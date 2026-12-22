# -*- coding: utf-8 -*-
"""Build the phone-manager-only public test APK from Ohide v1.0 (real Comma glass kept)."""
import hashlib
import os
import re
import shutil
import subprocess
import zipfile

JAVA = r"C:\Users\xiaom\.jdks\ms-17.0.19\bin\java.exe"
BAK = r"D:\deepseekharrnes\work\tools\smali\baksmali.jar"
SMALI = r"D:\deepseekharrnes\work\tools\smali\smali.jar"
BT = r"C:\Users\xiaom\AppData\Local\Android\Sdk\build-tools\37.0.0"
KEY = r"D:\deepseekharrnes\work\mm\session_20261222-merge\ohide-merge-test.p12"
MM = r"D:\deepseekharrnes\work\mm"
BASE = os.path.join(MM, "Ohide-v1.0.apk")
ROOT = os.path.join(MM, "session_20261222-merge", "public_build")
BUILD = os.path.join(ROOT, "build")
CLASSES = os.path.join(ROOT, "classes")
DEX = os.path.join(ROOT, "classes8.dex")
os.makedirs(BUILD, exist_ok=True)


def esc(s):
    return ''.join(('\\u%04x' % ord(ch)) if ord(ch) > 0x7f else ch for ch in s)


def run(cmd):
    print('RUN', ' '.join(cmd))
    subprocess.run(cmd, check=True)


# 1) baksmali classes3 from base (keep classes6/7 real Comma glass untouched)
z = zipfile.ZipFile(BASE)
dex3 = os.path.join(BUILD, "classes3.dex")
open(dex3, "wb").write(z.read("classes3.dex"))
tree = os.path.join(BUILD, "smali3")
if os.path.exists(tree):
    shutil.rmtree(tree)
run([JAVA, "-Xmx1024m", "-jar", BAK, "d", "-a", "33", "-j", "2", dex3, "-o", tree])

# 2) UI label / preference key replacement
ui_path = os.path.join(tree, "dev", "probe", "normsg", "MainActivityKt.smali")
ui = open(ui_path, encoding="utf-8").read()

string_map = {
    "环境反检测": "强制满分",
    "微信启动时会检查手机是否 root、有没有被改机。开启后它只会看到“没 root、没改动”。":
        "手机管家健康分始终显示 100；扫描模块的扣分不再影响总分。",
    "原生痕迹隐藏": "其余增强",
    "系统调用层的痕迹（隐藏模块文件、进程、挂载信息）由原生组件常驻接管，不需要开关。":
        "以上增强由 LSPosed 在手机管家进程内接管；开关修改后请重启手机管家，部分项需重启设备。",
    "风险广播拦截": "病毒风险强制安全",
    "拦截管家内部发出的应用风险广播，把这条通道彻底关掉。":
        "病毒查杀页面、病毒计数和病毒模块结果按无风险处理。",
    "记录原生调用": "安装风险拦截",
    "把微信反检测模块的 63 个原生调用打到日志里，排查问题时才需要开。":
        "系统安装应用查询风险结果时返回空风险；安装后的实时扫描也会跳过。",
    "与其他模块共存": "家庭守护事件拦截",
    "同时装了作者的 WxHelper 时打开：关掉会冲突的堆栈过滤，只隐藏自己，避免两边打架。":
        "拦截家庭守护在应用安装时写入的“安装风险应用”安全事件。",
    "微信": "管家",
    "微信 · 手机管家": "手机管家 · 家庭守护",
    "微信 · 接管项": "手机管家 · 增强项",
    "兼容": "家庭守护",
    "开关改动后需要重启对应的应用才生效，重启一次微信/管家最省事。":
        "开关改动后需要重启对应的应用才生效，重启一次手机管家最省事。",
    "反检测状态": "组件状态",
    "微信进程": "管家进程",
    "微信探测项": "手机管家探测项",
    "反检测构成": "功能构成",
    "B 组 微信探测": "B 组 管家探测",
    "记录原生调用 · 微信": "安装风险拦截 · 管家",
    "把微信反检测模块的 63 个原生调用写入日志，排查问题时才需要打开。statfs / getdents64 仅在微信执行风控检测时触发，未触发属正常。":
        "安装风险拦截开关生效后，安装应用时的风险结果和实时扫描均按安全处理。",
}
key_map = {
    "root_scan": "pm_full_score",
    "orim": "pm_virus_safe",
    "native_log": "pm_install_risk",
    "coexist": "pm_family_guard",
}

const_re = re.compile(r'^(\s*const-string(?:/jumbo)?\s+\S+,\s*)"(.*)"\s*$')


def decode_smali_string(raw):
    # Raw smali string currently has \uXXXX escapes; decode those and normal escapes minimally.
    def u(m):
        return chr(int(m.group(1), 16))
    return re.sub(r'(?<!\\)\\u([0-9a-fA-F]{4})', u, raw)


out_lines = []
counts = {}
for line in ui.splitlines():
    m = const_re.match(line)
    if m:
        raw = m.group(2)
        dec = decode_smali_string(raw)
        if dec in string_map:
            line = m.group(1) + '"' + esc(string_map[dec]) + '"'
            counts['str:' + dec[:20]] = counts.get('str:' + dec[:20], 0) + 1
        elif dec in key_map:
            line = m.group(1) + '"' + key_map[dec] + '"'
            counts['key:' + dec] = counts.get('key:' + dec, 0) + 1
    out_lines.append(line)
open(ui_path, "w", encoding="utf-8", newline="\n").write("\n".join(out_lines) + "\n")
print('UI replacements:', tuple(counts.values()), 'total', sum(counts.values()))

# new install-risk / family-guard switches default ON (the repurposed WeChat switches defaulted OFF)
ui2 = open(ui_path, encoding="utf-8").read()
ui2 = ui2.replace(
    'const-string v4, "pm_install_risk"\n\n    move/from16 v25, v7\n\n    const/4 v7, 0x0',
    'const-string v4, "pm_install_risk"\n\n    move/from16 v25, v7\n\n    const/4 v7, 0x1')
ui2 = ui2.replace(
    'const-string v6, "pm_family_guard"\n\n    move/from16 v26, v8\n\n    const/4 v8, 0x0',
    'const-string v6, "pm_family_guard"\n\n    move/from16 v26, v8\n\n    const/4 v8, 0x1')
open(ui_path, "w", encoding="utf-8", newline="\n").write(ui2)

# 2b) apply the same label map to the other UI/chrome/diagnostic smali files
for dp, dn, fn in os.walk(tree):
    for f in fn:
        if not f.endswith('.smali'):
            continue
        p = os.path.join(dp, f)
        if p == ui_path:
            continue
        s = open(p, encoding='utf-8', errors='ignore').read()
        lines = s.splitlines()
        changed = False
        out = []
        for line in lines:
            m = const_re.match(line)
            if m:
                dec = decode_smali_string(m.group(2))
                if dec in string_map:
                    line = m.group(1) + '"' + esc(string_map[dec]) + '"'
                    changed = True
            out.append(line)
        if changed:
            open(p, 'w', encoding='utf-8', newline='\n').write('\n'.join(out) + '\n')

# legacy diagnostics switch: keep its old key from bypassing the new install-risk switch
diag_path = os.path.join(tree, 'dev', 'probe', 'normsg', 'UiExtensions$Diagnostics.smali')
if os.path.exists(diag_path):
    diag = open(diag_path, encoding='utf-8').read()
    if 'const-string v0, "native_log"' in diag:
        diag = diag.replace('const-string v0, "native_log"', 'const-string v0, "pm_install_risk"')
        open(diag_path, 'w', encoding='utf-8', newline='\n').write(diag)

# 3) disable WeChat branch in ProbeHook (public = phone-manager only)
ph_path = os.path.join(tree, "dev", "probe", "normsg", "ProbeHook.smali")
ph = open(ph_path, encoding="utf-8").read()
old = 'const-string v0, "com.tencent.mm"'
if old in ph:
    ph = ph.replace(old, 'const-string v0, "com.tencent.mm.disabled"', 1)
    print('ProbeHook WeChat branch disabled')
else:
    print('WARN: ProbeHook com.tencent.mm const not found')
open(ph_path, "w", encoding="utf-8", newline="\n").write(ph)

# 4) install PhoneManagerBoost from AntiFraud.install (runs in phone manager process)
af_path = os.path.join(tree, "dev", "probe", "normsg", "AntiFraud.smali")
af = open(af_path, encoding="utf-8").read()
needle = '.method static install(Ljava/lang/ClassLoader;)V\n    .registers 8\n    .param p0, "cl"    # Ljava/lang/ClassLoader;\n'
if 'PhoneManagerBoost' not in af:
    if needle not in af:
        raise SystemExit('AntiFraud.install needle not found')
    af = af.replace(needle, needle + '\n    invoke-static {p0}, Ldev/probe/normsg/PhoneManagerBoost;->install(Ljava/lang/ClassLoader;)V\n', 1)
    open(af_path, "w", encoding="utf-8", newline="\n").write(af)
    print('AntiFraud.install -> PhoneManagerBoost injected')
else:
    print('AntiFraud already patched')

# 5) rebuild classes3
outdex3 = os.path.join(BUILD, "classes3_new.dex")
run([JAVA, "-Xmx1024m", "-jar", SMALI, "a", "-a", "33", "-j", "2", tree, "-o", outdex3])
print('classes3_new', os.path.getsize(outdex3))

# 6) compile injected classes and dex them as classes8
for p in [CLASSES, DEX]:
    if os.path.isdir(p):
        shutil.rmtree(p)
    elif os.path.exists(p):
        os.remove(p)
os.makedirs(CLASSES, exist_ok=True)
javac = r"C:\Users\xiaom\.jdks\ms-17.0.19\bin\javac.exe"
ajar = r"C:\Users\xiaom\AppData\Local\Android\Sdk\platforms\android-37\android.jar"
xposed = r"C:\Users\xiaom\.gradle\caches\modules-2\files-2.1\de.robv.android.xposed\api\82\35866b507b360d4789ff389ad7386b6e8bbf6cc4\api-82.jar"
appcls = r"D:\deepseekharrnes\work\mm\module\app\build\intermediates\javac\debug\compileDebugJavaWithJavac\classes"
src_dir = r"D:\deepseekharrnes\work\mm\module\app\src\main\java\dev\probe\normsg"
srcs = [os.path.join(src_dir, f) for f in ['BoostFlags.java', 'PhoneManagerBoost.java', 'FamilyGuardBlock.java', 'FamilyGuardEntry.java']]
run([javac, '-source', '17', '-target', '17', '-encoding', 'UTF-8', '-classpath', ajar + ';' + xposed + ';' + appcls, '-d', CLASSES] + srcs)
cls = [os.path.join(dp, f) for dp, dn, fn in os.walk(CLASSES) for f in fn if f.endswith('.class')]
d8 = os.path.join(BT, 'lib', 'd8.jar')
tmpout = os.path.join(ROOT, 'dex_tmp')
if os.path.exists(tmpout):
    shutil.rmtree(tmpout)
os.makedirs(tmpout)
run([JAVA, '-Xmx1g', '-cp', d8, 'com.android.tools.r8.D8', '--min-api', '33', '--lib', ajar, '--output', tmpout] + cls)
shutil.copyfile(os.path.join(tmpout, 'classes.dex'), DEX)
print('classes8', os.path.getsize(DEX))

# 7) repack keeping real Comma glass (classes6/7) and assets
unsigned = os.path.join(BUILD, 'Ohide-pm-public-unsigned.apk')
with zipfile.ZipFile(BASE) as a, zipfile.ZipFile(unsigned, 'w') as b:
    for i in a.infolist():
        up = i.filename.upper()
        if up.startswith('META-INF/') and up.endswith(('.SF', '.MF', '.RSA', '.EC', '.DSA')):
            continue
        data = a.read(i.filename)
        if i.filename == 'classes3.dex':
            data = open(outdex3, 'rb').read()
        elif i.filename == 'assets/xposed_init':
            data = data.rstrip(b'\n') + b'\ndev.probe.normsg.FamilyGuardEntry\n'
        b.writestr(i, data)
    b.write(DEX, 'classes8.dex')
aligned = os.path.join(BUILD, 'Ohide-pm-public-aligned.apk')
run([os.path.join(BT, 'zipalign.exe'), '-f', '-P', '16', '4', unsigned, aligned])
outapk = os.path.join(BUILD, 'Ohide-pm-public.apk')
run([os.path.join(BT, 'apksigner.bat'), 'sign', '--ks', KEY, '--ks-key-alias', 'test',
     '--ks-pass', 'pass:android', '--out', outapk, aligned])
run([os.path.join(BT, 'apksigner.bat'), 'verify', outapk])
print('OUT', outapk, os.path.getsize(outapk), hashlib.sha256(open(outapk, 'rb').read()).hexdigest())
