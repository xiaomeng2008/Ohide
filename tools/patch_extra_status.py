p=r"D:\deepseekharrnes\work\mm\zygisk\jni\zygisk_hide.cpp"
t=open(p,encoding="utf-8").read()
old='''            gCfiShadowOk.load(std::memory_order_acquire) ? 1 : 0);
        if (nDiag > 0 && outPos + static_cast<size_t>(nDiag) < sizeof(outBuf)) {
            outPos += static_cast<size_t>(nDiag);
        }
    } else if (!gIsSelfApp) {'''
assert t.count(old)==1, "status block"
new='''            gCfiShadowOk.load(std::memory_order_acquire) ? 1 : 0);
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
t=t.replace(old,new,1)
open(p,"w",encoding="utf-8",newline="\n").write(t)
print("extra status patch applied")
