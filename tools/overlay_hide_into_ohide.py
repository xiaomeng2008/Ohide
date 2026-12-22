# -*- coding: utf-8 -*-
"""把 Gradle 新构建里的隐藏类(StealthHook/HidePolicy/HideFramework)覆盖进 ohide v4.6 APK 的 classes3.dex，并重新签名。"""
import os, shutil, subprocess, zipfile, hashlib

JAVA = r"C:\Users\xiaom\.jdks\ms-17.0.19\bin\java.exe"
SMALI = r"D:\deepseekharrnes\work\tools\smali\smali.jar"
BAK = r"D:\deepseekharrnes\work\tools\smali\baksmali.jar"
SDK = r"C:\Users\xiaom\AppData\Local\Android\Sdk"
BT = os.path.join(SDK, "build-tools")
base = sorted(os.listdir(BT))[-1]
BT = os.path.join(BT, base)
print("build-tools", base)

S = r"D:\deepseekharrnes\work\mm\session_20261222-merge"
OH = os.path.join(S, "ohide", "Ohide-glass-v4.6", "Ohide-glass-chrome-v4.6-test.apk")
NEWD = os.path.join(S, "checkdex", "new_smali", "dev", "probe", "normsg")
OUTDIR = os.path.join(S, "overlay")
if os.path.exists(OUTDIR):
    shutil.rmtree(OUTDIR)
os.makedirs(OUTDIR)

# 1) ohide classes3 -> smali
z = zipfile.ZipFile(OH)
dex3 = os.path.join(OUTDIR, "classes3.dex")
open(dex3, "wb").write(z.read("classes3.dex"))
tree = os.path.join(OUTDIR, "smali3")
subprocess.run([JAVA, "-Xmx1024m", "-jar", BAK, "d", "-a", "33", "-j", "2", dex3, "-o", tree], check=True)

# 2) 删除旧 StealthHook*，复制新 hide 类
pkgdir = os.path.join(tree, "dev", "probe", "normsg")
for f in os.listdir(pkgdir):
    if f.startswith(("StealthHook", "HidePolicy", "HideFramework", "StatusProbe")):
        os.remove(os.path.join(pkgdir, f))
copied = 0
for f in os.listdir(NEWD):
    if f.startswith(("StealthHook", "HidePolicy", "HideFramework", "StatusProbe")):
        shutil.copy2(os.path.join(NEWD, f), os.path.join(pkgdir, f))
        copied += 1
print("copied", copied, "smali")

# 3) 重新汇编 classes3.dex
outdex = os.path.join(OUTDIR, "classes3_new.dex")
subprocess.run([JAVA, "-Xmx1024m", "-jar", SMALI, "a", "-a", "33", "-j", "2", tree, "-o", outdex], check=True)

# 4) 替换 APK 条目
unsigned = os.path.join(OUTDIR, "unsigned.apk")
with zipfile.ZipFile(OH) as a, zipfile.ZipFile(unsigned, "w") as b:
    for i in a.infolist():
        up = i.filename.upper()
        if up.startswith("META-INF/") and up.endswith((".SF", ".MF", ".RSA", ".EC", ".DSA")):
            continue
        data = open(outdex, "rb").read() if i.filename == "classes3.dex" else a.read(i.filename)
        b.writestr(i, data)
print("unsigned", os.path.getsize(unsigned))

# 5) align + sign（ohide v4.5/v4.6 测试证书）
aligned = os.path.join(OUTDIR, "aligned.apk")
zipalign = os.path.join(BT, "zipalign.exe")
apksigner = os.path.join(BT, "apksigner.bat")
subprocess.run([zipalign, "-f", "-P", "16", "4", unsigned, aligned], check=True)
outapk = os.path.join(S, "Ohide-glass-chrome-v4.6-hide41.apk")
ks = os.path.join(S, "ohide-merge-test.p12")
if not os.path.exists(ks):
    keytool = r"C:\Users\xiaom\.jdks\ms-17.0.19\bin\keytool.exe"
    subprocess.run([keytool, "-genkeypair", "-keystore", ks, "-storetype", "PKCS12", "-alias", "test",
                    "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
                    "-storepass", "android", "-keypass", "android",
                    "-dname", "CN=ohide-merge-test"], check=True)
r = subprocess.run([apksigner, "sign", "--ks", ks, "--ks-key-alias", "test", "--ks-pass", "pass:android",
                    "--out", outapk, aligned], capture_output=True, text=True)
print("sign rc", r.returncode, r.stdout[-500:], r.stderr[-500:])
if r.returncode != 0:
    raise SystemExit(1)
subprocess.run([apksigner, "verify", "--print-certs", outapk], check=True)
print("OUT", outapk, os.path.getsize(outapk), hashlib.sha256(open(outapk, "rb").read()).hexdigest())
