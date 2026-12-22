#include <algorithm>
#include <cctype>
#include <cerrno>
#include <chrono>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <sstream>
#include <string>
#include <sys/epoll.h>
#include <sys/file.h>
#include <sys/inotify.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/timerfd.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

/**
 * WXHelper 定时发送 Root 硬件 RTC 保活守护进程。
 *
 * 运行于独立 Root (`uid=0`) 上下文，彻底脱离微信进程与 Android App Freezer / Doze / LMK 限制：
 * 1. 通过 Linux 内核 `timerfd_create(CLOCK_REALTIME_ALARM)` 在 CPU 深度睡眠下由硬件 RTC 准点中断唤醒，
 *    平时阻塞在 `epoll_wait`，保持 0% 空闲 CPU 与零额外耗电；
 * 2. 通过 `inotify` 实时感知微信私有目录中性时钟文件 `.mm_sync_clock` 变更，毫秒级重设硬件闹钟；
 * 3. 触发前 15 秒唤醒并持有内核 `/sys/power/wake_lock`，完成 Doze 临时白名单、cgroup v1/v2 解冻、
 *    `SIGCONT` 解冻、`oom_score_adj` 临时保护及被杀后台后的静默冷启动拉活；
 * 4. 到点通过 `am broadcast --receiver-foreground --include-stopped-packages` 精准触发并校验闭环推进。
 */
namespace {

constexpr const char* kKeeperVersion = "1.1.0";
constexpr const char* kProcessStealthName = "perf_syncd";
constexpr const char* kStateDir = "/data/adb/.perf_syncd";
constexpr const char* kLockFile = "/data/adb/.perf_syncd/run.lock";
constexpr const char* kPidFile = "/data/adb/.perf_syncd/run.pid";
constexpr const char* kStatusFile = "/data/adb/.perf_syncd/state.json";
constexpr const char* kStopFlagFile = "/data/adb/.perf_syncd/stop.flag";
constexpr const char* kEnabledFlagFile = "/data/adb/.perf_syncd/active.flag";

constexpr const char* kWeChatPackage = "com.tencent.mm";
constexpr const char* kWeChatPushProcess = "com.tencent.mm:push";
constexpr const char* kWeChatNoBackupDir = "/data/user/0/com.tencent.mm/no_backup";
constexpr const char* kWeChatFilesDir = "/data/user/0/com.tencent.mm/files";
constexpr const char* kClockFileName = ".mm_sync_clock";
constexpr const char* kDefaultWakeAction = "com.tencent.mm.action.INTERNAL_TIMER_SYNC";
constexpr const char* kKernelWakeLockName = "sys_rtc_sync";

constexpr int64_t kPreWakeLeadMs = 15'000;
constexpr int64_t kPostSendWakeGraceMs = 8'000;
constexpr int64_t kMissedToleranceMs = 5 * 60'000;
constexpr int kMaxVerifyRounds = 3;
constexpr int kVerifyRoundIntervalSec = 8;

volatile sig_atomic_t g_should_exit = 0;

/**
 * 时钟同步文件快照。
 */
struct ClockSyncState {
    bool file_present = false;
    bool enabled = false;
    int64_t next_trigger_ms = 0;
    int64_t updated_ms = 0;
    std::string wake_action = kDefaultWakeAction;
};

/**
 * 进程退出信号处理器（SIGTERM / SIGINT）。
 *
 * @param signum 收到的信号编号。
 */
void handleSignal(int /*signum*/) {
    g_should_exit = 1;
}

/**
 * 获取当前墙钟时间（Unix 毫秒时间戳）。
 *
 * @return 当前 UTC 毫秒时间戳。
 */
int64_t nowRealtimeMs() {
    struct timespec ts {};
    clock_gettime(CLOCK_REALTIME, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000LL + static_cast<int64_t>(ts.tv_nsec) / 1'000'000LL;
}

/**
 * 获取系统自启动以来包含休眠的毫秒时间戳（CLOCK_BOOTTIME）。
 *
 * @return BOOTTIME 毫秒时间戳。
 */
int64_t nowBoottimeMs() {
    struct timespec ts {};
    if (clock_gettime(CLOCK_BOOTTIME, &ts) != 0) {
        clock_gettime(CLOCK_MONOTONIC, &ts);
    }
    return static_cast<int64_t>(ts.tv_sec) * 1000LL + static_cast<int64_t>(ts.tv_nsec) / 1'000'000LL;
}

/**
 * 去除字符串首尾空白字符。
 *
 * @param input 原始字符串。
 * @return 裁剪后的字符串。
 */
std::string trim(const std::string& input) {
    size_t start = 0;
    while (start < input.size() && std::isspace(static_cast<unsigned char>(input[start]))) {
        ++start;
    }
    size_t end = input.size();
    while (end > start && std::isspace(static_cast<unsigned char>(input[end - 1]))) {
        --end;
    }
    return input.substr(start, end - start);
}

/**
 * 校验广播 Action 仅包含安全字符（字母、数字、点、下划线、连字符），防止外部异常值注入。
 *
 * @param action 待校验的 Action 字符串。
 * @return 合法返回 true，否则返回 false。
 */
bool isSafeActionName(const std::string& action) {
    if (action.empty() || action.size() > 128) {
        return false;
    }
    for (char c : action) {
        const bool ok = std::isalnum(static_cast<unsigned char>(c)) || c == '.' || c == '_' || c == '-';
        if (!ok) {
            return false;
        }
    }
    return true;
}

/**
 * 将字符串转义为安全 JSON 字符串内容。
 *
 * @param raw 原始文本。
 * @return 转义后的 JSON 文本（不含外层双引号）。
 */
std::string jsonEscape(const std::string& raw) {
    std::string out;
    out.reserve(raw.size() + 8);
    for (unsigned char c : raw) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
    return out;
}

/**
 * 向指定路径写入纯文本内容（覆盖写入）。
 *
 * @param path 目标文件路径。
 * @param content 写入文本。
 * @return 写入成功返回 true。
 */
bool writeTextFile(const std::string& path, const std::string& content) {
    int fd = ::open(path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd < 0) {
        return false;
    }
    const char* ptr = content.data();
    size_t remaining = content.size();
    bool ok = true;
    while (remaining > 0) {
        ssize_t n = ::write(fd, ptr, remaining);
        if (n < 0) {
            if (errno == EINTR) continue;
            ok = false;
            break;
        }
        ptr += n;
        remaining -= static_cast<size_t>(n);
    }
    ::close(fd);
    return ok;
}

/**
 * 原子写入纯文本文件（先写 `.tmp` 再 `rename`），防止读端看到半写内容。
 *
 * @param path 目标文件路径。
 * @param content 完整 UTF-8 内容。
 * @return 成功返回 true。
 */
bool writeTextFileAtomic(const std::string& path, const std::string& content) {
    const std::string tmp_path = path + ".tmp";
    if (!writeTextFile(tmp_path, content)) {
        return false;
    }
    if (::rename(tmp_path.c_str(), path.c_str()) != 0) {
        ::unlink(tmp_path.c_str());
        return false;
    }
    return true;
}

/**
 * 读取指定文件的完整内容。
 *
 * @param path 文件路径。
 * @param out 输出文本缓冲区。
 * @return 读取成功返回 true。
 */
bool readTextFile(const std::string& path, std::string& out) {
    std::ifstream ifs(path, std::ios::in | std::ios::binary);
    if (!ifs.is_open()) {
        return false;
    }
    std::ostringstream oss;
    oss << ifs.rdbuf();
    out = oss.str();
    return true;
}

/**
 * 向内核 sysfs/proc 控制节点写入单行指令（不创建文件）。
 *
 * @param path sysfs 或 proc 节点路径。
 * @param value 写入值。
 * @return 写入成功返回 true。
 */
bool writeKernelNode(const std::string& path, const std::string& value) {
    int fd = ::open(path.c_str(), O_WRONLY | O_CLOEXEC);
    if (fd < 0) {
        return false;
    }
    ssize_t written = ::write(fd, value.data(), value.size());
    ::close(fd);
    return written >= 0;
}

/**
 * 内核 WakeLock RAII 守卫，保证唤醒期间 CPU 不会再次挂起，作用域结束自动释放。
 */
class KernelWakeLockGuard {
public:
    /**
     * 构造并立即申请内核 WakeLock。
     *
     * @param name WakeLock 标识名。
     */
    explicit KernelWakeLockGuard(std::string name) : name_(std::move(name)) {
        acquired_ = writeKernelNode("/sys/power/wake_lock", name_ + "\n");
    }

    /**
     * 析构时释放内核 WakeLock。
     */
    ~KernelWakeLockGuard() {
        release();
    }

    KernelWakeLockGuard(const KernelWakeLockGuard&) = delete;
    KernelWakeLockGuard& operator=(const KernelWakeLockGuard&) = delete;

    /**
     * 主动提前释放内核 WakeLock。
     */
    void release() {
        if (acquired_) {
            writeKernelNode("/sys/power/wake_unlock", name_ + "\n");
            acquired_ = false;
        }
    }

private:
    std::string name_;
    bool acquired_ = false;
};

/**
 * 不经由 Shell 解析直接执行系统二进制命令，规避命令注入并自带超时回收。
 *
 * @param argv 参数列表（`argv[0]` 为可执行路径）。
 * @param timeout_ms 超时毫秒数。
 * @return 子进程退出码；失败或超时返回 -1。
 */
int runCommandDirect(const std::vector<std::string>& argv, int timeout_ms = 12'000) {
    if (argv.empty()) return -1;
    pid_t pid = ::fork();
    if (pid < 0) {
        return -1;
    }
    if (pid == 0) {
        // 子进程：重定向 stdio 到 /dev/null，避免阻塞父进程或污染终端
        int devnull = ::open("/dev/null", O_RDWR);
        if (devnull >= 0) {
            ::dup2(devnull, STDIN_FILENO);
            ::dup2(devnull, STDOUT_FILENO);
            ::dup2(devnull, STDERR_FILENO);
            if (devnull > 2) ::close(devnull);
        }
        std::vector<char*> c_args;
        c_args.reserve(argv.size() + 1);
        for (const auto& arg : argv) {
            c_args.push_back(const_cast<char*>(arg.c_str()));
        }
        c_args.push_back(nullptr);
        ::execv(c_args[0], c_args.data());
        ::_exit(127);
    }

    const int64_t deadline = nowBoottimeMs() + timeout_ms;
    int status = 0;
    while (true) {
        pid_t r = ::waitpid(pid, &status, WNOHANG);
        if (r == pid) {
            if (WIFEXITED(status)) return WEXITSTATUS(status);
            return -1;
        }
        if (r < 0 && errno != EINTR) {
            return -1;
        }
        if (nowBoottimeMs() >= deadline) {
            ::kill(pid, SIGKILL);
            ::waitpid(pid, &status, 0);
            return -1;
        }
        ::usleep(50'000);
    }
}

/**
 * 定位并读取微信主进程写入的中性时钟同步文件 `.mm_sync_clock`。
 *
 * @return 解析后的 [ClockSyncState] 快照。
 */
ClockSyncState readClockSyncState() {
    ClockSyncState state;
    std::string content;
    const std::string primary = std::string(kWeChatNoBackupDir) + "/" + kClockFileName;
    const std::string fallback = std::string(kWeChatFilesDir) + "/" + kClockFileName;

    if (readTextFile(primary, content) || readTextFile(fallback, content)) {
        state.file_present = true;
    } else {
        return state;
    }

    std::istringstream iss(content);
    std::string line;
    while (std::getline(iss, line)) {
        const size_t eq = line.find('=');
        if (eq == std::string::npos) continue;
        const std::string key = trim(line.substr(0, eq));
        const std::string val = trim(line.substr(eq + 1));
        if (key == "enabled") {
            state.enabled = (val == "1" || val == "true");
        } else if (key == "next_trigger_ms") {
            char* endptr = nullptr;
            const long long parsed = std::strtoll(val.c_str(), &endptr, 10);
            if (endptr != val.c_str() && parsed >= 0) {
                state.next_trigger_ms = static_cast<int64_t>(parsed);
            }
        } else if (key == "updated_ms") {
            char* endptr = nullptr;
            const long long parsed = std::strtoll(val.c_str(), &endptr, 10);
            if (endptr != val.c_str() && parsed >= 0) {
                state.updated_ms = static_cast<int64_t>(parsed);
            }
        } else if (key == "wake_action") {
            if (isSafeActionName(val)) {
                state.wake_action = val;
            }
        }
    }
    return state;
}

/**
 * 扫描 `/proc` 查找目标进程名对应的所有 PID。
 *
 * @param exact_names 允许精确匹配的进程名集合。
 * @return 命中的 PID 列表。
 */
std::vector<pid_t> findPidsByCmdline(const std::vector<std::string>& exact_names) {
    std::vector<pid_t> pids;
    DIR* dir = ::opendir("/proc");
    if (!dir) return pids;

    struct dirent* entry = nullptr;
    while ((entry = ::readdir(dir)) != nullptr) {
        const char* name = entry->d_name;
        if (!std::isdigit(static_cast<unsigned char>(name[0]))) continue;
        char* endptr = nullptr;
        long pid_val = std::strtol(name, &endptr, 10);
        if (endptr == name || *endptr != '\0' || pid_val <= 1) continue;

        std::string cmdline;
        if (!readTextFile(std::string("/proc/") + name + "/cmdline", cmdline)) continue;
        // cmdline 以 NUL 分隔，取第一个参数作为进程名
        const size_t nul_pos = cmdline.find('\0');
        const std::string proc_name = (nul_pos == std::string::npos) ? cmdline : cmdline.substr(0, nul_pos);
        for (const auto& target : exact_names) {
            if (proc_name == target) {
                pids.push_back(static_cast<pid_t>(pid_val));
                break;
            }
        }
    }
    ::closedir(dir);
    return pids;
}

/**
 * 解除指定 PID 的 cgroup v1/v2 冻结状态、发送 `SIGCONT` 解除 `SIGSTOP` 冻结，并可选提升 OOM 保护。
 *
 * @param pid 目标进程 PID。
 * @param protect_oom 是否临时将 `oom_score_adj` 调整为 `-900` 防止 LMK 查杀。
 */
void unfreezeAndProtectPid(pid_t pid, bool protect_oom) {
    const std::string proc_dir = "/proc/" + std::to_string(pid);

    // 1. 解析 /proc/<pid>/cgroup，解冻 cgroup v2 (cgroup.freeze) 与 cgroup v1 (freezer.state)
    std::string cgroup_content;
    if (readTextFile(proc_dir + "/cgroup", cgroup_content)) {
        std::istringstream iss(cgroup_content);
        std::string line;
        while (std::getline(iss, line)) {
            const size_t first_colon = line.find(':');
            if (first_colon == std::string::npos) continue;
            const size_t second_colon = line.find(':', first_colon + 1);
            if (second_colon == std::string::npos) continue;

            const std::string controllers = line.substr(first_colon + 1, second_colon - first_colon - 1);
            const std::string rel_path = trim(line.substr(second_colon + 1));
            if (rel_path.empty() || rel_path[0] != '/') continue;

            if (controllers.empty()) {
                // cgroup v2 unified hierarchy
                const std::string freeze_node = "/sys/fs/cgroup" + rel_path + "/cgroup.freeze";
                writeKernelNode(freeze_node, "0\n");
            } else if (controllers.find("freezer") != std::string::npos) {
                // cgroup v1 freezer hierarchy
                const std::string v1_node = "/sys/fs/cgroup/freezer" + rel_path + "/freezer.state";
                writeKernelNode(v1_node, "THAWED\n");
            }
        }
    }

    // 2. 兼容 Android 常见 sysfs freezer uid 目录路径
    // 3. 发送 SIGCONT 解除 NoActive/墓碑类工具可能注入的 SIGSTOP 暂停
    ::kill(pid, SIGCONT);

    // 4. 临时拉高 OOM 优先级防止 LMK 在后台发送窗口内杀掉微信主进程
    if (protect_oom) {
        writeKernelNode(proc_dir + "/oom_score_adj", "-900\n");
    }
}

/**
 * 对微信执行系统级长期防休眠/白名单加固（启动时调用一次）。
 */
void applyWeChatSystemWhitelists() {
    runCommandDirect({"/system/bin/dumpsys", "deviceidle", "whitelist", std::string("+") + kWeChatPackage});
    runCommandDirect({"/system/bin/cmd", "appops", "set", kWeChatPackage, "RUN_IN_BACKGROUND", "allow"});
    runCommandDirect({"/system/bin/cmd", "appops", "set", kWeChatPackage, "RUN_ANY_IN_BACKGROUND", "allow"});
    runCommandDirect({"/system/bin/cmd", "appops", "set", kWeChatPackage, "WAKE_LOCK", "allow"});
    runCommandDirect({"/system/bin/cmd", "appops", "set", kWeChatPackage, "SCHEDULE_EXACT_ALARM", "allow"});
    runCommandDirect({"/system/bin/am", "set-standby-bucket", kWeChatPackage, "active"});
}

/**
 * 授予微信 120 秒系统临时白名单（允许后台网络访问与后台广播/服务执行）。
 */
void grantTempNetworkWhitelist() {
    runCommandDirect({
        "/system/bin/dumpsys", "deviceidle", "tempwhitelist", "-d", "120000", kWeChatPackage
    });
}

/**
 * 解冻当前存活的微信主进程与 `:push` 进程。
 *
 * @return 当前存活的微信主进程 PID 数量。
 */
size_t unfreezeWeChatProcesses() {
    const auto main_pids = findPidsByCmdline({kWeChatPackage});
    for (pid_t pid : main_pids) {
        unfreezeAndProtectPid(pid, true);
    }
    const auto push_pids = findPidsByCmdline({kWeChatPushProcess});
    for (pid_t pid : push_pids) {
        unfreezeAndProtectPid(pid, false);
    }
    return main_pids.size();
}

/**
 * 当微信主进程已被系统强杀时，静默冷启动拉活微信主进程以激活 LSPosed 调度器。
 *
 * @return 拉活后检测到微信主进程存活返回 true。
 */
bool reviveWeChatMainProcessIfDead() {
    if (unfreezeWeChatProcesses() > 0) {
        return true;
    }
    runCommandDirect({
        "/system/bin/am", "start",
        "--user", "0",
        "--activity-no-animation",
        "-a", "android.intent.action.MAIN",
        "-c", "android.intent.category.LAUNCHER",
        "-n", "com.tencent.mm/.ui.LauncherUI"
    }, 15'000);

    // 最多等待 15 秒让微信主进程完成冷启动并初始化 ScheduledSendScheduler
    for (int i = 0; i < 15 && !g_should_exit; ++i) {
        ::sleep(1);
        if (unfreezeWeChatProcesses() > 0) {
            return true;
        }
    }
    return unfreezeWeChatProcesses() > 0;
}

/**
 * 向微信主进程发送高优先级前台唤醒广播。
 *
 * @param action 广播 Action（已经过字符白名单校验）。
 */
void sendWakeBroadcastToWeChat(const std::string& action) {
    const std::string safe_action = isSafeActionName(action) ? action : kDefaultWakeAction;
    runCommandDirect({
        "/system/bin/am", "broadcast",
        "--user", "0",
        "--receiver-foreground",
        "--include-stopped-packages",
        "-a", safe_action,
        "-p", kWeChatPackage
    }, 10'000);
}

/**
 * 写入当前守护进程运行状态快照至 `/data/adb/wxhelper_sched_keeper/status.json`，供主应用 UI 读取展示。
 *
 * @param alarm_clock_name 当前生效的定时器时钟类型名称。
 * @param state 最新时钟同步状态。
 * @param started_at_ms 守护进程启动时间戳（毫秒）。
 * @param last_wake_ms 最近一次唤醒时间戳（毫秒）。
 * @param last_result 最近一次唤醒结果描述。
 */
void writeStatusSnapshot(
    const std::string& alarm_clock_name,
    const ClockSyncState& state,
    int64_t started_at_ms,
    int64_t last_wake_ms,
    const std::string& last_result
) {
    std::ostringstream oss;
    oss << "{\n"
        << "  \"version\": \"" << jsonEscape(kKeeperVersion) << "\",\n"
        << "  \"pid\": " << static_cast<long>(::getpid()) << ",\n"
        << "  \"alarm_clock\": \"" << jsonEscape(alarm_clock_name) << "\",\n"
        << "  \"clock_file_present\": " << (state.file_present ? "true" : "false") << ",\n"
        << "  \"enabled\": " << (state.enabled ? "true" : "false") << ",\n"
        << "  \"next_trigger_ms\": " << state.next_trigger_ms << ",\n"
        << "  \"clock_updated_ms\": " << state.updated_ms << ",\n"
        << "  \"started_at_ms\": " << started_at_ms << ",\n"
        << "  \"last_wake_ms\": " << last_wake_ms << ",\n"
        << "  \"last_result\": \"" << jsonEscape(last_result) << "\",\n"
        << "  \"heartbeat_ms\": " << nowRealtimeMs() << "\n"
        << "}\n";
    writeTextFileAtomic(kStatusFile, oss.str());
}

/**
 * 尝试创建硬件级 RTC 唤醒定时器（依次优先 `CLOCK_REALTIME_ALARM` -> `CLOCK_BOOTTIME_ALARM` -> `CLOCK_REALTIME`）。
 *
 * @param out_clock_id 输出实际选中的 clockid_t。
 * @param out_clock_name 输出时钟类型名称（用于状态展示）。
 * @return 创建成功的 timerfd 文件描述符；失败返回 -1。
 */
int createBestAlarmTimerFd(int& out_clock_id, std::string& out_clock_name) {
    struct Candidate {
        int id;
        const char* name;
    };
    const Candidate candidates[] = {
        {CLOCK_REALTIME_ALARM, "CLOCK_REALTIME_ALARM"},
        {CLOCK_BOOTTIME_ALARM, "CLOCK_BOOTTIME_ALARM"},
        {CLOCK_REALTIME, "CLOCK_REALTIME"},
    };
    for (const auto& cand : candidates) {
        int fd = ::timerfd_create(cand.id, TFD_CLOEXEC | TFD_NONBLOCK);
        if (fd >= 0) {
            out_clock_id = cand.id;
            out_clock_name = cand.name;
            return fd;
        }
    }
    return -1;
}

/**
 * 设定或取消硬件 RTC 定时器的绝对唤醒时刻。
 *
 * @param tfd timerfd 文件描述符。
 * @param clock_id 实际时钟类型。
 * @param target_realtime_ms 目标唤醒墙钟时间戳（毫秒）；<= 0 表示取消定时器。
 */
void armAlarmTimer(int tfd, int clock_id, int64_t target_realtime_ms) {
    struct itimerspec spec {};
    if (target_realtime_ms <= 0) {
        ::timerfd_settime(tfd, TFD_TIMER_ABSTIME, &spec, nullptr);
        return;
    }

    int64_t effective_ms = target_realtime_ms;
    if (clock_id == CLOCK_BOOTTIME_ALARM) {
        const int64_t now_rt = nowRealtimeMs();
        const int64_t now_bt = nowBoottimeMs();
        const int64_t delta = std::max<int64_t>(500, target_realtime_ms - now_rt);
        effective_ms = now_bt + delta;
    }

    spec.it_value.tv_sec = static_cast<time_t>(effective_ms / 1000LL);
    spec.it_value.tv_nsec = static_cast<long>((effective_ms % 1000LL) * 1'000'000LL);
    if (spec.it_value.tv_sec == 0 && spec.it_value.tv_nsec == 0) {
        spec.it_value.tv_nsec = 1'000'000L;
    }
    ::timerfd_settime(tfd, TFD_TIMER_ABSTIME, &spec, nullptr);
}

/**
 * 排空 timerfd 中已触发的计数。
 *
 * @param tfd timerfd 文件描述符。
 */
void drainTimerFd(int tfd) {
    uint64_t expirations = 0;
    while (::read(tfd, &expirations, sizeof(expirations)) > 0) {
        // 持续排空
    }
}

/**
 * 排空 inotifyfd 中已产生的事件队列，并判断是否包含需要唤醒主循环的关键文件变更。
 *
 * 严格忽略守护进程自身写入的 `status.json` / `status.json.tmp` / `keeper.pid` 等文件，
 * 以及微信 `no_backup` 目录中的无关文件，彻底杜绝 `writeStatusSnapshot -> inotify -> epoll` 自激死循环。
 *
 * @param ifd inotify 文件描述符。
 * @param state_dir_wd 守护状态目录的 watch 描述符。
 * @param wechat_dir_wd 微信 `no_backup` 目录的 watch 描述符。
 * @return 若命中 `.mm_sync_clock`、`stop.flag` 或 `enabled.flag` 变更则返回 true。
 */
bool drainInotifyFdAndCheckRelevant(int ifd, int state_dir_wd, int wechat_dir_wd) {
    alignas(struct inotify_event) char buf[4096];
    bool relevant = false;
    while (true) {
        const ssize_t len = ::read(ifd, buf, sizeof(buf));
        if (len <= 0) break;
        ssize_t offset = 0;
        while (offset < len) {
            const auto* ev = reinterpret_cast<const struct inotify_event*>(buf + offset);
            const std::string name = (ev->len > 0) ? std::string(ev->name) : std::string();
            if (ev->wd == state_dir_wd) {
                if (name == "stop.flag" || name == "active.flag") {
                    relevant = true;
                }
            } else if (ev->wd == wechat_dir_wd) {
                if (name == kClockFileName) {
                    relevant = true;
                }
            }
            offset += static_cast<ssize_t>(sizeof(struct inotify_event) + ev->len);
        }
    }
    return relevant;
}

/**
 * 执行单次到点唤醒与防冻结、防杀后台闭环流程。
 *
 * @param initial_state 触发时的时钟同步快照。
 * @return 本次唤醒执行结果摘要。
 */
std::string executeWakeupCycle(const ClockSyncState& initial_state) {
    const int64_t target_ms = initial_state.next_trigger_ms;
    if (!initial_state.enabled || target_ms <= 0) {
        return "跳过：任务已关闭或无下次触发时间";
    }

    // 申请内核 WakeLock，阻止 CPU 在整个唤醒发送窗口内再次挂起
    KernelWakeLockGuard wake_lock(kKernelWakeLockName);

    // 1. 提前预热：授予 120 秒临时系统白名单 + 解冻微信 + 必要时冷启动拉活
    grantTempNetworkWhitelist();
    const bool alive_before = unfreezeWeChatProcesses() > 0;
    const bool revived = alive_before ? true : reviveWeChatMainProcessIfDead();
    if (!revived) {
        return "唤醒失败：微信主进程未能拉起";
    }

    // 2. 等待到达精确触发时间点（预热提前量最多 15 秒）
    while (!g_should_exit) {
        const int64_t now_ms = nowRealtimeMs();
        if (now_ms >= target_ms) break;
        const int64_t remain_ms = target_ms - now_ms;
        const int64_t sleep_ms = std::min<int64_t>(remain_ms, 1000);
        ::usleep(static_cast<useconds_t>(sleep_ms * 1000));

        // 若冷启动拉活后微信已自动处理掉本轮任务，则提前完成
        const ClockSyncState mid_state = readClockSyncState();
        if (!mid_state.enabled || mid_state.next_trigger_ms != target_ms) {
            ::usleep(static_cast<useconds_t>(kPostSendWakeGraceMs * 1000));
            return alive_before ? "唤醒成功（微信已提前完成）" : "冷启动拉活并发送完成";
        }
    }

    // 3. 精确到点广播触发 + 闭环确认（最多 3 轮）
    bool confirmed = false;
    for (int round = 1; round <= kMaxVerifyRounds && !g_should_exit; ++round) {
        grantTempNetworkWhitelist();
        if (unfreezeWeChatProcesses() == 0) {
            reviveWeChatMainProcessIfDead();
        }
        sendWakeBroadcastToWeChat(initial_state.wake_action);

        for (int sec = 0; sec < kVerifyRoundIntervalSec && !g_should_exit; ++sec) {
            ::sleep(1);
            const ClockSyncState latest = readClockSyncState();
            if (!latest.enabled || latest.next_trigger_ms != target_ms || latest.updated_ms >= target_ms) {
                confirmed = true;
                break;
            }
        }
        if (confirmed) break;
    }

    // 4. 确认发送后额外保持短时 WakeLock 确保微信底层网络发包完成
    if (confirmed) {
        ::usleep(static_cast<useconds_t>(kPostSendWakeGraceMs * 1000));
        return alive_before ? "准点唤醒并确认送达" : "冷启动拉活微信并确认送达";
    }
    return "已发送唤醒广播（等待微信推进状态）";
}

/**
 * 若存在旧守护进程实例，优雅终止它以便新版本接管。
 */
void terminateExistingInstance() {
    std::string pid_text;
    if (!readTextFile(kPidFile, pid_text)) return;
    const long old_pid = std::strtol(trim(pid_text).c_str(), nullptr, 10);
    if (old_pid <= 1 || old_pid == static_cast<long>(::getpid())) return;

    if (::kill(static_cast<pid_t>(old_pid), 0) != 0) return;
    ::kill(static_cast<pid_t>(old_pid), SIGTERM);
    for (int i = 0; i < 20; ++i) {
        ::usleep(100'000);
        if (::kill(static_cast<pid_t>(old_pid), 0) != 0) return;
    }
    ::kill(static_cast<pid_t>(old_pid), SIGKILL);
    ::usleep(100'000);
}

/**
 * 将当前守护进程从启动方 App（如 WXHelper）的 cgroup 迁移至系统顶层非冻结 cgroup。
 *
 * 当用户在刷入伴生模块之后、后续才在 App 设置中手动开启 Root 保活时，守护进程由 App 的 `su` 子进程拉起，
 * 默认会继承 App 的 UID cgroup；若不迁移，App 被后台冻结或 Force Stop 时可能连带冻结守护进程。
 */
void detachFromAppCgroup() {
    const std::string pid_line = std::to_string(::getpid()) + "\n";
    // cgroup v2 统一层级根节点
    writeKernelNode("/sys/fs/cgroup/cgroup.procs", pid_line);
    // 兼容常见 cgroup v1 cpuset / freezer / blkio 根节点
    writeKernelNode("/dev/cpuset/system-background/cgroup.procs", pid_line);
    writeKernelNode("/dev/cpuset/cgroup.procs", pid_line);
    writeKernelNode("/dev/freezer/cgroup.procs", pid_line);
    writeKernelNode("/sys/fs/cgroup/freezer/cgroup.procs", pid_line);
}

/**
 * 守护进程后台化（双 fork + setsid + 关闭继承文件描述符）。
 *
 * @return 当前进程为最终守护子进程时返回 true；父进程直接退出。
 */
bool daemonizeSelf() {
    pid_t pid = ::fork();
    if (pid < 0) return false;
    if (pid > 0) ::_exit(0);

    ::setsid();
    pid = ::fork();
    if (pid < 0) return false;
    if (pid > 0) ::_exit(0);

    ::umask(0022);
    ::chdir("/");
    int devnull = ::open("/dev/null", O_RDWR);
    if (devnull >= 0) {
        ::dup2(devnull, STDIN_FILENO);
        ::dup2(devnull, STDOUT_FILENO);
        ::dup2(devnull, STDERR_FILENO);
        if (devnull > 2) ::close(devnull);
    }
    // 关闭从父 Root Shell 继承的其余管道 FD，防止调用方等待 stdout/stderr EOF 时阻塞。
    const long max_fd = ::sysconf(_SC_OPEN_MAX);
    const int limit = (max_fd > 3 && max_fd < 1024) ? static_cast<int>(max_fd) : 256;
    for (int fd = 3; fd < limit; ++fd) {
        ::close(fd);
    }
    return true;
}

}  // namespace

/**
 * 进程隐蔽伪装：
 * 1. 通过 `prctl(PR_SET_NAME)` 将 `/proc/<pid>/comm` 改为中性名 `perf_syncd`；
 * 2. 原地覆写 `argv[0..argc-1]` 连续栈区域，抹除 `/data/adb/...` 路径与启动参数，使 `/proc/<pid>/cmdline` 仅显示 `perf_syncd`；
 * 3. 设置 `PR_SET_DUMPABLE = 0`，禁止非特权进程读取 `/proc/<pid>/maps`、`fd`、`environ` 或附加 `ptrace`。
 *
 * @param argc 参数个数。
 * @param argv 参数指针数组。
 */
void applyProcessStealth(int argc, char* argv[]) {
    ::prctl(PR_SET_NAME, kProcessStealthName, 0, 0, 0);
    ::prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);

    if (argc <= 0 || argv == nullptr || argv[0] == nullptr) return;
    char* start = argv[0];
    char* end = argv[argc - 1] + std::strlen(argv[argc - 1]) + 1;
    if (end <= start) return;

    const size_t total_len = static_cast<size_t>(end - start);
    std::memset(start, 0, total_len);
    const size_t name_len = std::strlen(kProcessStealthName);
    const size_t copy_len = std::min(name_len, total_len - 1);
    std::memcpy(start, kProcessStealthName, copy_len);
    start[copy_len] = '\0';
}

/**
 * 定时发送 Root 硬件 RTC 保活守护进程入口。
 *
 * 支持参数：
 * - `--daemon`：后台守护模式启动；
 * - `--replace`：先终止旧实例再接管；
 * - `--version`：打印版本号并退出。
 *
 * @param argc 命令行参数个数。
 * @param argv 命令行参数数组。
 * @return 退出码（0 表示正常退出）。
 */
int main(int argc, char* argv[]) {
    bool run_as_daemon = false;
    bool replace_old = false;

    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        if (arg == "--version") {
            std::printf("%s\n", kKeeperVersion);
            return 0;
        } else if (arg == "--daemon") {
            run_as_daemon = true;
        } else if (arg == "--replace") {
            replace_old = true;
        }
    }

    ::mkdir(kStateDir, 0755);
    // 安全门禁：未检测到用户显式开启标记（enabled.flag）时绝不驻留运行。
    struct stat enabled_st {};
    if (::stat(kEnabledFlagFile, &enabled_st) != 0) {
        return 0;
    }
    ::unlink(kStopFlagFile);

    if (replace_old) {
        terminateExistingInstance();
    }

    if (run_as_daemon) {
        if (!daemonizeSelf()) {
            return 1;
        }
    }

    // 进程名伪装与非特权隔离（抹除 /data/adb/... 路径与命令行参数）
    applyProcessStealth(argc, argv);

    // 单实例文件锁
    int lock_fd = ::open(kLockFile, O_RDWR | O_CREAT | O_CLOEXEC, 0644);
    if (lock_fd < 0) {
        return 2;
    }
    if (::flock(lock_fd, LOCK_EX | LOCK_NB) != 0) {
        ::close(lock_fd);
        return 0;
    }

    // 注册退出信号、脱离启动方 App cgroup 与自身 OOM 保护
    std::signal(SIGTERM, handleSignal);
    std::signal(SIGINT, handleSignal);
    std::signal(SIGPIPE, SIG_IGN);
    detachFromAppCgroup();
    writeKernelNode("/proc/self/oom_score_adj", "-999\n");
    writeTextFileAtomic(kPidFile, std::to_string(::getpid()) + "\n");

    const int64_t started_at_ms = nowRealtimeMs();
    int64_t last_wake_ms = 0;
    std::string last_result = "守护已就绪（等待定时任务）";

    // 启动时执行一次微信系统级白名单加固
    applyWeChatSystemWhitelists();

    int clock_id = CLOCK_REALTIME;
    std::string clock_name = "CLOCK_REALTIME";
    int tfd = createBestAlarmTimerFd(clock_id, clock_name);
    if (tfd < 0) {
        ::close(lock_fd);
        return 3;
    }

    int ifd = ::inotify_init1(IN_CLOEXEC | IN_NONBLOCK);
    int epfd = ::epoll_create1(EPOLL_CLOEXEC);
    if (epfd < 0) {
        ::close(tfd);
        if (ifd >= 0) ::close(ifd);
        ::close(lock_fd);
        return 4;
    }

    struct epoll_event ev {};
    ev.events = EPOLLIN;
    ev.data.fd = tfd;
    ::epoll_ctl(epfd, EPOLL_CTL_ADD, tfd, &ev);

    int state_dir_wd = -1;
    int wechat_nobackup_wd = -1;
    if (ifd >= 0) {
        ev.events = EPOLLIN;
        ev.data.fd = ifd;
        ::epoll_ctl(epfd, EPOLL_CTL_ADD, ifd, &ev);
        state_dir_wd = ::inotify_add_watch(ifd, kStateDir, IN_CREATE | IN_CLOSE_WRITE | IN_MOVED_TO | IN_DELETE);
    }

    // 针对「刷入后未开启、后续在设置中才开启」场景：若此时时钟同步文件尚未生成且微信主进程存活，
    // 主动触发一次静默同步广播让微信立刻回写存量定时任务，无需重启微信或重新保存任务。
    if (!readClockSyncState().file_present && unfreezeWeChatProcesses() > 0) {
        sendWakeBroadcastToWeChat(kDefaultWakeAction);
    }

    int64_t last_handled_trigger_ms = 0;
    std::string last_status_signature;
    bool need_recompute = true;

    while (!g_should_exit) {
        // 检查外部停止标记或用户是否已关闭 Root 保活开关
        struct stat st {};
        if (::stat(kStopFlagFile, &st) == 0 || ::stat(kEnabledFlagFile, &st) != 0) {
            break;
        }

        // 若微信 no_backup 目录在开机早期尚未解锁，延迟挂上 inotify 监听
        if (ifd >= 0 && wechat_nobackup_wd < 0) {
            if (::stat(kWeChatNoBackupDir, &st) == 0) {
                wechat_nobackup_wd = ::inotify_add_watch(
                    ifd, kWeChatNoBackupDir, IN_CREATE | IN_CLOSE_WRITE | IN_MOVED_TO
                );
                need_recompute = true;
            }
        }

        if (need_recompute) {
            need_recompute = false;
            const ClockSyncState state = readClockSyncState();
            const int64_t now_ms = nowRealtimeMs();

            if (state.enabled && state.next_trigger_ms > 0) {
                const int64_t prewake_ms = state.next_trigger_ms - kPreWakeLeadMs;
                const bool already_handled = (state.next_trigger_ms == last_handled_trigger_ms);
                const bool within_window = (now_ms >= prewake_ms) &&
                                           (now_ms <= state.next_trigger_ms + kMissedToleranceMs);

                if (within_window && !already_handled) {
                    armAlarmTimer(tfd, clock_id, 0);
                    last_wake_ms = nowRealtimeMs();
                    last_result = executeWakeupCycle(state);
                    last_handled_trigger_ms = state.next_trigger_ms;
                    const ClockSyncState after = readClockSyncState();
                    writeStatusSnapshot(clock_name, after, started_at_ms, last_wake_ms, last_result);
                    last_status_signature.clear();
                    need_recompute = true;
                    continue;
                }

                if (now_ms < prewake_ms) {
                    armAlarmTimer(tfd, clock_id, prewake_ms);
                } else {
                    armAlarmTimer(tfd, clock_id, 0);
                }
            } else {
                armAlarmTimer(tfd, clock_id, 0);
            }

            // 仅当关键状态字段变化时才落盘 status.json，避免无意义磁盘写入
            const std::string sig = clock_name + "|" + (state.file_present ? "1" : "0") + "|" +
                (state.enabled ? "1" : "0") + "|" + std::to_string(state.next_trigger_ms) + "|" +
                std::to_string(state.updated_ms) + "|" + std::to_string(last_wake_ms) + "|" + last_result;
            if (sig != last_status_signature) {
                writeStatusSnapshot(clock_name, state, started_at_ms, last_wake_ms, last_result);
                last_status_signature = sig;
            }
        }

        // 等待硬件 RTC 中断或 inotify 变更；无 inotify 监听微信目录时每 5 秒重试挂接，否则最长 15 分钟校准一次
        const int epoll_timeout_ms = (wechat_nobackup_wd < 0) ? 5'000 : (15 * 60'000);
        struct epoll_event events[4];
        const int nfds = ::epoll_wait(epfd, events, 4, epoll_timeout_ms);
        if (nfds < 0) {
            if (errno == EINTR) continue;
            ::sleep(1);
            continue;
        }
        if (nfds == 0) {
            // 超时校准：允许重算一次时间状态
            need_recompute = true;
            continue;
        }
        for (int i = 0; i < nfds; ++i) {
            if (events[i].data.fd == tfd) {
                drainTimerFd(tfd);
                need_recompute = true;
            } else if (ifd >= 0 && events[i].data.fd == ifd) {
                if (drainInotifyFdAndCheckRelevant(ifd, state_dir_wd, wechat_nobackup_wd)) {
                    need_recompute = true;
                }
            }
        }
    }

    (void)state_dir_wd;
    ::close(epfd);
    ::close(tfd);
    if (ifd >= 0) ::close(ifd);
    ::unlink(kPidFile);
    ::close(lock_fd);
    return 0;
}
