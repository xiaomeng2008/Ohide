# 1) 复制最终 so 到模块目录，打包 zip（v4.3 终版 = 作者 1.4.0 源码基底 + 我们的补丁）
import os, shutil, zipfile
mod=r"D:\deepseekharrnes\work\mm\zygisk\module"
so=r"D:\deepseekharrnes\work\mm\zygisk\libs\arm64-v8a\libnormsg_hide.so"
shutil.copy2(so, os.path.join(mod,"zygisk","arm64-v8a.so"))
out=r"D:\deepseekharrnes\work\mm\环境伪装-zygisk-v4.3-webui.zip"
if os.path.exists(out): os.remove(out)
files=[]
for dp,dn,fn in os.walk(mod):
    dn[:] = [d for d in dn if d not in (".git",)]
    for f in fn:
        if f.endswith(".i64"): continue
        q=os.path.join(dp,f); rel=os.path.relpath(q,mod).replace("\\","/"); files.append((q,rel))
files.sort(key=lambda x:x[1])
with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED,compresslevel=9) as z:
    for q,rel in files: z.write(q,rel)
print("zip:", os.path.getsize(out), "entries:", len(files))
for q,rel in files: print("  ", rel)
