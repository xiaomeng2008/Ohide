# -*- coding: utf-8 -*-
import os, shutil, zipfile, hashlib

mm = r"D:\deepseekharrnes\work\mm"
mod = os.path.join(mm, "zygisk", "module")
so = os.path.join(mm, "zygisk", "libs", "arm64-v8a", "libnormsg_hide.so")
prop = os.path.join(mod, "module.prop")
t = open(prop, encoding="utf-8").read()
t = t.replace("version=v4.4-webui", "version=v4.5-webui").replace("versionCode=46", "versionCode=47")
t = t.replace("作者 WxHelper 1.4.1（zygisk 伴生）+ 4.0（lsp 隐藏）全量合并", "作者 WxHelper 1.4.1（zygisk 伴生）+ 4.1（lsp 隐藏）全量合并")
open(prop, "w", encoding="utf-8", newline="\n").write(t)
shutil.copy2(so, os.path.join(mod, "zygisk", "arm64-v8a.so"))

out = os.path.join(mm, "环境伪装-zygisk-v4.5-webui.zip")
if os.path.exists(out):
    os.remove(out)
files = []
for dp, dn, fn in os.walk(mod):
    for f in fn:
        q = os.path.join(dp, f)
        rel = os.path.relpath(q, mod).replace("\\", "/")
        files.append((q, rel))
files.sort(key=lambda x: x[1])
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for q, rel in files:
        z.write(q, rel)
print("zip", os.path.getsize(out), "entries", len(files))
print("so md5", hashlib.md5(open(so, "rb").read()).hexdigest())
print("zip sha256", hashlib.sha256(open(out, "rb").read()).hexdigest())
