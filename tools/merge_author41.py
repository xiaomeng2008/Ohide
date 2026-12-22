# -*- coding: utf-8 -*-
"""把作者 4.1 仓库的最新 zygisk_hide.cpp 作为基底，重放我们的 3 个补丁（双包/extra status/日志门控）。"""
src = r"D:\deepseekharrnes\work\mm\session_20261222-merge\wxh\WEIXINDAOCHU-master\zygisk-hide\jni\zygisk_hide.cpp"
dst = r"D:\deepseekharrnes\work\mm\zygisk\jni\zygisk_hide.cpp"
t = open(src, encoding="utf-8").read()

# 补丁 1：双包检测 + extra status 常量
old = '''constexpr auto kObfSelfModulePackage = MakeObf<0x63>("com.mfxiao.wxhelper");
constexpr auto kObfScopeListFile = MakeObf<0x5B>("scope.list");'''
assert t.count(old) == 1, "constants anchor"
new = '''constexpr auto kObfSelfModulePackage = MakeObf<0x63>("com.mfxiao.wxhelper");
constexpr auto kObfSelfModulePackage2 = MakeObf<0xB7>("dev.probe.normsg");
constexpr auto kObfStatusSuffixExtra =
    MakeObf<0x9D>(";wechat_installed=1;wechat_adapted=1;wechat_vc=3220");
constexpr auto kObfScopeListFile = MakeObf<0x5B>("scope.list");'''
t = t.replace(old, new, 1)

# 补丁 2：运行期日志门控
old2 = '''#ifdef WXH_ENABLE_LOG
constexpr auto kObfLogTag = MakeObf<0x31>("WxHelper.ZygiskHide");
constexpr const char *kLogTag = "PerfCache";
#endif'''
assert t.count(old2) == 1, "log anchor"
new2 = '''#ifdef WXH_ENABLE_LOG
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
#endif'''
t = t.replace(old2, new2, 1)

# 补丁 3：双包检测（自包判定）
old3 = '''            isWeChat_ = MatchesProcess(niceName, targetPkg, true);
            isSelfApp_ = MatchesProcess(niceName, selfPkg, false);
            if (!isWeChat_ && !isSelfApp_) {
                isWeChat_ = MatchesCustomScopeList(api_, niceName);
            }'''
assert t.count(old3) == 1, "self-app anchor"
new3 = '''            isWeChat_ = MatchesProcess(niceName, targetPkg, true);
            isSelfApp_ = MatchesProcess(niceName, selfPkg, false);
            if (!isSelfApp_) {
                // 双包检测：除作者控制包 com.mfxiao.wxhelper 外，也把本模块面板包 dev.probe.normsg 视为自包。
                char selfPkg2[sizeof(kObfSelfModulePackage2.data) + 1]{};
                kObfSelfModulePackage2.Decode(selfPkg2);
                isSelfApp_ = MatchesProcess(niceName, selfPkg2, false);
            }
            if (!isWeChat_ && !isSelfApp_) {
                isWeChat_ = MatchesCustomScopeList(api_, niceName);
            }'''
t = t.replace(old3, new3, 1)

# 补丁 4：extra status 后缀
old4 = '''            gCfiShadowOk.load(std::memory_order_acquire) ? 1 : 0);
        if (nDiag > 0 && outPos + static_cast<size_t>(nDiag) < sizeof(outBuf)) {
            outPos += static_cast<size_t>(nDiag);
        }
    } else if (!gIsSelfApp) {'''
assert t.count(old4) == 1, "status anchor"
new4 = '''            gCfiShadowOk.load(std::memory_order_acquire) ? 1 : 0);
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
    } else if (!gIsSelfApp) {'''
t = t.replace(old4, new4, 1)

open(dst, "w", encoding="utf-8", newline="\n").write(t)
print("wrote", len(t), "bytes ->", dst)
