p=r"D:\deepseekharrnes\work\mm\zygisk\jni\zygisk_hide.cpp"
t=open(p,encoding="utf-8").read()

# 双包检测：selfPkg 匹配后，再尝试 selfPkg2（dev.probe.normsg）
old='''        char targetPkg[sizeof(kObfTargetProcess.data) + 1]{};
        char selfPkg[sizeof(kObfSelfModulePackage.data) + 1]{};
        kObfTargetProcess.Decode(targetPkg);
        kObfSelfModulePackage.Decode(selfPkg);

        const char *niceName = env_->GetStringUTFChars(args->nice_name, nullptr);
        if (niceName) {
            isWeChat_ = MatchesProcess(niceName, targetPkg, true);
            isSelfApp_ = MatchesProcess(niceName, selfPkg, false);
            if (!isWeChat_ && !isSelfApp_) {
                isWeChat_ = MatchesCustomScopeList(api_, niceName);
            }
            env_->ReleaseStringUTFChars(args->nice_name, niceName);
        }'''
assert t.count(old)==1, "preApp block"
new='''        char targetPkg[sizeof(kObfTargetProcess.data) + 1]{};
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
        }'''
t=t.replace(old,new,1)
open(p,"w",encoding="utf-8",newline="\n").write(t)
print("dual-package patch applied")
