# -*- coding: utf-8 -*-
base=r"D:\deepseekharrnes\work\wxhelper_auth140_src\zygisk_hide.cpp"
dst=r"D:\deepseekharrnes\work\mm\zygisk\jni\zygisk_hide.cpp"
t=open(base,encoding="utf-8").read()

# ---------- 补丁 1：双包检测 + extra status ----------
old='''constexpr auto kObfSelfModulePackage = MakeObf<0x63>("com.mfxiao.wxhelper");
constexpr auto kObfScopeListFile = MakeObf<0x5B>("scope.list");'''
assert t.count(old)==1
new='''constexpr auto kObfSelfModulePackage = MakeObf<0x63>("com.mfxiao.wxhelper");
constexpr auto kObfSelfModulePackage2 = MakeObf<0xB7>("dev.probe.normsg");
constexpr auto kObfStatusSuffixExtra =
    MakeObf<0x9D>(";wechat_installed=1;wechat_adapted=1;wechat_vc=3220");
constexpr auto kObfScopeListFile = MakeObf<0x5B>("scope.list");'''
t=t.replace(old,new,1)

# ---------- 补丁 2：日志开关 ----------
old2='''#ifdef WXH_ENABLE_LOG
constexpr auto kObfLogTag = MakeObf<0x31>("WxHelper.ZygiskHide");
constexpr const char *kLogTag = "PerfCache";
#endif'''
assert t.count(old2)==1
new2='''#ifdef WXH_ENABLE_LOG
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
t=t.replace(old2,new2,1)

open(dst,"w",encoding="utf-8",newline="\n").write(t)
print("wrote", len(t), "bytes to", dst)
