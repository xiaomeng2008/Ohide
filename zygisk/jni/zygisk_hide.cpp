#include "zygisk.hpp"
#include "zygisk_hide_core.hpp"

#ifdef WXH_ENABLE_LOG
#include <android/log.h>
#endif
#include <atomic>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <fcntl.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <sys/system_properties.h>
#include <sys/uio.h>
#include <unistd.h>
#include <cstdarg>

static_assert(std::atomic<uint64_t>::is_always_lock_free,
              "64-bit atomic fd bitset must be lock-free on AArch64");

namespace {

using wxh_core::AlignPageRange;
using wxh_core::ContainsIgnoreCaseObf;
using wxh_core::ContainsIgnoreCasePlain;
using wxh_core::DecodeBase64Url256;
using wxh_core::EndsWithIgnoreCase;
using wxh_core::EqualsIgnoreCaseObf;
using wxh_core::ExecRange;
using wxh_core::FormatHex16;
using wxh_core::FormatUint;
using wxh_core::HasEnabledListenersSignature;
using wxh_core::HasStringCollectionReturnSig;
using wxh_core::InlinePatchedSite;
using wxh_core::IsBlockedJavaClassName;
using wxh_core::IsBlockedXposedClassName;
using wxh_core::IsBlockedXposedField;
using wxh_core::IsRootArtifactPath;
using wxh_core::IsSanitizedProcFile;
using wxh_core::IsSelfMemPath;
using wxh_core::IsTaskLeafPath;
using wxh_core::IsTrustedLoaderName;
using wxh_core::LinuxDirent64;
using wxh_core::MakeObf;
using wxh_core::MatchesProcess;
using wxh_core::MatchesScopeListText;
using wxh_core::ObfMarkerRef;
using wxh_core::ObfuscatedLiteral;
using wxh_core::Sha256Raw;
using wxh_core::ShouldHideText;
using wxh_core::StartsWithIgnoreCaseObf;
using wxh_core::StripArm64Tag;
using wxh_core::kDirent64HeaderSize;
using wxh_core::kDirentFilterBatchSize;

#ifdef WXH_ENABLE_LOG
constexpr auto kObfLogTag = MakeObf<0x31>("WxHelper.ZygiskHide");
constexpr const char *kLogTag = "PerfCache";
/**
 * @brief 运行期日志开关：`persist.sys.wxh.log=1` 才输出日志（进程内缓存一次）。
 *
 * 日志开关保持常编译但默认静默（默认关闭），调试时开属性即可看；关闭后 Zero 输出。
 */
static bool WxhLogEnabled() {
    static const bool enabled = []() {
        char buf[PROP_VALUE_MAX]{};
        const int n = __system_property_get("persist.sys.wxh.log", buf);
        return n > 0 && buf[0] == '1';
    }();
    return enabled;
}
static int WxhLogPrint(int prio, const char *tag, const char *fmt, ...) {
    if (!WxhLogEnabled()) return 0;
    // 动态解析 liblog：避免给模块增加 DT_NEEDED liblog.so，保持与作者发布版接近的链接画像。
    using LogVPrintFn = int (*)(int, const char *, const char *, va_list);
    static LogVPrintFn fn = []() -> LogVPrintFn {
        void *h = dlopen("liblog.so", RTLD_NOW | RTLD_LOCAL);
        if (!h) return nullptr;
        return reinterpret_cast<LogVPrintFn>(dlsym(h, "__android_log_vprint"));
    }();
    if (!fn) return 0;
    va_list ap;
    va_start(ap, fmt);
    const int r = fn(prio, tag, fmt, ap);
    va_end(ap);
    return r;
}
#define __android_log_print WxhLogPrint
#endif
constexpr auto kObfTargetProcess = MakeObf<0x47>("com.tencent.mm");
constexpr auto kObfSelfModulePackage = MakeObf<0x63>("com.mfxiao.wxhelper");
constexpr auto kObfSelfModulePackage2 = MakeObf<0xB7>("dev.probe.normsg");
constexpr auto kObfStatusSuffixExtra =
    MakeObf<0x9D>(";wechat_installed=1;wechat_adapted=1;wechat_vc=3220");
constexpr auto kObfScopeListFile = MakeObf<0x5B>("scope.list");
constexpr auto kObfVirtualControlPrefix = MakeObf<0x79>("/proc/self/wxhb/");
constexpr auto kObfStatusSuffix = MakeObf<0x85>(";zygisk_loaded=1");
constexpr auto kObfStatusDiagFmt = MakeObf<0x87>(";plt_ok=%d;dl_hook=%d;jni_skipped_self=1;linux_open=%d;cfi_ok=%d");
constexpr auto kObfNormsgSubstr = MakeObf<0x49>("wechatnormsg");

/**
 * @brief 获取经 `pthread_once` 预解码的目标加固库名称子串（避免明文落入 `.rodata`）。
 * @return `"wechatnormsg"` C 字符串。
 */
const char *GetDecodedNormsgSubstr() {
    static char buf[sizeof(kObfNormsgSubstr.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kObfNormsgSubstr.Decode(buf); });
    return buf;
}

// RSA-2048 公钥模数 N（大端序 256 字节，e = 65537）。
// 伴生模块仅持有公钥，即使被反编译也无法伪造签名调用控制接口。
constexpr uint8_t kRsaModulus[256] = {
    0xBC, 0xC4, 0xE3, 0xA0, 0x47, 0x13, 0x3F, 0x38, 0xEE, 0x2C, 0x38, 0xAA, 0x47, 0x28, 0x27, 0x0C,
    0x37, 0xF7, 0xEF, 0xF1, 0x87, 0xF6, 0xBF, 0x1D, 0x92, 0xDA, 0x82, 0x15, 0x8D, 0x0E, 0x00, 0xED,
    0x57, 0x28, 0xC2, 0x1E, 0xBE, 0xA9, 0x8A, 0x37, 0x55, 0xFE, 0x81, 0xF2, 0xEE, 0xB3, 0x71, 0x70,
    0x4F, 0xA6, 0x18, 0x27, 0x92, 0x6C, 0xC7, 0xD9, 0xDE, 0x8A, 0x73, 0x5C, 0x94, 0x74, 0x01, 0xC8,
    0xD1, 0xD4, 0xC8, 0x0A, 0xA8, 0x91, 0xC3, 0x71, 0xD6, 0xD5, 0xA7, 0x60, 0xDB, 0x55, 0xB2, 0xC5,
    0x7B, 0xB7, 0x46, 0xC2, 0x90, 0x6E, 0x38, 0xF5, 0xF9, 0x3F, 0xF2, 0xCF, 0x41, 0x32, 0xD4, 0xCE,
    0x92, 0x85, 0x02, 0x27, 0xCD, 0x71, 0x2D, 0x05, 0xB2, 0xC2, 0x89, 0x57, 0xBA, 0x27, 0x7A, 0xFF,
    0xCC, 0xC4, 0x9C, 0x88, 0xED, 0x37, 0xD2, 0xDC, 0x6D, 0xFD, 0xC0, 0x44, 0x4B, 0x3C, 0xB1, 0x0C,
    0x0E, 0x07, 0xBD, 0xF9, 0xEF, 0x28, 0xF6, 0x89, 0x95, 0x1F, 0xB5, 0xCB, 0x56, 0x60, 0x19, 0x7C,
    0x2F, 0xAF, 0x87, 0x0B, 0x50, 0x40, 0x08, 0x07, 0xC4, 0x98, 0x23, 0x22, 0x8F, 0x05, 0x80, 0x49,
    0x50, 0x2A, 0x54, 0x93, 0x1A, 0x2F, 0x0F, 0x45, 0x67, 0x1D, 0x0C, 0xDC, 0xF9, 0x03, 0x77, 0x56,
    0x35, 0xA2, 0x51, 0x8F, 0x27, 0xD9, 0xE5, 0xBD, 0x8E, 0x24, 0x09, 0xF8, 0xC6, 0x33, 0x9F, 0x91,
    0x12, 0x79, 0x05, 0x30, 0x4A, 0xEC, 0xD9, 0xCE, 0x7A, 0x7F, 0xA5, 0x74, 0x15, 0xD6, 0x23, 0x69,
    0xBC, 0x0D, 0x9C, 0xC0, 0xDD, 0x81, 0xCB, 0x2D, 0x52, 0x9D, 0xB7, 0xA8, 0x72, 0x3C, 0x38, 0xD7,
    0x91, 0x62, 0xAD, 0xA5, 0x76, 0x27, 0x6F, 0x0B, 0x61, 0xEB, 0xA8, 0x82, 0x3E, 0x36, 0x96, 0xB6,
    0x32, 0x94, 0x50, 0x88, 0xF6, 0x7C, 0x3D, 0x70, 0xF9, 0x37, 0xA5, 0xE8, 0x23, 0xB3, 0xCA, 0x35
};

/** @brief 细粒度 JNI 功能开关位（通过 `persist.sys.wxh.jni_feat` 控制，默认全开 `0xFF`）。 */
enum JniFeatureBit : uint32_t {
    kFeatXposedBridge = 1U << 0U,
    kFeatGetArtMethod = 1U << 1U,
    kFeatAccessFlags = 1U << 2U,
    kFeatAttestChallenge = 1U << 3U,
    kFeatClassLoad = 1U << 4U,
    kFeatSettingsSecure = 1U << 5U,
    kFeatProxy = 1U << 6U,
    kFeatDynCollections = 1U << 7U,
};

zygisk::Api *gApi = nullptr;
bool gIsSelfApp = false;
std::atomic<bool> gHideArmed{false};
std::atomic<bool> gBindConsumed{false};
std::atomic<bool> gJniHooksInstalled{false};
std::atomic<bool> gNormsgPatched{false};
std::atomic<bool> gPltHooksOk{false};
std::atomic<bool> gDlHookOk{false};
std::atomic<bool> gRuntimeLoadHookOk{false};
std::atomic<bool> gCfiShadowMapped{false};
std::atomic<bool> gCfiShadowOk{true};

int (*orig_open)(const char *pathname, int flags, ...) = nullptr;
int (*orig_open_2)(const char *pathname, int flags) = nullptr;
int (*orig_openat)(int dirfd, const char *pathname, int flags, ...) = nullptr;
int (*orig_openat_2)(int dirfd, const char *pathname, int flags) = nullptr;
int (*orig_faccessat)(int dirfd, const char *pathname, int mode, int flags) = nullptr;
int (*orig_access)(const char *pathname, int mode) = nullptr;
FILE *(*orig_fopen)(const char *pathname, const char *mode) = nullptr;
FILE *(*orig_popen)(const char *command, const char *type) = nullptr;
jclass (*orig_find_class)(JNIEnv *env, const char *name) = nullptr;
jmethodID (*orig_get_method_id)(JNIEnv *env, jclass clazz, const char *name, const char *sig) = nullptr;
jfieldID (*orig_get_field_id)(JNIEnv *env, jclass clazz, const char *name, const char *sig) = nullptr;
jmethodID (*orig_get_static_method_id)(JNIEnv *env, jclass clazz, const char *name, const char *sig) = nullptr;
jfieldID (*orig_get_static_field_id)(JNIEnv *env, jclass clazz, const char *name, const char *sig) = nullptr;
jobject (*orig_call_object_method_v)(JNIEnv *env, jobject obj, jmethodID mid, va_list args) = nullptr;
jobject (*orig_call_object_method_a)(JNIEnv *env, jobject obj, jmethodID mid, const jvalue *args) = nullptr;
jobject (*orig_call_static_object_method_v)(JNIEnv *env, jclass clazz, jmethodID mid, va_list args) = nullptr;
jobject (*orig_call_static_object_method_a)(JNIEnv *env, jclass clazz, jmethodID mid, const jvalue *args) = nullptr;
void *gOrigCallObjectMethodRaw = nullptr;
void *gOrigCallStaticObjectMethodRaw = nullptr;
jmethodID gAttestChallengeMid = nullptr;
jmethodID gClassForName1Mid = nullptr;
jmethodID gClassForName3Mid = nullptr;
jmethodID gClassLoaderLoadClass1Mid = nullptr;
jmethodID gClassLoaderLoadClass2Mid = nullptr;
jmethodID gClassGetDeclaredMethodMid = nullptr;
jmethodID gClassGetDeclaredFieldMid = nullptr;
jmethodID gSettingsSecureGetStringMid = nullptr;
jmethodID gSettingsSecureGetStringForUserMid = nullptr;
jmethodID gProxyGetInvocationHandlerMid = nullptr;
jmethodID gClassGetClassLoaderMid = nullptr;
jmethodID gClassGetNameMid = nullptr;
jmethodID gLoaderGetNameMid = nullptr;
jmethodID gLoaderGetParentMid = nullptr;
jclass gExecutableClsGlobal = nullptr;
jclass gMethodClsGlobal = nullptr;
jclass gConstructorClsGlobal = nullptr;
jclass gListClsGlobal = nullptr;
jclass gSetClsGlobal = nullptr;
jclass gStringClsGlobal = nullptr;
jclass gStringArrayClsGlobal = nullptr;
constexpr size_t kMaxTrackedDynamicMids = 8;

/**
 * @brief 线程安全动态 `jmethodID` 跟踪表：写入端互斥保护，热路径读取端完全无锁。
 */
struct DynamicMidTable {
    pthread_mutex_t writeMutex = PTHREAD_MUTEX_INITIALIZER;
    std::atomic<size_t> count{0};
    std::atomic<jmethodID> mids[kMaxTrackedDynamicMids]{};
};

DynamicMidTable gGetDexPathsMids{};
DynamicMidTable gGetEnabledListenersMids{};
JavaVM *gJavaVm = nullptr;

constexpr size_t kMaxNormsgExecRanges = 8;
pthread_mutex_t gNormsgRangeMutex = PTHREAD_MUTEX_INITIALIZER;
ExecRange gNormsgExecRanges[kMaxNormsgExecRanges]{};
std::atomic<size_t> gNormsgExecRangeCount{0};

ssize_t (*orig_readlinkat)(int dirfd, const char *pathname, char *buf, size_t bufsiz) = nullptr;
ssize_t (*orig_readlink)(const char *pathname, char *buf, size_t bufsiz) = nullptr;
int (*orig_stat)(const char *pathname, struct stat *statbuf) = nullptr;
int (*orig_lstat)(const char *pathname, struct stat *statbuf) = nullptr;
int (*orig_fstat)(int fd, struct stat *statbuf) = nullptr;
int (*orig_fstatat)(int dirfd, const char *pathname, struct stat *statbuf, int flags) = nullptr;
int (*orig_statfs)(const char *pathname, struct statfs *buf) = nullptr;
int (*orig_fstatfs)(int fd, struct statfs *buf) = nullptr;
int (*orig_close)(int fd) = nullptr;
int (*orig_dup)(int oldfd) = nullptr;
int (*orig_dup2)(int oldfd, int newfd) = nullptr;
int (*orig_dup3)(int oldfd, int newfd, int flags) = nullptr;
ssize_t (*orig_read)(int fd, void *buf, size_t count) = nullptr;
ssize_t (*orig_pread64)(int fd, void *buf, size_t count, off64_t offset) = nullptr;
DIR *(*orig_opendir)(const char *name) = nullptr;
struct dirent *(*orig_readdir)(DIR *dirp) = nullptr;
struct dirent *(*orig_readdir64)(DIR *dirp) = nullptr;
ssize_t (*orig_getdents64)(int fd, void *dirp, size_t count) = nullptr;
void *(*orig_dlopen)(const char *filename, int flags) = nullptr;
void *(*orig_android_dlopen_ext)(const char *filename, int flags, const void *extinfo) = nullptr;
void *(*orig_loader_dlopen)(const char *filename, int flags, const void *caller_addr) = nullptr;
void *(*orig_loader_android_dlopen_ext)(
    const char *filename, int flags, const void *extinfo, const void *caller_addr) = nullptr;
void *(*orig_dlsym)(void *handle, const char *symbol) = nullptr;
void *(*orig_dlvsym)(void *handle, const char *symbol, const char *version) = nullptr;
// 预解析 Bionic linker 底层 __loader_* 入口：用于在 HookedDlopen/HookedDlsym 转发时原样透传 caller_addr，
// 保持系统/APEX/厂商库的 linker namespace 语义不被本模块匿名代码页破坏。
void *(*gRealLoaderDlopen)(const char *filename, int flags, const void *caller_addr) = nullptr;
void *(*gRealLoaderAndroidDlopenExt)(
    const char *filename, int flags, const void *extinfo, const void *caller_addr) = nullptr;
void *(*gRealLoaderDlsym)(void *handle, const char *symbol, const void *caller_addr) = nullptr;
void *(*gRealLoaderDlvsym)(
    void *handle, const char *symbol, const char *version, const void *caller_addr) = nullptr;
int (*orig_dl_iterate_phdr)(int (*callback)(struct dl_phdr_info *, size_t, void *), void *data) = nullptr;
int (*orig_system_property_get)(const char *name, char *value) = nullptr;
const void *(*orig_system_property_find)(const char *name) = nullptr;
int (*orig_prop_read)(const void *propInfo, char *name, char *value) = nullptr;
void (*orig_prop_read_callback)(
    const void *propInfo,
    void (*callback)(void *, const char *, const char *, uint32_t),
    void *cookie) = nullptr;
jobject (*orig_jni_linux_open)(JNIEnv *env, jobject thiz, jstring path, jint flags, jint mode) = nullptr;
jstring (*orig_runtime_native_load)(
    JNIEnv *env, jclass cls, jstring filename, jobject classLoader, jclass caller) = nullptr;

constexpr size_t kMaxInlineSvcSites = 128;

InlinePatchedSite gInlinePatchedSites[kMaxInlineSvcSites]{};
std::atomic<size_t> gInlinePatchedSiteCount{0};

/**
 * @brief 创建匿名 memfd 并写入指定文本，返回文件偏移已重置到 0 的句柄。
 * @param text 待写入内容。
 * @param len 字节长度。
 * @return 成功返回 memfd，失败返回 -1。
 */
int CreateMemfdWithText(const char *text, size_t len) {
    const int fd = static_cast<int>(
        syscall(__NR_memfd_create, wxh_core::GetDecodedMemfdPerfCacheName() + 6, 1 /* MFD_CLOEXEC */));
    if (fd < 0) return -1;
    (void)write(fd, text, len);
    (void)lseek(fd, 0, SEEK_SET);
    return fd;
}

/**
 * @brief 轻量 POSIX 互斥锁作用域守卫，避免引入 `libc++` 线程同步及全局析构开销。
 */
class PthreadMutexGuard {
public:
    /**
     * @brief 加锁构造。
     * @param mtx 目标互斥锁指针。
     */
    explicit PthreadMutexGuard(pthread_mutex_t *mtx) : mtx_(mtx) {
        if (mtx_) pthread_mutex_lock(mtx_);
    }

    /**
     * @brief 析构解锁。
     */
    ~PthreadMutexGuard() {
        if (mtx_) pthread_mutex_unlock(mtx_);
    }

    PthreadMutexGuard(const PthreadMutexGuard &) = delete;
    PthreadMutexGuard &operator=(const PthreadMutexGuard &) = delete;

private:
    pthread_mutex_t *mtx_;
};

// --- 目录项 / 文件系统 / 系统属性探针所需的常量与共享状态 ---

constexpr unsigned long kOverlayFsMagic = 0x794C7630UL; // OVERLAYFS_SUPER_MAGIC
constexpr unsigned long kTmpFsMagic = 0x01021994UL;     // TMPFS_MAGIC / rootfs
constexpr unsigned long kRamFsMagic = 0x858458F6UL;     // RAMFS_MAGIC
constexpr size_t kPropValueMax = 92;                    // PROP_VALUE_MAX
constexpr size_t kStaticMemfdAliases = 8;
constexpr size_t kHardMaxMemfdAliases = 2048;
constexpr size_t kFastFdBitsetWords = 1024U / 64U;

/**
 * @brief 伪造 `/proc` 文件句柄的别名记录。
 *
 * `SanitizeProcFileFd` 把清洗后的内容写入 memfd 交给宿主，但宿主会用
 * `readlink("/proc/self/fd/N")` 反查句柄真实来源，`fstat` 也会看到 memfd 的体积与设备号。
 * 该结构保存原始路径（512 字节容量，完整容纳 378B+ 的 `/proc/self/wxhb/...` 控制路径）与
 * 原始 `struct stat`，供 `readlink*` / `fstat*` 还原成“原 `/proc` 文件”视图。
 */
struct MemfdAlias {
    int fd;
    dev_t memDev;
    ino_t memIno;
    char path[512];
    struct stat realStat;
};

pthread_mutex_t gAliasMutex = PTHREAD_MUTEX_INITIALIZER;
MemfdAlias gStaticMemfdAliases[kStaticMemfdAliases]{};
MemfdAlias *gMemfdAliases = gStaticMemfdAliases;
size_t gMemfdAliasCap = kStaticMemfdAliases;
size_t gMemfdAliasCount = 0;
size_t gMemfdAliasCursor = 0;
std::atomic<uint64_t> gAliasFdBits[kFastFdBitsetWords]{};
std::atomic<uint32_t> gAliasOverflowCount{0};
std::atomic<uint32_t> gAliasActiveCount{0};
std::atomic<int> gAliasLockOwnerTid{0};

/**
 * @brief 无锁快筛：判断 `fd` 是否可能拥有 memfd 别名（绝大多数普通句柄零锁直通）。
 * @param fd 目标句柄。
 * @return 可能存在别名返回 true，绝对不存在返回 false。
 */
inline bool MightHaveMemfdAlias(int fd) {
    if (fd < 0) return false;
    if (gAliasActiveCount.load(std::memory_order_acquire) == 0) return false;
    if (static_cast<unsigned>(fd) < 1024U) {
        const uint64_t word = gAliasFdBits[fd >> 6].load(std::memory_order_acquire);
        return (word & (1ULL << (fd & 63))) != 0;
    }
    return gAliasOverflowCount.load(std::memory_order_acquire) > 0;
}

/**
 * @brief 在已持有 `gAliasMutex` 时为 `fd` 置位快速位图或递增溢出计数。
 * @param fd 目标句柄。
 */
inline void SetAliasFdBitLocked(int fd) {
    if (fd < 0) return;
    if (static_cast<unsigned>(fd) < 1024U) {
        gAliasFdBits[fd >> 6].fetch_or(1ULL << (fd & 63), std::memory_order_release);
    } else {
        gAliasOverflowCount.fetch_add(1U, std::memory_order_release);
    }
}

/**
 * @brief 在已持有 `gAliasMutex` 时确认没有其他槽位仍占用 `fd` 后清除快速位图/溢出计数。
 * @param fd 目标句柄。
 */
inline void ClearAliasFdBitIfUnusedLocked(int fd) {
    if (fd < 0) return;
    for (size_t i = 0; i < gMemfdAliasCount; ++i) {
        if (gMemfdAliases[i].fd == fd) return;
    }
    if (static_cast<unsigned>(fd) < 1024U) {
        gAliasFdBits[fd >> 6].fetch_and(~(1ULL << (fd & 63)), std::memory_order_release);
    } else {
        uint32_t cur = gAliasOverflowCount.load(std::memory_order_relaxed);
        while (cur > 0 && !gAliasOverflowCount.compare_exchange_weak(
                              cur, cur - 1U, std::memory_order_release, std::memory_order_relaxed)) {
        }
    }
}

/**
 * @brief 在已持有 `gAliasMutex` 时回收已关闭或被复用的过期别名槽位。
 */
void ReapStaleMemfdAliasesLocked() {
    size_t i = 0;
    while (i < gMemfdAliasCount) {
        struct stat now{};
        const int entryFd = gMemfdAliases[i].fd;
        if (syscall(__NR_fstat, entryFd, &now) != 0 ||
            now.st_dev != gMemfdAliases[i].memDev ||
            now.st_ino != gMemfdAliases[i].memIno) {
            gMemfdAliases[i] = gMemfdAliases[--gMemfdAliasCount];
            ClearAliasFdBitIfUnusedLocked(entryFd);
            continue;
        }
        ++i;
    }
    gAliasActiveCount.store(static_cast<uint32_t>(gMemfdAliasCount), std::memory_order_release);
}

/**
 * @brief 在已持有 `gAliasMutex` 时为新别名分配槽位：先回收过期项，满额则 `mmap` 扩容至 2048。
 * @param targetFd 欲登记的目标句柄（若已存在则原位更新）。
 * @param outAlreadyTracked 可选，输出是否命中已有 `targetFd` 槽位（用于避免重复递增溢出计数）。
 * @return 分配到的槽位下标。
 */
size_t AcquireMemfdAliasSlotLocked(int targetFd, bool *outAlreadyTracked = nullptr) {
    if (outAlreadyTracked) *outAlreadyTracked = false;
    for (size_t i = 0; i < gMemfdAliasCount; ++i) {
        if (gMemfdAliases[i].fd == targetFd) {
            if (outAlreadyTracked) *outAlreadyTracked = true;
            return i;
        }
    }
    if (gMemfdAliasCount < gMemfdAliasCap) {
        return gMemfdAliasCount++;
    }
    // 槽位满额时先通过 fstat 回收已关闭的过期句柄，避免无谓扩容或误逐出存活句柄。
    ReapStaleMemfdAliasesLocked();
    if (gMemfdAliasCount < gMemfdAliasCap) {
        return gMemfdAliasCount++;
    }
    if (gMemfdAliasCap < kHardMaxMemfdAliases) {
        size_t newCap = gMemfdAliasCap * 2U;
        if (newCap > kHardMaxMemfdAliases) newCap = kHardMaxMemfdAliases;
        void *mem = mmap(nullptr, newCap * sizeof(MemfdAlias), PROT_READ | PROT_WRITE,
                         MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (mem != MAP_FAILED) {
            std::memcpy(mem, gMemfdAliases, gMemfdAliasCount * sizeof(MemfdAlias));
            if (gMemfdAliases != gStaticMemfdAliases) {
                (void)munmap(gMemfdAliases, gMemfdAliasCap * sizeof(MemfdAlias));
            }
            gMemfdAliases = static_cast<MemfdAlias *>(mem);
            gMemfdAliasCap = newCap;
            return gMemfdAliasCount++;
        }
    }
    const size_t evictIdx = gMemfdAliasCursor++ % gMemfdAliasCap;
    const int oldFd = gMemfdAliases[evictIdx].fd;
    gMemfdAliases[evictIdx].fd = -1;
    ClearAliasFdBitIfUnusedLocked(oldFd);
    return evictIdx;
}

/**
 * @brief 登记伪造句柄与原始 `/proc` 路径的映射关系（含崩溃信号重入防护）。
 * @param memFd 返回给宿主的 memfd。
 * @param realFd 尚未关闭的原始 `/proc` 句柄；传 -1 表示没有对应的真实文件（如控制通道应答）。
 * @param path 对外呈现的原始路径。
 */
void RegisterMemfdAlias(int memFd, int realFd, const char *path) {
    if (memFd < 0 || !path) return;
    struct stat memStat{};
    struct stat realStat{};
    if (syscall(__NR_fstat, memFd, &memStat) != 0) return;
    realStat = memStat;
    if (realFd >= 0) {
        struct stat tmp{};
        if (syscall(__NR_fstat, realFd, &tmp) == 0) realStat = tmp;
    }

    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    // 防止同线程崩溃信号处理器在持有 gAliasMutex 期间再次触发 pthread_mutex_lock 自死锁。
    if (gAliasLockOwnerTid.load(std::memory_order_relaxed) == selfTid) return;

    PthreadMutexGuard lock(&gAliasMutex);
    gAliasLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    bool alreadyTrackedForFd = false;
    const size_t slot = AcquireMemfdAliasSlotLocked(memFd, &alreadyTrackedForFd);
    MemfdAlias &entry = gMemfdAliases[slot];
    entry.fd = memFd;
    entry.memDev = memStat.st_dev;
    entry.memIno = memStat.st_ino;
    const size_t pathLen = std::strlen(path);
    const size_t copyLen = pathLen < sizeof(entry.path) - 1 ? pathLen : sizeof(entry.path) - 1;
    std::memcpy(entry.path, path, copyLen);
    entry.path[copyLen] = '\0';
    entry.realStat = realStat;
    // 对 fd >= 1024 原位复用既有槽位时不重复累加 gAliasOverflowCount，防止溢出计数永久泄漏。
    if (!alreadyTrackedForFd || static_cast<unsigned>(memFd) < 1024U) {
        SetAliasFdBitLocked(memFd);
    }
    gAliasActiveCount.store(static_cast<uint32_t>(gMemfdAliasCount), std::memory_order_release);
    gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
}

/**
 * @brief 按 fd 查找别名记录，并用 `fstat` 复核该 fd 仍是当初的 memfd（防止 fd 复用误判）。
 * @param fd 待查句柄。
 * @param out 命中时写入别名副本。
 * @return 命中返回 true。
 */
bool LookupMemfdAlias(int fd, MemfdAlias *out) {
    if (!MightHaveMemfdAlias(fd) || !out) return false;
    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    if (gAliasLockOwnerTid.load(std::memory_order_relaxed) == selfTid) return false;

    PthreadMutexGuard lock(&gAliasMutex);
    gAliasLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    for (size_t i = 0; i < gMemfdAliasCount; ++i) {
        MemfdAlias &entry = gMemfdAliases[i];
        if (entry.fd != fd) continue;
        struct stat now{};
        if (syscall(__NR_fstat, fd, &now) != 0 ||
            now.st_dev != entry.memDev || now.st_ino != entry.memIno) {
            gMemfdAliases[i] = gMemfdAliases[--gMemfdAliasCount];
            ClearAliasFdBitIfUnusedLocked(fd);
            gAliasActiveCount.store(static_cast<uint32_t>(gMemfdAliasCount), std::memory_order_release);
            gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
            return false;
        }
        *out = entry;
        gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
        return true;
    }
    gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
    return false;
}

/**
 * @brief 注销指定 fd 的别名记录（`close` 时调用，避免 fd 号复用后视图错乱）。
 * @param fd 待注销句柄。
 */
void RemoveMemfdAlias(int fd) {
    if (!MightHaveMemfdAlias(fd)) return;
    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    if (gAliasLockOwnerTid.load(std::memory_order_relaxed) == selfTid) {
        if (static_cast<unsigned>(fd) < 1024U) {
            gAliasFdBits[fd >> 6].fetch_and(~(1ULL << (fd & 63)), std::memory_order_release);
        }
        return;
    }
    PthreadMutexGuard lock(&gAliasMutex);
    gAliasLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    for (size_t i = 0; i < gMemfdAliasCount; ++i) {
        if (gMemfdAliases[i].fd == fd) {
            gMemfdAliases[i] = gMemfdAliases[--gMemfdAliasCount];
            ClearAliasFdBitIfUnusedLocked(fd);
            gAliasActiveCount.store(static_cast<uint32_t>(gMemfdAliasCount), std::memory_order_release);
            gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
            return;
        }
    }
    gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
}

/**
 * @brief 把别名记录复制到新句柄（`dup`/`dup2`/`dup3` 复制出的是同一个文件）。
 * @param newFd 新句柄。
 * @param src 源别名记录。
 */
void CloneMemfdAlias(int newFd, const MemfdAlias &src) {
    if (newFd < 0) return;
    struct stat now{};
    if (syscall(__NR_fstat, newFd, &now) != 0) return;

    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    if (gAliasLockOwnerTid.load(std::memory_order_relaxed) == selfTid) return;

    PthreadMutexGuard lock(&gAliasMutex);
    gAliasLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    bool alreadyTrackedForFd = false;
    const size_t slot = AcquireMemfdAliasSlotLocked(newFd, &alreadyTrackedForFd);
    MemfdAlias &entry = gMemfdAliases[slot];
    entry.fd = newFd;
    entry.memDev = now.st_dev;
    entry.memIno = now.st_ino;
    std::memcpy(entry.path, src.path, sizeof(entry.path));
    entry.realStat = src.realStat;
    if (!alreadyTrackedForFd || static_cast<unsigned>(newFd) < 1024U) {
        SetAliasFdBitLocked(newFd);
    }
    gAliasActiveCount.store(static_cast<uint32_t>(gMemfdAliasCount), std::memory_order_release);
    gAliasLockOwnerTid.store(0, std::memory_order_relaxed);
}

// --- `/proc/<pid>/mem` 句柄跟踪（用于把内存读取还原成补丁前的原始指令） ---

constexpr size_t kMaxTrackedMemFds = 8;

/** @brief 被跟踪的 `/proc/<pid>/mem` 句柄（dev/ino 复核防止 fd 复用误判）。 */
struct TrackedMemFd {
    int fd;
    dev_t dev;
    ino_t ino;
};

TrackedMemFd gTrackedMemFds[kMaxTrackedMemFds]{
    {-1, 0, 0}, {-1, 0, 0}, {-1, 0, 0}, {-1, 0, 0},
    {-1, 0, 0}, {-1, 0, 0}, {-1, 0, 0}, {-1, 0, 0}
};
pthread_mutex_t gMemFdMutex = PTHREAD_MUTEX_INITIALIZER;
std::atomic<uint64_t> gMemFdBits[kFastFdBitsetWords]{};
std::atomic<uint32_t> gMemFdOverflowCount{0};
std::atomic<uint32_t> gMemFdActiveCount{0};
std::atomic<int> gMemFdLockOwnerTid{0};

/**
 * @brief 无锁快筛：判断 `fd` 是否可能正在被跟踪为 `/proc/<pid>/mem` 句柄。
 * @param fd 目标句柄。
 * @return 可能命中返回 true，绝对未跟踪返回 false。
 */
inline bool MightBeTrackedMemFd(int fd) {
    if (fd < 0) return false;
    if (gMemFdActiveCount.load(std::memory_order_acquire) == 0) return false;
    if (static_cast<unsigned>(fd) < 1024U) {
        const uint64_t word = gMemFdBits[fd >> 6].load(std::memory_order_acquire);
        return (word & (1ULL << (fd & 63))) != 0;
    }
    return gMemFdOverflowCount.load(std::memory_order_acquire) > 0;
}

/**
 * @brief 在已持有 `gMemFdMutex` 时同步原子位图与活跃计数。
 */
inline void SyncMemFdFastStateLocked() {
    uint32_t active = 0;
    uint32_t overflow = 0;
    uint64_t bits[kFastFdBitsetWords]{};
    for (size_t i = 0; i < kMaxTrackedMemFds; ++i) {
        const int tfd = gTrackedMemFds[i].fd;
        if (tfd < 0) continue;
        ++active;
        if (static_cast<unsigned>(tfd) < 1024U) {
            bits[tfd >> 6] |= (1ULL << (tfd & 63));
        } else {
            ++overflow;
        }
    }
    for (size_t w = 0; w < kFastFdBitsetWords; ++w) {
        gMemFdBits[w].store(bits[w], std::memory_order_release);
    }
    gMemFdOverflowCount.store(overflow, std::memory_order_release);
    gMemFdActiveCount.store(active, std::memory_order_release);
}

/**
 * @brief 按 fd 登记 `/proc/<pid>/mem` 句柄。
 * @param fd 已打开的句柄。
 */
void TrackMemFd(int fd) {
    if (fd < 0) return;
    struct stat st{};
    if (syscall(__NR_fstat, fd, &st) != 0) return;

    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    if (gMemFdLockOwnerTid.load(std::memory_order_relaxed) == selfTid) return;

    PthreadMutexGuard lock(&gMemFdMutex);
    gMemFdLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    size_t slot = 0;
    for (size_t i = 0; i < kMaxTrackedMemFds; ++i) {
        if (gTrackedMemFds[i].fd == fd || gTrackedMemFds[i].fd < 0) {
            slot = i;
            break;
        }
        if (i + 1 == kMaxTrackedMemFds) slot = 0;
    }
    gTrackedMemFds[slot].fd = fd;
    gTrackedMemFds[slot].dev = st.st_dev;
    gTrackedMemFds[slot].ino = st.st_ino;
    SyncMemFdFastStateLocked();
    gMemFdLockOwnerTid.store(0, std::memory_order_relaxed);
}

/**
 * @brief 路径命中本进程 `/proc/<pid>/mem` 时登记句柄。
 * @param fd 已打开的句柄。
 * @param path 打开路径。
 */
void MaybeTrackMemFd(int fd, const char *path) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) &&
        IsSelfMemPath(path, static_cast<long>(getpid()))) {
        TrackMemFd(fd);
    }
}

/**
 * @brief 注销 fd 的 mem 句柄跟踪。
 * @param fd 待注销句柄。
 */
void UntrackMemFd(int fd) {
    if (!MightBeTrackedMemFd(fd)) return;
    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    if (gMemFdLockOwnerTid.load(std::memory_order_relaxed) == selfTid) {
        if (static_cast<unsigned>(fd) < 1024U) {
            gMemFdBits[fd >> 6].fetch_and(~(1ULL << (fd & 63)), std::memory_order_release);
        }
        return;
    }
    PthreadMutexGuard lock(&gMemFdMutex);
    gMemFdLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    for (size_t i = 0; i < kMaxTrackedMemFds; ++i) {
        if (gTrackedMemFds[i].fd == fd) {
            gTrackedMemFds[i].fd = -1;
            SyncMemFdFastStateLocked();
            gMemFdLockOwnerTid.store(0, std::memory_order_relaxed);
            return;
        }
    }
    gMemFdLockOwnerTid.store(0, std::memory_order_relaxed);
}

/**
 * @brief 判断 fd 是否为被跟踪的 `/proc/<pid>/mem` 句柄（先原子位图快筛，再持锁 `fstat` 复核）。
 * @param fd 目标句柄。
 * @return 命中返回 true。
 */
bool IsTrackedMemFd(int fd) {
    if (!MightBeTrackedMemFd(fd)) return false;
    const int selfTid = static_cast<int>(syscall(__NR_gettid));
    if (gMemFdLockOwnerTid.load(std::memory_order_relaxed) == selfTid) return false;

    PthreadMutexGuard lock(&gMemFdMutex);
    gMemFdLockOwnerTid.store(selfTid, std::memory_order_relaxed);
    for (size_t i = 0; i < kMaxTrackedMemFds; ++i) {
        if (gTrackedMemFds[i].fd != fd) continue;
        struct stat st{};
        const bool match = (syscall(__NR_fstat, fd, &st) == 0 &&
                            st.st_dev == gTrackedMemFds[i].dev &&
                            st.st_ino == gTrackedMemFds[i].ino);
        if (!match) {
            gTrackedMemFds[i].fd = -1;
            SyncMemFdFastStateLocked();
        }
        gMemFdLockOwnerTid.store(0, std::memory_order_relaxed);
        return match;
    }
    gMemFdLockOwnerTid.store(0, std::memory_order_relaxed);
    return false;
}

/**
 * @brief 把按文件偏移读到的缓冲区中、被补丁覆盖的代码段字节还原为原始 `svc #0`。
 * @param buf 读取结果缓冲区。
 * @param fileOffset 本次读取对应的文件偏移（mem 文件即虚拟地址）。
 * @param len 实际读取字节数。
 */
void RewritePatchedBytesInBuffer(uint8_t *buf, uint64_t fileOffset, size_t len) {
    if (!buf || len == 0) return;
    const size_t siteCount = gInlinePatchedSiteCount.load(std::memory_order_acquire);
    if (siteCount == 0 || siteCount > kMaxInlineSvcSites) return;
    wxh_core::RewritePatchedBytesInBuffer(buf, fileOffset, len, gInlinePatchedSites, siteCount);
}

/**
 * @brief 解析 fd 当前指向的真实路径（`readlink("/proc/self/fd/<fd>")`）。
 * @param fd 目标句柄。
 * @param out 输出缓冲区。
 * @param outSize 输出缓冲区长度。
 * @return 解析成功返回 true。
 */
bool ResolveFdPath(int fd, char *out, size_t outSize) {
    if (fd < 0 || !out || outSize < 2) return false;
    char num[24];
    const size_t numLen = FormatUint(static_cast<long>(fd), num);

    char linkPath[64];
    std::memcpy(linkPath, "/proc/self/fd/", 14);
    std::memcpy(linkPath + 14, num, numLen + 1);

    const long ret = syscall(__NR_readlinkat, AT_FDCWD, linkPath, out, outSize - 1);
    if (ret <= 0) return false;
    out[ret] = '\0';
    return true;
}

/**
 * @brief 判断路径是否属于 `statfs` 探测关注的挂载点（模块/虚拟化痕迹最常出现的位置）。
 * @param path 待检查绝对路径。
 * @return 命中关注挂载前缀返回 true。
 */
bool IsMountProbePath(const char *path) {
    if (!path || path[0] != '/') return false;
    // `/data/local/tmp` 真机本来就是 tmpfs，强行改写反而制造新的不一致。
    if (std::strncmp(path, "/data/local", 11) == 0) return false;
    static constexpr const char *kPrefixes[] = {
        "/system", "/vendor", "/product", "/system_ext", "/odm", "/apex", "/data", "/storage"
    };
    for (const char *prefix : kPrefixes) {
        const size_t len = std::strlen(prefix);
        if (std::strncmp(path, prefix, len) == 0 && (path[len] == '\0' || path[len] == '/')) {
            return true;
        }
    }
    return false;
}

/**
 * @brief 逐级向上寻找最近的非 overlay/tmpfs 祖先挂载点，取回该分区真实的 `statfs`。
 *
 * 只纠正 `f_type` 不够：Magisk/KernelSU 的 overlay 会让 `/system` 报出 upper 层
 * （通常是 `/data`）的容量与 `f_fsid`，与真实只读分区差异极大。这里整块复制祖先挂载点
 * 的统计值；`system-as-root` 机型上祖先即系统分区本身，数值天然一致。
 *
 * @param path 待探测路径。
 * @param out 输出 `statfs`。
 * @return 找到可用祖先返回 true。
 */
bool FindUnderlyingStatfs(const char *path, struct statfs *out) {
    if (!path || path[0] != '/' || out == nullptr) return false;
    char buf[256];
    const size_t pathLen = std::strlen(path);
    const size_t copyLen = pathLen < sizeof(buf) - 1 ? pathLen : sizeof(buf) - 1;
    std::memcpy(buf, path, copyLen);
    buf[copyLen] = '\0';

    for (int depth = 0; depth < 8; ++depth) {
        char *slash = std::strrchr(buf, '/');
        if (!slash) return false;
        if (slash == buf) {
            buf[1] = '\0';
        } else {
            *slash = '\0';
        }
        struct statfs probe{};
        if (syscall(__NR_statfs, buf, &probe) == 0) {
            const unsigned long type = static_cast<unsigned long>(probe.f_type);
            if (type != kOverlayFsMagic && type != kTmpFsMagic && type != kRamFsMagic) {
                *out = probe;
                return true;
            }
        }
        if (std::strcmp(buf, "/") == 0) return false;
    }
    return false;
}

/**
 * @brief 把 overlay/tmpfs 等模块挂载痕迹纠正为该分区真实的文件系统类型。
 * @param path 被探测路径（`fstatfs` 场景由 fd 反查得到）。
 * @param buf 内核已填充的 `statfs` 结果。
 */
void MaskStatfsResult(const char *path, struct statfs *buf) {
    if (!path || !buf) return;
    const unsigned long type = static_cast<unsigned long>(buf->f_type);
    if (type != kOverlayFsMagic && type != kTmpFsMagic) return;
    if (!IsMountProbePath(path)) return;
    struct statfs underlying{};
    if (!FindUnderlyingStatfs(path, &underlying)) return;
    if (static_cast<unsigned long>(underlying.f_type) == type) return;
    *buf = underlying;
}

/** @brief 系统属性处置方式。 */
enum class PropAction : uint8_t {
    kHide,    // 视作属性不存在（`value` 恒为 nullptr）
    kForce,   // 无条件覆写为目标值
    kCorrect, // 与目标值不一致时才覆写（引导链 / 完整性状态类，真机本就一致时不制造额外差异）
};

/** @brief 系统属性覆写规则。 */
struct ObfPropRule {
    const uint8_t *name;
    size_t nameLen;
    uint8_t nameKey;
    const char *value;
    PropAction action;
};

constexpr auto kPropRootAccess = MakeObf<0x11>("persist.sys.root_access");
constexpr auto kPropVirtualCamEnabled = MakeObf<0x23>("persist.sys.virtualcam.enabled");
constexpr auto kPropVirtualCamFaudio = MakeObf<0x35>("persist.sys.virtualcam.faudio");
constexpr auto kPropVirtualCamPicpos = MakeObf<0x47>("persist.sys.virtualcam.picpos");
constexpr auto kPropVirtualCamPolicy = MakeObf<0x59>("persist.sys.virtualcam.policy");
constexpr auto kPropArmcloudAddr = MakeObf<0x6B>("ro.boot.armcloud_server_addr");
constexpr auto kPropFlashLocked = MakeObf<0x7D>("ro.boot.flash.locked");
constexpr auto kPropVerifiedBoot = MakeObf<0x8F>("ro.boot.verifiedbootstate");
constexpr auto kPropVbmetaState = MakeObf<0xA1>("ro.boot.vbmeta.device_state");
constexpr auto kPropVerityMode = MakeObf<0xB3>("ro.boot.veritymode");
constexpr auto kPropWarrantyBit = MakeObf<0xC5>("ro.boot.warranty_bit");
constexpr auto kPropSecureBootLock = MakeObf<0xD7>("ro.secureboot.lockstate");
constexpr auto kPropBootSelinux = MakeObf<0xE9>("ro.boot.selinux");
constexpr auto kPropDebuggable = MakeObf<0x1B>("ro.debuggable");
constexpr auto kPropSecure = MakeObf<0x2D>("ro.secure");
constexpr auto kPropAdbRoot = MakeObf<0x3F>("service.adb.root");

constexpr ObfPropRule kPropRules[] = {
    // Root 方案属性：直接按不存在处理，`sub_6722D0` 的 std::stoi 兜底分支随之失效。
    {kPropRootAccess.data, sizeof(kPropRootAccess.data), 0x11, nullptr, PropAction::kHide},
    {kPropArmcloudAddr.data, sizeof(kPropArmcloudAddr.data), 0x6B, nullptr, PropAction::kHide},
    // 虚拟摄像头注入（模块环境）。
    {kPropVirtualCamEnabled.data, sizeof(kPropVirtualCamEnabled.data), 0x23, "0", PropAction::kForce},
    {kPropVirtualCamFaudio.data, sizeof(kPropVirtualCamFaudio.data), 0x35, "0", PropAction::kForce},
    {kPropVirtualCamPicpos.data, sizeof(kPropVirtualCamPicpos.data), 0x47, "0", PropAction::kForce},
    {kPropVirtualCamPolicy.data, sizeof(kPropVirtualCamPolicy.data), 0x59, "0", PropAction::kForce},
    // Bootloader 锁 / AVB 引导链状态：解 BL 后真值为 0 / orange / unlocked / disabled。
    {kPropFlashLocked.data, sizeof(kPropFlashLocked.data), 0x7D, "1", PropAction::kCorrect},
    {kPropVerifiedBoot.data, sizeof(kPropVerifiedBoot.data), 0x8F, "green", PropAction::kCorrect},
    {kPropVbmetaState.data, sizeof(kPropVbmetaState.data), 0xA1, "locked", PropAction::kCorrect},
    {kPropVerityMode.data, sizeof(kPropVerityMode.data), 0xB3, "enforcing", PropAction::kCorrect},
    {kPropWarrantyBit.data, sizeof(kPropWarrantyBit.data), 0xC5, "0", PropAction::kCorrect},
    {kPropSecureBootLock.data, sizeof(kPropSecureBootLock.data), 0xD7, "locked", PropAction::kCorrect},
    {kPropBootSelinux.data, sizeof(kPropBootSelinux.data), 0xE9, "enforcing", PropAction::kCorrect},
    // 调试与提权开关。
    {kPropDebuggable.data, sizeof(kPropDebuggable.data), 0x1B, "0", PropAction::kCorrect},
    {kPropSecure.data, sizeof(kPropSecure.data), 0x2D, "1", PropAction::kCorrect},
    {kPropAdbRoot.data, sizeof(kPropAdbRoot.data), 0x3F, "0", PropAction::kForce},
};

/**
 * @brief 逐字节解密并比对属性名，避免明文属性名单落入 `.rodata`。
 */
bool MatchObfPropertyName(const char *name, const ObfPropRule &rule) {
    for (size_t i = 0; i < rule.nameLen; ++i) {
        const char expect = static_cast<char>(rule.name[i] ^ static_cast<uint8_t>(rule.nameKey + i * 17U));
        if (name[i] != expect) return false;
    }
    return name[rule.nameLen] == '\0';
}

/**
 * @brief 在属性覆写表中查找给定属性名（首字符预筛，避免热路径无谓解密）。
 * @param name 属性名。
 * @return 命中规则返回指针，否则返回 nullptr。
 */
const ObfPropRule *FindPropRule(const char *name) {
    if (!name || name[0] == '\0') return nullptr;
    const char head = name[0];
    if (head != 'p' && head != 'r' && head != 's') return nullptr;
    for (const auto &rule : kPropRules) {
        if (MatchObfPropertyName(name, rule)) return &rule;
    }
    return nullptr;
}

/** @brief Key Attestation 的 Builder 类名（attestation 专用，不与普通 KeyStore 用法重叠）。 */
constexpr auto kObfKeyGenBuilderCls = MakeObf<0xF5>("android/security/keystore/KeyGenParameterSpec$Builder");
/** @brief 设置 attestation challenge 的方法名。 */
constexpr auto kObfSetAttestChallenge = MakeObf<0xF7>("setAttestationChallenge");
/** @brief 上述方法的 JNI 签名（返回 Builder 自身，便于链式调用）。 */
constexpr auto kObfSetAttestChallengeSig =
    MakeObf<0xF9>("([B)Landroid/security/keystore/KeyGenParameterSpec$Builder;");
/** @brief 字段缺失时抛出的异常类名。 */
constexpr auto kObfNoSuchFieldError = MakeObf<0xFB>("java/lang/NoSuchFieldError");
/** @brief `FindClass` 阻断时抛出的标准 JNI 异常类名。 */
constexpr auto kObfNoClassDefFoundError = MakeObf<0x5F>("java/lang/NoClassDefFoundError");
#ifdef WXH_ENABLE_LOG
/** @brief Binder 动态代理检测的入口类（仅诊断自检使用）。 */
constexpr auto kObfActivityManagerCls = MakeObf<0xB9>("android/app/ActivityManager");
constexpr auto kObfActivityMgrSingleton = MakeObf<0xBB>("IActivityManagerSingleton");
constexpr auto kObfSingletonSig = MakeObf<0xBD>("Landroid/util/Singleton;");
constexpr auto kObfSingletonInstance = MakeObf<0xBF>("mInstance");
constexpr auto kObfObjectSig = MakeObf<0xC1>("Ljava/lang/Object;");
#endif

/** @brief ART `Executable`/`Method` 内部状态反射名与目标拦截方法/字段名。 */
constexpr auto kObfFieldAccessFlags = MakeObf<0x49>("accessFlags");
constexpr auto kObfMethodGetArtMethod = MakeObf<0x4B>("getArtMethod");
constexpr auto kObfMethodGetDexPaths = MakeObf<0x4D>("getDexPaths");
constexpr auto kObfMethodGetEnabledListeners = MakeObf<0x4F>("getEnabledListenerPackages");
constexpr auto kObfSettingAccessibility = MakeObf<0x51>("enabled_accessibility_services");
constexpr auto kObfSettingNotifListeners = MakeObf<0x53>("enabled_notification_listeners");
constexpr auto kObfClassNotFoundEx = MakeObf<0x55>("java/lang/ClassNotFoundException");
constexpr auto kObfNoSuchFieldEx = MakeObf<0x57>("java/lang/NoSuchFieldException");
constexpr auto kObfNoSuchMethodEx = MakeObf<0x59>("java/lang/NoSuchMethodException");
constexpr auto kObfNoSuchMethodErr = MakeObf<0x5B>("java/lang/NoSuchMethodError");
constexpr auto kObfIllegalArgEx = MakeObf<0x5D>("java/lang/IllegalArgumentException");

/**
 * @brief 获取经 `pthread_once` 预解码的 `getArtMethod` 方法名（避免热路径栈上重复解密）。
 * @return `"getArtMethod"` C 字符串。
 */
const char *GetDecodedArtMethodName() {
    static char buf[sizeof(kObfMethodGetArtMethod.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kObfMethodGetArtMethod.Decode(buf); });
    return buf;
}

/**
 * @brief 获取经 `pthread_once` 预解码的 `getDexPaths` 方法名。
 * @return `"getDexPaths"` C 字符串。
 */
const char *GetDecodedDexPathsName() {
    static char buf[sizeof(kObfMethodGetDexPaths.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kObfMethodGetDexPaths.Decode(buf); });
    return buf;
}

/**
 * @brief 获取经 `pthread_once` 预解码的 `getEnabledListenerPackages` 方法名。
 * @return `"getEnabledListenerPackages"` C 字符串。
 */
const char *GetDecodedEnabledListenersName() {
    static char buf[sizeof(kObfMethodGetEnabledListeners.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kObfMethodGetEnabledListeners.Decode(buf); });
    return buf;
}

/**
 * @brief 获取经 `pthread_once` 预解码的 `accessFlags` 字段名。
 * @return `"accessFlags"` C 字符串。
 */
const char *GetDecodedAccessFlagsName() {
    static char buf[sizeof(kObfFieldAccessFlags.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kObfFieldAccessFlags.Decode(buf); });
    return buf;
}

/**
 * @brief 以线程安全方式向 `DynamicMidTable` 追加不重复的 `jmethodID`（先写槽位再 release 发布计数）。
 * @param table 目标动态方法表。
 * @param mid 待记录的方法 ID。
 */
void TrackDynamicMid(DynamicMidTable &table, jmethodID mid) {
    if (mid == nullptr) return;
    PthreadMutexGuard lock(&table.writeMutex);
    const size_t n = table.count.load(std::memory_order_relaxed);
    for (size_t i = 0; i < n; ++i) {
        if (table.mids[i].load(std::memory_order_relaxed) == mid) return;
    }
    if (n < kMaxTrackedDynamicMids) {
        table.mids[n].store(mid, std::memory_order_release);
        table.count.store(n + 1, std::memory_order_release);
    }
}

/**
 * @brief 无锁判断给定 `jmethodID` 是否命中 `DynamicMidTable`。
 * @param table 目标动态方法表。
 * @param mid 待检查的方法 ID。
 * @return 命中返回 true。
 */
bool MatchesTrackedMid(const DynamicMidTable &table, jmethodID mid) {
    if (mid == nullptr) return false;
    const size_t n = table.count.load(std::memory_order_acquire);
    const size_t bound = n < kMaxTrackedDynamicMids ? n : kMaxTrackedDynamicMids;
    for (size_t i = 0; i < bound; ++i) {
        if (table.mids[i].load(std::memory_order_relaxed) == mid) return true;
    }
    return false;
}

/**
 * @brief 判断传入对象是否为 `java.lang.reflect.Executable`/`Method`/`Constructor` 的 `Class`。
 * @param env JNI 环境。
 * @param clsObj 待判定的 `Class` 对象。
 * @return 命中返回 true。
 */
bool IsReflectExecutableClass(JNIEnv *env, jobject clsObj) {
    if (env == nullptr || clsObj == nullptr) return false;
    return (gExecutableClsGlobal != nullptr && env->IsSameObject(clsObj, gExecutableClsGlobal)) ||
           (gMethodClsGlobal != nullptr && env->IsSameObject(clsObj, gMethodClsGlobal)) ||
           (gConstructorClsGlobal != nullptr && env->IsSameObject(clsObj, gConstructorClsGlobal));
}

/**
 * @brief 调用原始 `FindClass`（仅当 `orig_find_class` 未安装时回退 `env->FindClass`）。
 */
inline jclass CallOrigFindClass(JNIEnv *env, const char *name) {
    return orig_find_class != nullptr ? orig_find_class(env, name) : env->FindClass(name);
}

/**
 * @brief 调用原始 `GetMethodID`（仅当 `orig_get_method_id` 未安装时回退 `env->GetMethodID`）。
 */
inline jmethodID CallOrigGetMethodID(JNIEnv *env, jclass cls, const char *name, const char *sig) {
    return orig_get_method_id != nullptr ? orig_get_method_id(env, cls, name, sig)
                                         : env->GetMethodID(cls, name, sig);
}

/**
 * @brief 调用原始 `GetStaticMethodID`（仅当 `orig_get_static_method_id` 未安装时回退 `env->GetStaticMethodID`）。
 */
inline jmethodID CallOrigGetStaticMethodID(JNIEnv *env, jclass cls, const char *name, const char *sig) {
    return orig_get_static_method_id != nullptr ? orig_get_static_method_id(env, cls, name, sig)
                                                : env->GetStaticMethodID(cls, name, sig);
}

/**
 * @brief 通过原始 `CallObjectMethodA(nullptr)` 零参调用对象方法，绕开已改写的 JNI 表与变参转发。
 */
inline jobject CallOrigCallObjectMethod0(JNIEnv *env, jobject obj, jmethodID mid) {
    if (env == nullptr || obj == nullptr || mid == nullptr) return nullptr;
    return orig_call_object_method_a != nullptr
               ? orig_call_object_method_a(env, obj, mid, nullptr)
               : env->CallObjectMethod(obj, mid);
}

/**
 * @brief 抛出指定全限定 JNI 类名的异常并释放局部类引用。
 * @param env JNI 环境。
 * @param obfCls 混淆的异常类名。
 * @param msg 异常消息。
 */
template <size_t N, uint8_t Key>
void ThrowObfException(JNIEnv *env, const ObfuscatedLiteral<N, Key> &obfCls, const char *msg) {
    if (env == nullptr) return;
    char clsBuf[N + 1]{};
    obfCls.Decode(clsBuf);
    jclass exCls = CallOrigFindClass(env, clsBuf);
    if (exCls != nullptr) {
        env->ThrowNew(exCls, msg != nullptr ? msg : "");
        env->DeleteLocalRef(exCls);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

bool GetRuntimeClassName(JNIEnv *env, jobject obj, char *out, size_t outSize);

/**
 * @brief 判断给定的 `ClassLoader` 实例（含其运行时类名、`getName()` 及有界父类链）是否属于可信注入加载器。
 *
 * `PathClassLoader` / `InMemoryDexClassLoader` / `InjectedClassLoader` 的 `getName()` 默认常为 `null`，
 * 因此必须同时检查运行时类名（`loader.getClass().getName()`）、`loader.getName()`，并沿 `getParent()`
 * 最多向上走 8 层（避开 `BootClassLoader`），全部使用 `orig_*` 指针避免触发自身 JNI 钩子。
 *
 * @param env JNI 环境。
 * @param loader `ClassLoader` 对象。
 * @param loaderNameOut 可选，输出诊断用加载器名称（优先运行时类名或实例名）。
 * @param outSize 输出缓冲区大小。
 * @return 属于可信注入加载器返回 true。
 */
bool IsTrustedClassLoaderObj(
    JNIEnv *env, jobject loader, char *loaderNameOut = nullptr, size_t outSize = 0) {
    if (loaderNameOut != nullptr && outSize > 0) loaderNameOut[0] = '\0';
    if (env == nullptr || loader == nullptr) return false;

    constexpr int kMaxLoaderDepth = 8;
    jobject current = loader;
    bool trusted = false;
    bool recordedName = false;

    for (int depth = 0; depth < kMaxLoaderDepth && current != nullptr; ++depth) {
        char clsName[128]{};
        if (GetRuntimeClassName(env, current, clsName, sizeof(clsName))) {
            if (!recordedName && loaderNameOut != nullptr && outSize > 1) {
                std::strncpy(loaderNameOut, clsName, outSize - 1);
                loaderNameOut[outSize - 1] = '\0';
                recordedName = true;
            }
            if (IsTrustedLoaderName(clsName)) {
                trusted = true;
                break;
            }
            if (std::strcmp(clsName, "java.lang.BootClassLoader") == 0) {
                break;
            }
        }

        jclass curCls = env->GetObjectClass(current);
        jmethodID getNameMid = gLoaderGetNameMid;
        if (getNameMid == nullptr && curCls != nullptr) {
            getNameMid = CallOrigGetMethodID(env, curCls, "getName", "()Ljava/lang/String;");
        }
        jstring jname = (getNameMid != nullptr && !env->ExceptionCheck())
                            ? static_cast<jstring>(CallOrigCallObjectMethod0(env, current, getNameMid))
                            : nullptr;
        if (jname != nullptr) {
            const char *cname = env->GetStringUTFChars(jname, nullptr);
            if (cname != nullptr) {
                if (loaderNameOut != nullptr && outSize > 1 && cname[0] != '\0') {
                    std::strncpy(loaderNameOut, cname, outSize - 1);
                    loaderNameOut[outSize - 1] = '\0';
                    recordedName = true;
                }
                if (IsTrustedLoaderName(cname)) trusted = true;
                env->ReleaseStringUTFChars(jname, cname);
            }
            env->DeleteLocalRef(jname);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (trusted) {
            if (curCls != nullptr) env->DeleteLocalRef(curCls);
            break;
        }

        jmethodID getParentMid = gLoaderGetParentMid;
        if (getParentMid == nullptr && curCls != nullptr) {
            getParentMid = CallOrigGetMethodID(env, curCls, "getParent", "()Ljava/lang/ClassLoader;");
        }
        if (curCls != nullptr) env->DeleteLocalRef(curCls);

        jobject next = (getParentMid != nullptr && !env->ExceptionCheck())
                           ? CallOrigCallObjectMethod0(env, current, getParentMid)
                           : nullptr;
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            next = nullptr;
        }
        if (current != loader) env->DeleteLocalRef(current);
        current = next;
    }

    if (current != nullptr && current != loader) env->DeleteLocalRef(current);
    return trusted;
}

/**
 * @brief 读取类所属的 `ClassLoader` 并判断它是否属于 LSPosed/模块可信注入加载器。
 * @param env JNI 环境。
 * @param cls 已解析出的类。
 * @param loaderNameOut 可选，输出 ClassLoader 诊断名称（空串表示 boot classloader）。
 * @param outSize 输出缓冲区长度。
 * @return 属于可信注入类加载器返回 true。
 */
bool IsTrustedClassLoader(JNIEnv *env, jclass cls, char *loaderNameOut, size_t outSize) {
    if (loaderNameOut != nullptr && outSize > 0) loaderNameOut[0] = '\0';
    if (env == nullptr || cls == nullptr) return false;

    jmethodID getLoader = gClassGetClassLoaderMid;
    if (getLoader == nullptr) {
        jclass classClass = env->GetObjectClass(cls);
        if (classClass != nullptr) {
            getLoader = CallOrigGetMethodID(
                env, classClass, "getClassLoader", "()Ljava/lang/ClassLoader;");
            env->DeleteLocalRef(classClass);
        }
    }
    jobject loader = (getLoader != nullptr && !env->ExceptionCheck())
                         ? CallOrigCallObjectMethod0(env, cls, getLoader)
                         : nullptr;
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        loader = nullptr;
    }
    if (loader == nullptr) return false;

    const bool trusted = IsTrustedClassLoaderObj(env, loader, loaderNameOut, outSize);
    env->DeleteLocalRef(loader);
    return trusted;
}

#ifdef WXH_ENABLE_LOG
/**
 * @brief 通过宿主 Application 的 ClassLoader 解析类名，模拟宿主自身的类查找（仅诊断自检使用）。
 * @param env JNI 环境（需已附加到当前线程）。
 * @param name JNI 类名。
 * @param appReadyOut 可选，输出 Application 是否已就绪。
 * @param loaderNameOut 可选，输出加载器名称。
 * @param outSize 加载器名称缓冲区长度。
 * @param threwOut 可选，输出是否抛异常。
 * @param loaderClsNameOut 可选，输出加载器运行时类名。
 * @param clsOutSize 运行时类名缓冲区长度。
 * @return 解析成功返回类（局部引用），失败返回 nullptr（异常已清除）。
 */
jclass LoadClassViaAppLoader(JNIEnv *env, const char *name, bool *appReadyOut, char *loaderNameOut,
                             size_t outSize, bool *threwOut, char *loaderClsNameOut,
                             size_t clsOutSize) {
    if (appReadyOut != nullptr) *appReadyOut = false;
    if (threwOut != nullptr) *threwOut = false;
    if (loaderNameOut != nullptr && outSize > 0) loaderNameOut[0] = '\0';
    if (loaderClsNameOut != nullptr && clsOutSize > 0) loaderClsNameOut[0] = '\0';
    if (env == nullptr || name == nullptr) return nullptr;

    jclass activityThread = CallOrigFindClass(env, "android/app/ActivityThread");
    if (activityThread == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }
    jmethodID current = CallOrigGetStaticMethodID(
        env, activityThread, "currentActivityThread", "()Landroid/app/ActivityThread;");
    jobject thread = current != nullptr ? env->CallStaticObjectMethod(activityThread, current) : nullptr;
    jmethodID getApp = CallOrigGetMethodID(
        env, activityThread, "getApplication", "()Landroid/app/Application;");
    jobject app = (getApp != nullptr && thread != nullptr && !env->ExceptionCheck())
                      ? CallOrigCallObjectMethod0(env, thread, getApp)
                      : nullptr;
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (app != nullptr && appReadyOut != nullptr) *appReadyOut = true;

    jclass appClass = app != nullptr ? env->GetObjectClass(app) : nullptr;
    jmethodID getLoader =
        appClass != nullptr
            ? CallOrigGetMethodID(env, appClass, "getClassLoader", "()Ljava/lang/ClassLoader;")
            : nullptr;
    jobject loader = (getLoader != nullptr && !env->ExceptionCheck())
                         ? CallOrigCallObjectMethod0(env, app, getLoader)
                         : nullptr;
    if (env->ExceptionCheck()) env->ExceptionClear();

    if (loader != nullptr && loaderClsNameOut != nullptr && clsOutSize > 1) {
        (void)GetRuntimeClassName(env, loader, loaderClsNameOut, clsOutSize);
    }

    if (loader != nullptr && loaderNameOut != nullptr && outSize > 1) {
        jclass loaderCls = env->GetObjectClass(loader);
        jmethodID nameMid =
            loaderCls != nullptr ? CallOrigGetMethodID(env, loaderCls, "getName", "()Ljava/lang/String;")
                                 : nullptr;
        jstring loaderJName = (nameMid != nullptr && !env->ExceptionCheck())
                                  ? static_cast<jstring>(CallOrigCallObjectMethod0(env, loader, nameMid))
                                  : nullptr;
        if (loaderJName != nullptr) {
            const char *cname = env->GetStringUTFChars(loaderJName, nullptr);
            if (cname != nullptr) {
                std::strncpy(loaderNameOut, cname, outSize - 1);
                loaderNameOut[outSize - 1] = '\0';
                env->ReleaseStringUTFChars(loaderJName, cname);
            }
            env->DeleteLocalRef(loaderJName);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (loaderCls != nullptr) env->DeleteLocalRef(loaderCls);
    }

    jclass loaderClass = loader != nullptr ? env->GetObjectClass(loader) : nullptr;
    jmethodID loadClass =
        loaderClass != nullptr
            ? CallOrigGetMethodID(env, loaderClass, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;")
            : nullptr;

    jclass result = nullptr;
    if (loadClass != nullptr && loader != nullptr) {
        jstring jname = env->NewStringUTF(name);
        if (jname != nullptr) {
            result = static_cast<jclass>(env->CallObjectMethod(loader, loadClass, jname));
            env->DeleteLocalRef(jname);
        }
    }
    if (env->ExceptionCheck()) {
        if (threwOut != nullptr) *threwOut = true;
        env->ExceptionClear();
        result = nullptr;
    }

    if (loaderClass != nullptr) env->DeleteLocalRef(loaderClass);
    if (loader != nullptr) env->DeleteLocalRef(loader);
    if (appClass != nullptr) env->DeleteLocalRef(appClass);
    if (app != nullptr) env->DeleteLocalRef(app);
    if (thread != nullptr) env->DeleteLocalRef(thread);
    env->DeleteLocalRef(activityThread);
    return result;
}
#endif

// 前置声明：供控制通道、Hook 入口与自检跨区调用。
int HookedOpen(const char *pathname, int flags, ...);
int HookedOpen2(const char *pathname, int flags);
int HookedOpenat(int dirfd, const char *pathname, int flags, ...);
int HookedOpenat2(int dirfd, const char *pathname, int flags);
void *ResolveRealLibcSym(const char *name, void *selfHook);
int HookedAccess(const char *pathname, int mode);
int HookedClose(int fd);
ssize_t HookedPread64(int fd, void *buf, size_t count, off64_t offset);
int HookedSystemPropertyGet(const char *name, char *value);
int HookedDup(int oldfd);
int SanitizeProcFileFd(int realFd, const char *sourcePath);
ssize_t HookedReadlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz);
void StartInlinePatchWatchdog();
void OnWechatNormsgLoaded();
bool IsWechatNormsgMapped();
void *HookedDlopen(const char *filename, int flags);
void *HookedAndroidDlopenExt(const char *filename, int flags, const void *extinfo);
void *HookedLoaderDlopen(const char *filename, int flags, const void *caller_addr);
void *HookedLoaderAndroidDlopenExt(
    const char *filename, int flags, const void *extinfo, const void *caller_addr);
void *HookedDlsym(void *handle, const char *symbol);
int HookedDlIteratePhdr(int (*callback)(struct dl_phdr_info *, size_t, void *), void *data);

#ifdef WXH_ENABLE_LOG
/**
 * @brief arm 完成后输出一次自检摘要（仅在 `WXH_ENABLE_LOG=ON` 诊断构建编译）。
 *
 * 自检刻意绕开 `orig_*`：本模块自身的 GOT 由 Zygisk 决定是否改写，实测部分进程里
 * 备份指针为空，直接用 libc 只能测出“模块自己能不能打开文件”，测不到宿主视角。
 * 这里改用裸系统调用做真值对照，并直接调用内部 Hook/Sanitize 函数验证：
 * 属性覆写、`su` 路径隐藏、memfd 别名回指（含 `dup` 复制）、`/proc/self/mem` 字节还原。
 *
 * @param afterPatch 是否为补丁安装后的二次自检。
 */
void RunArmSelfCheck(bool afterPatch) {
    char logTag[sizeof(kObfLogTag.data) + 1]{};
    kObfLogTag.Decode(logTag);
    const char *phase = afterPatch ? "补丁后" : "arm时";

    auto rawOpen = [](const char *path, int flags) {
        return static_cast<int>(syscall(__NR_openat, AT_FDCWD, path, flags, 0));
    };
    auto rawReadlink = [](const char *path, char *buf, size_t size) {
        return static_cast<ssize_t>(syscall(__NR_readlinkat, AT_FDCWD, path, buf, size));
    };
    auto probeProp = [&](const auto &obf, const char *label) {
        char name[sizeof(obf.data) + 1]{};
        obf.Decode(name);
        char rawValue[96]{};
        char hostValue[96]{};
        const int rawLen = orig_system_property_get ? orig_system_property_get(name, rawValue)
                                                        : __system_property_get(name, rawValue);
        const int hostLen = HookedSystemPropertyGet(name, hostValue);
        __android_log_print(ANDROID_LOG_INFO, logTag,
                            "自检[%s] 属性[%s] 真值=%s(%d) 宿主视图=%s(%d)", phase, label,
                            rawLen > 0 ? rawValue : "<absent>", rawLen,
                            hostLen > 0 ? hostValue : "<absent>", hostLen);
    };
    probeProp(kPropFlashLocked, "A");
    probeProp(kPropVerifiedBoot, "B");
    probeProp(kPropVbmetaState, "C");
    probeProp(kPropRootAccess, "D");
    probeProp(kPropDebuggable, "E");

    // Root 产物可见性：真值应为 0（存在）或 ENOENT（本机 KernelSU 不在 /system/bin），宿主视图恒为 ENOENT。
    static constexpr auto kProbeSuName = MakeObf<0x51>("su");
    char suName[sizeof(kProbeSuName.data) + 1]{};
    kProbeSuName.Decode(suName);
    char suPath[64];
    std::strcpy(suPath, "/system/bin/");
    std::strcat(suPath, suName);
    const int rawSu = static_cast<int>(syscall(__NR_faccessat, AT_FDCWD, suPath, F_OK, 0));
    const int rawSuErr = rawSu == 0 ? 0 : errno;
    const int hostSu = HookedAccess(suPath, F_OK);
    const int hostSuErr = hostSu == 0 ? 0 : errno;
    __android_log_print(ANDROID_LOG_INFO, logTag,
                        "自检[%s] su 真值=%d(errno=%d) 宿主视图=%d(errno=%d)", phase, rawSu, rawSuErr, hostSu,
                        hostSuErr);

    // 清洗句柄反查：真值应回指 `/proc/<pid>/maps`；清洗后的句柄及其 dup 副本必须回指原 `/proc/self/maps`。
    auto probeFdTarget = [&](int fd, bool viaHook, const char *label) {
        if (fd < 0) {
            __android_log_print(ANDROID_LOG_WARN, logTag, "自检[%s] %s fd<0 errno=%d", phase, label, errno);
            return;
        }
        char fdPath[48];
        std::memcpy(fdPath, "/proc/self/fd/", 14);
        (void)FormatUint(static_cast<long>(fd), fdPath + 14);
        char target[192]{};
        const ssize_t n = viaHook ? HookedReadlinkat(AT_FDCWD, fdPath, target, sizeof(target) - 1)
                                  : rawReadlink(fdPath, target, sizeof(target) - 1);
        __android_log_print(ANDROID_LOG_INFO, logTag, "自检[%s] %s fd=%d readlink=%s (n=%zd)", phase, label, fd,
                            n > 0 ? target : "<fail>", n);
    };
    const int rawMapFd = rawOpen("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    probeFdTarget(rawMapFd, false, "maps真值");
    if (rawMapFd >= 0) (void)syscall(__NR_close, rawMapFd);
    const int cleanedFd = SanitizeProcFileFd(rawOpen("/proc/self/maps", O_RDONLY | O_CLOEXEC), "/proc/self/maps");
    probeFdTarget(cleanedFd, true, "maps清洗");
    if (cleanedFd >= 0) {
        const int dupFd = HookedDup(cleanedFd);
        probeFdTarget(dupFd, true, "maps.dup");
        if (dupFd >= 0) (void)HookedClose(dupFd);
        (void)HookedClose(cleanedFd);
    }

    // Magisk 双特征检测（sub_690C0C）：`<PATH>/magisk` 规则判定 + `/proc/self/mounts` 行清洗。
    static constexpr auto kProbeMagisk = MakeObf<0x69>("magisk");
    char magiskName[sizeof(kProbeMagisk.data) + 1]{};
    kProbeMagisk.Decode(magiskName);
    char magiskPath[64];
    std::strcpy(magiskPath, "/system/bin/");
    std::strcat(magiskPath, magiskName);
    __android_log_print(ANDROID_LOG_INFO, logTag, "自检[%s] 规则 PATH/模块二进制=%d (期望 1)", phase,
                        IsRootArtifactPath(magiskPath, std::strlen(magiskPath)) ? 1 : 0);

    auto countMarkerLines = [&](int fd) {
        if (fd < 0) return -1;
        char chunk[8192];
        int hits = 0;
        ssize_t n = 0;
        while ((n = static_cast<ssize_t>(syscall(__NR_read, fd, chunk, sizeof(chunk)))) > 0) {
            if (ContainsIgnoreCaseObf(chunk, static_cast<size_t>(n),
                                       {kProbeMagisk.data, sizeof(kProbeMagisk.data), 0x69})) {
                ++hits;
            }
        }
        return hits;
    };
    const int rawMntFd = rawOpen("/proc/self/mounts", O_RDONLY | O_CLOEXEC);
    const int rawMntHits = countMarkerLines(rawMntFd);
    if (rawMntFd >= 0) (void)syscall(__NR_close, rawMntFd);
    const int cleanMntFd = HookedOpen("/proc/self/mounts", O_RDONLY | O_CLOEXEC);
    const int cleanMntHits = countMarkerLines(cleanMntFd);
    if (cleanMntFd >= 0) (void)HookedClose(cleanMntFd);
    __android_log_print(ANDROID_LOG_INFO, logTag, "自检[%s] mounts 特征命中: 真值=%d 宿主视图=%d", phase,
                        rawMntHits, cleanMntHits);

    // 真机可能没有 magisk 挂载行（KernelSU 的 overlay 不带该关键词），用合成样本验证行清洗逻辑。
    const int synthFd = static_cast<int>(
        syscall(__NR_memfd_create, wxh_core::GetDecodedMemfdPerfCacheName() + 6, 1));
    if (synthFd >= 0) {
        char sample[256];
        size_t pos = 0;
        auto append = [&](const char *text) {
            const size_t len = std::strlen(text);
            if (pos + len < sizeof(sample)) {
                std::memcpy(sample + pos, text, len);
                pos += len;
            }
        };
        append("tmpfs /dev tmpfs rw 0 0\n");
        append("overlay /system overlay rw,lowerdir=/.");
        append(magiskName);
        append("/block/x 0 0\n");
        append("tmpfs /sbin/.");
        append(magiskName);
        append(" tmpfs rw 0 0\n");
        (void)syscall(__NR_write, synthFd, sample, pos);
        (void)syscall(__NR_lseek, synthFd, 0, SEEK_SET);
        const int filteredFd = SanitizeProcFileFd(synthFd, "/proc/self/mounts");
        if (filteredFd >= 0) {
            char kept[256]{};
            const ssize_t keptLen =
                static_cast<ssize_t>(syscall(__NR_read, filteredFd, kept, sizeof(kept) - 1));
            int keptLines = 0;
            for (ssize_t i = 0; i < keptLen; ++i) {
                if (kept[i] == '\n') ++keptLines;
            }
            const size_t scanLen = keptLen > 0 ? static_cast<size_t>(keptLen) : 0;
            const bool residual =
                ContainsIgnoreCaseObf(kept, scanLen, {kProbeMagisk.data, sizeof(kProbeMagisk.data), 0x69});
            __android_log_print(ANDROID_LOG_INFO, logTag,
                                "自检[%s] mounts 合成清洗: 保留行=%d 残留=%d (期望 1/0)", phase, keptLines,
                                residual ? 1 : 0);
            (void)HookedClose(filteredFd);
        }
    }

    // FindClass 拦截：先用宿主 Application 的 ClassLoader 模拟宿主自身查找，确认该检测是否真的可见。
    if (gJavaVm != nullptr) {
        JNIEnv *probeEnv = nullptr;
        // arm 可能发生在宿主 Java 线程上：这种线程已 attach，绝不能由我们 detach，
        // 否则 ART 会以 "attempting to detach while still running code" 直接 abort。
        bool attachedByUs = false;
        if (gJavaVm->GetEnv(reinterpret_cast<void **>(&probeEnv), JNI_VERSION_1_6) != JNI_OK) {
            if (gJavaVm->AttachCurrentThread(&probeEnv, nullptr) == JNI_OK) {
                attachedByUs = true;
            } else {
                probeEnv = nullptr;
            }
        }
        if (probeEnv != nullptr) {
            static constexpr auto kProbeBridge = MakeObf<0x5D>("de/robv/android/xposed/XposedBridge");
            char bridgeName[sizeof(kProbeBridge.data) + 1]{};
            kProbeBridge.Decode(bridgeName);
            char loaderName[96]{};
            bool appReady = false;
            bool threw = false;
            char appClassLoaderName[96]{};
            jclass appVisible = LoadClassViaAppLoader(probeEnv, bridgeName, &appReady, loaderName,
                                                      sizeof(loaderName), &threw, appClassLoaderName,
                                                      sizeof(appClassLoaderName));
            char visibleLoader[96]{};
            if (appVisible != nullptr) {
                (void)IsTrustedClassLoader(probeEnv, appVisible, visibleLoader, sizeof(visibleLoader));
                probeEnv->DeleteLocalRef(appVisible);
            }
            __android_log_print(ANDROID_LOG_INFO, logTag,
                                "自检[%s] 桥类可见=%d app=%d loader=%s 异常=%d 规则命中=%d", phase,
                                appVisible != nullptr ? 1 : 0, appReady ? 1 : 0,
                                loaderName[0] != '\0' ? loaderName : "-", threw ? 1 : 0,
                                IsBlockedXposedClassName(bridgeName) ? 1 : 0);
            if (probeEnv->ExceptionCheck()) probeEnv->ExceptionClear();

            // Binder 动态代理检测（`0x32ebfc`/`0x3eff9c`/`0x1009cc`）：`sub_DD6E0` 读
            // `ActivityManager.IActivityManagerSingleton.mInstance` 的运行时类名，正常应为
            // `android.os.BinderProxy`；一旦被 Java 动态代理替换会变成 `$Proxy0` 之类，本行直接暴露。
            char amClsName[sizeof(kObfActivityManagerCls.data) + 1]{};
            char singletonField[sizeof(kObfActivityMgrSingleton.data) + 1]{};
            char singletonSig[sizeof(kObfSingletonSig.data) + 1]{};
            char instanceField[sizeof(kObfSingletonInstance.data) + 1]{};
            char objectSig[sizeof(kObfObjectSig.data) + 1]{};
            kObfActivityManagerCls.Decode(amClsName);
            kObfActivityMgrSingleton.Decode(singletonField);
            kObfSingletonSig.Decode(singletonSig);
            kObfSingletonInstance.Decode(instanceField);
            kObfObjectSig.Decode(objectSig);

            jclass amCls = CallOrigFindClass(probeEnv, amClsName);
            if (probeEnv->ExceptionCheck()) probeEnv->ExceptionClear();
            if (amCls == nullptr) {
                __android_log_print(ANDROID_LOG_WARN, logTag, "自检[%s] 服务单例: 入口类不可用", phase);
            } else {
                jfieldID singletonFid =
                    probeEnv->GetStaticFieldID(amCls, singletonField, singletonSig);
                if (probeEnv->ExceptionCheck()) probeEnv->ExceptionClear();
                jobject singleton =
                    singletonFid != nullptr ? probeEnv->GetStaticObjectField(amCls, singletonFid) : nullptr;
                if (probeEnv->ExceptionCheck()) probeEnv->ExceptionClear();

                jfieldID instanceFid = nullptr;
                jobject instance = nullptr;
                if (singleton != nullptr) {
                    jclass singletonCls = probeEnv->GetObjectClass(singleton);
                    instanceFid = singletonCls != nullptr
                                      ? probeEnv->GetFieldID(singletonCls, instanceField, objectSig)
                                      : nullptr;
                    if (probeEnv->ExceptionCheck()) probeEnv->ExceptionClear();
                    instance = instanceFid != nullptr
                                   ? probeEnv->GetObjectField(singleton, instanceFid)
                                   : nullptr;
                    if (probeEnv->ExceptionCheck()) probeEnv->ExceptionClear();
                    if (singletonCls != nullptr) probeEnv->DeleteLocalRef(singletonCls);
                }

                char instanceClsName[96]{};
                if (instance != nullptr) {
                    (void)GetRuntimeClassName(probeEnv, instance, instanceClsName,
                                              sizeof(instanceClsName));
                    probeEnv->DeleteLocalRef(instance);
                }
                const char *proxyPos = std::strstr(instanceClsName, "$Proxy");
                const bool reflectProxy =
                    proxyPos != nullptr && proxyPos[6] >= '0' && proxyPos[6] <= '9';
                __android_log_print(ANDROID_LOG_INFO, logTag,
                                    "自检[%s] 服务单例: fid=%d obj=%d ifid=%d inst=%d 类名=%s%s", phase,
                                    singletonFid != nullptr ? 1 : 0, singleton != nullptr ? 1 : 0,
                                    instanceFid != nullptr ? 1 : 0, instance != nullptr ? 1 : 0,
                                    instanceClsName[0] != '\0' ? instanceClsName : "-",
                                    reflectProxy ? " [告警:被动态代理替换]" : "");
                if (singleton != nullptr) probeEnv->DeleteLocalRef(singleton);
                probeEnv->DeleteLocalRef(amCls);
            }

            if (appClassLoaderName[0] != '\0') {
                const bool injectedLoader =
                    ContainsIgnoreCasePlain(appClassLoaderName, "Injected") ||
                    ContainsIgnoreCasePlain(appClassLoaderName, "lsposed");
                __android_log_print(ANDROID_LOG_INFO, logTag,
                                    "自检[%s] 宿主 Application ClassLoader=%s%s", phase,
                                    appClassLoaderName,
                                    injectedLoader ? " [告警:注入加载器]" : "");
            }

            if (attachedByUs) (void)gJavaVm->DetachCurrentThread();
        }
    }

    // /proc/self/mem 还原：期望读回原始 `svc #0`（0xd4000001），而非 `b <stub>`。
    const size_t siteCount = gInlinePatchedSiteCount.load(std::memory_order_acquire);
    if (siteCount > 0 && siteCount <= kMaxInlineSvcSites) {
        const int memFd = rawOpen("/proc/self/mem", O_RDONLY | O_CLOEXEC);
        if (memFd >= 0) {
            const off64_t site = static_cast<off64_t>(gInlinePatchedSites[0].addr);
            uint8_t rawBytes[4]{};
            const ssize_t n = static_cast<ssize_t>(syscall(__NR_pread64, memFd, rawBytes, sizeof(rawBytes), site));
            uint32_t rawInsn = 0;
            std::memcpy(&rawInsn, rawBytes, sizeof(rawInsn));
            uint32_t fixedInsn = 0;
            std::memcpy(&fixedInsn, rawBytes, sizeof(fixedInsn));
            if (n > 0) RewritePatchedBytesInBuffer(reinterpret_cast<uint8_t *>(&fixedInsn), site, sizeof(fixedInsn));
            __android_log_print(ANDROID_LOG_INFO, logTag,
                                "自检[%s] mem_read=%08x 还原后=%08x expect=d4000001 (n=%zd)", phase, rawInsn,
                                fixedInsn, n);
            (void)syscall(__NR_close, memFd);
        } else {
            __android_log_print(ANDROID_LOG_WARN, logTag, "自检[%s] mem_open 失败 errno=%d", phase, errno);
        }
    }
}
#endif

/**
 * @brief 处理带 RSA-2048 签名的虚拟控制路径并返回 memfd 句柄。
 * @param path 待检查的文件路径。
 * @return 成功匹配并处理返回 memfd，否则返回 -1。
 */
int TryHandleSignedControlPath(const char *path) {
    if (!path) return -1;
    char prefixBuf[sizeof(kObfVirtualControlPrefix.data) + 1]{};
    kObfVirtualControlPrefix.Decode(prefixBuf);
    const size_t prefixLen = sizeof(kObfVirtualControlPrefix.data);
    wxh_core::ControlPathView view{};
    if (!wxh_core::ParseControlPath(path, prefixBuf, prefixLen, &view)) {
        return -1;
    }

    const char modeCh = view.mode;
    if (!gIsSelfApp) {
        if (modeCh != 'b' || gBindConsumed.load(std::memory_order_acquire)) return -1;
    } else {
        if (modeCh != 'b' && modeCh != 's') return -1;
    }

#ifdef WXH_ENABLE_LOG
    char logTag[sizeof(kObfLogTag.data) + 1]{};
    kObfLogTag.Decode(logTag);
#endif

    uint8_t sig[256]{};
    if (!DecodeBase64Url256(view.p1, view.l1, view.p2, view.l2, sig)) {
#ifdef WXH_ENABLE_LOG
        __android_log_print(ANDROID_LOG_WARN, logTag, "控制路径 Base64 解码失败: l1=%zu l2=%zu",
                            view.l1, view.l2);
#endif
        return -1;
    }

    const long pid = static_cast<long>(getpid());
    char msg[96];
    size_t msgPos = 0;
    msg[msgPos++] = modeCh;
    msg[msgPos++] = ':';
    std::memcpy(msg + msgPos, view.nonce, view.nonceLen);
    msgPos += view.nonceLen;
    msg[msgPos++] = ':';
    msgPos += FormatUint(pid, msg + msgPos);

    if (!wxh_core::VerifyRsa2048Sha256WithModulus(
            reinterpret_cast<const uint8_t *>(msg), msgPos, sig, kRsaModulus)) {
#ifdef WXH_ENABLE_LOG
        __android_log_print(ANDROID_LOG_WARN, logTag, "控制路径 RSA 验签失败: mode=%c pid=%ld", modeCh, pid);
#endif
        return -1;
    }
#ifdef WXH_ENABLE_LOG
    __android_log_print(ANDROID_LOG_INFO, logTag, "控制路径 RSA 验签成功: mode=%c self=%d", modeCh,
                        gIsSelfApp ? 1 : 0);
#endif

    char ackInput[112];
    std::memcpy(ackInput, "ack:", 4);
    std::memcpy(ackInput + 4, msg, msgPos);
    uint8_t ackDigest[32]{};
    Sha256Raw(reinterpret_cast<const uint8_t *>(ackInput), 4 + msgPos, ackDigest);

    char outBuf[192];
    FormatHex16(ackDigest, outBuf);
    size_t outPos = 32;
    if (gIsSelfApp && modeCh == 's') {
        char suffixBuf[sizeof(kObfStatusSuffix.data) + 1]{};
        kObfStatusSuffix.Decode(suffixBuf);
        std::memcpy(outBuf + outPos, suffixBuf, sizeof(kObfStatusSuffix.data));
        outPos += sizeof(kObfStatusSuffix.data);

        // 在自身状态查询的 `;zygisk_loaded=1` 后附加诊断就绪键值，保持与 `ZygiskBindingVerifier` 完全兼容。
        char diagFmt[sizeof(kObfStatusDiagFmt.data) + 1]{};
        kObfStatusDiagFmt.Decode(diagFmt);
        const int nDiag = std::snprintf(
            outBuf + outPos,
            sizeof(outBuf) - outPos,
            diagFmt,
            gPltHooksOk.load(std::memory_order_acquire) ? 1 : 0,
            gDlHookOk.load(std::memory_order_acquire) ? 1 : 0,
            orig_jni_linux_open != nullptr ? 1 : 0,
            gCfiShadowOk.load(std::memory_order_acquire) ? 1 : 0);
        if (nDiag > 0 && outPos + static_cast<size_t>(nDiag) < sizeof(outBuf)) {
            outPos += static_cast<size_t>(nDiag);
        }
        // 本模块附加说明：告知面板侧微信已安装/适配的版本号（与作者 1.4.0 状态串保持兼容追加在后）。
        char extraBuf[sizeof(kObfStatusSuffixExtra.data) + 1]{};
        kObfStatusSuffixExtra.Decode(extraBuf);
        if (outPos + sizeof(kObfStatusSuffixExtra.data) < sizeof(outBuf)) {
            std::memcpy(outBuf + outPos, extraBuf, sizeof(kObfStatusSuffixExtra.data));
            outPos += sizeof(kObfStatusSuffixExtra.data);
        }
    } else if (!gIsSelfApp) {
        gHideArmed.store(true, std::memory_order_release);
        gBindConsumed.store(true, std::memory_order_release);
#ifdef WXH_ENABLE_LOG
        static std::atomic<bool> selfChecked{false};
        if (!selfChecked.exchange(true, std::memory_order_acq_rel)) {
            RunArmSelfCheck(false);
        }
#endif
        // 不受日志宏门控约束：若目标库此时已映射且尚未补丁则立即同步修补，否则启动看门狗兜底。
        if (IsWechatNormsgMapped() && !gNormsgPatched.load(std::memory_order_acquire)) {
            OnWechatNormsgLoaded();
        } else {
            StartInlinePatchWatchdog();
        }
    }

    const int ctrlFd = CreateMemfdWithText(outBuf, outPos);
    // 宿主可能对控制通道句柄做 readlink 反查：让它回指宿主自己构造的路径，不暴露 memfd。
    RegisterMemfdAlias(ctrlFd, -1, path);
    return ctrlFd;
}

/**
 * @brief 获取进程级随机中性线程名种子（`pthread_once` 线程安全初始化）。
 * @return 非零 32 位进程随机种子。
 */
uint32_t GetProcessNeutralSeed() {
    static uint32_t processSeed = 0x9E3779B9U;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        struct timespec ts{};
        (void)clock_gettime(CLOCK_MONOTONIC, &ts);
        const uint32_t s = static_cast<uint32_t>(ts.tv_nsec) ^
                           static_cast<uint32_t>(ts.tv_sec * 2654435761U) ^
                           static_cast<uint32_t>(getpid() * 2246822519U);
        processSeed = s != 0 ? s : 0x9E3779B9U;
    });
    return processSeed;
}

/**
 * @brief 按指定 TID 生成不超过 15 字节的进程内一致中性线程名。
 * @param tidVal 目标线程 TID。
 * @param workerOnly 是否仅生成后台 worker 风格命名（看门狗线程置 true）。
 * @param out 输出缓冲区（长度至少 16）。
 * @param outSize 输出缓冲区字节数。
 * @return 写入字符数（不含末尾 '\0'）。
 */
size_t BuildNeutralThreadNameForTid(uint32_t tidVal, bool workerOnly, char *out, size_t outSize) {
    return wxh_core::BuildNeutralThreadNameForTid(
        GetProcessNeutralSeed(), tidVal, workerOnly, out, outSize);
}

/**
 * @brief 为被清洗的 `/proc/.../task/<tid>/...` 生成进程内按 TID 一致且跨进程随机的中性线程名。
 * @param sourcePath 原始 `/proc` 路径（可为 nullptr）。
 * @param out 输出缓冲区（长度至少 16）。
 * @param outSize 缓冲区大小。
 * @return 写入的字符数（不含末尾 '\0'）。
 */
size_t BuildNeutralThreadName(const char *sourcePath, char *out, size_t outSize) {
    uint32_t tidVal = 0;
    (void)wxh_core::ExtractTaskTid(sourcePath, &tidVal);
    return BuildNeutralThreadNameForTid(tidVal, false, out, outSize);
}

/**
 * @brief 读取并清洗 `/proc` 伪文件内容，改为返回等价的 memfd 句柄。
 *
 * 对 `/environ`、`/cmdline` 按 NUL 字节逐条清洗；其余文件按行清洗并在 `/comm`、
 * `task/<tid>/stat`、`task/<tid>/status` 中改写线程名为中性命名。
 *
 * @param realFd 原始 `/proc` 句柄（函数内部负责关闭）。
 * @param sourcePath 原始打开路径，用于登记别名以便 `readlink`/`fstat` 反查时回指原路径。
 * @return 清洗后的 memfd 句柄，失败时原样返回 `realFd`。
 */
int SanitizeProcFileFd(int realFd, const char *sourcePath) {
    if (realFd < 0) return realFd;
    const int memFd = static_cast<int>(
        syscall(__NR_memfd_create, wxh_core::GetDecodedMemfdPerfCacheName() + 6, 1));
    if (memFd < 0) return realFd;

    char neutralComm[24]{};
    size_t neutralCommLen = 0;
    if (sourcePath != nullptr &&
        (EndsWithIgnoreCase(sourcePath, "/comm") ||
         IsTaskLeafPath(sourcePath, "/stat") ||
         IsTaskLeafPath(sourcePath, "/status"))) {
        neutralCommLen = BuildNeutralThreadName(sourcePath, neutralComm, sizeof(neutralComm));
    }

    wxh_core::SanitizeProcStream(
        sourcePath,
        neutralComm,
        neutralCommLen,
        [realFd](void *buf, size_t count) -> ssize_t {
            return static_cast<ssize_t>(syscall(__NR_read, realFd, buf, count));
        },
        [memFd](const void *buf, size_t count) {
            (void)syscall(__NR_write, memFd, buf, count);
        });

    // 先登记别名再关闭原句柄：别名需要原句柄的 fstat 结果（size/dev/ino）来伪装。
    RegisterMemfdAlias(memFd, realFd, sourcePath);
    if (orig_close) {
        (void)orig_close(realFd);
    } else {
        (void)syscall(__NR_close, realFd);
    }
    (void)syscall(__NR_lseek, memFd, 0, SEEK_SET);
    return memFd;
}

/**
 * @brief 将 `*at` 系统调用的 `(dirfd, pathname)` 解析为完整路径（绝对路径与 `AT_FDCWD` 零系统调用直通）。
 * @param dirfd 目录句柄。
 * @param pathname 相对或绝对路径。
 * @param buf 临时拼接缓冲区。
 * @param bufSize 缓冲区长度。
 * @return 解析后的完整路径或原始 `pathname`。
 */
const char *ResolveAtPath(int dirfd, const char *pathname, char *buf, size_t bufSize) {
    if (!pathname || pathname[0] == '\0' || pathname[0] == '/' || dirfd == AT_FDCWD || dirfd < 0) {
        return pathname;
    }
    char dirBuf[256];
    if (!ResolveFdPath(dirfd, dirBuf, sizeof(dirBuf))) return pathname;
    return wxh_core::ComposeDirfdPath(dirBuf, pathname, buf, bufSize);
}

/**
 * @brief 调用原始 3 参数 `open`/`open64`，若未备份则回退到底层 `openat` 系统调用。
 * @param pathname 目标路径。
 * @param flags 打开标志。
 * @param mode 文件权限模式。
 * @return 文件描述符或 -1。
 */
inline int CallRealOpen(const char *pathname, int flags, mode_t mode) {
    return orig_open
               ? orig_open(pathname, flags, mode)
               : static_cast<int>(syscall(__NR_openat, AT_FDCWD, pathname, flags, mode));
}

/**
 * @brief 调用原始 2 参数 fortified `__open_2`，未备份且不含建文件标志时回退 `CallRealOpen`。
 * @param pathname 目标路径。
 * @param flags 打开标志。
 * @return 文件描述符或 -1。
 */
inline int CallRealOpen2(const char *pathname, int flags) {
    if (orig_open_2) return orig_open_2(pathname, flags);
    if (!wxh_core::NeedsOpenModeArg(flags)) {
        return CallRealOpen(pathname, flags, 0);
    }
    using Open2Fn = int (*)(const char *, int);
    static Open2Fn fallbackOpen2 = nullptr;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        fallbackOpen2 = reinterpret_cast<Open2Fn>(
            ResolveRealLibcSym("__open_2", reinterpret_cast<void *>(&HookedOpen2)));
    });
    if (fallbackOpen2) return fallbackOpen2(pathname, flags);
    errno = EINVAL;
    return -1;
}

/**
 * @brief `open`/`open64`/`__open_2` 共用拦截主流程：控制通道、路径隐藏、`/proc` 清洗与 `mem` 句柄跟踪。
 * @param pathname 目标路径。
 * @param flags 打开标志。
 * @param mode 文件权限模式（仅 `isFortify2 == false` 时有效）。
 * @param isFortify2 是否来自 2 参数 fortified `__open_2` 入口。
 * @return 文件描述符或 -1。
 */
int OpenWithCommonPolicy(const char *pathname, int flags, mode_t mode, bool isFortify2) {
    const int ctrlFd = TryHandleSignedControlPath(pathname);
    if (ctrlFd >= 0) return ctrlFd;

    auto forwardOpen = [&]() -> int {
        return isFortify2 ? CallRealOpen2(pathname, flags) : CallRealOpen(pathname, flags, mode);
    };

    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && pathname) {
        const size_t len = std::strlen(pathname);
        if (ShouldHideText(pathname, len)) {
            errno = ENOENT;
            return -1;
        }
        if ((flags & O_ACCMODE) == O_RDONLY && (flags & O_PATH) == 0 && IsSanitizedProcFile(pathname)) {
            return SanitizeProcFileFd(forwardOpen(), pathname);
        }
    }
    const int fd = forwardOpen();
    MaybeTrackMemFd(fd, pathname);
    return fd;
}

/**
 * @brief 拦截 `open`/`open64`：提取可选 `mode` 并委托公共拦截流程。
 * @param pathname 目标路径。
 * @param flags 打开标志。
 * @return 文件描述符或 -1。
 */
int HookedOpen(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (wxh_core::NeedsOpenModeArg(flags)) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }
    return OpenWithCommonPolicy(pathname, flags, mode, false);
}

/**
 * @brief 拦截 fortified `__open_2`（固定 2 参数签名）：绝不读取未传 `mode` 也不复用 `orig_open`。
 * @param pathname 目标路径。
 * @param flags 打开标志。
 * @return 文件描述符或 -1。
 */
int HookedOpen2(const char *pathname, int flags) {
    return OpenWithCommonPolicy(pathname, flags, 0, true);
}

/**
 * @brief 调用原始 4 参数 `openat`/`openat64`/`__openat`，若未备份则回退到底层 `openat` 系统调用。
 * @param dirfd 目录句柄。
 * @param pathname 路径。
 * @param flags 打开标志。
 * @param mode 文件权限模式。
 * @return 文件描述符或 -1。
 */
inline int CallRealOpenat(int dirfd, const char *pathname, int flags, mode_t mode) {
    return orig_openat
               ? orig_openat(dirfd, pathname, flags, mode)
               : static_cast<int>(syscall(__NR_openat, dirfd, pathname, flags, mode));
}

/**
 * @brief 调用原始 3 参数 fortified `__openat_2`，未备份且不含建文件标志时回退 `CallRealOpenat`。
 * @param dirfd 目录句柄。
 * @param pathname 路径。
 * @param flags 打开标志。
 * @return 文件描述符或 -1。
 */
inline int CallRealOpenat2(int dirfd, const char *pathname, int flags) {
    if (orig_openat_2) return orig_openat_2(dirfd, pathname, flags);
    if (!wxh_core::NeedsOpenModeArg(flags)) {
        return CallRealOpenat(dirfd, pathname, flags, 0);
    }
    using Openat2Fn = int (*)(int, const char *, int);
    static Openat2Fn fallbackOpenat2 = nullptr;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        fallbackOpenat2 = reinterpret_cast<Openat2Fn>(
            ResolveRealLibcSym("__openat_2", reinterpret_cast<void *>(&HookedOpenat2)));
    });
    if (fallbackOpenat2) return fallbackOpenat2(dirfd, pathname, flags);
    errno = EINVAL;
    return -1;
}

/**
 * @brief `openat`/`openat64`/`__openat`/`__openat_2` 共用拦截主流程：解析 `dirfd` 路径并执行隐藏与清洗。
 * @param dirfd 目录句柄。
 * @param pathname 路径。
 * @param flags 打开标志。
 * @param mode 文件权限模式（仅 `isFortify2 == false` 时有效）。
 * @param isFortify2 是否来自 3 参数 fortified `__openat_2` 入口。
 * @return 文件描述符或 -1。
 */
int OpenatWithCommonPolicy(int dirfd, const char *pathname, int flags, mode_t mode, bool isFortify2) {
    char resolvedBuf[512];
    const char *effectivePath = ResolveAtPath(dirfd, pathname, resolvedBuf, sizeof(resolvedBuf));

    const int ctrlFd = TryHandleSignedControlPath(effectivePath);
    if (ctrlFd >= 0) return ctrlFd;

    auto forwardOpenat = [&]() -> int {
        return isFortify2
                   ? CallRealOpenat2(dirfd, pathname, flags)
                   : CallRealOpenat(dirfd, pathname, flags, mode);
    };

    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && effectivePath) {
        const size_t len = std::strlen(effectivePath);
        if (ShouldHideText(effectivePath, len)) {
            errno = ENOENT;
            return -1;
        }
        if ((flags & O_ACCMODE) == O_RDONLY && (flags & O_PATH) == 0 &&
            IsSanitizedProcFile(effectivePath)) {
            return SanitizeProcFileFd(forwardOpenat(), effectivePath);
        }
    }
    const int fd = forwardOpenat();
    MaybeTrackMemFd(fd, effectivePath);
    return fd;
}

/**
 * @brief 拦截 `openat`/`openat64`/`__openat`：先经 `ResolveAtPath` 还原 `dirfd` 相对路径，再统一执行路径隐藏与 `/proc` 清洗。
 * @param dirfd 目录句柄。
 * @param pathname 路径。
 * @param flags 打开标志。
 * @return 文件描述符或 -1。
 */
int HookedOpenat(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (wxh_core::NeedsOpenModeArg(flags)) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }
    return OpenatWithCommonPolicy(dirfd, pathname, flags, mode, false);
}

/**
 * @brief 拦截 fortified `__openat_2`（固定 3 参数签名）：绝不读取未传 `mode` 也不复用 `orig_openat`。
 * @param dirfd 目录句柄。
 * @param pathname 路径。
 * @param flags 打开标志。
 * @return 文件描述符或 -1。
 */
int HookedOpenat2(int dirfd, const char *pathname, int flags) {
    return OpenatWithCommonPolicy(dirfd, pathname, flags, 0, true);
}

/**
 * @brief 拦截 `faccessat`：结合 `dirfd` 还原相对路径并隐藏敏感路径。
 * @param dirfd 目录句柄。
 * @param pathname 目标路径。
 * @param mode 检查模式。
 * @param flags 标志位。
 * @return 成功返回 0，失败返回 -1。
 */
int HookedFaccessat(int dirfd, const char *pathname, int mode, int flags) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && pathname) {
        char resolvedBuf[512];
        const char *effectivePath = ResolveAtPath(dirfd, pathname, resolvedBuf, sizeof(resolvedBuf));
        if (effectivePath && ShouldHideText(effectivePath, std::strlen(effectivePath))) {
            errno = ENOENT;
            return -1;
        }
    }
    return orig_faccessat ? orig_faccessat(dirfd, pathname, mode, flags)
                          : static_cast<int>(syscall(__NR_faccessat, dirfd, pathname, mode, flags));
}

/**
 * @brief 拦截 `readlinkat`：解析 `dirfd` 相对路径、还原清洗 memfd 别名并拦截 `memfd:perf-cache` 暴露。
 * @param dirfd 目录句柄。
 * @param pathname 目标路径。
 * @param buf 输出缓冲区。
 * @param bufsiz 缓冲区容量。
 * @return 写入字节数或 -1。
 */
ssize_t HookedReadlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
    char resolvedBuf[512];
    const char *effectivePath = pathname;
    const bool active = !gIsSelfApp && gHideArmed.load(std::memory_order_acquire);
    if (active && pathname) {
        effectivePath = ResolveAtPath(dirfd, pathname, resolvedBuf, sizeof(resolvedBuf));
        if (effectivePath && ShouldHideText(effectivePath, std::strlen(effectivePath))) {
            errno = ENOENT;
            return -1;
        }
        // 宿主常用 readlink("/proc/<pid>/fd/N") 反查句柄来源：清洗过的句柄必须回指原 /proc 路径。
        if (buf && bufsiz > 0 && effectivePath) {
            int queriedFd = -1;
            MemfdAlias alias{};
            if (wxh_core::ParseProcFdQuery(nullptr, effectivePath, static_cast<long>(getpid()), &queriedFd) &&
                LookupMemfdAlias(queriedFd, &alias)) {
                const size_t aliasLen = std::strlen(alias.path);
                const size_t copyLen = aliasLen < bufsiz ? aliasLen : bufsiz;
                std::memcpy(buf, alias.path, copyLen);
                return static_cast<ssize_t>(copyLen);
            }
        }
    }

    const ssize_t ret = orig_readlinkat
                            ? orig_readlinkat(dirfd, pathname, buf, bufsiz)
                            : static_cast<ssize_t>(syscall(__NR_readlinkat, dirfd, pathname, buf, bufsiz));
    if (active && ret > 0 && buf && effectivePath && wxh_core::IsAnyProcFdTargetQuery(effectivePath)) {
        const size_t checkLen = static_cast<size_t>(ret) < bufsiz ? static_cast<size_t>(ret) : bufsiz;
        if (ShouldHideText(buf, checkLen) || wxh_core::IsMemfdPerfCacheTarget(buf, checkLen)) {
            std::memset(buf, 0, checkLen);
            errno = ENOENT;
            return -1;
        }
    }
    return ret;
}

/**
 * @brief 拦截 `access`：屏蔽敏感路径存在性探测。
 * @param pathname 目标路径。
 * @param mode 检查模式。
 * @return 成功返回 0，失败返回 -1。
 */
int HookedAccess(const char *pathname, int mode) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && pathname &&
        ShouldHideText(pathname, std::strlen(pathname))) {
        errno = ENOENT;
        return -1;
    }
    return orig_access ? orig_access(pathname, mode)
                       : static_cast<int>(syscall(__NR_faccessat, AT_FDCWD, pathname, mode, 0));
}

/**
 * @brief 预解析 Bionic `libdl.so` / `linker64` 导出的 `__loader_*` 原生加载器入口（线程安全且仅执行一次）。
 *
 * 必须在 `RegisterPltHooks` 与 `PatchDlopenTargetLibs` 改写任何 GOT/PLT 槽位之前调用，
 * 确保 `HookedDlopen`、`HookedAndroidDlopenExt`、`HookedDlsym`、`HookedDlvsym` 转发时能携带
 * 真实调用方的 `__builtin_return_address(0)`，避免 Android linker 将系统/厂商库的加载归属到匿名页而触发命名空间拒绝。
 */
void ResolveRealLoaderApisOnce() {
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        void *libdlHandle = dlopen("libdl.so", RTLD_NOW | RTLD_NOLOAD);
        auto lookup = [libdlHandle](const char *symName) -> void * {
            void *sym = libdlHandle ? dlsym(libdlHandle, symName) : nullptr;
            if (sym == nullptr) sym = dlsym(RTLD_DEFAULT, symName);
            return sym;
        };
        void *fnDlopen = lookup("__loader_dlopen");
        if (fnDlopen != nullptr && fnDlopen != reinterpret_cast<void *>(&HookedLoaderDlopen)) {
            gRealLoaderDlopen = reinterpret_cast<decltype(gRealLoaderDlopen)>(fnDlopen);
        }
        void *fnDlopenExt = lookup("__loader_android_dlopen_ext");
        if (fnDlopenExt != nullptr &&
            fnDlopenExt != reinterpret_cast<void *>(&HookedLoaderAndroidDlopenExt)) {
            gRealLoaderAndroidDlopenExt =
                reinterpret_cast<decltype(gRealLoaderAndroidDlopenExt)>(fnDlopenExt);
        }
        void *fnDlsym = lookup("__loader_dlsym");
        if (fnDlsym != nullptr) {
            gRealLoaderDlsym = reinterpret_cast<decltype(gRealLoaderDlsym)>(fnDlsym);
        }
        void *fnDlvsym = lookup("__loader_dlvsym");
        if (fnDlvsym != nullptr) {
            gRealLoaderDlvsym = reinterpret_cast<decltype(gRealLoaderDlvsym)>(fnDlvsym);
        }
    });
}

/**
 * @brief 线程安全解析真实 libc 导出符号（用于模块自身 GOT 未重定位时兜底）。
 * @param name 符号名称。
 * @param selfHook 本模块对应的 Hook 地址（防止取回自身形成递归）。
 * @return 真实函数指针，失败返回 nullptr。
 */
void *ResolveRealLibcSym(const char *name, void *selfHook) {
    if (!name) return nullptr;
    const void *callerAddr = __builtin_return_address(0);
    auto query = [callerAddr](void *handle, const char *symName) -> void * {
        if (gRealLoaderDlsym) return gRealLoaderDlsym(handle, symName, callerAddr);
        return orig_dlsym ? orig_dlsym(handle, symName) : dlsym(handle, symName);
    };
    void *sym = query(RTLD_NEXT, name);
    if (sym != nullptr && sym != selfHook) return sym;
    sym = query(RTLD_DEFAULT, name);
    if (sym != nullptr && sym != selfHook) return sym;
    void *libc = gRealLoaderDlopen
                     ? gRealLoaderDlopen("libc.so", RTLD_NOLOAD, callerAddr)
                     : (orig_dlopen ? orig_dlopen("libc.so", RTLD_NOLOAD) : dlopen("libc.so", RTLD_NOLOAD));
    if (libc != nullptr) {
        sym = query(libc, name);
        if (sym != nullptr && sym != selfHook) return sym;
    }
    return nullptr;
}

/**
 * @brief 拦截 `fopen`：隐藏敏感路径、只读 `/proc` 走清洗流水线并安全兜底解析模式与句柄关闭。
 * @param pathname 文件路径。
 * @param mode 打开模式串。
 * @return `FILE*` 或 nullptr。
 */
FILE *HookedFopen(const char *pathname, const char *mode) {
    int openFlags = O_RDONLY;
    bool isReadOnly = !mode;
    const bool validMode = mode ? wxh_core::FopenModeToFlags(mode, &openFlags, &isReadOnly) : false;

    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && pathname) {
        if (ShouldHideText(pathname, std::strlen(pathname))) {
            errno = ENOENT;
            return nullptr;
        }
        if (isReadOnly && IsSanitizedProcFile(pathname)) {
            const int realFd = orig_open
                                   ? orig_open(pathname, O_RDONLY, 0)
                                   : static_cast<int>(syscall(__NR_openat, AT_FDCWD, pathname, O_RDONLY, 0));
            const int cleanFd = SanitizeProcFileFd(realFd, pathname);
            if (cleanFd >= 0) {
                FILE *fp = fdopen(cleanFd, mode ? mode : "r");
                if (fp == nullptr) {
                    const int savedErr = errno;
                    RemoveMemfdAlias(cleanFd);
                    if (orig_close) (void)orig_close(cleanFd);
                    else (void)syscall(__NR_close, cleanFd);
                    errno = savedErr;
                }
                return fp;
            }
        }
    }
    if (orig_fopen) return orig_fopen(pathname, mode);

    using FopenFn = FILE *(*)(const char *, const char *);
    static FopenFn fallbackFopen = nullptr;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        fallbackFopen = reinterpret_cast<FopenFn>(
            ResolveRealLibcSym("fopen", reinterpret_cast<void *>(&HookedFopen)));
    });
    if (fallbackFopen != nullptr) return fallbackFopen(pathname, mode);

    if (!validMode && mode != nullptr) {
        errno = EINVAL;
        return nullptr;
    }
    const int fd = static_cast<int>(syscall(__NR_openat, AT_FDCWD, pathname, openFlags, 0666));
    if (fd < 0) return nullptr;
    FILE *fp = fdopen(fd, mode ? mode : "r");
    if (fp == nullptr) {
        const int savedErr = errno;
        (void)syscall(__NR_close, fd);
        errno = savedErr;
    }
    return fp;
}

/**
 * @brief 获取经 `pthread_once` 预解码的 `ip route` 探测命令子串。
 * @return `"ip route"` C 字符串。
 */
const char *GetDecodedIpRouteCmd() {
    static constexpr auto kIpRouteCmd = MakeObf<0x2D>("ip route");
    static char buf[sizeof(kIpRouteCmd.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kIpRouteCmd.Decode(buf); });
    return buf;
}

/**
 * @brief 拦截 `popen`：屏蔽低版本 Android 上的 `ip route` 路由采集（使用 `pthread_once` 消除竞态）。
 * @param command shell 命令。
 * @param type 打开模式。
 * @return 未命中或未激活时透传原始 `popen`。
 */
FILE *HookedPopen(const char *command, const char *type) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && command) {
        if (std::strstr(command, GetDecodedIpRouteCmd()) != nullptr) {
            errno = EACCES;
            return nullptr;
        }
    }
    if (orig_popen) return orig_popen(command, type);

    using PopenFn = FILE *(*)(const char *, const char *);
    static PopenFn fallback = nullptr;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        fallback = reinterpret_cast<PopenFn>(
            ResolveRealLibcSym("popen", reinterpret_cast<void *>(&HookedPopen)));
    });
    return fallback ? fallback(command, type) : nullptr;
}

/**
 * @brief 拦截 `readlink`：还原清洗 memfd 别名并屏蔽 `/proc/<pid>/fd` 中的敏感及 `memfd:perf-cache` 目标。
 * @param pathname 符号链接路径。
 * @param buf 输出缓冲区。
 * @param bufsiz 缓冲区容量。
 * @return 写入字节数或 -1。
 */
ssize_t HookedReadlink(const char *pathname, char *buf, size_t bufsiz) {
    const bool active = !gIsSelfApp && gHideArmed.load(std::memory_order_acquire);
    if (active && pathname && ShouldHideText(pathname, std::strlen(pathname))) {
        errno = ENOENT;
        return -1;
    }
    if (active && buf && bufsiz > 0 && pathname) {
        int queriedFd = -1;
        MemfdAlias alias{};
        if (wxh_core::ParseProcFdQuery(nullptr, pathname, static_cast<long>(getpid()), &queriedFd) &&
            LookupMemfdAlias(queriedFd, &alias)) {
            const size_t aliasLen = std::strlen(alias.path);
            const size_t copyLen = aliasLen < bufsiz ? aliasLen : bufsiz;
            std::memcpy(buf, alias.path, copyLen);
            return static_cast<ssize_t>(copyLen);
        }
    }

    const ssize_t ret = orig_readlink
                            ? orig_readlink(pathname, buf, bufsiz)
                            : static_cast<ssize_t>(syscall(__NR_readlinkat, AT_FDCWD, pathname, buf, bufsiz));
    if (active && ret > 0 && buf && pathname && wxh_core::IsAnyProcFdTargetQuery(pathname)) {
        const size_t checkLen = static_cast<size_t>(ret) < bufsiz ? static_cast<size_t>(ret) : bufsiz;
        if (ShouldHideText(buf, checkLen) || wxh_core::IsMemfdPerfCacheTarget(buf, checkLen)) {
            std::memset(buf, 0, checkLen);
            errno = ENOENT;
            return -1;
        }
    }
    return ret;
}

/**
 * @brief 拦截 `stat` / `stat64`：隐藏敏感路径文件状态，并在备份指针为空时走 `newfstatat` 兜底。
 */
int HookedStat(const char *pathname, struct stat *statbuf) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && pathname &&
        ShouldHideText(pathname, std::strlen(pathname))) {
        errno = ENOENT;
        return -1;
    }
    return orig_stat ? orig_stat(pathname, statbuf)
                     : static_cast<int>(syscall(__NR_newfstatat, AT_FDCWD, pathname, statbuf, 0));
}

/**
 * @brief 拦截 `lstat` / `lstat64`：隐藏敏感路径符号链接状态，并在备份指针为空时走 `newfstatat(AT_SYMLINK_NOFOLLOW)` 兜底。
 */
int HookedLstat(const char *pathname, struct stat *statbuf) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && pathname &&
        ShouldHideText(pathname, std::strlen(pathname))) {
        errno = ENOENT;
        return -1;
    }
    return orig_lstat
               ? orig_lstat(pathname, statbuf)
               : static_cast<int>(syscall(__NR_newfstatat, AT_FDCWD, pathname, statbuf, AT_SYMLINK_NOFOLLOW));
}

/**
 * @brief 拦截 `fstatat` / `fstatat64`：解析 `dirfd` 相对路径，并还原 `AT_EMPTY_PATH` 或跟随 `/proc/<pid>/fd/<N>` 的原始元数据。
 */
int HookedFstatat(int dirfd, const char *pathname, struct stat *statbuf, int flags) {
    char resolvedBuf[512];
    const char *effectivePath = pathname;
    const bool active = !gIsSelfApp && gHideArmed.load(std::memory_order_acquire);
    if (active && pathname && pathname[0] != '\0') {
        effectivePath = ResolveAtPath(dirfd, pathname, resolvedBuf, sizeof(resolvedBuf));
        if (effectivePath && ShouldHideText(effectivePath, std::strlen(effectivePath))) {
            errno = ENOENT;
            return -1;
        }
    }
    const int ret = orig_fstatat ? orig_fstatat(dirfd, pathname, statbuf, flags)
                                 : static_cast<int>(syscall(__NR_newfstatat, dirfd, pathname, statbuf, flags));
    if (ret == 0 && statbuf && active) {
        if ((flags & AT_EMPTY_PATH) != 0 && (!pathname || pathname[0] == '\0') && dirfd >= 0) {
            MemfdAlias alias{};
            if (LookupMemfdAlias(dirfd, &alias)) {
                *statbuf = alias.realStat;
            }
        } else if ((flags & AT_SYMLINK_NOFOLLOW) == 0 && effectivePath != nullptr) {
            int qFd = -1;
            MemfdAlias alias{};
            if (wxh_core::ParseProcFdQuery(nullptr, effectivePath, static_cast<long>(getpid()), &qFd) &&
                LookupMemfdAlias(qFd, &alias)) {
                *statbuf = alias.realStat;
            }
        }
    }
    return ret;
}

bool ResolveDirentFdTarget(const char *dirPath, const char *name, char *out, size_t outSize);
bool ShouldHideTaskDirent(const char *dirPath, const char *tidName);

/**
 * @brief 判定 `/proc/<pid>/fd` 中的单个数字目录项是否需要隐藏（敏感目标、`memfd:perf-cache` 或受控别名）。
 * @param dirPath `/fd` 目录真实路径。
 * @param name 目录项名字。
 * @return 需要隐藏返回 true。
 */
bool ShouldHideProcFdDirent(const char *dirPath, const char *name) {
    char target[256];
    if (ResolveDirentFdTarget(dirPath, name, target, sizeof(target))) {
        const size_t targetLen = std::strlen(target);
        if (ShouldHideText(target, targetLen) || wxh_core::IsMemfdPerfCacheTarget(target, targetLen)) {
            return true;
        }
    }
    if (wxh_core::IsSelfProcFdDir(dirPath, static_cast<long>(getpid()))) {
        int fdNum = -1;
        if (wxh_core::ParseNonNegativeFdDigits(name, &fdNum)) {
            MemfdAlias alias{};
            if (LookupMemfdAlias(fdNum, &alias) &&
                ShouldHideText(alias.path, std::strlen(alias.path))) {
                return true;
            }
        }
    }
    return false;
}

/**
 * @brief 在 `readdir` / `readdir64` 遍历中按目录类型判定条目是否应隐藏（非数字名零额外系统调用直通）。
 * @param dirp 目录流指针。
 * @param name 当前目录项名称。
 * @return 需要隐藏返回 true。
 */
bool ShouldHideDirentEntry(DIR *dirp, const char *name) {
    if (!name) return false;
    if (ShouldHideText(name, std::strlen(name))) return true;
    // 只有纯数字条目的 `/fd` 或 `/task` 目录需要读取符号链接或 `comm`，普通目录项零开销放行。
    if (name[0] < '0' || name[0] > '9') return false;
    for (const char *p = name; *p != '\0'; ++p) {
        if (*p < '0' || *p > '9') return false;
    }
    if (!dirp) return false;
    const int dfd = dirfd(dirp);
    if (dfd < 0) return false;
    char dirPath[256];
    if (!ResolveFdPath(dfd, dirPath, sizeof(dirPath))) return false;
    if (EndsWithIgnoreCase(dirPath, "/fd")) {
        return ShouldHideProcFdDirent(dirPath, name);
    }
    if (EndsWithIgnoreCase(dirPath, "/task")) {
        return ShouldHideTaskDirent(dirPath, name);
    }
    return false;
}

/**
 * @brief 拦截 `opendir`：拦截敏感目录并支持 `pthread_once` `dlsym` 兜底。
 */
DIR *HookedOpendir(const char *name) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && name &&
        ShouldHideText(name, std::strlen(name))) {
        errno = ENOENT;
        return nullptr;
    }
    if (orig_opendir) return orig_opendir(name);

    using OpendirFn = DIR *(*)(const char *);
    static OpendirFn fallback = nullptr;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        fallback = reinterpret_cast<OpendirFn>(
            ResolveRealLibcSym("opendir", reinterpret_cast<void *>(&HookedOpendir)));
    });
    return fallback ? fallback(name) : nullptr;
}

/**
 * @brief 拦截 `readdir`：过滤敏感目录项及 `/proc/.../fd`、`/proc/.../task` 隐藏条目。
 */
struct dirent *HookedReaddir(DIR *dirp) {
    using ReaddirFn = struct dirent *(*)(DIR *);
    ReaddirFn realFn = orig_readdir;
    if (realFn == nullptr) {
        static ReaddirFn fallback = nullptr;
        static pthread_once_t once = PTHREAD_ONCE_INIT;
        pthread_once(&once, []() {
            fallback = reinterpret_cast<ReaddirFn>(
                ResolveRealLibcSym("readdir", reinterpret_cast<void *>(&HookedReaddir)));
        });
        realFn = fallback;
    }
    while (true) {
        struct dirent *entry = realFn ? realFn(dirp) : nullptr;
        if (!entry) return nullptr;
        if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) &&
            ShouldHideDirentEntry(dirp, entry->d_name)) {
            continue;
        }
        return entry;
    }
}

/**
 * @brief 拦截 `readdir64`：与 `HookedReaddir` 独立绑定真实函数指针，避免覆盖 `orig_readdir`。
 */
struct dirent *HookedReaddir64(DIR *dirp) {
    using ReaddirFn = struct dirent *(*)(DIR *);
    ReaddirFn realFn = orig_readdir64;
    if (realFn == nullptr) {
        static ReaddirFn fallback = nullptr;
        static pthread_once_t once = PTHREAD_ONCE_INIT;
        pthread_once(&once, []() {
            void *sym = ResolveRealLibcSym("readdir64", reinterpret_cast<void *>(&HookedReaddir64));
            if (sym == nullptr) {
                sym = ResolveRealLibcSym("readdir", reinterpret_cast<void *>(&HookedReaddir));
            }
            fallback = reinterpret_cast<ReaddirFn>(sym);
        });
        realFn = fallback;
    }
    while (true) {
        struct dirent *entry = realFn ? realFn(dirp) : nullptr;
        if (!entry) return nullptr;
        if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) &&
            ShouldHideDirentEntry(dirp, entry->d_name)) {
            continue;
        }
        return entry;
    }
}

/**
 * @brief 拦截 `close`：仅在无锁原子位图命中时才进锁注销别名，普通句柄零锁直通。
 * @param fd 待关闭句柄。
 * @return 底层 `close` 结果。
 */
int HookedClose(int fd) {
    if (MightHaveMemfdAlias(fd)) RemoveMemfdAlias(fd);
    if (MightBeTrackedMemFd(fd)) UntrackMemFd(fd);
    return orig_close ? orig_close(fd) : static_cast<int>(syscall(__NR_close, fd));
}

/**
 * @brief 拦截 `dup`：为复制出的句柄补一条别名/跟踪记录。
 * @param oldfd 源句柄。
 * @return 新句柄或 -1。
 */
int HookedDup(int oldfd) {
    const int ret = orig_dup ? orig_dup(oldfd) : static_cast<int>(syscall(__NR_dup, oldfd));
    if (ret >= 0 && !gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        MemfdAlias alias{};
        if (LookupMemfdAlias(oldfd, &alias)) {
            CloneMemfdAlias(ret, alias);
        } else if (IsTrackedMemFd(oldfd)) {
            TrackMemFd(ret);
        }
    }
    return ret;
}

/**
 * @brief 拦截 `dup2`：`newfd` 会被先关闭，需要同步迁移别名与 mem 跟踪。
 * @param oldfd 源句柄。
 * @param newfd 目标句柄。
 * @return 新句柄或 -1。
 */
int HookedDup2(int oldfd, int newfd) {
    if (oldfd == newfd) {
        return orig_dup2 ? orig_dup2(oldfd, newfd)
                         : static_cast<int>(syscall(__NR_dup3, oldfd, newfd, 0));
    }
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) {
        return orig_dup2 ? orig_dup2(oldfd, newfd)
                         : static_cast<int>(syscall(__NR_dup3, oldfd, newfd, 0));
    }

    MemfdAlias alias{};
    const bool hasAlias = LookupMemfdAlias(oldfd, &alias);
    const bool wasMem = IsTrackedMemFd(oldfd);
    RemoveMemfdAlias(newfd);
    UntrackMemFd(newfd);
    const int ret = orig_dup2 ? orig_dup2(oldfd, newfd)
                              : static_cast<int>(syscall(__NR_dup3, oldfd, newfd, 0));
    if (ret >= 0) {
        if (hasAlias) CloneMemfdAlias(ret, alias);
        if (wasMem) TrackMemFd(ret);
    }
    return ret;
}

/**
 * @brief 拦截 `dup3`：语义同 `dup2`，额外带 flags（仅 O_CLOEXEC）。
 * @param oldfd 源句柄。
 * @param newfd 目标句柄。
 * @param flags 标志位。
 * @return 新句柄或 -1。
 */
int HookedDup3(int oldfd, int newfd, int flags) {
    if (oldfd == newfd) {
        return orig_dup3 ? orig_dup3(oldfd, newfd, flags)
                         : static_cast<int>(syscall(__NR_dup3, oldfd, newfd, flags));
    }
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) {
        return orig_dup3 ? orig_dup3(oldfd, newfd, flags)
                         : static_cast<int>(syscall(__NR_dup3, oldfd, newfd, flags));
    }

    MemfdAlias alias{};
    const bool hasAlias = LookupMemfdAlias(oldfd, &alias);
    const bool wasMem = IsTrackedMemFd(oldfd);
    RemoveMemfdAlias(newfd);
    UntrackMemFd(newfd);
    const int ret = orig_dup3 ? orig_dup3(oldfd, newfd, flags)
                              : static_cast<int>(syscall(__NR_dup3, oldfd, newfd, flags));
    if (ret >= 0) {
        if (hasAlias) CloneMemfdAlias(ret, alias);
        if (wasMem) TrackMemFd(ret);
    }
    return ret;
}

/**
 * @brief 拦截 `pread64`：读取被跟踪的 `/proc/<pid>/mem` 时还原补丁字节。
 * @param fd 目标句柄。
 * @param buf 输出缓冲区。
 * @param count 读取长度。
 * @param offset 读取偏移（mem 文件即虚拟地址）。
 * @return 底层读取结果。
 */
ssize_t HookedPread64(int fd, void *buf, size_t count, off64_t offset) {
    const ssize_t ret = orig_pread64 ? orig_pread64(fd, buf, count, offset)
                                     : static_cast<ssize_t>(syscall(__NR_pread64, fd, buf, count, offset));
    if (ret > 0 && buf && !gIsSelfApp && gHideArmed.load(std::memory_order_acquire) &&
        offset >= 0 && IsTrackedMemFd(fd)) {
        RewritePatchedBytesInBuffer(
            static_cast<uint8_t *>(buf), static_cast<uint64_t>(offset), static_cast<size_t>(ret));
    }
    return ret;
}

/**
 * @brief 拦截 `read`：读取被跟踪的 `/proc/<pid>/mem` 时按当前文件位置还原补丁字节。
 * @param fd 目标句柄。
 * @param buf 输出缓冲区。
 * @param count 读取长度。
 * @return 底层读取结果。
 */
ssize_t HookedRead(int fd, void *buf, size_t count) {
    const bool tracked = !gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && IsTrackedMemFd(fd);
    uint64_t start = 0;
    if (tracked) {
        const long pos = syscall(__NR_lseek, fd, 0, SEEK_CUR);
        if (pos < 0) {
            return orig_read ? orig_read(fd, buf, count)
                             : static_cast<ssize_t>(syscall(__NR_read, fd, buf, count));
        }
        start = static_cast<uint64_t>(pos);
    }

    const ssize_t ret = orig_read ? orig_read(fd, buf, count)
                                  : static_cast<ssize_t>(syscall(__NR_read, fd, buf, count));
    if (tracked && ret > 0 && buf) {
        RewritePatchedBytesInBuffer(static_cast<uint8_t *>(buf), start, static_cast<size_t>(ret));
    }
    return ret;
}

/**
 * @brief 拦截 `fstat`：对清洗过的 `/proc` 句柄返回原始 `struct stat`，抹掉 memfd 的体积与设备号差异。
 * @param fd 目标句柄。
 * @param statbuf 输出元数据。
 * @return 底层 `fstat` 结果。
 */
int HookedFstat(int fd, struct stat *statbuf) {
    const int ret = orig_fstat ? orig_fstat(fd, statbuf)
                               : static_cast<int>(syscall(__NR_fstat, fd, statbuf));
    if (ret == 0 && statbuf && !gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        MemfdAlias alias{};
        if (LookupMemfdAlias(fd, &alias)) {
            *statbuf = alias.realStat;
        }
    }
    return ret;
}

/**
 * @brief 拦截 `statfs`：纠正 overlayfs/tmpfs 等模块挂载痕迹，避免分区类型暴露注入环境。
 * @param pathname 被探测路径。
 * @param buf 输出文件系统信息。
 * @return 底层 `statfs` 结果。
 */
int HookedStatfs(const char *pathname, struct statfs *buf) {
    const bool active = !gIsSelfApp && gHideArmed.load(std::memory_order_acquire);
    if (active && pathname && ShouldHideText(pathname, std::strlen(pathname))) {
        errno = ENOENT;
        return -1;
    }
    const int ret = orig_statfs ? orig_statfs(pathname, buf)
                                : static_cast<int>(syscall(__NR_statfs, pathname, buf));
    if (ret == 0 && buf && pathname && active) {
        MaskStatfsResult(pathname, buf);
    }
    return ret;
}

/**
 * @brief 拦截 `fstatfs`：由 fd 反查路径后执行同样的挂载痕迹纠正。
 * @param fd 目标句柄。
 * @param buf 输出文件系统信息。
 * @return 底层 `fstatfs` 结果。
 */
int HookedFstatfs(int fd, struct statfs *buf) {
    const int ret = orig_fstatfs ? orig_fstatfs(fd, buf)
                                 : static_cast<int>(syscall(__NR_fstatfs, fd, buf));
    if (ret == 0 && buf && !gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        char path[256];
        if (ResolveFdPath(fd, path, sizeof(path))) MaskStatfsResult(path, buf);
    }
    return ret;
}

/**
 * @brief 解析 `/proc/<pid>/fd/<N>` 目录项指向的真实路径。
 * @param dirPath 目录真实路径（如 `/proc/1234/fd`）。
 * @param name 目录项名称（纯数字 fd 号）。
 * @param out 输出缓冲区。
 * @param outSize 输出缓冲区长度。
 * @return 解析成功返回 true；无权限或非数字项返回 false。
 */
bool ResolveDirentFdTarget(const char *dirPath, const char *name, char *out, size_t outSize) {
    if (!dirPath || !name || !out || outSize < 2) return false;
    if (name[0] < '0' || name[0] > '9') return false;

    size_t nameLen = 0;
    while (name[nameLen] >= '0' && name[nameLen] <= '9') ++nameLen;
    if (name[nameLen] != '\0' || nameLen == 0) return false;

    char linkPath[512];
    const size_t dirLen = std::strlen(dirPath);
    if (dirLen + 1 + nameLen + 1 > sizeof(linkPath)) return false;
    std::memcpy(linkPath, dirPath, dirLen);
    linkPath[dirLen] = '/';
    std::memcpy(linkPath + dirLen + 1, name, nameLen + 1);

    const long ret = syscall(__NR_readlinkat, AT_FDCWD, linkPath, out, outSize - 1);
    if (ret <= 0) return false;
    out[ret] = '\0';
    return true;
}

/**
 * @brief 读取 `/proc/<pid>/task/<tid>/comm` 线程名并判断是否命中敏感特征词。
 * @param dirPath 目录路径（以 `/task` 结尾）。
 * @param tidName 纯数字 TID 目录项名称。
 * @return 命中敏感特征词返回 true，失败或正常线程返回 false。
 */
bool ShouldHideTaskDirent(const char *dirPath, const char *tidName) {
    if (!dirPath || !tidName) return false;
    if (tidName[0] < '0' || tidName[0] > '9') return false;
    size_t tidLen = 0;
    while (tidName[tidLen] >= '0' && tidName[tidLen] <= '9') ++tidLen;
    if (tidName[tidLen] != '\0' || tidLen == 0) return false;

    char commPath[512];
    const size_t dirLen = std::strlen(dirPath);
    if (dirLen + 1 + tidLen + 5 + 1 > sizeof(commPath)) return false;
    std::memcpy(commPath, dirPath, dirLen);
    commPath[dirLen] = '/';
    std::memcpy(commPath + dirLen + 1, tidName, tidLen);
    std::memcpy(commPath + dirLen + 1 + tidLen, "/comm", 6);

    const int fd = static_cast<int>(syscall(__NR_openat, AT_FDCWD, commPath, O_RDONLY | O_CLOEXEC, 0));
    if (fd < 0) return false;
    char commBuf[64]{};
    const long n = syscall(__NR_read, fd, commBuf, sizeof(commBuf) - 1);
    (void)syscall(__NR_close, fd);
    if (n <= 0) return false;
    return ShouldHideText(commBuf, static_cast<size_t>(n));
}

/**
 * @brief 过滤单批目录项：按特征词剔除条目；`/proc/<pid>/fd` 与 `/task` 目录额外二次过滤。
 * @param dirPath 目录路径（可为 nullptr，表示无法确定）。
 * @param src 内核返回的原始目录项批数据。
 * @param len 原始批数据长度。
 * @param dst 压缩输出缓冲区。
 * @return 保留字节数。
 */
size_t FilterDirentBatch(const char *dirPath, const uint8_t *src, size_t len, uint8_t *dst) {
    return wxh_core::FilterDirentBatchCore(
        dirPath,
        src,
        len,
        dst,
        [](const char *dPath, const char *name) -> bool {
            return ShouldHideProcFdDirent(dPath, name);
        },
        [](const char *dPath, const char *name) -> bool {
            return ShouldHideTaskDirent(dPath, name);
        });
}

/**
 * @brief 处理 `getdents64`（覆盖 PLT 与内联 `svc #0` 两条路径）：移除 512 字节下限跳过并消除 `size_t` 截断。
 * @param fd 目录句柄。
 * @param dirp 调用方缓冲区。
 * @param count 调用方缓冲区字节数（`size_t` 完整宽度）。
 * @return 保留字节数；无条目或出错时返回内核原始返回值。
 */
long HandleGetdents64(int fd, void *dirp, size_t count) {
    if (!dirp || count == 0) {
        return syscall(__NR_getdents64, fd, dirp, count);
    }

    char dirPath[256];
    const bool havePath = ResolveFdPath(fd, dirPath, sizeof(dirPath));
    if (havePath && ShouldHideText(dirPath, std::strlen(dirPath))) return -ENOENT;

    uint8_t batch[kDirentFilterBatchSize];
    const unsigned int batchSize = wxh_core::ClampGetdentsCount(count, sizeof(batch));
    auto *out = static_cast<uint8_t *>(dirp);
    while (true) {
        const long n = syscall(__NR_getdents64, fd, batch, batchSize);
        if (n <= 0) return n;
        const size_t kept =
            FilterDirentBatch(havePath ? dirPath : nullptr, batch, static_cast<size_t>(n), out);
        if (kept > 0) return static_cast<long>(kept);
    }
}

/**
 * @brief 拦截 `getdents64`：直接以 `size_t` 传入 `HandleGetdents64`，封堵小缓冲与高位截断绕过。
 * @param fd 目录句柄。
 * @param dirp 调用方缓冲区。
 * @param count 缓冲区长度。
 * @return 保留字节数。
 */
ssize_t HookedGetdents64(int fd, void *dirp, size_t count) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        const long ret = HandleGetdents64(fd, dirp, count);
        if (ret < 0) {
            // 系统调用层返回负错误码，这里换回 libc 约定的 -1 + errno。
            errno = static_cast<int>(-ret);
            return -1;
        }
        return static_cast<ssize_t>(ret);
    }
    return orig_getdents64 ? orig_getdents64(fd, dirp, count)
                           : static_cast<ssize_t>(syscall(__NR_getdents64, fd, dirp, count));
}

/**
 * @brief 把规则目标值写入调用方缓冲区。
 * @param rule 命中规则。
 * @param value 输出缓冲区（可为 nullptr）。
 * @return 目标值长度。
 */
int WritePropValue(const ObfPropRule &rule, char *value) {
    if (rule.value == nullptr) {
        if (value) value[0] = '\0';
        return 0;
    }
    const size_t len = std::strlen(rule.value);
    if (value) std::memcpy(value, rule.value, len + 1);
    return static_cast<int>(len);
}

/**
 * @brief 取规则目标值，必要时越界截断，供回调 trampoline 复用。
 */
const char *BuildPropValue(const ObfPropRule &rule, char *buf, size_t bufSize) {
    if (bufSize == 0) return "";
    if (rule.value == nullptr) {
        buf[0] = '\0';
        return buf;
    }
    const size_t len = std::strlen(rule.value);
    const size_t copyLen = len < bufSize - 1 ? len : bufSize - 1;
    std::memcpy(buf, rule.value, copyLen);
    buf[copyLen] = '\0';
    return buf;
}

/**
 * @brief 拦截 `__system_property_get`：按规则隐藏或覆写 Root / BL 锁 / 模块环境相关属性。
 * @param name 属性名。
 * @param value 输出缓冲区（至少 `PROP_VALUE_MAX` 字节）。
 * @return 覆写后的值长度；未命中时透传底层结果。
 */
int HookedSystemPropertyGet(const char *name, char *value) {
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) {
        return orig_system_property_get ? orig_system_property_get(name, value) : 0;
    }
    const ObfPropRule *rule = FindPropRule(name);
    if (!rule) {
        return orig_system_property_get ? orig_system_property_get(name, value) : 0;
    }
    if (rule->action == PropAction::kCorrect) {
        const int realLen = orig_system_property_get ? orig_system_property_get(name, value) : 0;
        if (realLen > 0 && value && std::strcmp(value, rule->value) == 0) return realLen;
    }
    return WritePropValue(*rule, value);
}

/**
 * @brief 拦截 `__system_property_find`：需要彻底隐藏的属性直接返回“不存在”。
 * @param name 属性名。
 * @return 属性描述符指针，或 nullptr。
 */
const void *HookedSystemPropertyFind(const char *name) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        const ObfPropRule *rule = FindPropRule(name);
        if (rule && rule->value == nullptr) return nullptr;
    }
    return orig_system_property_find ? orig_system_property_find(name) : nullptr;
}

/** @brief `__system_property_read_callback` 的转发上下文。 */
struct PropCallbackCtx {
    void (*callback)(void *, const char *, const char *, uint32_t);
    void *cookie;
};

/**
 * @brief 拦截 `__system_property_read`：`find` + `read` 的组合读取路径同样需要覆写。
 * @param propInfo 属性描述符。
 * @param name 输出属性名（可为 nullptr）。
 * @param value 输出属性值。
 * @return 覆写后的值长度。
 */
int HookedPropRead(const void *propInfo, char *name, char *value) {
    const int ret = orig_prop_read ? orig_prop_read(propInfo, name, value) : 0;
    if (ret < 0 || !name || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) return ret;

    const ObfPropRule *rule = FindPropRule(name);
    if (!rule) return ret;
    if (rule->action == PropAction::kCorrect && value && ret > 0 &&
        std::strcmp(value, rule->value) == 0) {
        return ret;
    }
    return WritePropValue(*rule, value);
}

/**
 * @brief 在属性回调返回前就地覆写 value，覆盖 `find` + `read_callback` 的读取路径。
 */
void PropCallbackTrampoline(void *cookie, const char *name, const char *value, uint32_t serial) {
    auto *ctx = static_cast<PropCallbackCtx *>(cookie);
    if (!ctx || !ctx->callback) return;

    const char *effective = value ? value : "";
    char overrideBuf[kPropValueMax];
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        const ObfPropRule *rule = FindPropRule(name);
        if (rule) {
            const bool needOverride = rule->action != PropAction::kCorrect ||
                                      std::strcmp(effective, rule->value) != 0;
            if (needOverride) {
                effective = BuildPropValue(*rule, overrideBuf, sizeof(overrideBuf));
            }
        }
    }
    ctx->callback(ctx->cookie, name, effective, serial);
}

/**
 * @brief 拦截 `__system_property_read_callback`：用 trampoline 改写回调实参。
 */
void HookedPropReadCallback(
    const void *propInfo,
    void (*callback)(void *, const char *, const char *, uint32_t),
    void *cookie) {
    if (!callback) return;
    PropCallbackCtx ctx{callback, cookie};
    if (orig_prop_read_callback) {
        orig_prop_read_callback(propInfo, PropCallbackTrampoline, &ctx);
    }
}

void *HookedLoaderDlopen(const char *filename, int flags, const void *caller_addr);
void *HookedLoaderAndroidDlopenExt(
    const char *filename, int flags, const void *extinfo, const void *caller_addr);

/** @brief 符号名到本地拦截实现的绑定表，用于封堵 `dlopen` + `dlsym` 取原生函数的绕过路径。 */
struct HookSymbolBinding {
    const char *name;
    void *replacement;
};

/**
 * @brief 按导出符号名查找本地拦截实现（含 `*64` 与动态加载器符号）。
 * @param name 符号名。
 * @return 命中返回绑定项，否则返回 nullptr。
 */
const HookSymbolBinding *LookupHookSymbolBinding(const char *name) {
    if (!name) return nullptr;
    static const HookSymbolBinding kBindings[] = {
        {"open", reinterpret_cast<void *>(HookedOpen)},
        {"open64", reinterpret_cast<void *>(HookedOpen)},
        {"__open_2", reinterpret_cast<void *>(HookedOpen2)},
        {"openat", reinterpret_cast<void *>(HookedOpenat)},
        {"openat64", reinterpret_cast<void *>(HookedOpenat)},
        {"__openat", reinterpret_cast<void *>(HookedOpenat)},
        {"__openat_2", reinterpret_cast<void *>(HookedOpenat2)},
        {"fopen", reinterpret_cast<void *>(HookedFopen)},
        {"fopen64", reinterpret_cast<void *>(HookedFopen)},
        {"popen", reinterpret_cast<void *>(HookedPopen)},
        {"access", reinterpret_cast<void *>(HookedAccess)},
        {"faccessat", reinterpret_cast<void *>(HookedFaccessat)},
        {"stat", reinterpret_cast<void *>(HookedStat)},
        {"stat64", reinterpret_cast<void *>(HookedStat)},
        {"lstat", reinterpret_cast<void *>(HookedLstat)},
        {"lstat64", reinterpret_cast<void *>(HookedLstat)},
        {"fstat", reinterpret_cast<void *>(HookedFstat)},
        {"fstat64", reinterpret_cast<void *>(HookedFstat)},
        {"fstatat", reinterpret_cast<void *>(HookedFstatat)},
        {"fstatat64", reinterpret_cast<void *>(HookedFstatat)},
        {"readlink", reinterpret_cast<void *>(HookedReadlink)},
        {"readlinkat", reinterpret_cast<void *>(HookedReadlinkat)},
        {"opendir", reinterpret_cast<void *>(HookedOpendir)},
        {"readdir", reinterpret_cast<void *>(HookedReaddir)},
        {"readdir64", reinterpret_cast<void *>(HookedReaddir64)},
        {"statfs", reinterpret_cast<void *>(HookedStatfs)},
        {"fstatfs", reinterpret_cast<void *>(HookedFstatfs)},
        {"getdents64", reinterpret_cast<void *>(HookedGetdents64)},
        {"dup", reinterpret_cast<void *>(HookedDup)},
        {"dup2", reinterpret_cast<void *>(HookedDup2)},
        {"dup3", reinterpret_cast<void *>(HookedDup3)},
        {"read", reinterpret_cast<void *>(HookedRead)},
        {"pread64", reinterpret_cast<void *>(HookedPread64)},
        {"pread", reinterpret_cast<void *>(HookedPread64)},
        {"__system_property_get", reinterpret_cast<void *>(HookedSystemPropertyGet)},
        {"__system_property_find", reinterpret_cast<void *>(HookedSystemPropertyFind)},
        {"__system_property_read", reinterpret_cast<void *>(HookedPropRead)},
        {"__system_property_read_callback", reinterpret_cast<void *>(HookedPropReadCallback)},
        {"dlopen", reinterpret_cast<void *>(HookedDlopen)},
        {"android_dlopen_ext", reinterpret_cast<void *>(HookedAndroidDlopenExt)},
        {"__loader_dlopen", reinterpret_cast<void *>(HookedLoaderDlopen)},
        {"__loader_android_dlopen_ext", reinterpret_cast<void *>(HookedLoaderAndroidDlopenExt)},
        {"dl_iterate_phdr", reinterpret_cast<void *>(HookedDlIteratePhdr)},
    };
    for (const auto &binding : kBindings) {
        if (std::strcmp(name, binding.name) == 0) return &binding;
    }
    return nullptr;
}

/**
 * @brief 拦截 `dlsym`：保留原始调用者返回地址透传至 `__loader_dlsym` 以维持 Android linker 命名空间，
 *        同时封堵 `dlopen("libc.so") + dlsym` 绕过 GOT Hook。
 * @param handle 目标句柄。
 * @param symbol 符号名。
 * @return 拦截实现或底层结果。
 */
[[gnu::noinline]] void *HookedDlsym(void *handle, const char *symbol) {
    const void *callerAddr = __builtin_return_address(0);
    void *resolved = gRealLoaderDlsym
                         ? gRealLoaderDlsym(handle, symbol, callerAddr)
                         : (orig_dlsym ? orig_dlsym(handle, symbol) : nullptr);
    if (resolved == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) return resolved;
    const HookSymbolBinding *binding = LookupHookSymbolBinding(symbol);
    return binding ? binding->replacement : resolved;
}

/**
 * @brief 拦截 `dlvsym`：保留原始调用者返回地址透传至 `__loader_dlvsym`，带版本号的符号解析同样替换为拦截实现。
 * @param handle 目标句柄。
 * @param symbol 符号名。
 * @param version 版本字符串。
 * @return 拦截实现或底层结果。
 */
[[gnu::noinline]] void *HookedDlvsym(void *handle, const char *symbol, const char *version) {
    const void *callerAddr = __builtin_return_address(0);
    void *resolved = gRealLoaderDlvsym
                         ? gRealLoaderDlvsym(handle, symbol, version, callerAddr)
                         : (orig_dlvsym ? orig_dlvsym(handle, symbol, version) : nullptr);
    if (resolved == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) return resolved;
    const HookSymbolBinding *binding = LookupHookSymbolBinding(symbol);
    return binding ? binding->replacement : resolved;
}

void RegisterPltHooks(zygisk::Api *api);

#if defined(__aarch64__)
/**
 * @brief 直接执行原始 AArch64 `svc #0` 系统调用（6 参数）。
 * @param nr 系统调用号（x8）。
 * @param a0 第 1 个参数（x0）。
 * @param a1 第 2 个参数（x1）。
 * @param a2 第 3 个参数（x2）。
 * @param a3 第 4 个参数（x3）。
 * @param a4 第 5 个参数（x4）。
 * @param a5 第 6 个参数（x5）。
 * @return 内核返回的原始结果（失败时为负错误码 `-errno`）。
 */
inline long WxRawInlineSyscall6(
    long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
    register long x8 asm("x8") = nr;
    register long x0 asm("x0") = a0;
    register long x1 asm("x1") = a1;
    register long x2 asm("x2") = a2;
    register long x3 asm("x3") = a3;
    register long x4 asm("x4") = a4;
    register long x5 asm("x5") = a5;
    asm volatile("svc #0"
                 : "+r"(x0)
                 : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5)
                 : "memory", "cc");
    return x0;
}

/**
 * @brief 把 `process_vm_readv` 的流式读取偏移映射为本地 iovec 缓冲区指针。
 * @param local 本地 iovec 数组。
 * @param liovcnt 本地 iovec 数量。
 * @param pos 已传输字节流中的偏移。
 * @return 对应缓冲区指针，越界返回 nullptr。
 */
uint8_t *MapStreamOffsetToLocal(const struct iovec *local, unsigned long liovcnt, size_t pos) {
    size_t acc = 0;
    for (unsigned long i = 0; i < liovcnt; ++i) {
        const size_t len = local[i].iov_len;
        if (pos < acc + len) {
            return static_cast<uint8_t *>(local[i].iov_base) + (pos - acc);
        }
        acc += len;
    }
    return nullptr;
}

/**
 * @brief 把本进程内存读取结果中、被内联 SVC 跳板覆盖的字节还原为原始 `svc #0`。
 * @param local 本地 iovec 数组。
 * @param liovcnt 本地 iovec 数量。
 * @param remote 远端（本进程）iovec 数组。
 * @param riovcnt 远端 iovec 数量。
 * @param totalRead 实际传输字节数。
 */
void RewritePatchedSitesInReadBuffer(
    const struct iovec *local, unsigned long liovcnt,
    const struct iovec *remote, unsigned long riovcnt,
    size_t totalRead) {
    if (!local || !remote || liovcnt == 0 || riovcnt == 0) return;
    if (liovcnt > 8 || riovcnt > 8) return; // 只处理常规的两段式读取，避免额外复杂度
    const size_t siteCount = gInlinePatchedSiteCount.load(std::memory_order_acquire);
    if (siteCount == 0 || siteCount > kMaxInlineSvcSites) return;

    size_t remoteStreamBase = 0;
    for (unsigned long ri = 0; ri < riovcnt && remoteStreamBase < totalRead; ++ri) {
        const uintptr_t remoteBase = reinterpret_cast<uintptr_t>(remote[ri].iov_base);
        const size_t remain = totalRead - remoteStreamBase;
        const size_t usable = remote[ri].iov_len < remain ? remote[ri].iov_len : remain;
        for (size_t si = 0; si < siteCount; ++si) {
            const uintptr_t siteAddr = gInlinePatchedSites[si].addr;
            const uint32_t origInsn = gInlinePatchedSites[si].origInsn;
            for (size_t byteIdx = 0; byteIdx < 4; ++byteIdx) {
                const uintptr_t target = siteAddr + byteIdx;
                if (target < remoteBase || target >= remoteBase + usable) continue;
                uint8_t *dst = MapStreamOffsetToLocal(
                    local, liovcnt, remoteStreamBase + static_cast<size_t>(target - remoteBase));
                if (dst) *dst = static_cast<uint8_t>((origInsn >> (byteIdx * 8U)) & 0xFFU);
            }
        }
        remoteStreamBase += usable;
    }
}

/**
 * @brief 处理内联 `svc #0 __NR_process_vm_readv`：执行后还原被补丁覆盖的自身代码段字节。
 * @param pid 目标进程。
 * @param localIov 本地 iovec。
 * @param localCount 本地 iovec 数量。
 * @param remoteIov 远端 iovec。
 * @param remoteCount 远端 iovec 数量。
 * @param flags 保留标志。
 * @return 内核原始返回值。
 */
long HandleProcessVmReadv(
    long pid, long localIov, long localCount, long remoteIov, long remoteCount, long flags) {
    const long ret = WxRawInlineSyscall6(
        __NR_process_vm_readv, pid, localIov, localCount, remoteIov, remoteCount, flags);
    if (ret > 0 && pid == static_cast<long>(getpid())) {
        RewritePatchedSitesInReadBuffer(
            reinterpret_cast<const struct iovec *>(localIov),
            static_cast<unsigned long>(localCount),
            reinterpret_cast<const struct iovec *>(remoteIov),
            static_cast<unsigned long>(remoteCount),
            static_cast<size_t>(ret));
    }
    return ret;
}

/**
 * @brief 内联 `svc #0` 桩代码调用的 C++ 分发入口。
 *
 * 当非自身宿主进程且已激活隐藏开关（`!gIsSelfApp && gHideArmed`）时，将
 * `openat(56)`、`faccessat(48)`、`readlinkat(78)`、`newfstatat(79)`、`fstat(80)`、
 * `statfs(43)`、`fstatfs(44)`、`getdents64(61)`、`process_vm_readv(270)` 转发到对应的
 * Hook 处理函数，并在内联 `close(57)` 时按位图快筛清理 memfd 别名；其余系统调用或未激活时
 * 直接透传执行原始 `svc #0`。
 */
extern "C" __attribute__((visibility("hidden"))) long WxDispatchInlineSyscall(
    long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire)) {
        switch (nr) {
            case 56: { // __NR_openat
                const int ret = HookedOpenat(
                    static_cast<int>(a0),
                    reinterpret_cast<const char *>(a1),
                    static_cast<int>(a2),
                    static_cast<mode_t>(a3));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -ENOENT;
                }
                return static_cast<long>(ret);
            }
            case 48: { // __NR_faccessat
                const int ret = HookedFaccessat(
                    static_cast<int>(a0),
                    reinterpret_cast<const char *>(a1),
                    static_cast<int>(a2),
                    static_cast<int>(a3));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -ENOENT;
                }
                return static_cast<long>(ret);
            }
            case 78: { // __NR_readlinkat
                const ssize_t ret = HookedReadlinkat(
                    static_cast<int>(a0),
                    reinterpret_cast<const char *>(a1),
                    reinterpret_cast<char *>(a2),
                    static_cast<size_t>(a3));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -ENOENT;
                }
                return static_cast<long>(ret);
            }
            case 79: { // __NR_newfstatat
                const int ret = HookedFstatat(
                    static_cast<int>(a0),
                    reinterpret_cast<const char *>(a1),
                    reinterpret_cast<struct stat *>(a2),
                    static_cast<int>(a3));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -ENOENT;
                }
                return static_cast<long>(ret);
            }
            case 80: { // __NR_fstat
                const int ret = HookedFstat(
                    static_cast<int>(a0),
                    reinterpret_cast<struct stat *>(a1));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -EBADF;
                }
                return static_cast<long>(ret);
            }
            case 43: { // __NR_statfs
                const int ret = HookedStatfs(
                    reinterpret_cast<const char *>(a0),
                    reinterpret_cast<struct statfs *>(a1));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -ENOENT;
                }
                return static_cast<long>(ret);
            }
            case 44: { // __NR_fstatfs
                const int ret = HookedFstatfs(
                    static_cast<int>(a0),
                    reinterpret_cast<struct statfs *>(a1));
                if (ret < 0) {
                    const int err = errno;
                    return err > 0 ? -static_cast<long>(err) : -EBADF;
                }
                return static_cast<long>(ret);
            }
            case 61: // __NR_getdents64
                return HandleGetdents64(
                    static_cast<int>(a0),
                    reinterpret_cast<void *>(a1),
                    static_cast<size_t>(static_cast<unsigned int>(a2)));
            case 57: { // __NR_close —— 内联 close 绕过 PLT Hook，需按快速位图清理 memfd 别名
                const int closeFd = static_cast<int>(a0);
                if (MightHaveMemfdAlias(closeFd)) RemoveMemfdAlias(closeFd);
                if (MightBeTrackedMemFd(closeFd)) UntrackMemFd(closeFd);
                break;
            }
            case 270: // __NR_process_vm_readv
                return HandleProcessVmReadv(a0, a1, a2, a3, a4, a5);
            default:
                break;
        }
    }
    return WxRawInlineSyscall6(nr, a0, a1, a2, a3, a4, a5);
}

/** @brief 已完成内联 `svc #0` 扫描与修补的可执行内存区间 `[start, end)`。 */
struct InlinePatchedRange {
    uintptr_t start;
    uintptr_t end;
};

/** @brief 复用的桩代码内存页描述符（RW/RX 切换，避免每条 `svc` 单独 mmap）。 */
struct InlineStubSlab {
    uintptr_t base = 0;
    size_t size = 0;
    size_t used = 0;
};

constexpr size_t kMaxInlinePatchedRanges = 64;
constexpr size_t kInlineStubSize = 128;
constexpr long long kBranchMaxDist = 0x07F00000LL;

pthread_mutex_t gInlineSvcMutex = PTHREAD_MUTEX_INITIALIZER;
InlinePatchedRange gInlinePatchedRanges[kMaxInlinePatchedRanges]{};
size_t gInlinePatchedRangeCount = 0;
InlineStubSlab gInlineStubSlab{};

/**
 * @brief 编码 `stp rt, rt2, [sp, #offset]`（64 位无符号正偏移）。
 */
constexpr uint32_t EncodeStpSp(uint32_t rt, uint32_t rt2, uint32_t offset) {
    return 0xA90003E0U | (((offset / 8U) & 0x7FU) << 15U) |
           ((rt2 & 0x1FU) << 10U) | (rt & 0x1FU);
}

/**
 * @brief 编码 `ldp rt, rt2, [sp, #offset]`（64 位无符号正偏移）。
 */
constexpr uint32_t EncodeLdpSp(uint32_t rt, uint32_t rt2, uint32_t offset) {
    return 0xA94003E0U | (((offset / 8U) & 0x7FU) << 15U) |
           ((rt2 & 0x1FU) << 10U) | (rt & 0x1FU);
}

/**
 * @brief 编码 `mov xd, xm`（64 位寄存器拷贝，`orr xd, xzr, xm`）。
 */
constexpr uint32_t EncodeMovReg64(uint32_t rd, uint32_t rm) {
    return 0xAA0003E0U | ((rm & 0x1FU) << 16U) | (rd & 0x1FU);
}

/**
 * @brief 检查给定映射区间是否已被记录为已修补（包含完全相等或被覆盖）。
 * @param start 映射起始地址。
 * @param end 映射结束地址。
 * @return 若已修补则返回 true，否则返回 false。
 */
bool IsRangeAlreadyPatched(uintptr_t start, uintptr_t end) {
    for (size_t i = 0; i < gInlinePatchedRangeCount; ++i) {
        const auto &r = gInlinePatchedRanges[i];
        if (start >= r.start && end <= r.end) return true;
    }
    return false;
}

/**
 * @brief 在目标 `site` 地址 ±128MB 范围内申请一页可写匿名内存用于存放跳板桩。
 * @param site 目标 `svc #0` 指令地址。
 * @param pageSize 系统页大小（字节）。
 * @return 满足 ±128MB 跳转距离要求的匿名页基址，失败返回 nullptr。
 */
void *AllocNearStubPage(uintptr_t site, size_t pageSize) {
    auto tryHint = [&](long long delta) -> void * {
        const long long rawHint = static_cast<long long>(site) + delta;
        if (rawHint < 0x10000LL) return nullptr;
        const uintptr_t alignedHint =
            static_cast<uintptr_t>(rawHint) & ~(static_cast<uintptr_t>(pageSize) - 1U);
        void *mem = mmap(
            reinterpret_cast<void *>(alignedHint),
            pageSize,
            PROT_READ | PROT_WRITE,
            MAP_PRIVATE | MAP_ANONYMOUS,
            -1,
            0);
        if (mem == MAP_FAILED) return nullptr;
        const long long dist = std::llabs(
            static_cast<long long>(reinterpret_cast<intptr_t>(mem)) -
            static_cast<long long>(static_cast<intptr_t>(site)));
        if (dist < kBranchMaxDist) return mem;
        munmap(mem, pageSize);
        return nullptr;
    };

    static constexpr long long kQuickDeltas[] = {
        0x10000LL, -0x10000LL, 0x40000LL, -0x40000LL,
        0x100000LL, -0x100000LL, 0x400000LL, -0x400000LL,
        0x1000000LL, -0x1000000LL, 0x2000000LL, -0x2000000LL,
        0x4000000LL, -0x4000000LL, 0x6000000LL, -0x6000000LL,
        0x7800000LL, -0x7800000LL
    };
    for (long long d : kQuickDeltas) {
        if (void *mem = tryHint(d)) return mem;
    }

    // 快速探测未命中时，按 2MB 步长在 ±124MB 区间内线性探测空闲虚拟地址。
    for (long long d = 0x200000LL; d <= 0x7C00000LL; d += 0x200000LL) {
        if (void *mem = tryHint(d)) return mem;
        if (void *mem = tryHint(-d)) return mem;
    }
    return nullptr;
}

/**
 * @brief 从共享 Slab 获取或新分配一个与 `site` 距离在 ±128MB 内的 128 字节桩槽位。
 * @param site 目标 `svc #0` 指令地址。
 * @param pageSize 系统页大小。
 * @return 可写桩槽位地址，失败返回 nullptr。
 */
uint8_t *AcquireInlineStubSlot(uintptr_t site, size_t pageSize) {
    if (gInlineStubSlab.base != 0 && gInlineStubSlab.used + kInlineStubSize <= gInlineStubSlab.size) {
        const uintptr_t candidate = gInlineStubSlab.base + gInlineStubSlab.used;
        const long long dist = std::llabs(
            static_cast<long long>(static_cast<intptr_t>(candidate)) -
            static_cast<long long>(static_cast<intptr_t>(site)));
        if (dist < kBranchMaxDist) {
            if (mprotect(reinterpret_cast<void *>(gInlineStubSlab.base),
                         gInlineStubSlab.size,
                         PROT_READ | PROT_WRITE) == 0) {
                gInlineStubSlab.used += kInlineStubSize;
                return reinterpret_cast<uint8_t *>(candidate);
            }
        }
    }

    void *newPage = AllocNearStubPage(site, pageSize);
    if (!newPage) return nullptr;
    gInlineStubSlab.base = reinterpret_cast<uintptr_t>(newPage);
    gInlineStubSlab.size = pageSize;
    gInlineStubSlab.used = kInlineStubSize;
    return static_cast<uint8_t *>(newPage);
}

/**
 * @brief 向 `stubMem` 写入 AArch64 `svc #0` 拦截跳板指令序列与分发函数地址字面量。
 * @param stubMem 128 字节可写桩内存起始地址（需 8 字节对齐）。
 * @param siteAddr 被替换的原 `svc #0` 指令地址。
 * @return 生成并校验跳转范围成功返回 true，否则返回 false。
 */
bool EmitAarch64SvcStub(uint8_t *stubMem, uintptr_t siteAddr) {
    const uintptr_t stubAddr = reinterpret_cast<uintptr_t>(stubMem);
    const int64_t backOffset =
        static_cast<int64_t>(siteAddr + 4U) - static_cast<int64_t>(stubAddr + 29U * 4U);
    if (backOffset < -0x08000000LL || backOffset > 0x07FFFFFCLL || (backOffset & 3LL) != 0) {
        return false;
    }

    uint32_t *code = reinterpret_cast<uint32_t *>(stubMem);
    size_t idx = 0;

    // 1. 分配 144 字节（16 字节对齐）栈帧并保存 x0..x15、x29、x30。
    code[idx++] = 0xD10243FFU; // sub sp, sp, #144
    code[idx++] = EncodeStpSp(0, 1, 0);
    code[idx++] = EncodeStpSp(2, 3, 16);
    code[idx++] = EncodeStpSp(4, 5, 32);
    code[idx++] = EncodeStpSp(6, 7, 48);
    code[idx++] = EncodeStpSp(8, 9, 64);
    code[idx++] = EncodeStpSp(10, 11, 80);
    code[idx++] = EncodeStpSp(12, 13, 96);
    code[idx++] = EncodeStpSp(14, 15, 112);
    code[idx++] = EncodeStpSp(29, 30, 128);

    // 2. 按降序将 (x8, x0..x5) 重排至 C ABI 参数寄存器 (x0..x6)，避免覆盖。
    code[idx++] = EncodeMovReg64(6, 5); // x6 = a5
    code[idx++] = EncodeMovReg64(5, 4); // x5 = a4
    code[idx++] = EncodeMovReg64(4, 3); // x4 = a3
    code[idx++] = EncodeMovReg64(3, 2); // x3 = a2
    code[idx++] = EncodeMovReg64(2, 1); // x2 = a1
    code[idx++] = EncodeMovReg64(1, 0); // x1 = a0
    code[idx++] = EncodeMovReg64(0, 8); // x0 = nr

    // 3. 从桩尾 8 字节字面量（offset=120，即 idx=30）加载 WxDispatchInlineSyscall 地址并调用。
    const uint32_t literalImm19 = static_cast<uint32_t>(30U - idx);
    code[idx++] = 0x58000010U | ((literalImm19 & 0x7FFFFU) << 5U); // ldr x16, <literal>
    code[idx++] = 0xD63F0200U;                                     // blr x16

    // 4. 保留 x0 返回值，恢复 x1..x15、x29、x30 并释放栈帧。
    code[idx++] = 0xF94007E1U; // ldr x1, [sp, #8]
    code[idx++] = EncodeLdpSp(2, 3, 16);
    code[idx++] = EncodeLdpSp(4, 5, 32);
    code[idx++] = EncodeLdpSp(6, 7, 48);
    code[idx++] = EncodeLdpSp(8, 9, 64);
    code[idx++] = EncodeLdpSp(10, 11, 80);
    code[idx++] = EncodeLdpSp(12, 13, 96);
    code[idx++] = EncodeLdpSp(14, 15, 112);
    code[idx++] = EncodeLdpSp(29, 30, 128);
    code[idx++] = 0x910243FFU; // add sp, sp, #144

    // 5. 直接跳回原 svc #0 的下一条指令。
    code[idx++] = 0x14000000U | (static_cast<uint32_t>(backOffset >> 2) & 0x03FFFFFFU);

    // 6. 在 offset=120 处写入 64 位目标函数地址（30 * 4 = 120，天然 8 字节对齐）。
    const uint64_t dispatchAddr = reinterpret_cast<uint64_t>(&WxDispatchInlineSyscall);
    std::memcpy(stubMem + idx * 4U, &dispatchAddr, sizeof(dispatchAddr));
    return true;
}

/**
 * @brief 将指定 `svc #0` 指令原位替换为跳转到跳板桩的 `b <stub>` 指令。
 * @param siteAddr `svc #0` 指令地址。
 * @param stubAddr 跳板桩起始地址。
 * @param pageSize 系统页大小。
 * @return 修补成功返回 true，失败返回 false。
 */
bool PatchSvcSiteWithBranch(uintptr_t siteAddr, uintptr_t stubAddr, size_t pageSize) {
    const int64_t fwdOffset = static_cast<int64_t>(stubAddr) - static_cast<int64_t>(siteAddr);
    if (fwdOffset < -0x08000000LL || fwdOffset > 0x07FFFFFCLL || (fwdOffset & 3LL) != 0) {
        return false;
    }

    // 先将桩页切回 RX 并刷指令缓存，确保目标页改写后任意线程跳入时即可安全执行。
    if (mprotect(reinterpret_cast<void *>(gInlineStubSlab.base),
                 gInlineStubSlab.size,
                 PROT_READ | PROT_EXEC) != 0) {
        return false;
    }
    __builtin___clear_cache(
        reinterpret_cast<char *>(stubAddr),
        reinterpret_cast<char *>(stubAddr + kInlineStubSize));

    const uintptr_t sitePage = siteAddr & ~(static_cast<uintptr_t>(pageSize) - 1U);
    if (mprotect(reinterpret_cast<void *>(sitePage),
                 pageSize,
                 PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        return false;
    }

    const uint32_t branchInsn =
        0x14000000U | (static_cast<uint32_t>(fwdOffset >> 2) & 0x03FFFFFFU);
    *reinterpret_cast<volatile uint32_t *>(siteAddr) = branchInsn;
    __builtin___clear_cache(
        reinterpret_cast<char *>(siteAddr),
        reinterpret_cast<char *>(siteAddr + 4U));

    (void)mprotect(reinterpret_cast<void *>(sitePage), pageSize, PROT_READ | PROT_EXEC);
    return true;
}
#endif

/**
 * @brief 扫描 `/proc/self/maps` 中包含目标加固库的可执行段并安装内联 `svc #0` 拦截。
 *
 * 对已处理过的 `[start, end)` 区间做去重保护，防止重复修补；单进程累计修补上限为 128 处。
 */
void PatchWechatNormsgInlineSvcs() {
#if defined(__aarch64__)
    PthreadMutexGuard lock(&gInlineSvcMutex);
    size_t siteCount = gInlinePatchedSiteCount.load(std::memory_order_relaxed);
    if (siteCount >= kMaxInlineSvcSites) return;

    FILE *fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return;

    const long rawPageSize = sysconf(_SC_PAGESIZE);
    const size_t pageSize = rawPageSize > 0 ? static_cast<size_t>(rawPageSize) : 4096U;
    const char *targetLib = GetDecodedNormsgSubstr();

#ifdef WXH_ENABLE_LOG
    size_t newlyPatched = 0;
    size_t skippedNearAlloc = 0;
#endif
    char line[512];
    while (std::fgets(line, sizeof(line), fp) != nullptr) {
        if (siteCount >= kMaxInlineSvcSites) break;

        unsigned long startUl = 0;
        unsigned long endUl = 0;
        char perms[8]{};
        char path[256]{};
        if (std::sscanf(line, "%lx-%lx %7s %*x %*x:%*x %*llu %255s",
                        &startUl, &endUl, perms, path) != 4) {
            continue;
        }
        if (perms[2] != 'x') continue;
        if (std::strstr(path, targetLib) == nullptr) continue;

        const uintptr_t start = static_cast<uintptr_t>(startUl);
        const uintptr_t end = static_cast<uintptr_t>(endUl);
        if (end <= start) continue;
        if (IsRangeAlreadyPatched(start, end)) continue;

        for (uintptr_t addr = (start + 3U) & ~uintptr_t(3U); addr + 4U <= end; addr += 4U) {
            if (siteCount >= kMaxInlineSvcSites) break;
            const uint32_t insn = *reinterpret_cast<const uint32_t *>(addr);
            if (insn != 0xD4000001U) continue; // svc #0

            uint8_t *stubMem = AcquireInlineStubSlot(addr, pageSize);
            if (!stubMem) {
#ifdef WXH_ENABLE_LOG
                ++skippedNearAlloc;
#endif
                continue;
            }
            if (!EmitAarch64SvcStub(stubMem, addr)) {
                (void)mprotect(reinterpret_cast<void *>(gInlineStubSlab.base),
                               gInlineStubSlab.size,
                               PROT_READ | PROT_EXEC);
#ifdef WXH_ENABLE_LOG
                ++skippedNearAlloc;
#endif
                continue;
            }
            if (PatchSvcSiteWithBranch(addr, reinterpret_cast<uintptr_t>(stubMem), pageSize)) {
                // 先写入站点记录，再以 release 序发布总数，保证无锁读端看到完整数据。
                gInlinePatchedSites[siteCount].addr = addr;
                gInlinePatchedSites[siteCount].origInsn = 0xD4000001U;
                ++siteCount;
                gInlinePatchedSiteCount.store(siteCount, std::memory_order_release);
#ifdef WXH_ENABLE_LOG
                ++newlyPatched;
#endif
            } else {
                (void)mprotect(reinterpret_cast<void *>(gInlineStubSlab.base),
                               gInlineStubSlab.size,
                               PROT_READ | PROT_EXEC);
            }
        }

        if (gInlinePatchedRangeCount < kMaxInlinePatchedRanges) {
            gInlinePatchedRanges[gInlinePatchedRangeCount++] = {start, end};
        }
    }
    std::fclose(fp);

#ifdef WXH_ENABLE_LOG
    static bool scanLogged = false;
    if (newlyPatched > 0 || !scanLogged) {
        scanLogged = true;
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "内联 SVC #0 扫描完成: 新增修补=%zu 累计=%zu 跳过=%zu",
            newlyPatched,
            siteCount,
            skippedNearAlloc);
    }
#endif
#endif
}

/** @brief 延迟加载库的符号绑定：符号名、本地拦截实现、原始函数备份槽。 */
struct LateHookBinding {
    const char *name;
    void *replacement;
    void **origSlot;
};

/**
 * @brief 按符号名查找延迟绑定项（补齐 `dlvsym`、`*64` 与 `__loader_*` 符号）。
 * @param name 符号名。
 * @return 命中返回绑定项，否则返回 nullptr。
 */
const LateHookBinding *LookupLateHookBinding(const char *name) {
    if (!name) return nullptr;
    static const LateHookBinding kBindings[] = {
        {"open", reinterpret_cast<void *>(HookedOpen), reinterpret_cast<void **>(&orig_open)},
        {"open64", reinterpret_cast<void *>(HookedOpen), reinterpret_cast<void **>(&orig_open)},
        {"__open_2", reinterpret_cast<void *>(HookedOpen2), reinterpret_cast<void **>(&orig_open_2)},
        {"openat", reinterpret_cast<void *>(HookedOpenat), reinterpret_cast<void **>(&orig_openat)},
        {"openat64", reinterpret_cast<void *>(HookedOpenat), reinterpret_cast<void **>(&orig_openat)},
        {"__openat", reinterpret_cast<void *>(HookedOpenat), reinterpret_cast<void **>(&orig_openat)},
        {"__openat_2", reinterpret_cast<void *>(HookedOpenat2), reinterpret_cast<void **>(&orig_openat_2)},
        {"fopen", reinterpret_cast<void *>(HookedFopen), reinterpret_cast<void **>(&orig_fopen)},
        {"fopen64", reinterpret_cast<void *>(HookedFopen), reinterpret_cast<void **>(&orig_fopen)},
        {"popen", reinterpret_cast<void *>(HookedPopen), reinterpret_cast<void **>(&orig_popen)},
        {"access", reinterpret_cast<void *>(HookedAccess), reinterpret_cast<void **>(&orig_access)},
        {"faccessat", reinterpret_cast<void *>(HookedFaccessat), reinterpret_cast<void **>(&orig_faccessat)},
        {"stat", reinterpret_cast<void *>(HookedStat), reinterpret_cast<void **>(&orig_stat)},
        {"stat64", reinterpret_cast<void *>(HookedStat), reinterpret_cast<void **>(&orig_stat)},
        {"lstat", reinterpret_cast<void *>(HookedLstat), reinterpret_cast<void **>(&orig_lstat)},
        {"lstat64", reinterpret_cast<void *>(HookedLstat), reinterpret_cast<void **>(&orig_lstat)},
        {"fstat", reinterpret_cast<void *>(HookedFstat), reinterpret_cast<void **>(&orig_fstat)},
        {"fstat64", reinterpret_cast<void *>(HookedFstat), reinterpret_cast<void **>(&orig_fstat)},
        {"fstatat", reinterpret_cast<void *>(HookedFstatat), reinterpret_cast<void **>(&orig_fstatat)},
        {"fstatat64", reinterpret_cast<void *>(HookedFstatat), reinterpret_cast<void **>(&orig_fstatat)},
        {"readlink", reinterpret_cast<void *>(HookedReadlink), reinterpret_cast<void **>(&orig_readlink)},
        {"readlinkat", reinterpret_cast<void *>(HookedReadlinkat), reinterpret_cast<void **>(&orig_readlinkat)},
        {"opendir", reinterpret_cast<void *>(HookedOpendir), reinterpret_cast<void **>(&orig_opendir)},
        {"readdir", reinterpret_cast<void *>(HookedReaddir), reinterpret_cast<void **>(&orig_readdir)},
        {"readdir64", reinterpret_cast<void *>(HookedReaddir64), reinterpret_cast<void **>(&orig_readdir64)},
        {"statfs", reinterpret_cast<void *>(HookedStatfs), reinterpret_cast<void **>(&orig_statfs)},
        {"fstatfs", reinterpret_cast<void *>(HookedFstatfs), reinterpret_cast<void **>(&orig_fstatfs)},
        {"getdents64", reinterpret_cast<void *>(HookedGetdents64), reinterpret_cast<void **>(&orig_getdents64)},
        {"dup", reinterpret_cast<void *>(HookedDup), reinterpret_cast<void **>(&orig_dup)},
        {"dup2", reinterpret_cast<void *>(HookedDup2), reinterpret_cast<void **>(&orig_dup2)},
        {"dup3", reinterpret_cast<void *>(HookedDup3), reinterpret_cast<void **>(&orig_dup3)},
        {"read", reinterpret_cast<void *>(HookedRead), reinterpret_cast<void **>(&orig_read)},
        {"pread64", reinterpret_cast<void *>(HookedPread64), reinterpret_cast<void **>(&orig_pread64)},
        {"pread", reinterpret_cast<void *>(HookedPread64), reinterpret_cast<void **>(&orig_pread64)},
        {"close", reinterpret_cast<void *>(HookedClose), reinterpret_cast<void **>(&orig_close)},
        {"dlopen", reinterpret_cast<void *>(HookedDlopen), reinterpret_cast<void **>(&orig_dlopen)},
        {"android_dlopen_ext", reinterpret_cast<void *>(HookedAndroidDlopenExt),
         reinterpret_cast<void **>(&orig_android_dlopen_ext)},
        {"__loader_dlopen", reinterpret_cast<void *>(HookedLoaderDlopen),
         reinterpret_cast<void **>(&orig_loader_dlopen)},
        {"__loader_android_dlopen_ext", reinterpret_cast<void *>(HookedLoaderAndroidDlopenExt),
         reinterpret_cast<void **>(&orig_loader_android_dlopen_ext)},
        {"dlsym", reinterpret_cast<void *>(HookedDlsym), reinterpret_cast<void **>(&orig_dlsym)},
        {"dlvsym", reinterpret_cast<void *>(HookedDlvsym), reinterpret_cast<void **>(&orig_dlvsym)},
        {"dl_iterate_phdr", reinterpret_cast<void *>(HookedDlIteratePhdr),
         reinterpret_cast<void **>(&orig_dl_iterate_phdr)},
        {"__system_property_get", reinterpret_cast<void *>(HookedSystemPropertyGet),
         reinterpret_cast<void **>(&orig_system_property_get)},
        {"__system_property_find", reinterpret_cast<void *>(HookedSystemPropertyFind),
         reinterpret_cast<void **>(&orig_system_property_find)},
        {"__system_property_read", reinterpret_cast<void *>(HookedPropRead),
         reinterpret_cast<void **>(&orig_prop_read)},
        {"__system_property_read_callback", reinterpret_cast<void *>(HookedPropReadCallback),
         reinterpret_cast<void **>(&orig_prop_read_callback)},
    };
    for (const auto &binding : kBindings) {
        if (std::strcmp(name, binding.name) == 0) return &binding;
    }
    return nullptr;
}

/**
 * @brief 查询地址所在映射的原始保护属性（直接读 `/proc/self/maps`，避免走被改写的 PLT）。
 * @param addr 目标地址。
 * @return `PROT_*` 位组合，未找到时返回 `PROT_READ`。
 */
int QueryMappingProtection(uintptr_t addr) {
    const int fd = static_cast<int>(syscall(__NR_openat, AT_FDCWD, "/proc/self/maps", O_RDONLY | O_CLOEXEC, 0));
    if (fd < 0) return PROT_READ;
    FILE *fp = fdopen(fd, "r");
    if (fp == nullptr) {
        (void)syscall(__NR_close, fd);
        return PROT_READ;
    }
    int prot = PROT_READ;
    char line[512];
    while (std::fgets(line, sizeof(line), fp) != nullptr) {
        unsigned long start = 0;
        unsigned long end = 0;
        char perms[8]{};
        if (std::sscanf(line, "%lx-%lx %7s", &start, &end, perms) != 3) continue;
        if (addr < static_cast<uintptr_t>(start) || addr >= static_cast<uintptr_t>(end)) continue;
        prot = 0;
        if (perms[0] == 'r') prot |= PROT_READ;
        if (perms[1] == 'w') prot |= PROT_WRITE;
        if (perms[2] == 'x') prot |= PROT_EXEC;
        break;
    }
    std::fclose(fp);
    return prot != 0 ? prot : PROT_READ;
}

pthread_mutex_t gGotWriteMutex = PTHREAD_MUTEX_INITIALIZER;

/**
 * @brief 互斥串行写入 GOT / JNI 表槽位，并按原映射属性恢复保护位。
 * @param slot 目标槽位。
 * @param value 写入值。
 * @param outOld 可选，输出写入前的旧值。
 * @return 写入成功返回 true。
 */
bool WriteGotSlot(void **slot, void *value, void **outOld) {
    if (slot == nullptr) return false;
    PthreadMutexGuard lock(&gGotWriteMutex);

    const long rawPage = sysconf(_SC_PAGESIZE);
    const size_t page = rawPage > 0 ? static_cast<size_t>(rawPage) : 4096U;
    const uintptr_t addr = reinterpret_cast<uintptr_t>(slot);
    uintptr_t start = 0;
    uintptr_t end = 0;
    if (!AlignPageRange(addr, addr + sizeof(void *), page, &start, &end)) return false;

    const int prot = QueryMappingProtection(addr);
    const bool alreadyWritable = (prot & PROT_WRITE) != 0;
    if (!alreadyWritable &&
        mprotect(reinterpret_cast<void *>(start), end - start, PROT_READ | PROT_WRITE) != 0) {
        return false;
    }
    if (outOld != nullptr) *outOld = *slot;
    __atomic_store_n(slot, value, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char *>(slot),
                            reinterpret_cast<char *>(slot) + sizeof(void *));
    if (!alreadyWritable) {
        (void)mprotect(reinterpret_cast<void *>(start), end - start, prot);
    }
    return true;
}

/**
 * @brief 不经任何 PLT 槽位的原始系统调用。
 *
 * `FixupOwnPltSlots` 必须在模块初始化最开始运行，此时绝大多数 libc 包装函数
 * （`fopen`/`sysconf`/`mprotect`）的 PLT 槽位还没有被解析，直接调用会跳飞。
 * 这里用内联 `svc #0` 绕开 PLT。
 */
[[gnu::always_inline]] static inline long RawSyscall4(long nr, long a0, long a1, long a2, long a3) {
#if defined(__aarch64__)
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a0;
    register long x1 __asm__("x1") = a1;
    register long x2 __asm__("x2") = a2;
    register long x3 __asm__("x3") = a3;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
    return x0;
#else
    (void)nr; (void)a0; (void)a1; (void)a2; (void)a3;
    return -1;
#endif
}

/**
 * @brief 不经 PLT 槽位从 `/proc/self/auxv` 读取真实系统页大小（兼容 4KB 与 16KB 页机型）。
 * @return 系统页大小（字节），读取失败回退 `4096U`。
 */
static size_t QueryPageSizeRaw() {
#if defined(__aarch64__)
    const long fd = RawSyscall4(__NR_openat, AT_FDCWD,
                                reinterpret_cast<long>("/proc/self/auxv"),
                                O_RDONLY | O_CLOEXEC, 0);
    if (fd >= 0) {
        Elf64_auxv_t auxv[32];
        for (;;) {
            const long n = RawSyscall4(__NR_read, fd, reinterpret_cast<long>(auxv), sizeof(auxv), 0);
            if (n <= 0) break;
            const size_t count = static_cast<size_t>(n) / sizeof(Elf64_auxv_t);
            for (size_t i = 0; i < count; ++i) {
                if (auxv[i].a_type == AT_PAGESZ && auxv[i].a_un.a_val >= 4096U) {
                    (void)RawSyscall4(__NR_close, fd, 0, 0, 0);
                    return static_cast<size_t>(auxv[i].a_un.a_val);
                }
                if (auxv[i].a_type == AT_NULL) {
                    (void)RawSyscall4(__NR_close, fd, 0, 0, 0);
                    return 4096U;
                }
            }
        }
        (void)RawSyscall4(__NR_close, fd, 0, 0, 0);
    }
#endif
    return 4096U;
}

/** @brief 解析十六进制串，指针随解析位置前进。 */
static bool ParseHexToken(const char **cursor, uintptr_t *out) {
    const char *p = *cursor;
    uintptr_t value = 0;
    bool any = false;
    for (;; ++p) {
        const char c = *p;
        int digit = -1;
        if (c >= '0' && c <= '9') digit = c - '0';
        else if (c >= 'a' && c <= 'f') digit = c - 'a' + 10;
        else if (c >= 'A' && c <= 'F') digit = c - 'A' + 10;
        else break;
        value = (value << 4) | static_cast<uintptr_t>(digit);
        any = true;
    }
    if (!any) return false;
    *cursor = p;
    *out = value;
    return true;
}

/**
 * @brief 不经 PLT 查询地址在 `/proc/self/maps` 中的原始内存保护位，供 16KB 页安全恢复权限。
 * @param addr 目标地址。
 * @return `PROT_*` 位组合，未找到时返回 `PROT_READ`。
 */
static int QueryMappingProtectionRaw(uintptr_t addr) {
#if defined(__aarch64__)
    const long fd = RawSyscall4(__NR_openat, AT_FDCWD,
                                reinterpret_cast<long>("/proc/self/maps"),
                                O_RDONLY | O_CLOEXEC, 0);
    if (fd < 0) return PROT_READ;

    char chunk[2048];
    char line[512];
    size_t lineLen = 0;
    int prot = PROT_READ;
    bool done = false;

    while (!done) {
        const long n = RawSyscall4(__NR_read, fd, reinterpret_cast<long>(chunk), sizeof(chunk), 0);
        if (n <= 0) break;
        for (long i = 0; i < n && !done; ++i) {
            const char c = chunk[i];
            if (c != '\n') {
                if (lineLen + 1 < sizeof(line)) line[lineLen++] = c;
                continue;
            }
            line[lineLen] = '\0';
            lineLen = 0;

            const char *p = line;
            uintptr_t start = 0;
            uintptr_t end = 0;
            if (!ParseHexToken(&p, &start) || *p != '-') continue;
            ++p;
            if (!ParseHexToken(&p, &end) || addr < start || addr >= end) continue;
            while (*p == ' ') ++p;
            int parsedProt = 0;
            if (p[0] == 'r') parsedProt |= PROT_READ;
            if (p[1] == 'w') parsedProt |= PROT_WRITE;
            if (p[2] == 'x') parsedProt |= PROT_EXEC;
            prot = parsedProt != 0 ? parsedProt : PROT_READ;
            done = true;
        }
    }
    (void)RawSyscall4(__NR_close, fd, 0, 0, 0);
    return prot;
#else
    (void)addr;
    return PROT_READ;
#endif
}

/**
 * @brief 从 `/proc/self/maps` 定位包含指定地址的映射，反推其所属 ELF 的加载基址。
 *
 * 全程只用 `svc`，不触碰任何 PLT 槽位，并使用动态 `pageSize` 校验基址对齐。
 *
 * @param selfAddr 本模块内的一个已知地址。
 * @param pageSize 动态系统页大小。
 * @return ELF 加载基址，失败返回 0。
 */
static uintptr_t FindSelfLoadBaseRaw(uintptr_t selfAddr, size_t pageSize) {
#if defined(__aarch64__)
    const long fd = RawSyscall4(__NR_openat, AT_FDCWD, reinterpret_cast<long>("/proc/self/maps"),
                                O_RDONLY | O_CLOEXEC, 0);
    if (fd < 0) return 0;

    const uintptr_t pageMask = pageSize >= 4096U ? static_cast<uintptr_t>(pageSize - 1U) : 0xFFFU;
    char chunk[2048];
    char line[512];
    size_t lineLen = 0;
    uintptr_t base = 0;
    bool done = false;

    while (!done) {
        const long n = RawSyscall4(__NR_read, fd, reinterpret_cast<long>(chunk), sizeof(chunk), 0);
        if (n <= 0) break;
        for (long i = 0; i < n && !done; ++i) {
            const char c = chunk[i];
            if (c != '\n') {
                if (lineLen + 1 < sizeof(line)) line[lineLen++] = c;
                continue;
            }
            line[lineLen] = '\0';
            lineLen = 0;

            const char *p = line;
            uintptr_t start = 0;
            uintptr_t end = 0;
            uintptr_t fileOff = 0;
            if (!ParseHexToken(&p, &start) || *p != '-') continue;
            ++p;
            if (!ParseHexToken(&p, &end) || end <= start) continue;
            if (selfAddr < start || selfAddr >= end) continue;
            // 跳过 `perms` 一列，下一列就是映射的文件内偏移（offset）。
            while (*p == ' ') ++p;
            while (*p != '\0' && *p != ' ') ++p;
            while (*p == ' ') ++p;
            if (!ParseHexToken(&p, &fileOff)) continue;
            // 加载基址必然按系统页对齐；不对齐说明解析异常，宁可放弃也不乱写 GOT。
            if (fileOff >= start || ((start - fileOff) & pageMask) != 0) continue;
            base = start - fileOff;
            done = true;
        }
    }
    (void)RawSyscall4(__NR_close, fd, 0, 0, 0);
    return base;
#else
    (void)selfAddr;
    (void)pageSize;
    return 0;
#endif
}

/**
 * @brief 修正本模块自身 `.got.plt` 中未应用重定位的槽位（支持 4KB 与 16KB 页机型）。
 * @return 实际修正的槽位数量。
 */
[[gnu::noinline]] size_t FixupOwnPltSlots() {
    const size_t pageSize = QueryPageSizeRaw();
    const uintptr_t selfAddr = reinterpret_cast<uintptr_t>(&FixupOwnPltSlots);
    const uintptr_t base = FindSelfLoadBaseRaw(selfAddr, pageSize);
    if (base == 0) return 0;

    const auto *ehdr = reinterpret_cast<const ElfW(Ehdr) *>(base);
    if (ehdr->e_ident[EI_MAG0] != ELFMAG0 || ehdr->e_ident[EI_CLASS] != ELFCLASS64) return 0;
    if (ehdr->e_phoff == 0 || ehdr->e_phnum == 0 || ehdr->e_phnum > 64) return 0;

    const auto *phdrs = reinterpret_cast<const ElfW(Phdr) *>(base + ehdr->e_phoff);
    const ElfW(Dyn) *dyn = nullptr;
    for (uint16_t i = 0; i < ehdr->e_phnum; ++i) {
        if (phdrs[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const ElfW(Dyn) *>(base + phdrs[i].p_vaddr);
            break;
        }
    }
    if (dyn == nullptr) return 0;

    const ElfW(Rela) *jmprel = nullptr;
    size_t pltrelsz = 0;
    size_t relaent = sizeof(ElfW(Rela));
    for (const ElfW(Dyn) *d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_JMPREL:
                jmprel = reinterpret_cast<const ElfW(Rela) *>(base + d->d_un.d_ptr);
                break;
            case DT_PLTRELSZ:
                pltrelsz = static_cast<size_t>(d->d_un.d_val);
                break;
            case DT_RELAENT:
                relaent = static_cast<size_t>(d->d_un.d_val);
                break;
            default:
                break;
        }
    }
    if (jmprel == nullptr || pltrelsz == 0) return 0;

    const size_t stride = relaent != 0 ? relaent : sizeof(ElfW(Rela));
    const size_t count = pltrelsz / stride;

    uintptr_t lo = UINTPTR_MAX;
    uintptr_t hi = 0;
    size_t pending = 0;
    for (size_t k = 0; k < count; ++k) {
        const auto *rela = reinterpret_cast<const ElfW(Rela) *>(
            reinterpret_cast<const char *>(jmprel) + k * stride);
        if (ELF64_R_TYPE(rela->r_info) != R_AARCH64_JUMP_SLOT) continue;
        auto **slot = reinterpret_cast<void **>(base + rela->r_offset);
        const uintptr_t current = reinterpret_cast<uintptr_t>(*slot);
        if (current >= base) continue;
        if (current < 0x1000 || current > 0x400000) continue;
        const uintptr_t slotAddr = reinterpret_cast<uintptr_t>(slot);
        if (slotAddr < lo) lo = slotAddr;
        if (slotAddr + sizeof(void *) > hi) hi = slotAddr + sizeof(void *);
        ++pending;
    }
    if (pending == 0) return 0;

    uintptr_t pageStart = 0;
    uintptr_t pageEnd = 0;
    if (!AlignPageRange(lo, hi, pageSize, &pageStart, &pageEnd)) return 0;

    // 16KB 页或跨页 .got.plt 可能横跨 GNU_RELRO 与 .data 边界，逐页记录并恢复原映射保护位。
    constexpr size_t kMaxPltPages = 16;
    const size_t numPages = (pageEnd - pageStart) / pageSize;
    int pageProts[kMaxPltPages]{};
    int singleProt = PROT_READ;
    if (numPages > 1 && numPages <= kMaxPltPages) {
        for (size_t p = 0; p < numPages; ++p) {
            pageProts[p] = QueryMappingProtectionRaw(pageStart + p * pageSize);
        }
    } else {
        singleProt = QueryMappingProtectionRaw(lo);
    }

    const long protResult = RawSyscall4(__NR_mprotect, static_cast<long>(pageStart),
                                        static_cast<long>(pageEnd - pageStart),
                                        PROT_READ | PROT_WRITE, 0);
    if (protResult != 0) return 0;

    size_t fixed = 0;
    for (size_t k = 0; k < count; ++k) {
        const auto *rela = reinterpret_cast<const ElfW(Rela) *>(
            reinterpret_cast<const char *>(jmprel) + k * stride);
        if (ELF64_R_TYPE(rela->r_info) != R_AARCH64_JUMP_SLOT) continue;
        auto **slot = reinterpret_cast<void **>(base + rela->r_offset);
        const uintptr_t current = reinterpret_cast<uintptr_t>(*slot);
        if (current >= base || current < 0x1000 || current > 0x400000) continue;
        *slot = reinterpret_cast<void *>(base + current);
        ++fixed;
    }
    __builtin___clear_cache(reinterpret_cast<char *>(pageStart), reinterpret_cast<char *>(pageEnd));
    if (numPages > 1 && numPages <= kMaxPltPages) {
        for (size_t p = 0; p < numPages; ++p) {
            (void)RawSyscall4(__NR_mprotect, static_cast<long>(pageStart + p * pageSize),
                              static_cast<long>(pageSize), pageProts[p], 0);
        }
    } else {
        (void)RawSyscall4(__NR_mprotect, static_cast<long>(pageStart),
                          static_cast<long>(pageEnd - pageStart), singleProt, 0);
    }

#ifdef WXH_ENABLE_LOG
    char logTag[sizeof(kObfLogTag.data) + 1]{};
    kObfLogTag.Decode(logTag);
    __android_log_print(ANDROID_LOG_INFO, logTag,
                        "修正未重定位 PLT 槽位: %zu 项 (base=%p, 共 %zu 项)", fixed,
                        reinterpret_cast<void *>(base), count);
#endif
    return fixed;
}

/** @brief 解析十进制无符号整数，指针随解析位置前进。 */
static bool ParseDecToken(const char **cursor, uint64_t *out) {
    const char *p = *cursor;
    uint64_t value = 0;
    bool any = false;
    for (;; ++p) {
        const char c = *p;
        if (c < '0' || c > '9') break;
        value = value * 10ULL + static_cast<uint64_t>(c - '0');
        any = true;
    }
    if (!any) return false;
    *cursor = p;
    *out = value;
    return true;
}

/**
 * @brief 向进程 `[anon:cfi shadow]` 登记本模块全部可执行段为 `kCfiUncheckedShadow (1)`。
 *
 * Zygisk Next 等自定义加载器映射的模块 `.so` 未经 Bionic `linker64` 的 `CfiShadowWriter` 注册，
 * 对应影子页保持 `PROT_NONE`（`---`）；当系统/OEM 启用 Cross-DSO CFI（`-fsanitize=cfi`）的库
 * （如 vivo `libVivoJsonResourceManager_jni.so`）通过 `JNIEnv` 槽位或 `dlsym` 间接调用本模块函数时，
 * `__cfi_slowpath` 读影子页会触发 `SIGSEGV (SEGV_ACCERR)`。
 * 本函数全程走原始 `svc` 读取 `/proc/self/maps`（零堆分配、不走 PLT），写入 `1` 后恢复 `PROT_READ`；
 * 若进程未映射 `[anon:cfi shadow]` 或 `mprotect` 被拒，仅更新状态位而不降级防检测能力。
 */
void EnsureSelfCfiShadowUnchecked() {
#if defined(__aarch64__)
    static pthread_mutex_t cfiMutex = PTHREAD_MUTEX_INITIALIZER;
    PthreadMutexGuard lock(&cfiMutex);
    if (gCfiShadowMapped.load(std::memory_order_acquire) &&
        gCfiShadowOk.load(std::memory_order_acquire)) {
        return;
    }

    const size_t pageSize = QueryPageSizeRaw();
    const uintptr_t selfAddr = reinterpret_cast<uintptr_t>(&EnsureSelfCfiShadowUnchecked);

    static bool identityInit = false;
    static uintptr_t sSelfElfBase = 0;
    static uintptr_t sSelfElfEnd = 0;
    static uint64_t sSelfDevMaj = 0;
    static uint64_t sSelfDevMin = 0;
    static uint64_t sSelfIno = 0;
    static bool sHasSelfIno = false;

    if (!identityInit) {
        identityInit = true;
        sSelfElfBase = FindSelfLoadBaseRaw(selfAddr, pageSize);
        if (sSelfElfBase != 0 &&
            *reinterpret_cast<const volatile uint32_t *>(sSelfElfBase) == 0x464C457FU) {
            const auto *ehdr = reinterpret_cast<const ElfW(Ehdr) *>(sSelfElfBase);
            if (ehdr->e_phoff >= sizeof(ElfW(Ehdr)) && ehdr->e_phnum > 0 && ehdr->e_phnum <= 64) {
                const auto *phdrs = reinterpret_cast<const ElfW(Phdr) *>(sSelfElfBase + ehdr->e_phoff);
                uintptr_t maxEnd = sSelfElfBase;
                for (uint16_t i = 0; i < ehdr->e_phnum; ++i) {
                    if (phdrs[i].p_type != PT_LOAD) continue;
                    const uintptr_t segEnd = sSelfElfBase +
                        static_cast<uintptr_t>(phdrs[i].p_vaddr + phdrs[i].p_memsz);
                    if (segEnd > maxEnd) maxEnd = segEnd;
                }
                sSelfElfEnd = maxEnd;
            }
        }
    }

    struct ShadowSubVma {
        uintptr_t start;
        uintptr_t end;
        bool readable;
    };
    constexpr size_t kMaxSelfExecRanges = 16;
    constexpr size_t kMaxShadowSubVmas = 64;
    ExecRange selfExecs[kMaxSelfExecRanges]{};
    size_t selfExecCount = 0;
    ShadowSubVma shadowVmas[kMaxShadowSubVmas]{};
    size_t shadowVmaCount = 0;
    uintptr_t shadowBase = 0;
    uintptr_t shadowContigEnd = 0;

    // 首次先查出本模块所属设备的 (dev, ino)，保证分拆为多段 r-xp 时全部捕获。
    if (!sHasSelfIno) {
        const long fdId = RawSyscall4(__NR_openat, AT_FDCWD,
                                      reinterpret_cast<long>("/proc/self/maps"),
                                      O_RDONLY | O_CLOEXEC, 0);
        if (fdId >= 0) {
            char chunk[2048];
            char line[512];
            size_t lineLen = 0;
            bool found = false;
            while (!found) {
                const long n = RawSyscall4(__NR_read, fdId, reinterpret_cast<long>(chunk), sizeof(chunk), 0);
                if (n <= 0) break;
                for (long i = 0; i < n && !found; ++i) {
                    const char c = chunk[i];
                    if (c != '\n') {
                        if (lineLen + 1 < sizeof(line)) line[lineLen++] = c;
                        continue;
                    }
                    line[lineLen] = '\0';
                    lineLen = 0;
                    const char *p = line;
                    uintptr_t start = 0, end = 0, off = 0, maj = 0, min = 0;
                    uint64_t ino = 0;
                    if (!ParseHexToken(&p, &start) || *p != '-') continue;
                    ++p;
                    if (!ParseHexToken(&p, &end) || selfAddr < start || selfAddr >= end) continue;
                    while (*p == ' ') ++p;
                    while (*p != '\0' && *p != ' ') ++p;
                    while (*p == ' ') ++p;
                    if (!ParseHexToken(&p, &off)) continue;
                    while (*p == ' ') ++p;
                    if (!ParseHexToken(&p, &maj) || *p != ':') continue;
                    ++p;
                    if (!ParseHexToken(&p, &min)) continue;
                    while (*p == ' ') ++p;
                    if (!ParseDecToken(&p, &ino)) continue;
                    sSelfDevMaj = maj;
                    sSelfDevMin = min;
                    sSelfIno = ino;
                    sHasSelfIno = true;
                    found = true;
                }
            }
            (void)RawSyscall4(__NR_close, fdId, 0, 0, 0);
        }
    }

    const long fd = RawSyscall4(__NR_openat, AT_FDCWD,
                                reinterpret_cast<long>("/proc/self/maps"),
                                O_RDONLY | O_CLOEXEC, 0);
    if (fd < 0) return;

    char chunk[2048];
    char line[512];
    size_t lineLen = 0;
    for (;;) {
        const long n = RawSyscall4(__NR_read, fd, reinterpret_cast<long>(chunk), sizeof(chunk), 0);
        if (n <= 0) break;
        for (long i = 0; i < n; ++i) {
            const char c = chunk[i];
            if (c != '\n') {
                if (lineLen + 1 < sizeof(line)) line[lineLen++] = c;
                continue;
            }
            line[lineLen] = '\0';
            lineLen = 0;

            const char *p = line;
            uintptr_t start = 0, end = 0, off = 0, maj = 0, min = 0;
            uint64_t ino = 0;
            if (!ParseHexToken(&p, &start) || *p != '-') continue;
            ++p;
            if (!ParseHexToken(&p, &end) || end <= start) continue;
            while (*p == ' ') ++p;
            const char *perms = p;
            if (perms[0] == '\0' || perms[1] == '\0' || perms[2] == '\0') continue;
            while (*p != '\0' && *p != ' ') ++p;
            while (*p == ' ') ++p;
            if (!ParseHexToken(&p, &off)) continue;
            while (*p == ' ') ++p;
            if (!ParseHexToken(&p, &maj) || *p != ':') continue;
            ++p;
            if (!ParseHexToken(&p, &min)) continue;
            while (*p == ' ') ++p;
            if (!ParseDecToken(&p, &ino)) continue;
            while (*p == ' ' || *p == '\t') ++p;

            if (wxh_core::IsCfiShadowMapsTag(p)) {
                if (shadowBase == 0) {
                    shadowBase = start;
                    shadowContigEnd = end;
                } else if (start == shadowContigEnd) {
                    shadowContigEnd = end;
                }
                if (shadowVmaCount < kMaxShadowSubVmas) {
                    shadowVmas[shadowVmaCount++] = {start, end, perms[0] == 'r'};
                }
                continue;
            }

            if (perms[2] == 'x' && selfExecCount < kMaxSelfExecRanges) {
                const bool matchIno = (sHasSelfIno && sSelfIno != 0 &&
                                       maj == sSelfDevMaj && min == sSelfDevMin && ino == sSelfIno);
                const bool matchElfSpan = (sSelfElfBase != 0 && sSelfElfEnd > sSelfElfBase &&
                                           start >= sSelfElfBase && end <= sSelfElfEnd);
                const bool matchAddr = (selfAddr >= start && selfAddr < end);
                if (matchIno || matchElfSpan || matchAddr) {
                    selfExecs[selfExecCount++] = {start, end};
                }
            }
        }
    }
    (void)RawSyscall4(__NR_close, fd, 0, 0, 0);

    if (shadowBase == 0 || shadowContigEnd <= shadowBase) {
        // 进程尚未创建 [anon:cfi shadow]，保持默认就绪且允许后续 dlopen 补登。
        return;
    }
    gCfiShadowMapped.store(true, std::memory_order_release);

    if (selfExecCount == 0) {
        gCfiShadowOk.store(false, std::memory_order_release);
        return;
    }

    bool allOk = true;
    for (size_t i = 0; i < selfExecCount; ++i) {
        uintptr_t writeStart = 0;
        uintptr_t writeEnd = 0;
        if (!wxh_core::ComputeCfiShadowWriteSpan(
                shadowBase, shadowContigEnd,
                selfExecs[i].start, selfExecs[i].end,
                &writeStart, &writeEnd)) {
            allOk = false;
            continue;
        }
        uintptr_t pageStart = 0;
        uintptr_t pageEnd = 0;
        if (!AlignPageRange(writeStart, writeEnd, pageSize, &pageStart, &pageEnd)) {
            allOk = false;
            continue;
        }

        // 若目标页已全部可读，先无 mprotect 检查是否全为 kCfiUncheckedShadow (1)（避免不必要权限切换）。
        bool allReadable = true;
        for (uintptr_t pg = pageStart; pg < pageEnd; pg += pageSize) {
            bool pageReadable = false;
            for (size_t vi = 0; vi < shadowVmaCount; ++vi) {
                if (pg >= shadowVmas[vi].start && pg + pageSize <= shadowVmas[vi].end) {
                    pageReadable = shadowVmas[vi].readable;
                    break;
                }
            }
            if (!pageReadable) {
                allReadable = false;
                break;
            }
        }
        if (allReadable) {
            bool alreadySet = true;
            for (uintptr_t p = writeStart; p < writeEnd; p += wxh_core::kCfiShadowEntrySize) {
                if (*reinterpret_cast<const volatile uint16_t *>(p) != wxh_core::kCfiUncheckedShadow) {
                    alreadySet = false;
                    break;
                }
            }
            if (alreadySet) continue;
        }

        const long protRes = RawSyscall4(__NR_mprotect, static_cast<long>(pageStart),
                                         static_cast<long>(pageEnd - pageStart),
                                         PROT_READ | PROT_WRITE, 0);
        if (protRes != 0) {
            allOk = false;
            continue;
        }
        for (uintptr_t p = writeStart; p < writeEnd; p += wxh_core::kCfiShadowEntrySize) {
            __atomic_store_n(reinterpret_cast<uint16_t *>(p),
                             wxh_core::kCfiUncheckedShadow,
                             __ATOMIC_RELEASE);
        }
        (void)RawSyscall4(__NR_mprotect, static_cast<long>(pageStart),
                          static_cast<long>(pageEnd - pageStart),
                          PROT_READ, 0);
    }

    gCfiShadowOk.store(allOk, std::memory_order_release);
#ifdef WXH_ENABLE_LOG
    char logTag[sizeof(kObfLogTag.data) + 1]{};
    kObfLogTag.Decode(logTag);
    __android_log_print(ANDROID_LOG_INFO, logTag,
                        "CFI shadow 自登记完成: ok=%d execSegs=%zu shadow=%p..%p",
                        allOk ? 1 : 0, selfExecCount,
                        reinterpret_cast<void *>(shadowBase),
                        reinterpret_cast<void *>(shadowContigEnd));
#endif
#endif
}

/**
 * @brief 从 `/proc/self/maps` 刷新 `libwechatnormsg.so` 全部可执行 VMA 区间（直接走系统调用）。
 */
void RefreshNormsgAddrRangeFromMaps() {
    const int fd = static_cast<int>(
        syscall(__NR_openat, AT_FDCWD, "/proc/self/maps", O_RDONLY | O_CLOEXEC, 0));
    if (fd < 0) return;

    ExecRange found[kMaxNormsgExecRanges]{};
    size_t count = 0;
    const char *targetLib = GetDecodedNormsgSubstr();

    char chunk[2048];
    char line[512];
    size_t lineLen = 0;
    while (count < kMaxNormsgExecRanges) {
        const long n = syscall(__NR_read, fd, chunk, sizeof(chunk));
        if (n <= 0) break;
        for (long i = 0; i < n && count < kMaxNormsgExecRanges; ++i) {
            const char c = chunk[i];
            if (c != '\n') {
                if (lineLen + 1 < sizeof(line)) line[lineLen++] = c;
                continue;
            }
            line[lineLen] = '\0';
            lineLen = 0;

            unsigned long startUl = 0;
            unsigned long endUl = 0;
            char perms[8]{};
            char path[256]{};
            if (std::sscanf(line, "%lx-%lx %7s %*x %*x:%*x %*llu %255s",
                            &startUl, &endUl, perms, path) == 4) {
                if (perms[2] == 'x' && std::strstr(path, targetLib) != nullptr && endUl > startUl) {
                    found[count++] = {static_cast<uintptr_t>(startUl), static_cast<uintptr_t>(endUl)};
                }
            }
        }
    }
    (void)syscall(__NR_close, fd);

    if (count > 0) {
        PthreadMutexGuard lock(&gNormsgRangeMutex);
        for (size_t i = 0; i < count; ++i) gNormsgExecRanges[i] = found[i];
        gNormsgExecRangeCount.store(count, std::memory_order_release);
    }
}

/**
 * @brief 判断外层 JNI 调用方返回地址是否属于 `libwechatnormsg.so`（含多 VMA 与 `dladdr` 兜底）。
 * @param callerPc 剥离或未剥离 PAC/TBI 标记的外层调用方返回地址。
 * @return 来自目标加固库返回 true，微信自身/Matrix/LSPosed 等其他模块返回 false。
 */
bool IsNormsgCaller(uintptr_t callerPc) {
    const uintptr_t pc = StripArm64Tag(callerPc);
    if (pc == 0) return false;
    {
        // 读取 gNormsgExecRanges 时持 gNormsgRangeMutex 消除与 RefreshNormsgAddrRangeFromMaps 的数据竞争；
        // 仅在冷门敏感查询命中时进入，且必须在退出作用域解锁后再调用 RefreshNormsgAddrRangeFromMaps 避免自死锁。
        PthreadMutexGuard lock(&gNormsgRangeMutex);
        const size_t cnt = gNormsgExecRangeCount.load(std::memory_order_acquire);
        if (cnt > 0) {
            return wxh_core::IsNormsgRangeMatch(pc, gNormsgExecRanges, cnt);
        }
    }
    Dl_info info{};
    if (dladdr(reinterpret_cast<const void *>(pc), &info) != 0 &&
        info.dli_fname != nullptr &&
        ContainsIgnoreCasePlain(info.dli_fname, GetDecodedNormsgSubstr())) {
        RefreshNormsgAddrRangeFromMaps();
        return true;
    }
    return false;
}

/**
 * @brief 读取细粒度 JNI 功能开关位掩码（`persist.sys.wxh.jni_feat`，默认 `0xFF` 全开）。
 * @return 细粒度功能掩码。
 */
uint32_t GetJniFeatureMask() {
    static uint32_t cached = 0xFFU;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        char buf[PROP_VALUE_MAX]{};
        const int n = __system_property_get("persist.sys.wxh.jni_feat", buf);
        cached = wxh_core::ParseJniFeatureMask(buf, n);
    });
    return cached;
}

thread_local bool tInJniHook = false;

/** @brief 作用域重入守卫：防止 JNI 钩子内部辅助反射再次触发自身拦截。 */
struct JniHookReentryGuard {
    bool &flag;
    /**
     * @brief 构造时置位重入标记。
     * @param f 线程局部标记引用。
     */
    explicit JniHookReentryGuard(bool &f) : flag(f) { flag = true; }
    /**
     * @brief 析构时恢复重入标记。
     */
    ~JniHookReentryGuard() { flag = false; }
};

/**
 * @brief `FindClass` 拦截：阻断宿主透过自身 ClassLoader 解析 Xposed 桥类。
 *
 * 仅在名称精确命中阻塞桥类后才构造 `JniHookReentryGuard`，非命中热路径零重入与零反射开销；
 * 拦截时抛出标准 JNI `NoClassDefFoundError`（混淆字面量，无明文泄漏）。
 *
 * @param env JNI 环境。
 * @param name 待查找的类名。
 * @return 未命中/可信来源返回原类，否则抛 `NoClassDefFoundError` 并返回 nullptr。
 */
jclass HookedFindClass(JNIEnv *env, const char *name) {
    jclass result = orig_find_class != nullptr ? orig_find_class(env, name) : nullptr;
    if (result == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) ||
        tInJniHook || !IsBlockedXposedClassName(name)) {
        return result;
    }
    if ((GetJniFeatureMask() & kFeatXposedBridge) == 0) {
        return result;
    }

    JniHookReentryGuard guard(tInJniHook);
#ifdef WXH_ENABLE_LOG
    char loaderName[96]{};
    if (IsTrustedClassLoader(env, result, loaderName, sizeof(loaderName))) {
        return result;
    }
    static std::atomic<int> blockedLogs{0};
    if (blockedLogs.fetch_add(1, std::memory_order_relaxed) < 8) {
        char logTag[sizeof(kObfLogTag.data) + 1]{};
        kObfLogTag.Decode(logTag);
        __android_log_print(ANDROID_LOG_INFO, logTag, "FindClass 拦截: %s (loader=%s)", name,
                            loaderName[0] != '\0' ? loaderName : "<boot>");
    }
#else
    if (IsTrustedClassLoader(env, result, nullptr, 0)) {
        return result;
    }
#endif

    env->DeleteLocalRef(result);
    ThrowObfException(env, kObfNoClassDefFoundError, name);
    return nullptr;
}

/**
 * @brief `GetStaticFieldID` 拦截：让宿主读不到 `XposedBridge.sHookedMethodCallbacks`。
 * @param env JNI 环境。
 * @param clazz 目标类。
 * @param name 字段名。
 * @param sig JNI 签名。
 * @return 未命中/可信加载器返回原字段 ID，否则抛 `NoSuchFieldError` 并返回 nullptr。
 */
jfieldID HookedGetStaticFieldID(JNIEnv *env, jclass clazz, const char *name, const char *sig) {
    const jfieldID result = orig_get_static_field_id != nullptr
                                ? orig_get_static_field_id(env, clazz, name, sig)
                                : nullptr;
    if (result == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) ||
        tInJniHook || !IsBlockedXposedField(name, sig)) {
        return result;
    }
    if ((GetJniFeatureMask() & kFeatXposedBridge) == 0) {
        return result;
    }

    JniHookReentryGuard guard(tInJniHook);
#ifdef WXH_ENABLE_LOG
    char loaderName[96]{};
    if (IsTrustedClassLoader(env, clazz, loaderName, sizeof(loaderName))) {
        return result;
    }
    static std::atomic<int> blockedLogs{0};
    if (blockedLogs.fetch_add(1, std::memory_order_relaxed) < 8) {
        char logTag[sizeof(kObfLogTag.data) + 1]{};
        kObfLogTag.Decode(logTag);
        __android_log_print(ANDROID_LOG_INFO, logTag, "GetStaticFieldID 拦截: %s (loader=%s)", name,
                            loaderName[0] != '\0' ? loaderName : "<boot>");
    }
#else
    if (IsTrustedClassLoader(env, clazz, nullptr, 0)) {
        return result;
    }
#endif

    ThrowObfException(env, kObfNoSuchFieldError, name);
    return nullptr;
}

/**
 * @brief 惰性解析 `KeyGenParameterSpec$Builder.setAttestationChallenge` 的方法 ID。
 *
 * 使用 `CallOrigFindClass` 支持 `bit0=0`（未钩住 `FindClass`）场景回退 `env->FindClass`。
 *
 * @param env JNI 环境。
 * @return 方法 ID，功能关闭或解析失败返回 nullptr。
 */
jmethodID ResolveAttestChallengeMid(JNIEnv *env) {
    if (env == nullptr || (GetJniFeatureMask() & kFeatAttestChallenge) == 0) return nullptr;

    char clsName[sizeof(kObfKeyGenBuilderCls.data) + 1]{};
    kObfKeyGenBuilderCls.Decode(clsName);
    jclass cls = CallOrigFindClass(env, clsName);
    if (cls == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    char methodName[sizeof(kObfSetAttestChallenge.data) + 1]{};
    char methodSig[sizeof(kObfSetAttestChallengeSig.data) + 1]{};
    kObfSetAttestChallenge.Decode(methodName);
    kObfSetAttestChallengeSig.Decode(methodSig);

    jmethodID mid = CallOrigGetMethodID(env, cls, methodName, methodSig);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        mid = nullptr;
    }
    env->DeleteLocalRef(cls);
    return mid;
}

/**
 * @brief 取对象运行时类名（`Object.getClass().getName()`），优先复用预解析 MID 与 `orig_*` 指针。
 * @param env JNI 环境。
 * @param obj 目标对象。
 * @param out 输出缓冲区。
 * @param outSize 缓冲区长度。
 * @return 成功返回 true。
 */
bool GetRuntimeClassName(JNIEnv *env, jobject obj, char *out, size_t outSize) {
    if (out != nullptr && outSize > 0) out[0] = '\0';
    if (env == nullptr || obj == nullptr || out == nullptr || outSize < 2) return false;

    jclass objCls = env->GetObjectClass(obj);
    if (objCls == nullptr) return false;
    jmethodID getName = gClassGetNameMid;
    if (getName == nullptr) {
        jclass classCls = env->GetObjectClass(objCls);
        if (classCls != nullptr) {
            getName = CallOrigGetMethodID(env, classCls, "getName", "()Ljava/lang/String;");
            env->DeleteLocalRef(classCls);
        }
    }
    if (getName == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(objCls);
        return false;
    }
    auto nameStr = static_cast<jstring>(CallOrigCallObjectMethod0(env, objCls, getName));
    bool ok = false;
    if (nameStr != nullptr) {
        const char *chars = env->GetStringUTFChars(nameStr, nullptr);
        if (chars != nullptr) {
            std::strncpy(out, chars, outSize - 1);
            out[outSize - 1] = '\0';
            env->ReleaseStringUTFChars(nameStr, chars);
            ok = true;
        }
        env->DeleteLocalRef(nameStr);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objCls);
    return ok;
}

/**
 * @brief 直接读取 `jclass` 自身所代表的 Java 类名（调用 `cls.getName()`，不经过 `GetObjectClass(cls)`）。
 *
 * 用于 `HookedGetMethodID`/`HookedGetStaticMethodID` 等入参本身已是 `jclass` 的场景，
 * 避免 `GetObjectClass(jclass)` 恒返回 `java.lang.Class` 导致声明类白名单判定失效。
 *
 * @param env JNI 环境。
 * @param cls 目标 `jclass` 对象。
 * @param out 输出缓冲区。
 * @param outSize 缓冲区长度。
 * @return 成功读取类名返回 true。
 */
bool GetJavaClassName(JNIEnv *env, jclass cls, char *out, size_t outSize) {
    if (out != nullptr && outSize > 0) out[0] = '\0';
    if (env == nullptr || cls == nullptr || out == nullptr || outSize < 2) return false;

    jmethodID getName = gClassGetNameMid;
    if (getName == nullptr) {
        jclass classCls = env->GetObjectClass(cls);
        if (classCls != nullptr) {
            getName = CallOrigGetMethodID(env, classCls, "getName", "()Ljava/lang/String;");
            env->DeleteLocalRef(classCls);
        }
    }
    if (getName == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    auto nameStr = static_cast<jstring>(CallOrigCallObjectMethod0(env, cls, getName));
    bool ok = false;
    if (nameStr != nullptr) {
        const char *chars = env->GetStringUTFChars(nameStr, nullptr);
        if (chars != nullptr) {
            std::strncpy(out, chars, outSize - 1);
            out[outSize - 1] = '\0';
            env->ReleaseStringUTFChars(nameStr, chars);
            ok = true;
        }
        env->DeleteLocalRef(nameStr);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    return ok;
}

/**
 * @brief 判断当前调用是否命中来自 `libwechatnormsg.so` 的 attestation challenge 设置。
 * @param mid 待判定的方法 ID。
 * @param callerPc 外层 JNI 调用方的返回地址。
 * @return 命中且允许拦截时返回 true。
 */
bool IsAttestChallengeCall(jmethodID mid, uintptr_t callerPc) {
    const jmethodID targetMid = gAttestChallengeMid;
    if (mid == nullptr || targetMid == nullptr || mid != targetMid) return false;
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire)) return false;
    if (!IsNormsgCaller(callerPc)) return false;
#ifdef WXH_ENABLE_LOG
    static std::atomic<int> hits{0};
    const int n = hits.fetch_add(1, std::memory_order_relaxed) + 1;
    if (n <= 8) {
        char logTag[sizeof(kObfLogTag.data) + 1]{};
        kObfLogTag.Decode(logTag);
        __android_log_print(ANDROID_LOG_INFO, logTag, "Attestation challenge 拦截命中 #%d", n);
    }
#endif
    return true;
}

/**
 * @brief 判断 `jstring` 是否精确等于混淆字面量。
 * @param env JNI 环境。
 * @param jstr 目标 Java 字符串。
 * @param obf 混淆字面量。
 * @return 相等返回 true。
 */
template <size_t N, uint8_t Key>
bool JstringEqualsObf(JNIEnv *env, jstring jstr, const ObfuscatedLiteral<N, Key> &obf) {
    if (env == nullptr || jstr == nullptr) return false;
    const char *utf = env->GetStringUTFChars(jstr, nullptr);
    if (utf == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    char target[N + 1]{};
    obf.Decode(target);
    const bool eq = std::strcmp(utf, target) == 0;
    env->ReleaseStringUTFChars(jstr, utf);
    return eq;
}

/**
 * @brief 判断 `jstring` 是否属于需要拦截的 Java 类名。
 * @param env JNI 环境。
 * @param jstr 目标类名字符串。
 * @return 命中返回 true。
 */
bool JstringIsBlockedClass(JNIEnv *env, jstring jstr) {
    if (env == nullptr || jstr == nullptr) return false;
    const char *utf = env->GetStringUTFChars(jstr, nullptr);
    if (utf == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    const bool blocked = IsBlockedJavaClassName(utf);
    env->ReleaseStringUTFChars(jstr, utf);
    return blocked;
}

/**
 * @brief 过滤 `String[]` / `List<String>` / `Set<String>` 返回值中的敏感路径或包名。
 * @param env JNI 环境。
 * @param result 原始返回值（数组或集合）。
 * @return 清洗后的对象，或未命中时的原对象。
 */
jobject FilterStringCollectionResult(JNIEnv *env, jobject result) {
    if (env == nullptr || result == nullptr) return result;

    auto isSensitiveJstring = [&](jobject elem) -> bool {
        if (elem == nullptr || gStringClsGlobal == nullptr || !env->IsInstanceOf(elem, gStringClsGlobal)) {
            return false;
        }
        auto jstr = static_cast<jstring>(elem);
        const char *utf = env->GetStringUTFChars(jstr, nullptr);
        if (utf == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return false;
        }
        const bool hide = ShouldHideText(utf, std::strlen(utf));
        env->ReleaseStringUTFChars(jstr, utf);
        return hide;
    };

    if (gStringArrayClsGlobal != nullptr && env->IsInstanceOf(result, gStringArrayClsGlobal)) {
        auto arr = static_cast<jobjectArray>(result);
        const jsize len = env->GetArrayLength(arr);
        jsize cleanCount = 0;
        bool hasDirty = false;
        for (jsize i = 0; i < len; ++i) {
            jobject item = env->GetObjectArrayElement(arr, i);
            if (isSensitiveJstring(item)) {
                hasDirty = true;
            } else {
                ++cleanCount;
            }
            if (item != nullptr) env->DeleteLocalRef(item);
        }
        if (!hasDirty) return result;
        jobjectArray filtered = env->NewObjectArray(cleanCount, gStringClsGlobal, nullptr);
        if (filtered != nullptr) {
            jsize dst = 0;
            for (jsize i = 0; i < len; ++i) {
                jobject item = env->GetObjectArrayElement(arr, i);
                if (!isSensitiveJstring(item)) {
                    env->SetObjectArrayElement(filtered, dst++, item);
                }
                if (item != nullptr) env->DeleteLocalRef(item);
            }
            env->DeleteLocalRef(arr);
            return filtered;
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        return result;
    }

    const bool isSet = gSetClsGlobal != nullptr && env->IsInstanceOf(result, gSetClsGlobal);
    const bool isList = gListClsGlobal != nullptr && env->IsInstanceOf(result, gListClsGlobal);
    if (!isSet && !isList) return result;

    jclass colCls = CallOrigFindClass(env, "java/util/Collection");
    if (colCls == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return result;
    }
    jmethodID toArrayMid = CallOrigGetMethodID(env, colCls, "toArray", "()[Ljava/lang/Object;");
    env->DeleteLocalRef(colCls);
    if (toArrayMid == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return result;
    }
    auto arr = static_cast<jobjectArray>(CallOrigCallObjectMethod0(env, result, toArrayMid));
    if (arr == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (arr != nullptr) env->DeleteLocalRef(arr);
        return result;
    }

    const jsize len = env->GetArrayLength(arr);
    bool hasDirty = false;
    for (jsize i = 0; i < len; ++i) {
        jobject item = env->GetObjectArrayElement(arr, i);
        if (isSensitiveJstring(item)) hasDirty = true;
        if (item != nullptr) env->DeleteLocalRef(item);
        if (hasDirty) break;
    }
    if (!hasDirty) {
        env->DeleteLocalRef(arr);
        return result;
    }

    const char *targetClsName = isSet ? "java/util/HashSet" : "java/util/ArrayList";
    jclass outCls = CallOrigFindClass(env, targetClsName);
    jmethodID initMid = outCls != nullptr ? CallOrigGetMethodID(env, outCls, "<init>", "()V") : nullptr;
    jmethodID addMid =
        outCls != nullptr ? CallOrigGetMethodID(env, outCls, "add", "(Ljava/lang/Object;)Z") : nullptr;
    jobject filteredCol = (outCls != nullptr && initMid != nullptr && addMid != nullptr)
                              ? env->NewObject(outCls, initMid)
                              : nullptr;
    if (filteredCol != nullptr && !env->ExceptionCheck()) {
        for (jsize i = 0; i < len; ++i) {
            jobject item = env->GetObjectArrayElement(arr, i);
            if (!isSensitiveJstring(item)) {
                (void)env->CallBooleanMethod(filteredCol, addMid, item);
            }
            if (item != nullptr) env->DeleteLocalRef(item);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            env->DeleteLocalRef(filteredCol);
            filteredCol = nullptr;
        }
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (outCls != nullptr) env->DeleteLocalRef(outCls);
    env->DeleteLocalRef(arr);
    if (filteredCol != nullptr) {
        env->DeleteLocalRef(result);
        return filteredCol;
    }
    return result;
}

/**
 * @brief 过滤以 `:` 分隔的无障碍/通知监听服务列表字符串，移除命中敏感特征的组件条目。
 * @param env JNI 环境。
 * @param rawStr 原始 `Settings.Secure` 返回值。
 * @return 过滤后的 `jstring`，未命中敏感项则原样返回。
 */
jstring FilterColonSeparatedServices(JNIEnv *env, jstring rawStr) {
    if (env == nullptr || rawStr == nullptr) return rawStr;
    const char *utf = env->GetStringUTFChars(rawStr, nullptr);
    if (utf == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return rawStr;
    }
    const size_t totalLen = std::strlen(utf);
    if (!ShouldHideText(utf, totalLen)) {
        env->ReleaseStringUTFChars(rawStr, utf);
        return rawStr;
    }

    char outBuf[2048]{};
    size_t outPos = 0;
    size_t start = 0;
    for (size_t i = 0; i <= totalLen; ++i) {
        if (i == totalLen || utf[i] == ':') {
            const size_t segLen = i - start;
            if (segLen > 0 && !ShouldHideText(utf + start, segLen)) {
                const size_t need = (outPos > 0 ? 1U : 0U) + segLen;
                if (outPos + need < sizeof(outBuf)) {
                    if (outPos > 0) outBuf[outPos++] = ':';
                    std::memcpy(outBuf + outPos, utf + start, segLen);
                    outPos += segLen;
                }
            }
            start = i + 1;
        }
    }
    outBuf[outPos] = '\0';
    env->ReleaseStringUTFChars(rawStr, utf);

    jstring filtered = env->NewStringUTF(outBuf);
    if (filtered != nullptr) {
        env->DeleteLocalRef(rawStr);
        return filtered;
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    return rawStr;
}

/**
 * @brief `GetMethodID` 拦截：热路径预解码零拷贝比较，仅对 `normsg` 拦 `getArtMethod`，并校验声明类与签名后跟踪集合方法。
 * @param env JNI 环境。
 * @param clazz 目标类。
 * @param name 方法名。
 * @param sig 方法签名。
 * @return 原始方法 ID 或被拦截时返回 nullptr。
 */
jmethodID HookedGetMethodID(JNIEnv *env, jclass clazz, const char *name, const char *sig) {
    const uintptr_t callerPc = StripArm64Tag(
        reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0))));
    const jmethodID result =
        orig_get_method_id != nullptr ? orig_get_method_id(env, clazz, name, sig) : nullptr;
    if (result == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) ||
        tInJniHook || name == nullptr) {
        return result;
    }

    const uint32_t feat = GetJniFeatureMask();
    if ((feat & kFeatGetArtMethod) != 0 &&
        std::strcmp(name, GetDecodedArtMethodName()) == 0) {
        JniHookReentryGuard guard(tInJniHook);
        if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, clazz)) {
            ThrowObfException(env, kObfNoSuchMethodErr, name);
            return nullptr;
        }
    } else if ((feat & kFeatDynCollections) != 0 &&
               std::strcmp(name, GetDecodedDexPathsName()) == 0) {
        if (sig != nullptr && std::strncmp(sig, "()", 2) == 0 && HasStringCollectionReturnSig(sig)) {
            JniHookReentryGuard guard(tInJniHook);
            char clsName[128]{};
            if (GetJavaClassName(env, clazz, clsName, sizeof(clsName)) &&
                (std::strncmp(clsName, "dalvik.system.", 14) == 0 ||
                 std::strncmp(clsName, "android.", 8) == 0)) {
                TrackDynamicMid(gGetDexPathsMids, result);
            }
        }
    } else if ((feat & kFeatDynCollections) != 0 &&
               std::strcmp(name, GetDecodedEnabledListenersName()) == 0) {
        if (HasEnabledListenersSignature(sig)) {
            JniHookReentryGuard guard(tInJniHook);
            char clsName[128]{};
            if (GetJavaClassName(env, clazz, clsName, sizeof(clsName)) &&
                (std::strncmp(clsName, "androidx.", 9) == 0 ||
                 std::strncmp(clsName, "android.", 8) == 0)) {
                TrackDynamicMid(gGetEnabledListenersMids, result);
            }
        }
    }
    return result;
}

/**
 * @brief `GetFieldID` 拦截：仅对 `normsg` 阻断 `Executable.accessFlags`，不影响 Matrix 的 `artMethod` 字段查询。
 * @param env JNI 环境。
 * @param clazz 目标类。
 * @param name 字段名。
 * @param sig 字段签名。
 * @return 原始字段 ID 或被拦截时返回 nullptr。
 */
jfieldID HookedGetFieldID(JNIEnv *env, jclass clazz, const char *name, const char *sig) {
    const uintptr_t callerPc = StripArm64Tag(
        reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0))));
    const jfieldID result =
        orig_get_field_id != nullptr ? orig_get_field_id(env, clazz, name, sig) : nullptr;
    if (result == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) ||
        tInJniHook || name == nullptr) {
        return result;
    }

    if ((GetJniFeatureMask() & kFeatAccessFlags) != 0 &&
        std::strcmp(name, GetDecodedAccessFlagsName()) == 0) {
        JniHookReentryGuard guard(tInJniHook);
        if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, clazz)) {
            ThrowObfException(env, kObfNoSuchFieldError, name);
            return nullptr;
        }
    }
    return result;
}

/**
 * @brief `GetStaticMethodID` 拦截：校验证明类与签名后跟踪静态 `getEnabledListenerPackages` 解析。
 * @param env JNI 环境。
 * @param clazz 目标类。
 * @param name 方法名。
 * @param sig 方法签名。
 * @return 原始方法 ID。
 */
jmethodID HookedGetStaticMethodID(JNIEnv *env, jclass clazz, const char *name, const char *sig) {
    const jmethodID result = orig_get_static_method_id != nullptr
                                 ? orig_get_static_method_id(env, clazz, name, sig)
                                 : nullptr;
    if (result == nullptr || gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) ||
        tInJniHook || name == nullptr) {
        return result;
    }

    if ((GetJniFeatureMask() & kFeatDynCollections) != 0 &&
        std::strcmp(name, GetDecodedEnabledListenersName()) == 0 &&
        HasEnabledListenersSignature(sig)) {
        JniHookReentryGuard guard(tInJniHook);
        char clsName[128]{};
        if (GetJavaClassName(env, clazz, clsName, sizeof(clsName)) &&
            (std::strncmp(clsName, "androidx.", 9) == 0 ||
             std::strncmp(clsName, "android.", 8) == 0)) {
            TrackDynamicMid(gGetEnabledListenersMids, result);
        }
    }
    return result;
}

/**
 * @brief 统一处理 `CallObjectMethodV` 逻辑（由外层入口传入已捕获的 `callerPc`）。
 * @param env JNI 环境。
 * @param obj 接收者。
 * @param mid 方法 ID。
 * @param args 可变参数列表。
 * @param callerPc 最外层 JNI 调用方返回地址。
 * @return 处理或透传后的对象返回值。
 */
jobject HookedCallObjectMethodVImpl(
    JNIEnv *env, jobject obj, jmethodID mid, va_list args, uintptr_t callerPc) {
    if (env == nullptr) return nullptr;
    if (IsAttestChallengeCall(mid, callerPc)) {
        // 必须返回全新局部引用，否则宿主 DeleteLocalRef(ret) 会把输入 obj 槽位写坏为 0xFFFFFFFD。
        return obj != nullptr ? env->NewLocalRef(obj) : nullptr;
    }
    if (orig_call_object_method_v == nullptr) return nullptr;
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) || tInJniHook) {
        return orig_call_object_method_v(env, obj, mid, args);
    }

    const uint32_t feat = GetJniFeatureMask();
    if (mid != nullptr && mid == gClassGetDeclaredFieldMid && (feat & kFeatAccessFlags) != 0) {
        JniHookReentryGuard guard(tInJniHook);
        va_list copy;
        va_copy(copy, args);
        auto fieldName = va_arg(copy, jstring);
        va_end(copy);
        if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, obj) &&
            JstringEqualsObf(env, fieldName, kObfFieldAccessFlags)) {
            ThrowObfException(env, kObfNoSuchFieldEx, GetDecodedAccessFlagsName());
            return nullptr;
        }
    } else if (mid != nullptr && mid == gClassGetDeclaredMethodMid && (feat & kFeatGetArtMethod) != 0) {
        JniHookReentryGuard guard(tInJniHook);
        va_list copy;
        va_copy(copy, args);
        auto methodName = va_arg(copy, jstring);
        va_end(copy);
        if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, obj) &&
            JstringEqualsObf(env, methodName, kObfMethodGetArtMethod)) {
            ThrowObfException(env, kObfNoSuchMethodEx, GetDecodedArtMethodName());
            return nullptr;
        }
    } else if (mid != nullptr && (feat & kFeatClassLoad) != 0 &&
               (mid == gClassLoaderLoadClass1Mid || mid == gClassLoaderLoadClass2Mid)) {
        JniHookReentryGuard guard(tInJniHook);
        va_list copy;
        va_copy(copy, args);
        auto clsName = va_arg(copy, jstring);
        va_end(copy);
        if (JstringIsBlockedClass(env, clsName) && !IsTrustedClassLoaderObj(env, obj)) {
            ThrowObfException(env, kObfClassNotFoundEx, "blocked");
            return nullptr;
        }
    }

    jobject result = orig_call_object_method_v(env, obj, mid, args);
    if (result != nullptr && (feat & kFeatDynCollections) != 0 &&
        (MatchesTrackedMid(gGetDexPathsMids, mid) ||
         MatchesTrackedMid(gGetEnabledListenersMids, mid))) {
        JniHookReentryGuard guard(tInJniHook);
        return FilterStringCollectionResult(env, result);
    }
    return result;
}

/**
 * @brief `CallObjectMethodV` 拦截入口。
 */
jobject HookedCallObjectMethodV(JNIEnv *env, jobject obj, jmethodID mid, va_list args) {
    const uintptr_t callerPc = StripArm64Tag(
        reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0))));
    return HookedCallObjectMethodVImpl(env, obj, mid, args, callerPc);
}

/**
 * @brief `CallObjectMethod`（varargs）拦截包装（当槽位 34 仍属于 `libart.so` 时使用）。
 */
jobject HookedCallObjectMethod(JNIEnv *env, jobject obj, jmethodID mid, ...) {
    if (env == nullptr) return nullptr;
    const uintptr_t callerPc = StripArm64Tag(
        reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0))));
    if (IsAttestChallengeCall(mid, callerPc)) {
        return obj != nullptr ? env->NewLocalRef(obj) : nullptr;
    }
    if (orig_call_object_method_v == nullptr) return nullptr;

    va_list args;
    va_start(args, mid);
    jobject result = HookedCallObjectMethodVImpl(env, obj, mid, args, callerPc);
    va_end(args);
    return result;
}

/**
 * @brief `CallObjectMethodA` 拦截包装。
 */
jobject HookedCallObjectMethodA(JNIEnv *env, jobject obj, jmethodID mid, const jvalue *args) {
    if (env == nullptr) return nullptr;
    const uintptr_t callerPc = StripArm64Tag(
        reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0))));
    if (IsAttestChallengeCall(mid, callerPc)) {
        return obj != nullptr ? env->NewLocalRef(obj) : nullptr;
    }
    if (orig_call_object_method_a == nullptr) return nullptr;
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) || tInJniHook) {
        return orig_call_object_method_a(env, obj, mid, args);
    }

    const uint32_t feat = GetJniFeatureMask();
    if (args != nullptr && mid != nullptr) {
        if (mid == gClassGetDeclaredFieldMid && (feat & kFeatAccessFlags) != 0) {
            JniHookReentryGuard guard(tInJniHook);
            auto fieldName = static_cast<jstring>(args[0].l);
            if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, obj) &&
                JstringEqualsObf(env, fieldName, kObfFieldAccessFlags)) {
                ThrowObfException(env, kObfNoSuchFieldEx, GetDecodedAccessFlagsName());
                return nullptr;
            }
        } else if (mid == gClassGetDeclaredMethodMid && (feat & kFeatGetArtMethod) != 0) {
            JniHookReentryGuard guard(tInJniHook);
            auto methodName = static_cast<jstring>(args[0].l);
            if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, obj) &&
                JstringEqualsObf(env, methodName, kObfMethodGetArtMethod)) {
                ThrowObfException(env, kObfNoSuchMethodEx, GetDecodedArtMethodName());
                return nullptr;
            }
        } else if ((feat & kFeatClassLoad) != 0 &&
                   (mid == gClassLoaderLoadClass1Mid || mid == gClassLoaderLoadClass2Mid)) {
            JniHookReentryGuard guard(tInJniHook);
            auto clsName = static_cast<jstring>(args[0].l);
            if (JstringIsBlockedClass(env, clsName) && !IsTrustedClassLoaderObj(env, obj)) {
                ThrowObfException(env, kObfClassNotFoundEx, "blocked");
                return nullptr;
            }
        }
    }

    jobject result = orig_call_object_method_a(env, obj, mid, args);
    if (result != nullptr && (feat & kFeatDynCollections) != 0 &&
        (MatchesTrackedMid(gGetDexPathsMids, mid) ||
         MatchesTrackedMid(gGetEnabledListenersMids, mid))) {
        JniHookReentryGuard guard(tInJniHook);
        return FilterStringCollectionResult(env, result);
    }
    return result;
}

/**
 * @brief `CallStaticObjectMethodV` 拦截：覆盖 `Class.forName`、无障碍/通知设置读取及 `Proxy.getInvocationHandler`。
 */
jobject HookedCallStaticObjectMethodV(JNIEnv *env, jclass clazz, jmethodID mid, va_list args) {
    if (env == nullptr || orig_call_static_object_method_v == nullptr) return nullptr;
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) || tInJniHook || mid == nullptr) {
        return orig_call_static_object_method_v(env, clazz, mid, args);
    }

    const uint32_t feat = GetJniFeatureMask();
    if ((feat & kFeatClassLoad) != 0 && (mid == gClassForName1Mid || mid == gClassForName3Mid)) {
        JniHookReentryGuard guard(tInJniHook);
        va_list copy;
        va_copy(copy, args);
        auto clsName = va_arg(copy, jstring);
        jobject loader = nullptr;
        if (mid == gClassForName3Mid) {
            (void)va_arg(copy, jint);
            loader = va_arg(copy, jobject);
        }
        va_end(copy);
        if (JstringIsBlockedClass(env, clsName) &&
            (loader == nullptr || !IsTrustedClassLoaderObj(env, loader))) {
            ThrowObfException(env, kObfClassNotFoundEx, "blocked");
            return nullptr;
        }
    } else if ((feat & kFeatSettingsSecure) != 0 &&
               (mid == gSettingsSecureGetStringMid || mid == gSettingsSecureGetStringForUserMid)) {
        JniHookReentryGuard guard(tInJniHook);
        va_list copy;
        va_copy(copy, args);
        (void)va_arg(copy, jobject);
        auto keyStr = va_arg(copy, jstring);
        va_end(copy);
        const bool isTargetKey = JstringEqualsObf(env, keyStr, kObfSettingAccessibility) ||
                                 JstringEqualsObf(env, keyStr, kObfSettingNotifListeners);
        jobject res = orig_call_static_object_method_v(env, clazz, mid, args);
        if (isTargetKey && res != nullptr) {
            return FilterColonSeparatedServices(env, static_cast<jstring>(res));
        }
        return res;
    }

    jobject result = orig_call_static_object_method_v(env, clazz, mid, args);
    if (result != nullptr && (feat & kFeatProxy) != 0 && mid == gProxyGetInvocationHandlerMid) {
        JniHookReentryGuard guard(tInJniHook);
        char clsName[128]{};
        if (GetRuntimeClassName(env, result, clsName, sizeof(clsName)) &&
            ShouldHideText(clsName, std::strlen(clsName))) {
            env->DeleteLocalRef(result);
            ThrowObfException(env, kObfIllegalArgEx, "not a proxy instance");
            return nullptr;
        }
    } else if (result != nullptr && (feat & kFeatDynCollections) != 0 &&
               MatchesTrackedMid(gGetEnabledListenersMids, mid)) {
        JniHookReentryGuard guard(tInJniHook);
        return FilterStringCollectionResult(env, result);
    }
    return result;
}

/**
 * @brief `CallStaticObjectMethod`（varargs）拦截包装（当槽位 114 仍属于 `libart.so` 时使用）。
 */
jobject HookedCallStaticObjectMethod(JNIEnv *env, jclass clazz, jmethodID mid, ...) {
    if (env == nullptr || orig_call_static_object_method_v == nullptr) return nullptr;
    va_list args;
    va_start(args, mid);
    jobject result = HookedCallStaticObjectMethodV(env, clazz, mid, args);
    va_end(args);
    return result;
}

/**
 * @brief `CallStaticObjectMethodA` 拦截包装。
 */
jobject HookedCallStaticObjectMethodA(JNIEnv *env, jclass clazz, jmethodID mid, const jvalue *args) {
    if (env == nullptr || orig_call_static_object_method_a == nullptr) return nullptr;
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) || tInJniHook || mid == nullptr) {
        return orig_call_static_object_method_a(env, clazz, mid, args);
    }

    const uint32_t feat = GetJniFeatureMask();
    if (args != nullptr && (feat & kFeatClassLoad) != 0 &&
        (mid == gClassForName1Mid || mid == gClassForName3Mid)) {
        JniHookReentryGuard guard(tInJniHook);
        auto clsName = static_cast<jstring>(args[0].l);
        jobject loader = (mid == gClassForName3Mid) ? args[2].l : nullptr;
        if (JstringIsBlockedClass(env, clsName) &&
            (loader == nullptr || !IsTrustedClassLoaderObj(env, loader))) {
            ThrowObfException(env, kObfClassNotFoundEx, "blocked");
            return nullptr;
        }
    } else if (args != nullptr && (feat & kFeatSettingsSecure) != 0 &&
               (mid == gSettingsSecureGetStringMid || mid == gSettingsSecureGetStringForUserMid)) {
        JniHookReentryGuard guard(tInJniHook);
        auto keyStr = static_cast<jstring>(args[1].l);
        const bool isTargetKey = JstringEqualsObf(env, keyStr, kObfSettingAccessibility) ||
                                 JstringEqualsObf(env, keyStr, kObfSettingNotifListeners);
        jobject res = orig_call_static_object_method_a(env, clazz, mid, args);
        if (isTargetKey && res != nullptr) {
            return FilterColonSeparatedServices(env, static_cast<jstring>(res));
        }
        return res;
    }

    jobject result = orig_call_static_object_method_a(env, clazz, mid, args);
    if (result != nullptr && (feat & kFeatProxy) != 0 && mid == gProxyGetInvocationHandlerMid) {
        JniHookReentryGuard guard(tInJniHook);
        char clsName[128]{};
        if (GetRuntimeClassName(env, result, clsName, sizeof(clsName)) &&
            ShouldHideText(clsName, std::strlen(clsName))) {
            env->DeleteLocalRef(result);
            ThrowObfException(env, kObfIllegalArgEx, "not a proxy instance");
            return nullptr;
        }
    } else if (result != nullptr && (feat & kFeatDynCollections) != 0 &&
               MatchesTrackedMid(gGetEnabledListenersMids, mid)) {
        JniHookReentryGuard guard(tInJniHook);
        return FilterStringCollectionResult(env, result);
    }
    return result;
}

#if defined(__aarch64__)
/**
 * @brief 槽位 34 第三方钩子链式转发前置决策：0=短路/异常返回，1=尾调原钩子，2=调用后过滤。
 */
extern "C" [[gnu::used]] __attribute__((visibility("hidden"))) uintptr_t WxhPreCallObjectMethod(
    JNIEnv *env, jobject obj, jmethodID mid, const uintptr_t *savedX, uintptr_t callerPc, void **outVal) {
    if (env == nullptr) {
        *outVal = nullptr;
        return 0;
    }
    if (IsAttestChallengeCall(mid, callerPc)) {
        *outVal = obj != nullptr ? env->NewLocalRef(obj) : nullptr;
        return 0;
    }
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && !tInJniHook && mid != nullptr) {
        const uint32_t feat = GetJniFeatureMask();
        if (mid == gClassGetDeclaredFieldMid && (feat & kFeatAccessFlags) != 0) {
            JniHookReentryGuard guard(tInJniHook);
            auto fieldName = reinterpret_cast<jstring>(savedX[3]);
            if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, obj) &&
                JstringEqualsObf(env, fieldName, kObfFieldAccessFlags)) {
                ThrowObfException(env, kObfNoSuchFieldEx, GetDecodedAccessFlagsName());
                *outVal = nullptr;
                return 0;
            }
        } else if (mid == gClassGetDeclaredMethodMid && (feat & kFeatGetArtMethod) != 0) {
            JniHookReentryGuard guard(tInJniHook);
            auto methodName = reinterpret_cast<jstring>(savedX[3]);
            if (IsNormsgCaller(callerPc) && IsReflectExecutableClass(env, obj) &&
                JstringEqualsObf(env, methodName, kObfMethodGetArtMethod)) {
                ThrowObfException(env, kObfNoSuchMethodEx, GetDecodedArtMethodName());
                *outVal = nullptr;
                return 0;
            }
        } else if ((feat & kFeatClassLoad) != 0 &&
                   (mid == gClassLoaderLoadClass1Mid || mid == gClassLoaderLoadClass2Mid)) {
            JniHookReentryGuard guard(tInJniHook);
            auto clsName = reinterpret_cast<jstring>(savedX[3]);
            if (JstringIsBlockedClass(env, clsName) && !IsTrustedClassLoaderObj(env, obj)) {
                ThrowObfException(env, kObfClassNotFoundEx, "blocked");
                *outVal = nullptr;
                return 0;
            }
        } else if ((feat & kFeatDynCollections) != 0 &&
                   (MatchesTrackedMid(gGetDexPathsMids, mid) ||
                    MatchesTrackedMid(gGetEnabledListenersMids, mid))) {
            *outVal = gOrigCallObjectMethodRaw;
            return 2;
        }
    }
    *outVal = gOrigCallObjectMethodRaw;
    return 1;
}

/**
 * @brief 槽位 34 第三方钩子链式转发后置过滤（仅当命中动态字符串集合方法时执行）。
 */
extern "C" [[gnu::used]] __attribute__((visibility("hidden"))) jobject WxhPostCallObjectMethod(
    JNIEnv *env, jmethodID mid, jobject result) {
    if (env != nullptr && result != nullptr && !gIsSelfApp &&
        gHideArmed.load(std::memory_order_acquire) && !tInJniHook &&
        (GetJniFeatureMask() & kFeatDynCollections) != 0 &&
        (MatchesTrackedMid(gGetDexPathsMids, mid) ||
         MatchesTrackedMid(gGetEnabledListenersMids, mid))) {
        JniHookReentryGuard guard(tInJniHook);
        return FilterStringCollectionResult(env, result);
    }
    return result;
}

/**
 * @brief 槽位 34 AArch64 裸汇编链式跳板：当其他模块先占用了 `CallObjectMethod` 时完整保留寄存器与栈变参转发。
 */
[[gnu::naked]] jobject HookedCallObjectMethodChain(JNIEnv *, jobject, jmethodID, ...) {
    __asm__ volatile(
        "sub sp, sp, #160\n"
        "stp x0, x1, [sp, #0]\n"
        "stp x2, x3, [sp, #16]\n"
        "stp x4, x5, [sp, #32]\n"
        "stp x6, x7, [sp, #48]\n"
        "stp d0, d1, [sp, #64]\n"
        "stp d2, d3, [sp, #80]\n"
        "stp d4, d5, [sp, #96]\n"
        "stp d6, d7, [sp, #112]\n"
        "stp x29, x30, [sp, #128]\n"
        "add x29, sp, #128\n"
        "mov x3, sp\n"
        "mov x4, x30\n"
        "add x5, sp, #144\n"
        "bl WxhPreCallObjectMethod\n"
        "cbz x0, 1f\n"
        "cmp x0, #2\n"
        "b.eq 2f\n"
        "ldr x16, [sp, #144]\n"
        "ldp d0, d1, [sp, #64]\n"
        "ldp d2, d3, [sp, #80]\n"
        "ldp d4, d5, [sp, #96]\n"
        "ldp d6, d7, [sp, #112]\n"
        "ldp x0, x1, [sp, #0]\n"
        "ldp x2, x3, [sp, #16]\n"
        "ldp x4, x5, [sp, #32]\n"
        "ldp x6, x7, [sp, #48]\n"
        "ldp x29, x30, [sp, #128]\n"
        "add sp, sp, #160\n"
        "br x16\n"
        "1:\n"
        "ldr x0, [sp, #144]\n"
        "ldp x29, x30, [sp, #128]\n"
        "add sp, sp, #160\n"
        "ret\n"
        "2:\n"
        "ldr x16, [sp, #144]\n"
        "ldp d0, d1, [sp, #64]\n"
        "ldp d2, d3, [sp, #80]\n"
        "ldp d4, d5, [sp, #96]\n"
        "ldp d6, d7, [sp, #112]\n"
        "ldp x0, x1, [sp, #0]\n"
        "ldp x2, x3, [sp, #16]\n"
        "ldp x4, x5, [sp, #32]\n"
        "ldp x6, x7, [sp, #48]\n"
        "blr x16\n"
        "mov x2, x0\n"
        "ldr x0, [sp, #0]\n"
        "ldr x1, [sp, #16]\n"
        "bl WxhPostCallObjectMethod\n"
        "ldp x29, x30, [sp, #128]\n"
        "add sp, sp, #160\n"
        "ret\n");
}

/**
 * @brief 槽位 114 第三方钩子链式转发前置决策：0=异常返回，1=尾调原钩子，2=调用后过滤。
 */
extern "C" [[gnu::used]] __attribute__((visibility("hidden"))) uintptr_t WxhPreCallStaticObjectMethod(
    JNIEnv *env, jclass, jmethodID mid, const uintptr_t *savedX, void **outVal) {
    if (env == nullptr) {
        *outVal = nullptr;
        return 0;
    }
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && !tInJniHook && mid != nullptr) {
        const uint32_t feat = GetJniFeatureMask();
        if ((feat & kFeatClassLoad) != 0 && (mid == gClassForName1Mid || mid == gClassForName3Mid)) {
            JniHookReentryGuard guard(tInJniHook);
            auto clsName = reinterpret_cast<jstring>(savedX[3]);
            jobject loader = (mid == gClassForName3Mid) ? reinterpret_cast<jobject>(savedX[5]) : nullptr;
            if (JstringIsBlockedClass(env, clsName) &&
                (loader == nullptr || !IsTrustedClassLoaderObj(env, loader))) {
                ThrowObfException(env, kObfClassNotFoundEx, "blocked");
                *outVal = nullptr;
                return 0;
            }
        } else if ((feat & kFeatSettingsSecure) != 0 &&
                   (mid == gSettingsSecureGetStringMid || mid == gSettingsSecureGetStringForUserMid)) {
            JniHookReentryGuard guard(tInJniHook);
            auto keyStr = reinterpret_cast<jstring>(savedX[4]);
            if (JstringEqualsObf(env, keyStr, kObfSettingAccessibility) ||
                JstringEqualsObf(env, keyStr, kObfSettingNotifListeners)) {
                *outVal = gOrigCallStaticObjectMethodRaw;
                return 2;
            }
        } else if (((feat & kFeatProxy) != 0 && mid == gProxyGetInvocationHandlerMid) ||
                   ((feat & kFeatDynCollections) != 0 &&
                    MatchesTrackedMid(gGetEnabledListenersMids, mid))) {
            *outVal = gOrigCallStaticObjectMethodRaw;
            return 2;
        }
    }
    *outVal = gOrigCallStaticObjectMethodRaw;
    return 1;
}

/**
 * @brief 槽位 114 第三方钩子链式转发后置过滤：覆盖无障碍设置、`Proxy.getInvocationHandler` 与监听器集合。
 */
extern "C" [[gnu::used]] __attribute__((visibility("hidden"))) jobject WxhPostCallStaticObjectMethod(
    JNIEnv *env, jmethodID mid, jobject result) {
    if (env == nullptr || result == nullptr || gIsSelfApp ||
        !gHideArmed.load(std::memory_order_acquire) || tInJniHook || mid == nullptr) {
        return result;
    }
    const uint32_t feat = GetJniFeatureMask();
    JniHookReentryGuard guard(tInJniHook);
    if ((feat & kFeatSettingsSecure) != 0 &&
        (mid == gSettingsSecureGetStringMid || mid == gSettingsSecureGetStringForUserMid)) {
        return FilterColonSeparatedServices(env, static_cast<jstring>(result));
    }
    if ((feat & kFeatProxy) != 0 && mid == gProxyGetInvocationHandlerMid) {
        char clsName[128]{};
        if (GetRuntimeClassName(env, result, clsName, sizeof(clsName)) &&
            ShouldHideText(clsName, std::strlen(clsName))) {
            env->DeleteLocalRef(result);
            ThrowObfException(env, kObfIllegalArgEx, "not a proxy instance");
            return nullptr;
        }
        return result;
    }
    if ((feat & kFeatDynCollections) != 0 && MatchesTrackedMid(gGetEnabledListenersMids, mid)) {
        return FilterStringCollectionResult(env, result);
    }
    return result;
}

/**
 * @brief 槽位 114 AArch64 裸汇编链式跳板：当其他模块先占用了 `CallStaticObjectMethod` 时完整保留寄存器与栈变参转发。
 */
[[gnu::naked]] jobject HookedCallStaticObjectMethodChain(JNIEnv *, jclass, jmethodID, ...) {
    __asm__ volatile(
        "sub sp, sp, #160\n"
        "stp x0, x1, [sp, #0]\n"
        "stp x2, x3, [sp, #16]\n"
        "stp x4, x5, [sp, #32]\n"
        "stp x6, x7, [sp, #48]\n"
        "stp d0, d1, [sp, #64]\n"
        "stp d2, d3, [sp, #80]\n"
        "stp d4, d5, [sp, #96]\n"
        "stp d6, d7, [sp, #112]\n"
        "stp x29, x30, [sp, #128]\n"
        "add x29, sp, #128\n"
        "mov x3, sp\n"
        "add x4, sp, #144\n"
        "bl WxhPreCallStaticObjectMethod\n"
        "cbz x0, 1f\n"
        "cmp x0, #2\n"
        "b.eq 2f\n"
        "ldr x16, [sp, #144]\n"
        "ldp d0, d1, [sp, #64]\n"
        "ldp d2, d3, [sp, #80]\n"
        "ldp d4, d5, [sp, #96]\n"
        "ldp d6, d7, [sp, #112]\n"
        "ldp x0, x1, [sp, #0]\n"
        "ldp x2, x3, [sp, #16]\n"
        "ldp x4, x5, [sp, #32]\n"
        "ldp x6, x7, [sp, #48]\n"
        "ldp x29, x30, [sp, #128]\n"
        "add sp, sp, #160\n"
        "br x16\n"
        "1:\n"
        "ldr x0, [sp, #144]\n"
        "ldp x29, x30, [sp, #128]\n"
        "add sp, sp, #160\n"
        "ret\n"
        "2:\n"
        "ldr x16, [sp, #144]\n"
        "ldp d0, d1, [sp, #64]\n"
        "ldp d2, d3, [sp, #80]\n"
        "ldp d4, d5, [sp, #96]\n"
        "ldp d6, d7, [sp, #112]\n"
        "ldp x0, x1, [sp, #0]\n"
        "ldp x2, x3, [sp, #16]\n"
        "ldp x4, x5, [sp, #32]\n"
        "ldp x6, x7, [sp, #48]\n"
        "blr x16\n"
        "mov x2, x0\n"
        "ldr x0, [sp, #0]\n"
        "ldr x1, [sp, #16]\n"
        "bl WxhPostCallStaticObjectMethod\n"
        "ldp x29, x30, [sp, #128]\n"
        "add sp, sp, #160\n"
        "ret\n");
}
#endif

/**
 * @brief 判断给定 JNI 函数槽位指针是否属于未修改的 `libart.so`。
 * @param addr 槽位当前函数地址。
 * @param artRef 同表内已知指向 `libart.so` 的参照地址（如槽位 35/115）。
 * @return 属于 `libart.so` 返回 true。
 */
bool IsArtSymbolAddr(void *addr, void *artRef) {
    if (addr == nullptr) return false;
    Dl_info info{};
    if (dladdr(addr, &info) == 0) return false;
    if (artRef != nullptr) {
        Dl_info refInfo{};
        if (dladdr(artRef, &refInfo) != 0 && refInfo.dli_fbase != nullptr &&
            info.dli_fbase == refInfo.dli_fbase) {
            return true;
        }
    }
    return info.dli_fname != nullptr && EndsWithIgnoreCase(info.dli_fname, "/libart.so");
}

/**
 * @brief 在改写 `Get*ID` / `Call*ObjectMethod` 之前预解析所有系统类全局引用与方法 ID。
 * @param env 当前线程 JNI 环境。
 */
void ResolveJniTargetIds(JNIEnv *env) {
    if (env == nullptr) return;
    const uint32_t feat = GetJniFeatureMask();

    auto findGlobal = [&](const char *name) -> jclass {
        jclass local = CallOrigFindClass(env, name);
        if (local == nullptr || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return nullptr;
        }
        jclass global = static_cast<jclass>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
        return global;
    };

    gExecutableClsGlobal = findGlobal("java/lang/reflect/Executable");
    gMethodClsGlobal = findGlobal("java/lang/reflect/Method");
    gConstructorClsGlobal = findGlobal("java/lang/reflect/Constructor");
    gListClsGlobal = findGlobal("java/util/List");
    gSetClsGlobal = findGlobal("java/util/Set");
    gStringClsGlobal = findGlobal("java/lang/String");
    gStringArrayClsGlobal = findGlobal("[Ljava/lang/String;");

    jclass clsClass = CallOrigFindClass(env, "java/lang/Class");
    if (clsClass != nullptr && !env->ExceptionCheck()) {
        // 先解析 Class/ClassLoader 自身反射方法，供可信加载器判定与类名校验复用（零额外 Hook 递归）。
        gClassGetClassLoaderMid = CallOrigGetMethodID(
            env, clsClass, "getClassLoader", "()Ljava/lang/ClassLoader;");
        if (env->ExceptionCheck()) { env->ExceptionClear(); gClassGetClassLoaderMid = nullptr; }
        gClassGetNameMid = CallOrigGetMethodID(
            env, clsClass, "getName", "()Ljava/lang/String;");
        if (env->ExceptionCheck()) { env->ExceptionClear(); gClassGetNameMid = nullptr; }

        if ((feat & kFeatClassLoad) != 0) {
            gClassForName1Mid = CallOrigGetStaticMethodID(
                env, clsClass, "forName", "(Ljava/lang/String;)Ljava/lang/Class;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gClassForName1Mid = nullptr; }
            gClassForName3Mid = CallOrigGetStaticMethodID(
                env, clsClass, "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gClassForName3Mid = nullptr; }
        }
        if ((feat & kFeatGetArtMethod) != 0) {
            gClassGetDeclaredMethodMid = CallOrigGetMethodID(
                env, clsClass, "getDeclaredMethod",
                "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gClassGetDeclaredMethodMid = nullptr; }
        }
        if ((feat & kFeatAccessFlags) != 0) {
            gClassGetDeclaredFieldMid = CallOrigGetMethodID(
                env, clsClass, "getDeclaredField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gClassGetDeclaredFieldMid = nullptr; }
        }
        env->DeleteLocalRef(clsClass);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }

    jclass loaderCls = CallOrigFindClass(env, "java/lang/ClassLoader");
    if (loaderCls != nullptr && !env->ExceptionCheck()) {
        gLoaderGetNameMid = CallOrigGetMethodID(
            env, loaderCls, "getName", "()Ljava/lang/String;");
        if (env->ExceptionCheck()) { env->ExceptionClear(); gLoaderGetNameMid = nullptr; }
        gLoaderGetParentMid = CallOrigGetMethodID(
            env, loaderCls, "getParent", "()Ljava/lang/ClassLoader;");
        if (env->ExceptionCheck()) { env->ExceptionClear(); gLoaderGetParentMid = nullptr; }
        if ((feat & kFeatClassLoad) != 0) {
            gClassLoaderLoadClass1Mid = CallOrigGetMethodID(
                env, loaderCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gClassLoaderLoadClass1Mid = nullptr; }
            gClassLoaderLoadClass2Mid = CallOrigGetMethodID(
                env, loaderCls, "loadClass", "(Ljava/lang/String;Z)Ljava/lang/Class;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gClassLoaderLoadClass2Mid = nullptr; }
        }
        env->DeleteLocalRef(loaderCls);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }

    if ((feat & kFeatSettingsSecure) != 0) {
        jclass settingsCls = CallOrigFindClass(env, "android/provider/Settings$Secure");
        if (settingsCls != nullptr && !env->ExceptionCheck()) {
            gSettingsSecureGetStringMid = CallOrigGetStaticMethodID(
                env, settingsCls, "getString",
                "(Landroid/content/ContentResolver;Ljava/lang/String;)Ljava/lang/String;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gSettingsSecureGetStringMid = nullptr; }
            gSettingsSecureGetStringForUserMid = CallOrigGetStaticMethodID(
                env, settingsCls, "getStringForUser",
                "(Landroid/content/ContentResolver;Ljava/lang/String;I)Ljava/lang/String;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gSettingsSecureGetStringForUserMid = nullptr; }
            env->DeleteLocalRef(settingsCls);
        } else if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }

    if ((feat & kFeatProxy) != 0) {
        jclass proxyCls = CallOrigFindClass(env, "java/lang/reflect/Proxy");
        if (proxyCls != nullptr && !env->ExceptionCheck()) {
            gProxyGetInvocationHandlerMid = CallOrigGetStaticMethodID(
                env, proxyCls, "getInvocationHandler",
                "(Ljava/lang/Object;)Ljava/lang/reflect/InvocationHandler;");
            if (env->ExceptionCheck()) { env->ExceptionClear(); gProxyGetInvocationHandlerMid = nullptr; }
            env->DeleteLocalRef(proxyCls);
        } else if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
}

/**
 * @brief 读取 JNI 钩子启用位掩码（`persist.sys.wxh.jni`，向后兼容 `0..7`）。
 *
 * 位掩码语义：`bit0`=FindClass，`bit1`=Get*ID/Field，`bit2`=Call*ObjectMethod*。
 * 此前 `sub_6408A0` 链路上 `GetObjectClass` 收到 `-3`（`0xFFFFFFFD`）的崩溃，根因是
 * `setAttestationChallenge` 短路直接返回入参 `obj` 导致 JNI 局部引用别名释放（已通过
 * `env->NewLocalRef(obj)` 修复）。
 *
 * @return 位掩码（`0..7`，默认 `7`）。
 */
int GetJniHookMask() {
    static int cached = 7;
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        char buf[PROP_VALUE_MAX]{};
        const int n = __system_property_get("persist.sys.wxh.jni", buf);
        cached = wxh_core::ParseJniHookMask(buf, n);
    });
    return cached;
}

/**
 * @brief 安装进程级 JNI 函数表钩子（跳过模块自身进程，并支持按位独立开关及第三方槽位链式共存）。
 * @param env 当前线程 JNI 环境。
 */
void InstallJniHooks(JNIEnv *env) {
    if (env == nullptr || gIsSelfApp) return;
    if (gJniHooksInstalled.exchange(true, std::memory_order_acq_rel)) return;
    void **table = *reinterpret_cast<void ***>(env);
    if (table == nullptr) return;

#ifdef WXH_ENABLE_LOG
    char logTag[sizeof(kObfLogTag.data) + 1]{};
    kObfLogTag.Decode(logTag);
#endif
    const int hookMask = GetJniHookMask();
#ifdef WXH_ENABLE_LOG
    __android_log_print(ANDROID_LOG_INFO, logTag,
                        "JNI 钩子位掩码=%d feat=0x%x (bit0=FindClass bit1=GetID bit2=CallObject)",
                        hookMask, GetJniFeatureMask());
#endif
    if (hookMask == 0) return;

    void *old = nullptr;

    // 1) FindClass（slot 6）：受 bit0 与 kFeatXposedBridge 控制；失败时不阻塞后续 bit1/bit2 安装。
    if ((hookMask & 1) != 0 && (GetJniFeatureMask() & kFeatXposedBridge) != 0) {
        if (WriteGotSlot(&table[6], reinterpret_cast<void *>(HookedFindClass), &old)) {
            orig_find_class = reinterpret_cast<jclass (*)(JNIEnv *, const char *)>(old);
#ifdef WXH_ENABLE_LOG
            __android_log_print(ANDROID_LOG_INFO, logTag, "JNI FindClass 拦截已安装 (slot=6)");
#endif
        } else {
#ifdef WXH_ENABLE_LOG
            __android_log_print(ANDROID_LOG_WARN, logTag, "JNI FindClass 钩子安装失败 (slot=6)");
#endif
        }
    }

    // 2) 预解析 attestation 与全量反射/设置/代理方法 ID —— 必须在 Get*ID 与 Call*ObjectMethod 改写之前完成。
    gAttestChallengeMid = ResolveAttestChallengeMid(env);
    ResolveJniTargetIds(env);
#ifdef WXH_ENABLE_LOG
    __android_log_print(
        ANDROID_LOG_INFO,
        logTag,
        "KeyAttestation challenge 拦截: mid=%d forName=%d/%d loadClass=%d/%d settings=%d/%d",
        gAttestChallengeMid != nullptr ? 1 : 0,
        gClassForName1Mid != nullptr ? 1 : 0,
        gClassForName3Mid != nullptr ? 1 : 0,
        gClassLoaderLoadClass1Mid != nullptr ? 1 : 0,
        gClassLoaderLoadClass2Mid != nullptr ? 1 : 0,
        gSettingsSecureGetStringMid != nullptr ? 1 : 0,
        gSettingsSecureGetStringForUserMid != nullptr ? 1 : 0);
#endif

    // 3) GetStaticFieldID / GetMethodID / GetFieldID / GetStaticMethodID（slot 144/33/94/113）。
    if ((hookMask & 2) != 0) {
        if ((GetJniFeatureMask() & kFeatXposedBridge) != 0) {
            if (WriteGotSlot(&table[144], reinterpret_cast<void *>(HookedGetStaticFieldID), &old)) {
                orig_get_static_field_id =
                    reinterpret_cast<jfieldID (*)(JNIEnv *, jclass, const char *, const char *)>(old);
#ifdef WXH_ENABLE_LOG
                __android_log_print(ANDROID_LOG_INFO, logTag, "JNI GetStaticFieldID 拦截已安装 (slot=144)");
#endif
            } else {
#ifdef WXH_ENABLE_LOG
                __android_log_print(ANDROID_LOG_WARN, logTag, "JNI GetStaticFieldID 钩子安装失败 (slot=144)");
#endif
            }
        }
        if (WriteGotSlot(&table[33], reinterpret_cast<void *>(HookedGetMethodID), &old)) {
            orig_get_method_id =
                reinterpret_cast<jmethodID (*)(JNIEnv *, jclass, const char *, const char *)>(old);
        }
        if (WriteGotSlot(&table[94], reinterpret_cast<void *>(HookedGetFieldID), &old)) {
            orig_get_field_id =
                reinterpret_cast<jfieldID (*)(JNIEnv *, jclass, const char *, const char *)>(old);
        }
        if (WriteGotSlot(&table[113], reinterpret_cast<void *>(HookedGetStaticMethodID), &old)) {
            orig_get_static_method_id =
                reinterpret_cast<jmethodID (*)(JNIEnv *, jclass, const char *, const char *)>(old);
        }
#ifdef WXH_ENABLE_LOG
        __android_log_print(ANDROID_LOG_INFO, logTag,
                            "JNI Get*ID 拦截已安装 (slot=33/94/113: %d/%d/%d)",
                            orig_get_method_id != nullptr ? 1 : 0,
                            orig_get_field_id != nullptr ? 1 : 0,
                            orig_get_static_method_id != nullptr ? 1 : 0);
#endif
    }

    // 4) CallObjectMethod 与 CallStaticObjectMethod 三兄弟（slot 34/35/36 与 114/115/116）。
    if ((hookMask & 4) != 0) {
        if (WriteGotSlot(&table[35], reinterpret_cast<void *>(HookedCallObjectMethodV), &old)) {
            orig_call_object_method_v =
                reinterpret_cast<jobject (*)(JNIEnv *, jobject, jmethodID, va_list)>(old);
        }
        if (WriteGotSlot(&table[36], reinterpret_cast<void *>(HookedCallObjectMethodA), &old)) {
            orig_call_object_method_a =
                reinterpret_cast<jobject (*)(JNIEnv *, jobject, jmethodID, const jvalue *)>(old);
        }
        if (orig_call_object_method_v == nullptr) {
            orig_call_object_method_v =
                reinterpret_cast<jobject (*)(JNIEnv *, jobject, jmethodID, va_list)>(table[35]);
        }

        // 若槽位 34 仍指向 libart.so，直接走轻量 C++ 变参转发；若已被第三方模块改写，则挂裸汇编链式跳板保活。
        void *slot34Target = reinterpret_cast<void *>(HookedCallObjectMethod);
#if defined(__aarch64__)
        void *cur34 = table[34];
        if (cur34 != nullptr && !IsArtSymbolAddr(cur34, reinterpret_cast<void *>(orig_call_object_method_v))) {
            gOrigCallObjectMethodRaw = cur34;
            slot34Target = reinterpret_cast<void *>(HookedCallObjectMethodChain);
        }
#endif
        if (WriteGotSlot(&table[34], slot34Target, &old)) {
            if (gOrigCallObjectMethodRaw == nullptr) gOrigCallObjectMethodRaw = old;
#ifdef WXH_ENABLE_LOG
            __android_log_print(ANDROID_LOG_INFO, logTag,
                                "JNI CallObjectMethod 拦截已安装 (slot=34/35/36 chain=%d)",
                                slot34Target != reinterpret_cast<void *>(HookedCallObjectMethod) ? 1 : 0);
#endif
        }

        if (WriteGotSlot(&table[115], reinterpret_cast<void *>(HookedCallStaticObjectMethodV), &old)) {
            orig_call_static_object_method_v =
                reinterpret_cast<jobject (*)(JNIEnv *, jclass, jmethodID, va_list)>(old);
        }
        if (WriteGotSlot(&table[116], reinterpret_cast<void *>(HookedCallStaticObjectMethodA), &old)) {
            orig_call_static_object_method_a =
                reinterpret_cast<jobject (*)(JNIEnv *, jclass, jmethodID, const jvalue *)>(old);
        }
        if (orig_call_static_object_method_v == nullptr) {
            orig_call_static_object_method_v =
                reinterpret_cast<jobject (*)(JNIEnv *, jclass, jmethodID, va_list)>(table[115]);
        }

        void *slot114Target = reinterpret_cast<void *>(HookedCallStaticObjectMethod);
#if defined(__aarch64__)
        void *cur114 = table[114];
        if (cur114 != nullptr &&
            !IsArtSymbolAddr(cur114, reinterpret_cast<void *>(orig_call_static_object_method_v))) {
            gOrigCallStaticObjectMethodRaw = cur114;
            slot114Target = reinterpret_cast<void *>(HookedCallStaticObjectMethodChain);
        }
#endif
        if (WriteGotSlot(&table[114], slot114Target, &old)) {
            if (gOrigCallStaticObjectMethodRaw == nullptr) gOrigCallStaticObjectMethodRaw = old;
#ifdef WXH_ENABLE_LOG
            __android_log_print(ANDROID_LOG_INFO, logTag,
                                "JNI CallStaticObjectMethod 拦截已安装 (slot=114/115/116 chain=%d)",
                                slot114Target != reinterpret_cast<void *>(HookedCallStaticObjectMethod) ? 1 : 0);
#endif
        }
    }
}

/** @brief 延迟 PLT 绑定统计。 */
struct LatePatchContext {
    const char *nameSubstr;
    size_t patched;
    size_t already;
    size_t noBackup;
};

/**
 * @brief 计算 `dl_phdr_info` 对应共享库在内存中的 `[soStart, soEnd)` 地址跨度（基于 `PT_LOAD`）。
 */
inline void ComputeSharedObjectRange(
    const struct dl_phdr_info *info, uintptr_t *outStart, uintptr_t *outEnd) {
    uintptr_t minAddr = UINTPTR_MAX;
    uintptr_t maxAddr = 0;
    const uintptr_t base = static_cast<uintptr_t>(info->dlpi_addr);
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type != PT_LOAD) continue;
        const uintptr_t segStart = base + info->dlpi_phdr[i].p_vaddr;
        const uintptr_t segEnd = segStart + info->dlpi_phdr[i].p_memsz;
        if (segStart < minAddr) minAddr = segStart;
        if (segEnd > maxAddr) maxAddr = segEnd;
    }
    *outStart = minAddr;
    *outEnd = maxAddr;
}

/**
 * @brief `dl_iterate_phdr` 回调：按符号名改写目标库的 `R_AARCH64_JUMP_SLOT` GOT 槽，并正确区分未解析 `.plt` 桩与外部旧值。
 */
int LatePatchPhdrCallback(struct dl_phdr_info *info, size_t, void *data) {
    auto *ctx = static_cast<LatePatchContext *>(data);
    if (ctx == nullptr || info == nullptr || info->dlpi_name == nullptr) return 0;
    if (std::strstr(info->dlpi_name, ctx->nameSubstr) == nullptr) return 0;

    const uintptr_t base = static_cast<uintptr_t>(info->dlpi_addr);
    uintptr_t soStart = UINTPTR_MAX;
    uintptr_t soEnd = 0;
    ComputeSharedObjectRange(info, &soStart, &soEnd);

    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type != PT_DYNAMIC) continue;
        const auto *dyn = reinterpret_cast<const ElfW(Dyn) *>(base + info->dlpi_phdr[i].p_vaddr);
        const ElfW(Sym) *symtab = nullptr;
        const char *strtab = nullptr;
        const ElfW(Rela) *jmprel = nullptr;
        size_t pltrelsz = 0;
        size_t relaent = sizeof(ElfW(Rela));
        for (const ElfW(Dyn) *d = dyn; d->d_tag != DT_NULL; ++d) {
            switch (d->d_tag) {
                case DT_SYMTAB:
                    symtab = reinterpret_cast<const ElfW(Sym) *>(base + d->d_un.d_ptr);
                    break;
                case DT_STRTAB:
                    strtab = reinterpret_cast<const char *>(base + d->d_un.d_ptr);
                    break;
                case DT_JMPREL:
                    jmprel = reinterpret_cast<const ElfW(Rela) *>(base + d->d_un.d_ptr);
                    break;
                case DT_PLTRELSZ:
                    pltrelsz = static_cast<size_t>(d->d_un.d_val);
                    break;
                case DT_RELAENT:
                    relaent = static_cast<size_t>(d->d_un.d_val);
                    break;
                default:
                    break;
            }
        }
        if (symtab == nullptr || strtab == nullptr || jmprel == nullptr || pltrelsz == 0) break;

        const size_t stride = relaent != 0 ? relaent : sizeof(ElfW(Rela));
        const size_t count = pltrelsz / stride;
        for (size_t k = 0; k < count; ++k) {
            const auto *rela = reinterpret_cast<const ElfW(Rela) *>(
                reinterpret_cast<const char *>(jmprel) + k * stride);
            if (ELF64_R_TYPE(rela->r_info) != R_AARCH64_JUMP_SLOT) continue;
            const size_t symIndex = static_cast<size_t>(ELF64_R_SYM(rela->r_info));
            const char *name = strtab + symtab[symIndex].st_name;
            const LateHookBinding *binding = LookupLateHookBinding(name);
            if (binding == nullptr) continue;

            auto **slot = reinterpret_cast<void **>(base + rela->r_offset);
            void *curSlot = *slot;
            if (curSlot == binding->replacement) {
                ++ctx->already;
                continue;
            }

            const uintptr_t curAddr = reinterpret_cast<uintptr_t>(curSlot);
            const bool isPltStub = (curSlot == nullptr) || (curAddr >= soStart && curAddr < soEnd);
            if (binding->origSlot != nullptr && *binding->origSlot == nullptr) {
                void *real = !isPltStub ? curSlot
                                        : (orig_dlsym != nullptr ? orig_dlsym(RTLD_DEFAULT, name)
                                                                 : dlsym(RTLD_DEFAULT, name));
                if (real == nullptr || real == binding->replacement) {
                    ++ctx->noBackup;
                    continue;
                }
                *binding->origSlot = real;
            }
            void *old = nullptr;
            if (!WriteGotSlot(slot, binding->replacement, &old)) {
                ++ctx->noBackup;
                continue;
            }
            if (binding->origSlot != nullptr && *binding->origSlot == nullptr &&
                old != nullptr && old != binding->replacement) {
                const uintptr_t oldAddr = reinterpret_cast<uintptr_t>(old);
                if (oldAddr < soStart || oldAddr >= soEnd) {
                    *binding->origSlot = old;
                }
            }
            ++ctx->patched;
#ifdef WXH_ENABLE_LOG
            __android_log_print(ANDROID_LOG_INFO, kLogTag, "晚加载 PLT 改写符号: %s", name);
#endif
        }
        break;
    }
    return 1; // 已命中目标库，停止遍历
}

/**
 * @brief 为晚加载的动态库自行安装 PLT 拦截（替代已失效的 Zygisk `pltHookRegister`）。
 * @param nameSubstr 库路径子串。
 */
void PatchLateLibraryPlt(const char *nameSubstr) {
    if (nameSubstr == nullptr) return;
    LatePatchContext ctx{nameSubstr, 0, 0, 0};
    (void)dl_iterate_phdr(LatePatchPhdrCallback, &ctx);
#ifdef WXH_ENABLE_LOG
    if (ctx.patched > 0 || ctx.noBackup > 0) {
        __android_log_print(ANDROID_LOG_INFO, kLogTag,
                            "晚加载库 PLT 绑定: lib=%s 改写=%zu 已存在=%zu 跳过=%zu", nameSubstr,
                            ctx.patched, ctx.already, ctx.noBackup);
    }
#else
    (void)ctx.patched;
    (void)ctx.already;
    (void)ctx.noBackup;
#endif
}

/**
 * @brief 集中式、幂等执行 `libwechatnormsg.so` 加载后的全部晚绑定与内联 SVC 修补工作。
 */
void OnWechatNormsgLoaded() {
    static pthread_mutex_t gNormsgLoadMutex = PTHREAD_MUTEX_INITIALIZER;
    PthreadMutexGuard lock(&gNormsgLoadMutex);
    PatchLateLibraryPlt(GetDecodedNormsgSubstr());
    PatchWechatNormsgInlineSvcs();
    RefreshNormsgAddrRangeFromMaps();
    if (gInlinePatchedSiteCount.load(std::memory_order_acquire) > 0 ||
        gNormsgExecRangeCount.load(std::memory_order_acquire) > 0) {
        gNormsgPatched.store(true, std::memory_order_release);
    }
}

/**
 * @brief 判断 `libwechatnormsg.so` 的可执行段是否已映射进当前进程。
 * @return 已映射返回 true。
 */
bool IsWechatNormsgMapped() {
    FILE *fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return false;
    const char *targetLib = GetDecodedNormsgSubstr();
    bool found = false;
    char line[512];
    while (std::fgets(line, sizeof(line), fp) != nullptr) {
        if (std::strstr(line, targetLib) == nullptr) continue;
        const char *space = std::strchr(line, ' ');
        if (space == nullptr || space[0] == '\0' || space[1] == '\0' || space[2] == '\0' ||
            space[3] == '\0' || space[4] == '\0') {
            continue;
        }
        // 只认可执行段（`r-xp`），避免把尚未完成加载的只读映射当成目标。
        if (space[1] == 'r' && space[3] == 'x') {
            found = true;
            break;
        }
    }
    std::fclose(fp);
    return found;
}

/**
 * @brief 内联补丁看门狗线程体（兜底轮询路径）：入口即设置不超过 15 字节的中性线程名。
 */
void *InlinePatchWatchdog(void *) {
    const uint32_t selfTid = static_cast<uint32_t>(syscall(__NR_gettid));
    char neutralName[16]{};
    (void)BuildNeutralThreadNameForTid(selfTid, true, neutralName, sizeof(neutralName));
    neutralName[15] = '\0';
    // 立即消除继承自宿主主线程的 `com.tencent.mm` comm，避免暴露于 `/proc/self/task/*/comm`。
    (void)prctl(PR_SET_NAME, neutralName, 0, 0, 0);

    for (int i = 0; i < 1200; ++i) {
        if (gNormsgPatched.load(std::memory_order_acquire) &&
            gInlinePatchedSiteCount.load(std::memory_order_acquire) > 0) {
            break;
        }
        if (IsWechatNormsgMapped()) {
            OnWechatNormsgLoaded();
            if (gInlinePatchedSiteCount.load(std::memory_order_acquire) > 0) break;
        }
        usleep(500 * 1000);
    }

#ifdef WXH_ENABLE_LOG
    char logTag[sizeof(kObfLogTag.data) + 1]{};
    kObfLogTag.Decode(logTag);
    if (gInlinePatchedSiteCount.load(std::memory_order_acquire) > 0) {
        RunArmSelfCheck(true);
    } else {
        __android_log_print(ANDROID_LOG_WARN, logTag,
                            "内联 SVC 看门狗结束: 未发现可修补的目标库代码段");
    }
#endif
    return nullptr;
}

/**
 * @brief 启动内联补丁看门狗（`pthread_once` 保证每进程仅启动一次）。
 */
void StartInlinePatchWatchdog() {
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        pthread_t thread;
        if (pthread_create(&thread, nullptr, InlinePatchWatchdog, nullptr) == 0) {
            (void)pthread_detach(thread);
        }
    });
}

/** @brief `dl_iterate_phdr` 过滤上下文，用于在枚举 linker 链表时跳过模块及注入框架库。 */
struct FilteredPhdrCtx {
    int (*userCb)(struct dl_phdr_info *, size_t, void *);
    void *userData;
};

/**
 * @brief `dl_iterate_phdr` 过滤回调：跳过路径命中敏感特征词的 SO。
 * @param info 动态库 phdr 信息。
 * @param size 结构体大小。
 * @param data `FilteredPhdrCtx` 指针。
 * @return 过滤命中返回 0 继续枚举，否则透传用户回调返回值。
 */
int FilteredPhdrCallback(struct dl_phdr_info *info, size_t size, void *data) {
    auto *ctx = static_cast<FilteredPhdrCtx *>(data);
    if (ctx == nullptr || ctx->userCb == nullptr) return 0;
    if (info != nullptr && info->dlpi_name != nullptr &&
        ShouldHideText(info->dlpi_name, std::strlen(info->dlpi_name))) {
        return 0;
    }
    return ctx->userCb(info, size, ctx->userData);
}

/**
 * @brief 拦截 `dl_iterate_phdr`：阻止宿主通过 linker `solist` 枚举到敏感共享库。
 */
int HookedDlIteratePhdr(int (*callback)(struct dl_phdr_info *, size_t, void *), void *data) {
    if (gIsSelfApp || !gHideArmed.load(std::memory_order_acquire) || callback == nullptr) {
        return orig_dl_iterate_phdr ? orig_dl_iterate_phdr(callback, data)
                                    : dl_iterate_phdr(callback, data);
    }
    FilteredPhdrCtx ctx{callback, data};
    return orig_dl_iterate_phdr ? orig_dl_iterate_phdr(FilteredPhdrCallback, &ctx)
                                : dl_iterate_phdr(FilteredPhdrCallback, &ctx);
}

thread_local bool tInNormsgPatch = false;

/**
 * @brief 同步处理疑似加载目标加固库后的修补入口（带线程重入防护，保证仅在 `JNI_OnLoad` 前执行一次）。
 * @param filename 被加载库路径或名称。
 * @param handle `dlopen*` 返回的句柄（非空表示映射成功）。
 * @param sourceName 日志用加载器名称（仅诊断模式使用）。
 */
inline void HandlePostDlopenNormsg(const char *filename, void *handle, const char *sourceName) {
    if (handle == nullptr) return;
    if (!gIsSelfApp && !gCfiShadowMapped.load(std::memory_order_acquire)) {
        // 若进程此前尚未创建 [anon:cfi shadow] 而本次 dlopen 首次触发其初始化，在 JNI_OnLoad 前同步补登。
        EnsureSelfCfiShadowUnchecked();
    }
    if (filename == nullptr || tInNormsgPatch) return;
    if (std::strstr(filename, GetDecodedNormsgSubstr()) == nullptr) return;
    tInNormsgPatch = true;
#ifdef WXH_ENABLE_LOG
    __android_log_print(ANDROID_LOG_INFO, kLogTag,
                        "捕获宿主加载 %s (%s)，同步安装晚加载 PLT 与内联 SVC",
                        filename, sourceName);
#else
    (void)sourceName;
#endif
    OnWechatNormsgLoaded();
    tInNormsgPatch = false;
}

/**
 * @brief 拦截 `dlopen`：通过 `__loader_dlopen(..., __builtin_return_address(0))` 保持调用方 linker namespace，
 *        同时阻断敏感模块路径探测并在加载目标加固库后同步刷新拦截。
 */
[[gnu::noinline]] void *HookedDlopen(const char *filename, int flags) {
    const void *callerAddr = __builtin_return_address(0);
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && filename != nullptr &&
        ShouldHideText(filename, std::strlen(filename))) {
        return nullptr;
    }
    auto *loaderFn = gRealLoaderDlopen ? gRealLoaderDlopen : orig_loader_dlopen;
    void *handle = loaderFn ? loaderFn(filename, flags, callerAddr)
                            : (orig_dlopen ? orig_dlopen(filename, flags) : nullptr);
    HandlePostDlopenNormsg(filename, handle, "dlopen");
    return handle;
}

/**
 * @brief 拦截 `android_dlopen_ext`：原样透传调用方 `caller_addr` 至 `__loader_android_dlopen_ext`，
 *        避免破坏系统/厂商/APEX 命名空间。
 */
[[gnu::noinline]] void *HookedAndroidDlopenExt(const char *filename, int flags, const void *extinfo) {
    const void *callerAddr = __builtin_return_address(0);
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && filename != nullptr &&
        ShouldHideText(filename, std::strlen(filename))) {
        return nullptr;
    }
    auto *loaderExtFn = gRealLoaderAndroidDlopenExt ? gRealLoaderAndroidDlopenExt : orig_loader_android_dlopen_ext;
    void *handle = loaderExtFn ? loaderExtFn(filename, flags, extinfo, callerAddr)
                               : (orig_android_dlopen_ext ? orig_android_dlopen_ext(filename, flags, extinfo) : nullptr);
    HandlePostDlopenNormsg(filename, handle, "android_dlopen_ext");
    return handle;
}

/**
 * @brief 拦截 `linker64` 的 `__loader_dlopen`（保留 `caller_addr` 命名空间上下文）。
 */
void *HookedLoaderDlopen(const char *filename, int flags, const void *caller_addr) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && filename != nullptr &&
        ShouldHideText(filename, std::strlen(filename))) {
        return nullptr;
    }
    auto *realFn = orig_loader_dlopen ? orig_loader_dlopen : gRealLoaderDlopen;
    void *handle = realFn ? realFn(filename, flags, caller_addr) : nullptr;
    HandlePostDlopenNormsg(filename, handle, "__loader_dlopen");
    return handle;
}

/**
 * @brief 拦截 `linker64` 的 `__loader_android_dlopen_ext`（精确拦截 `libnativeloader.so` 在 `JNI_OnLoad` 前的加载路径）。
 */
void *HookedLoaderAndroidDlopenExt(
    const char *filename, int flags, const void *extinfo, const void *caller_addr) {
    if (!gIsSelfApp && gHideArmed.load(std::memory_order_acquire) && filename != nullptr &&
        ShouldHideText(filename, std::strlen(filename))) {
        return nullptr;
    }
    auto *realFn = orig_loader_android_dlopen_ext ? orig_loader_android_dlopen_ext : gRealLoaderAndroidDlopenExt;
    void *handle = realFn ? realFn(filename, flags, extinfo, caller_addr) : nullptr;
    HandlePostDlopenNormsg(filename, handle, "__loader_android_dlopen_ext");
    return handle;
}

/**
 * @brief 拦截 `java.lang.Runtime.nativeLoad` 作为同步加载兜底网（若 `dlopen` 层未截获则补扫）。
 */
jstring HookedRuntimeNativeLoad(
    JNIEnv *env, jclass cls, jstring javaFilename, jobject classLoader, jclass caller) {
    jstring ret = orig_runtime_native_load
                      ? orig_runtime_native_load(env, cls, javaFilename, classLoader, caller)
                      : nullptr;
    if (env != nullptr && javaFilename != nullptr && !gIsSelfApp &&
        !gNormsgPatched.load(std::memory_order_acquire)) {
        const char *utf = env->GetStringUTFChars(javaFilename, nullptr);
        if (utf != nullptr) {
            const bool hit = (std::strstr(utf, GetDecodedNormsgSubstr()) != nullptr);
            env->ReleaseStringUTFChars(javaFilename, utf);
            if (hit) {
                OnWechatNormsgLoaded();
            }
        } else if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
    return ret;
}

/** @brief `PatchDlopenTargetLibs` 的遍历上下文。 */
struct DlopenGotPatchCtx {
    uintptr_t selfBase = 0;
    size_t patched = 0;
    size_t already = 0;
};

/**
 * @brief 遍历 `libnativeloader.so`、`libart.so`、`libdl.so`、`libdl_android.so` 的 `DT_JMPREL` 与 `DT_RELA` (`GLOB_DAT`) 拦截加载器。
 */
int PatchDlopenGotPhdrCallback(struct dl_phdr_info *info, size_t, void *data) {
    auto *ctx = static_cast<DlopenGotPatchCtx *>(data);
    if (!ctx || !info || !info->dlpi_name) return 0;
    const uintptr_t base = static_cast<uintptr_t>(info->dlpi_addr);
    if (base == 0 || base == ctx->selfBase) return 0;

    static constexpr auto kLibNativeLoader = MakeObf<0x15>("libnativeloader.so");
    static constexpr auto kLibArt = MakeObf<0x27>("libart.so");
    static constexpr auto kLibDl = MakeObf<0x39>("libdl.so");
    static constexpr auto kLibDlAndroid = MakeObf<0x4B>("libdl_android.so");
    char n0[sizeof(kLibNativeLoader.data) + 1]{};
    char n1[sizeof(kLibArt.data) + 1]{};
    char n2[sizeof(kLibDl.data) + 1]{};
    char n3[sizeof(kLibDlAndroid.data) + 1]{};
    kLibNativeLoader.Decode(n0);
    kLibArt.Decode(n1);
    kLibDl.Decode(n2);
    kLibDlAndroid.Decode(n3);

    if (std::strstr(info->dlpi_name, n0) == nullptr &&
        std::strstr(info->dlpi_name, n1) == nullptr &&
        std::strstr(info->dlpi_name, n2) == nullptr &&
        std::strstr(info->dlpi_name, n3) == nullptr) {
        return 0;
    }

    uintptr_t soStart = UINTPTR_MAX;
    uintptr_t soEnd = 0;
    ComputeSharedObjectRange(info, &soStart, &soEnd);

    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type != PT_DYNAMIC) continue;
        const auto *dyn = reinterpret_cast<const ElfW(Dyn) *>(base + info->dlpi_phdr[i].p_vaddr);
        const ElfW(Sym) *symtab = nullptr;
        const char *strtab = nullptr;
        const ElfW(Rela) *jmprel = nullptr;
        size_t pltrelsz = 0;
        const ElfW(Rela) *rela = nullptr;
        size_t relasz = 0;
        size_t relaent = sizeof(ElfW(Rela));
        for (const ElfW(Dyn) *d = dyn; d->d_tag != DT_NULL; ++d) {
            switch (d->d_tag) {
                case DT_SYMTAB:
                    symtab = reinterpret_cast<const ElfW(Sym) *>(base + d->d_un.d_ptr);
                    break;
                case DT_STRTAB:
                    strtab = reinterpret_cast<const char *>(base + d->d_un.d_ptr);
                    break;
                case DT_JMPREL:
                    jmprel = reinterpret_cast<const ElfW(Rela) *>(base + d->d_un.d_ptr);
                    break;
                case DT_PLTRELSZ:
                    pltrelsz = static_cast<size_t>(d->d_un.d_val);
                    break;
                case DT_RELA:
                    rela = reinterpret_cast<const ElfW(Rela) *>(base + d->d_un.d_ptr);
                    break;
                case DT_RELASZ:
                    relasz = static_cast<size_t>(d->d_un.d_val);
                    break;
                case DT_RELAENT:
                    relaent = static_cast<size_t>(d->d_un.d_val);
                    break;
                default:
                    break;
            }
        }
        if (symtab == nullptr || strtab == nullptr) break;
        const size_t stride = relaent != 0 ? relaent : sizeof(ElfW(Rela));

        auto scanTable = [&](const ElfW(Rela) *table, size_t totalBytes, uint32_t targetType) {
            if (table == nullptr || totalBytes == 0) return;
            const size_t count = totalBytes / stride;
            for (size_t k = 0; k < count; ++k) {
                const auto *r = reinterpret_cast<const ElfW(Rela) *>(
                    reinterpret_cast<const char *>(table) + k * stride);
                if (ELF64_R_TYPE(r->r_info) != targetType) continue;
                const size_t symIndex = static_cast<size_t>(ELF64_R_SYM(r->r_info));
                const char *symName = strtab + symtab[symIndex].st_name;

                void *replacement = nullptr;
                void **origSlot = nullptr;
                if (std::strcmp(symName, "dlopen") == 0) {
                    replacement = reinterpret_cast<void *>(HookedDlopen);
                    origSlot = reinterpret_cast<void **>(&orig_dlopen);
                } else if (std::strcmp(symName, "android_dlopen_ext") == 0) {
                    replacement = reinterpret_cast<void *>(HookedAndroidDlopenExt);
                    origSlot = reinterpret_cast<void **>(&orig_android_dlopen_ext);
                } else if (std::strcmp(symName, "__loader_dlopen") == 0) {
                    replacement = reinterpret_cast<void *>(HookedLoaderDlopen);
                    origSlot = reinterpret_cast<void **>(&orig_loader_dlopen);
                } else if (std::strcmp(symName, "__loader_android_dlopen_ext") == 0) {
                    replacement = reinterpret_cast<void *>(HookedLoaderAndroidDlopenExt);
                    origSlot = reinterpret_cast<void **>(&orig_loader_android_dlopen_ext);
                } else {
                    continue;
                }

                auto **slot = reinterpret_cast<void **>(base + r->r_offset);
                void *curSlot = *slot;
                if (curSlot == replacement) {
                    ++ctx->already;
                    continue;
                }
                const uintptr_t curAddr = reinterpret_cast<uintptr_t>(curSlot);
                const bool isPltStub = (curSlot == nullptr) || (curAddr >= soStart && curAddr < soEnd);
                if (*origSlot == nullptr) {
                    void *real = !isPltStub ? curSlot
                                            : (orig_dlsym ? orig_dlsym(RTLD_DEFAULT, symName)
                                                          : dlsym(RTLD_DEFAULT, symName));
                    if (real == nullptr || real == replacement) continue;
                    *origSlot = real;
                }
                void *old = nullptr;
                if (WriteGotSlot(slot, replacement, &old)) {
                    if (*origSlot == nullptr && old != nullptr && old != replacement) {
                        const uintptr_t oldAddr = reinterpret_cast<uintptr_t>(old);
                        if (oldAddr < soStart || oldAddr >= soEnd) {
                            *origSlot = old;
                        }
                    }
                    ++ctx->patched;
                }
            }
        };

        scanTable(jmprel, pltrelsz, R_AARCH64_JUMP_SLOT);
        scanTable(rela, relasz, R_AARCH64_GLOB_DAT);
        break;
    }
    return 0;
}

/**
 * @brief 直接修补 APEX/ART 动态加载路径的 `DT_JMPREL` 与 `DT_RELA` (`GLOB_DAT`)，确保在 `JNI_OnLoad` 前截获 `wechatnormsg`。
 */
void PatchDlopenTargetLibs() {
    DlopenGotPatchCtx ctx{};
    ctx.selfBase = FindSelfLoadBaseRaw(
        reinterpret_cast<uintptr_t>(&PatchDlopenTargetLibs), QueryPageSizeRaw());
    (void)dl_iterate_phdr(PatchDlopenGotPhdrCallback, &ctx);
    if (ctx.patched > 0 || ctx.already > 0) {
        gDlHookOk.store(true, std::memory_order_release);
    }
#ifdef WXH_ENABLE_LOG
    __android_log_print(ANDROID_LOG_INFO, kLogTag,
                        "dlopen/loader GOT+PLT 修补: patched=%zu already=%zu",
                        ctx.patched, ctx.already);
#endif
}

/**
 * @brief 拦截 `libcore/io/Linux.open` 处理控制路径，并严格清理局部类引用与异常状态。
 */
jobject HookedJniLinuxOpen(JNIEnv *env, jobject thiz, jstring jpath, jint flags, jint mode) {
    if (jpath != nullptr) {
        const char *path = env->GetStringUTFChars(jpath, nullptr);
        if (path != nullptr) {
            const int ctrlFd = TryHandleSignedControlPath(path);
            env->ReleaseStringUTFChars(jpath, path);
            if (ctrlFd >= 0) {
                jclass fdCls = env->FindClass("java/io/FileDescriptor");
                jmethodID ctor =
                    (fdCls && !env->ExceptionCheck()) ? env->GetMethodID(fdCls, "<init>", "()V") : nullptr;
                jfieldID descField = (fdCls && ctor && !env->ExceptionCheck())
                                         ? env->GetFieldID(fdCls, "descriptor", "I")
                                         : nullptr;
                jobject fdObj = nullptr;
                if (fdCls && ctor && descField && !env->ExceptionCheck()) {
                    fdObj = env->NewObject(fdCls, ctor);
                    if (fdObj != nullptr && !env->ExceptionCheck()) {
                        env->SetIntField(fdObj, descField, ctrlFd);
                    }
                }
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    if (fdObj != nullptr) {
                        env->DeleteLocalRef(fdObj);
                        fdObj = nullptr;
                    }
                }
                if (fdCls != nullptr) env->DeleteLocalRef(fdCls);
                if (fdObj != nullptr) return fdObj;
                RemoveMemfdAlias(ctrlFd);
                if (orig_close) (void)orig_close(ctrlFd);
                else (void)syscall(__NR_close, ctrlFd);
            }
        }
    }
    return orig_jni_linux_open ? orig_jni_linux_open(env, thiz, jpath, flags, mode) : nullptr;
}

/**
 * @brief 判断给定 `.so` 映射路径是否应跳过全局 PLT Hook。
 *
 * 跳过厂商硬件 HAL 库（`/vendor/`、`/odm/` 等，如 Vulkan/EGL/Gralloc/SnapAlloc 驱动）与 Bionic 核心运行库自身
 * （`libc.so`/`libdl.so`/`libdl_android.so`/`linker64`），避免干扰图形渲染管线或引发底层自递归；
 * 对 `libdl*`/`libnativeloader`/`libart` 的加载器拦截仍由 `PatchDlopenTargetLibs()` 精准覆盖。
 *
 * @param path `/proc/self/maps` 解析出的共享库路径。
 * @return 应跳过返回 true。
 */
bool ShouldSkipPltHookTargetPath(const char *path) {
    if (!path || path[0] == '\0') return true;
    if (std::strncmp(path, "/vendor/", 8) == 0 ||
        std::strncmp(path, "/odm/", 5) == 0 ||
        std::strncmp(path, "/vendor_dlkm/", 13) == 0 ||
        std::strncmp(path, "/odm_dlkm/", 10) == 0) {
        return true;
    }
    if (EndsWithIgnoreCase(path, "/libc.so") ||
        EndsWithIgnoreCase(path, "/libdl.so") ||
        EndsWithIgnoreCase(path, "/libdl_android.so") ||
        EndsWithIgnoreCase(path, "/linker64")) {
        return true;
    }
    return false;
}

/**
 * @brief 注册已映射共享库的 PLT Hook 并提交；在模块自身进程仅安装绑定验签所需的最小 `open/openat/close` 集合。
 * @param api Zygisk API 指针。
 */
void RegisterPltHooks(zygisk::Api *api) {
    if (!api) return;

    // 进程内已注册过的库（dev:ino）：重复注册会把 orig_* 回写成我们自己的 Hook，导致自递归。
    // 使用 mmap 按需分配去重表而非静态 16KB .bss 数组，压缩模块虚拟地址跨度（兼容热更新/16KB 页预留区）。
    struct LibIdentity { dev_t dev; ino_t ino; };
    constexpr size_t kMaxHookedLibs = 1024;
    constexpr size_t kFallbackHookedLibs = 64;
    static LibIdentity gFallbackLibs[kFallbackHookedLibs]{};
    static LibIdentity *gHookedLibs = nullptr;
    static size_t gHookedLibCap = 0;
    static size_t gHookedLibCount = 0;
    static pthread_mutex_t hookMutex = PTHREAD_MUTEX_INITIALIZER;
    PthreadMutexGuard lock(&hookMutex);
    if (gHookedLibs == nullptr) {
        void *mem = mmap(nullptr, kMaxHookedLibs * sizeof(LibIdentity), PROT_READ | PROT_WRITE,
                         MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (mem != MAP_FAILED) {
            gHookedLibs = static_cast<LibIdentity *>(mem);
            gHookedLibCap = kMaxHookedLibs;
        } else {
            gHookedLibs = gFallbackLibs;
            gHookedLibCap = kFallbackHookedLibs;
        }
    }

    // 解析当前模块自身的 (dev, ino)，避免在 memory_type=0 文件映射模式下把本模块自身纳入 PLT Hook 引发自递归。
    dev_t selfDev = 0;
    ino_t selfIno = 0;
    const uintptr_t selfFnAddr = reinterpret_cast<uintptr_t>(&RegisterPltHooks);
    if (FILE *selfFp = std::fopen("/proc/self/maps", "r")) {
        char selfLine[512];
        while (std::fgets(selfLine, sizeof(selfLine), selfFp) != nullptr) {
            unsigned long sAddr = 0, eAddr = 0;
            unsigned int sMaj = 0, sMin = 0;
            unsigned long long sIno = 0;
            if (std::sscanf(selfLine, "%lx-%lx %*4s %*x %x:%x %llu",
                            &sAddr, &eAddr, &sMaj, &sMin, &sIno) == 5 &&
                selfFnAddr >= static_cast<uintptr_t>(sAddr) &&
                selfFnAddr < static_cast<uintptr_t>(eAddr)) {
                selfDev = makedev(sMaj, sMin);
                selfIno = static_cast<ino_t>(sIno);
                break;
            }
        }
        std::fclose(selfFp);
    }

    FILE *fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return;

#ifdef WXH_ENABLE_LOG
    size_t newlyRegistered = 0;
#endif
    char line[512];
    while (std::fgets(line, sizeof(line), fp) != nullptr && gHookedLibCount < gHookedLibCap) {
        unsigned int major = 0, minor = 0;
        unsigned long long ino = 0;
        char path[256]{};
        if (std::sscanf(line, "%*x-%*x %*4s %*x %x:%x %llu %255s", &major, &minor, &ino, path) == 4) {
            if (ino == 0) continue;
            if (!std::strstr(path, ".so")) continue;
            const dev_t dev = makedev(major, minor);
            const ino_t inode = static_cast<ino_t>(ino);
            // 跳过本模块自身、厂商 HAL/Bionic 核心运行库以及命中隐藏词表的框架库，防止自递归或误伤渲染/框架。
            if ((selfIno != 0 && dev == selfDev && inode == selfIno) ||
                ShouldSkipPltHookTargetPath(path) ||
                ShouldHideText(path, std::strlen(path))) {
                continue;
            }
            bool dup = false;
            for (size_t i = 0; i < gHookedLibCount; ++i) {
                if (gHookedLibs[i].dev == dev && gHookedLibs[i].ino == inode) { dup = true; break; }
            }
            if (dup) continue;
            gHookedLibs[gHookedLibCount++] = {dev, inode};
#ifdef WXH_ENABLE_LOG
            ++newlyRegistered;
#endif

            api->pltHookRegister(dev, inode, "open", reinterpret_cast<void *>(HookedOpen),
                                 reinterpret_cast<void **>(&orig_open));
            api->pltHookRegister(dev, inode, "open64", reinterpret_cast<void *>(HookedOpen),
                                 reinterpret_cast<void **>(&orig_open));
            // 独立入口与独立原指针绑定 fortified __open_2，避免覆盖 orig_open 后在带 O_CREAT 调用时触发 Bionic fortify abort。
            api->pltHookRegister(dev, inode, "__open_2", reinterpret_cast<void *>(HookedOpen2),
                                 reinterpret_cast<void **>(&orig_open_2));
            api->pltHookRegister(dev, inode, "openat", reinterpret_cast<void *>(HookedOpenat),
                                 reinterpret_cast<void **>(&orig_openat));
            api->pltHookRegister(dev, inode, "openat64", reinterpret_cast<void *>(HookedOpenat),
                                 reinterpret_cast<void **>(&orig_openat));
            api->pltHookRegister(dev, inode, "__openat", reinterpret_cast<void *>(HookedOpenat),
                                 reinterpret_cast<void **>(&orig_openat));
            api->pltHookRegister(dev, inode, "__openat_2", reinterpret_cast<void *>(HookedOpenat2),
                                 reinterpret_cast<void **>(&orig_openat_2));
            api->pltHookRegister(dev, inode, "close", reinterpret_cast<void *>(HookedClose),
                                 reinterpret_cast<void **>(&orig_close));
            // 模块自身界面进程 (com.mfxiao.wxhelper) 仅需要签名控制通道与句柄关闭钩子，
            // 严禁对其安装 dlopen/dlsym/stat/read/属性等宿主隐藏钩子，确保零渲染干扰。
            if (gIsSelfApp) {
                continue;
            }
            api->pltHookRegister(dev, inode, "faccessat", reinterpret_cast<void *>(HookedFaccessat),
                                 reinterpret_cast<void **>(&orig_faccessat));
            api->pltHookRegister(dev, inode, "access", reinterpret_cast<void *>(HookedAccess),
                                 reinterpret_cast<void **>(&orig_access));
            api->pltHookRegister(dev, inode, "fopen", reinterpret_cast<void *>(HookedFopen),
                                 reinterpret_cast<void **>(&orig_fopen));
            api->pltHookRegister(dev, inode, "popen", reinterpret_cast<void *>(HookedPopen),
                                 reinterpret_cast<void **>(&orig_popen));
            api->pltHookRegister(dev, inode, "readlinkat", reinterpret_cast<void *>(HookedReadlinkat),
                                 reinterpret_cast<void **>(&orig_readlinkat));
            api->pltHookRegister(dev, inode, "readlink", reinterpret_cast<void *>(HookedReadlink),
                                 reinterpret_cast<void **>(&orig_readlink));
            api->pltHookRegister(dev, inode, "stat", reinterpret_cast<void *>(HookedStat),
                                 reinterpret_cast<void **>(&orig_stat));
            api->pltHookRegister(dev, inode, "stat64", reinterpret_cast<void *>(HookedStat),
                                 reinterpret_cast<void **>(&orig_stat));
            api->pltHookRegister(dev, inode, "lstat", reinterpret_cast<void *>(HookedLstat),
                                 reinterpret_cast<void **>(&orig_lstat));
            api->pltHookRegister(dev, inode, "lstat64", reinterpret_cast<void *>(HookedLstat),
                                 reinterpret_cast<void **>(&orig_lstat));
            api->pltHookRegister(dev, inode, "fstatat", reinterpret_cast<void *>(HookedFstatat),
                                 reinterpret_cast<void **>(&orig_fstatat));
            api->pltHookRegister(dev, inode, "fstatat64", reinterpret_cast<void *>(HookedFstatat),
                                 reinterpret_cast<void **>(&orig_fstatat));
            api->pltHookRegister(dev, inode, "fstat", reinterpret_cast<void *>(HookedFstat),
                                 reinterpret_cast<void **>(&orig_fstat));
            api->pltHookRegister(dev, inode, "fstat64", reinterpret_cast<void *>(HookedFstat),
                                 reinterpret_cast<void **>(&orig_fstat));
            api->pltHookRegister(dev, inode, "statfs", reinterpret_cast<void *>(HookedStatfs),
                                 reinterpret_cast<void **>(&orig_statfs));
            api->pltHookRegister(dev, inode, "fstatfs", reinterpret_cast<void *>(HookedFstatfs),
                                 reinterpret_cast<void **>(&orig_fstatfs));
            api->pltHookRegister(dev, inode, "dup", reinterpret_cast<void *>(HookedDup),
                                 reinterpret_cast<void **>(&orig_dup));
            api->pltHookRegister(dev, inode, "dup2", reinterpret_cast<void *>(HookedDup2),
                                 reinterpret_cast<void **>(&orig_dup2));
            api->pltHookRegister(dev, inode, "dup3", reinterpret_cast<void *>(HookedDup3),
                                 reinterpret_cast<void **>(&orig_dup3));
            api->pltHookRegister(dev, inode, "read", reinterpret_cast<void *>(HookedRead),
                                 reinterpret_cast<void **>(&orig_read));
            api->pltHookRegister(dev, inode, "pread64", reinterpret_cast<void *>(HookedPread64),
                                 reinterpret_cast<void **>(&orig_pread64));
            api->pltHookRegister(dev, inode, "pread", reinterpret_cast<void *>(HookedPread64),
                                 reinterpret_cast<void **>(&orig_pread64));
            api->pltHookRegister(dev, inode, "opendir", reinterpret_cast<void *>(HookedOpendir),
                                 reinterpret_cast<void **>(&orig_opendir));
            api->pltHookRegister(dev, inode, "readdir", reinterpret_cast<void *>(HookedReaddir),
                                 reinterpret_cast<void **>(&orig_readdir));
            api->pltHookRegister(dev, inode, "readdir64", reinterpret_cast<void *>(HookedReaddir64),
                                 reinterpret_cast<void **>(&orig_readdir64));
            api->pltHookRegister(dev, inode, "getdents64", reinterpret_cast<void *>(HookedGetdents64),
                                 reinterpret_cast<void **>(&orig_getdents64));
            api->pltHookRegister(dev, inode, "dlsym", reinterpret_cast<void *>(HookedDlsym),
                                 reinterpret_cast<void **>(&orig_dlsym));
            api->pltHookRegister(dev, inode, "dlvsym", reinterpret_cast<void *>(HookedDlvsym),
                                 reinterpret_cast<void **>(&orig_dlvsym));
            api->pltHookRegister(dev, inode, "__system_property_get",
                                 reinterpret_cast<void *>(HookedSystemPropertyGet),
                                 reinterpret_cast<void **>(&orig_system_property_get));
            api->pltHookRegister(dev, inode, "__system_property_find",
                                 reinterpret_cast<void *>(HookedSystemPropertyFind),
                                 reinterpret_cast<void **>(&orig_system_property_find));
            api->pltHookRegister(dev, inode, "__system_property_read",
                                 reinterpret_cast<void *>(HookedPropRead),
                                 reinterpret_cast<void **>(&orig_prop_read));
            api->pltHookRegister(dev, inode, "__system_property_read_callback",
                                 reinterpret_cast<void *>(HookedPropReadCallback),
                                 reinterpret_cast<void **>(&orig_prop_read_callback));
            api->pltHookRegister(dev, inode, "dlopen", reinterpret_cast<void *>(HookedDlopen),
                                 reinterpret_cast<void **>(&orig_dlopen));
            api->pltHookRegister(dev, inode, "android_dlopen_ext", reinterpret_cast<void *>(HookedAndroidDlopenExt),
                                 reinterpret_cast<void **>(&orig_android_dlopen_ext));
            api->pltHookRegister(dev, inode, "__loader_dlopen", reinterpret_cast<void *>(HookedLoaderDlopen),
                                 reinterpret_cast<void **>(&orig_loader_dlopen));
            api->pltHookRegister(dev, inode, "__loader_android_dlopen_ext",
                                 reinterpret_cast<void *>(HookedLoaderAndroidDlopenExt),
                                 reinterpret_cast<void **>(&orig_loader_android_dlopen_ext));
            api->pltHookRegister(dev, inode, "dl_iterate_phdr", reinterpret_cast<void *>(HookedDlIteratePhdr),
                                 reinterpret_cast<void **>(&orig_dl_iterate_phdr));
        }
    }
    std::fclose(fp);
    const bool committed = api->pltHookCommit();
    if (committed) {
        gPltHooksOk.store(true, std::memory_order_release);
    }
    if (orig_dlopen != nullptr || orig_android_dlopen_ext != nullptr ||
        orig_loader_dlopen != nullptr || orig_loader_android_dlopen_ext != nullptr) {
        gDlHookOk.store(true, std::memory_order_release);
    }
#ifdef WXH_ENABLE_LOG
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "PLT Hook 提交完成: 新增 libs=%zu 累计=%zu committed=%d",
        newlyRegistered,
        gHookedLibCount,
        committed ? 1 : 0);
#endif
}

/** @brief 非目标进程自卸载计划（16 字节 POD 结构体，AArch64 下通过 `x0`/`x1` 返回，不触发栈保护）。 */
struct UnmapSelfPlan {
    uintptr_t start;
    size_t len;
};

/**
 * @brief 在非目标进程中计算当前模块精确映射区间并擦除 ELF 头，供调用方尾调用 `libc.so` 的 `munmap`。
 * @return 包含待卸载起始地址与长度的 `UnmapSelfPlan`。
 */
[[gnu::noinline]] UnmapSelfPlan PrepareUnmapSelfPlan() {
    UnmapSelfPlan plan{0, 0};
#if defined(__aarch64__)
    const uintptr_t selfAddr = reinterpret_cast<uintptr_t>(&PrepareUnmapSelfPlan);
    FILE *fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return plan;

    uintptr_t rxStart = 0;
    uintptr_t rxEnd = 0;
    char line[512];
    while (std::fgets(line, sizeof(line), fp) != nullptr) {
        unsigned long startUl = 0;
        unsigned long endUl = 0;
        char perms[8]{};
        unsigned long long ino = 0;
        char path[64]{};
        const int parsed = std::sscanf(
            line, "%lx-%lx %7s %*x %*x:%*x %llu %63s",
            &startUl, &endUl, perms, &ino, path);
        if (parsed < 4) continue;

        const uintptr_t start = static_cast<uintptr_t>(startUl);
        const uintptr_t end = static_cast<uintptr_t>(endUl);
        if (perms[0] == 'r' && perms[2] == 'x' &&
            selfAddr >= start && selfAddr < end) {
            rxStart = start;
            rxEnd = end;
            break;
        }
    }
    std::fclose(fp);

    if (rxStart == 0 || rxEnd <= rxStart) return plan;
    if (*reinterpret_cast<const volatile uint32_t *>(rxStart) != 0x464C457FU) return plan;

    const long rawPageSize = sysconf(_SC_PAGESIZE);
    const size_t pageSize = rawPageSize > 0 ? static_cast<size_t>(rawPageSize) : 4096U;

    const auto *ehdr = reinterpret_cast<const Elf64_Ehdr *>(rxStart);
    uintptr_t maxRelEnd = rxEnd - rxStart;
    if (ehdr->e_phoff >= sizeof(Elf64_Ehdr) && ehdr->e_phnum > 0 && ehdr->e_phnum <= 32) {
        const auto *phdrs = reinterpret_cast<const Elf64_Phdr *>(rxStart + ehdr->e_phoff);
        for (uint16_t i = 0; i < ehdr->e_phnum; ++i) {
            if (phdrs[i].p_type == PT_LOAD) {
                const uintptr_t segEnd = static_cast<uintptr_t>(phdrs[i].p_vaddr + phdrs[i].p_memsz);
                if (segEnd > maxRelEnd) maxRelEnd = segEnd;
            }
        }
    }
    const size_t unmapLen = (maxRelEnd + pageSize - 1U) & ~(pageSize - 1U);

    if (mprotect(reinterpret_cast<void *>(rxStart),
                 pageSize,
                 PROT_READ | PROT_WRITE | PROT_EXEC) == 0) {
        std::memset(reinterpret_cast<void *>(rxStart), 0, 64);
        (void)mprotect(reinterpret_cast<void *>(rxStart), pageSize, PROT_READ | PROT_EXEC);
    }

    plan.start = rxStart;
    plan.len = unmapLen;
#endif
    return plan;
}

/**
 * @brief 在 `preAppSpecialize` 阶段通过 `api->getModuleDir()` 读取模块目录下的 `scope.list` 自定义作用域列表。
 *
 * `getModuleDir()` 由 Zygisk 守护进程以特权打开目录句柄并经 `SCM_RIGHTS` 传递，不受 App 沙盒 SELinux 限制；
 * 函数内所有文件描述符均在返回前立即关闭，确保绝对不向子进程泄漏任何 fd（满足 Zygisk Next fd-leaking 检查）。
 *
 * @param api Zygisk API 指针。
 * @param niceName 当前特化进程名。
 * @return 命中 `scope.list` 中任意合法包名返回 true，否则返回 false。
 */
bool MatchesCustomScopeList(zygisk::Api *api, const char *niceName) {
    if (!api || !api->getModuleDir || !niceName || niceName[0] == '\0') return false;
    const int dirFd = api->getModuleDir();
    if (dirFd < 0) return false;

    char fileName[sizeof(kObfScopeListFile.data) + 1]{};
    kObfScopeListFile.Decode(fileName);

    const int scopeFd = static_cast<int>(
        syscall(__NR_openat, dirFd, fileName, O_RDONLY | O_CLOEXEC, 0));
    bool matched = false;
    if (scopeFd >= 0) {
        char buf[4096]{};
        size_t total = 0U;
        while (total < sizeof(buf) - 1U) {
            const long n = syscall(__NR_read, scopeFd, buf + total, sizeof(buf) - 1U - total);
            if (n <= 0) break;
            total += static_cast<size_t>(n);
        }
        (void)syscall(__NR_close, scopeFd);
        if (total > 0U) {
            matched = MatchesScopeListText(niceName, buf, total);
        }
    }
    (void)syscall(__NR_close, dirFd);
    return matched;
}

/**
 * @brief 非目标进程纯净卸载入口：仅声明 `DLCLOSE_MODULE_LIBRARY`，绝不对非目标进程执行任何内存/ELF 改写。
 *
 * 此前在 `postAppSpecialize` 中调用 `PrepareUnmapSelfPlan()` 会对非目标进程执行 `mprotect(RWX)` 并抹除 ELF 头，
 * 既会触发加固/银行类应用的 RWX 与 VMA 分裂检测，也会破坏 Zygisk Next 在回调返回后的正常 `dlclose`/`munmap`。
 * 修复 `zygisk.hpp` v4 ABI 后，仅声明 `DLCLOSE_MODULE_LIBRARY` 即可由 Zygisk Next 彻底卸载本模块及自身加载器，
 * 在非作用域进程中实现零残留映射。
 *
 * @param api Zygisk API 指针。
 */
[[gnu::noinline]] void UnloadSelfInNonTarget(zygisk::Api *api) {
    if (api && api->setOption) {
        api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
    }
}

/**
 * @brief WXHelper Zygisk 伴生隐藏模块主类，仅在微信进程、自定义作用域包名与模块自身进程保持驻留。
 */
class WxHelperZygiskHideModule : public zygisk::ModuleBase {
public:
    /**
     * @brief Zygisk 模块加载回调，保存 API 表与 JNI 环境指针。
     * @param api Zygisk API 接口表。
     * @param env 当前 JNI 环境指针。
     */
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        api_ = api;
        env_ = env;
    }

    /**
     * @brief App 进程特化前回调：按默认作用域与 `scope.list` 判定归属，非目标进程立即声明卸载。
     * @param args App 特化参数。
     */
    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        isWeChat_ = false;
        isSelfApp_ = false;
        if (!env_ || !args || !args->nice_name) {
            UnloadSelfInNonTarget(api_);
            return;
        }
        char targetPkg[sizeof(kObfTargetProcess.data) + 1]{};
        char selfPkg[sizeof(kObfSelfModulePackage.data) + 1]{};
        kObfTargetProcess.Decode(targetPkg);
        kObfSelfModulePackage.Decode(selfPkg);

        const char *niceName = env_->GetStringUTFChars(args->nice_name, nullptr);
        if (niceName) {
            isWeChat_ = MatchesProcess(niceName, targetPkg, true);
            isSelfApp_ = MatchesProcess(niceName, selfPkg, false);
            if (!isSelfApp_) {
                // 双包检测：除作者控制包 com.mfxiao.wxhelper 外，也把本模块面板包 dev.probe.normsg 视为自包。
                char selfPkg2[sizeof(kObfSelfModulePackage2.data) + 1]{};
                kObfSelfModulePackage2.Decode(selfPkg2);
                isSelfApp_ = MatchesProcess(niceName, selfPkg2, false);
            }
            if (!isWeChat_ && !isSelfApp_) {
                isWeChat_ = MatchesCustomScopeList(api_, niceName);
            }
            env_->ReleaseStringUTFChars(args->nice_name, niceName);
        }
        if (!isWeChat_ && !isSelfApp_) {
            UnloadSelfInNonTarget(api_);
        }
    }

    /**
     * @brief App 进程特化后回调：仅对作用域内宿主安装 JNI 表、动态加载器与 PLT Hook；非目标进程零操作直接返回。
     * @param args App 特化参数。
     */
    void postAppSpecialize(const zygisk::AppSpecializeArgs *) override {
        if (!isWeChat_ && !isSelfApp_) {
            UnloadSelfInNonTarget(api_);
            return;
        }

        gApi = api_;
        gIsSelfApp = isSelfApp_;
        // 必须排在所有 JNI 注册之前：hookJniNativeMethods 一旦生效，宿主可能立刻
        // 回调 Linux.open，此时若栈帧异常会走尚未重定位的 __stack_chk_fail 槽位。
        (void)FixupOwnPltSlots();
        // 必须在 InstallJniHooks / RegisterPltHooks / PrepareUnmapSelfPlan 之前把本模块可执行段
        // 写入 [anon:cfi shadow]，避免启用 Cross-DSO CFI 的系统库调用 JNIEnv 槽位时触发 SEGV_ACCERR。
        EnsureSelfCfiShadowUnchecked();
        // 在任何 GOT/PLT 改写前先解析 Bionic 真实 __loader_* 入口，确保 dlopen/dlsym 转发保留调用方命名空间。
        ResolveRealLoaderApisOnce();
        if (api_ && env_) {
            JNINativeMethod methods[] = {
                {
                    "open",
                    "(Ljava/lang/String;II)Ljava/io/FileDescriptor;",
                    reinterpret_cast<void *>(HookedJniLinuxOpen)
                }
            };
            api_->hookJniNativeMethods(env_, "libcore/io/Linux", methods, 1);
            if (methods[0].fnPtr != reinterpret_cast<void *>(HookedJniLinuxOpen)) {
                orig_jni_linux_open = reinterpret_cast<decltype(orig_jni_linux_open)>(methods[0].fnPtr);
            }
            if (env_->ExceptionCheck()) env_->ExceptionClear();
        }
        if (env_ != nullptr) (void)env_->GetJavaVM(&gJavaVm);

        if (!isSelfApp_) {
            InstallJniHooks(env_);
        }
        RegisterPltHooks(api_);
        if (!isSelfApp_) {
            PatchDlopenTargetLibs();
            if (api_ && env_) {
                JNINativeMethod loadMethods[] = {
                    {
                        "nativeLoad",
                        "(Ljava/lang/String;Ljava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/String;",
                        reinterpret_cast<void *>(HookedRuntimeNativeLoad)
                    }
                };
                api_->hookJniNativeMethods(env_, "java/lang/Runtime", loadMethods, 1);
                if (loadMethods[0].fnPtr != reinterpret_cast<void *>(HookedRuntimeNativeLoad)) {
                    orig_runtime_native_load =
                        reinterpret_cast<decltype(orig_runtime_native_load)>(loadMethods[0].fnPtr);
                    gRuntimeLoadHookOk.store(orig_runtime_native_load != nullptr, std::memory_order_release);
                }
                if (env_->ExceptionCheck()) env_->ExceptionClear();
            }
            if (IsWechatNormsgMapped() && !gNormsgPatched.load(std::memory_order_acquire)) {
                OnWechatNormsgLoaded();
            }
            // 在微信进程完成自身 PLT 修复与所有 Hook 注册后，同样抹除本模块 64 字节 ELF 头，
            // 阻止内存扫描型 ELF 探针在微信进程内识别出 zygisk_module_entry。
            (void)PrepareUnmapSelfPlan();
        }
#ifdef WXH_ENABLE_LOG
        char logTag[sizeof(kObfLogTag.data) + 1]{};
        kObfLogTag.Decode(logTag);
        static constexpr auto kObfReadyFmt = MakeObf<0xA3>("Zygisk 伴生模块就绪 (JNI+PLT): self=%d jniHook=%d");
        char readyFmt[sizeof(kObfReadyFmt.data) + 1]{};
        kObfReadyFmt.Decode(readyFmt);
        __android_log_print(
            ANDROID_LOG_INFO,
            logTag,
            readyFmt,
            isSelfApp_ ? 1 : 0,
            orig_jni_linux_open != nullptr ? 1 : 0);
#endif
    }

    /**
     * @brief `system_server` 特化前回调：伴生模块不驻留系统服务进程，直接声明卸载。
     * @param args Server 特化参数。
     */
    void preServerSpecialize(zygisk::ServerSpecializeArgs *) override {
        if (api_) api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
    }

    /**
     * @brief `system_server` 特化后回调：兜底声明卸载，不改写内存或 ELF 头，确保系统服务彻底零残留卸载。
     * @param args Server 特化参数。
     */
    void postServerSpecialize(const zygisk::ServerSpecializeArgs *) override {
        UnloadSelfInNonTarget(api_);
    }

private:
    zygisk::Api *api_ = nullptr;
    JNIEnv *env_ = nullptr;
    bool isWeChat_ = false;
    bool isSelfApp_ = false;
};

} // namespace

REGISTER_ZYGISK_MODULE(WxHelperZygiskHideModule)
