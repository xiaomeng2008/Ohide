# -*- coding: utf-8 -*-
"""就地把 APK AndroidManifest 的 versionName/versionCode 改为 1.0/1（AXML 等长改写），重建并签名。"""
import os, struct, zipfile, subprocess, hashlib

SRC = r"D:\deepseekharrnes\work\mm\session_20261222-merge\Ohide-glass-chrome-v4.6-hide41.apk"
OUT = r"D:\deepseekharrnes\work\mm\session_20261222-merge\Ohide-v1.0-unsigned.apk"
ALIGNED = r"D:\deepseekharrnes\work\mm\session_20261222-merge\Ohide-v1.0-aligned.apk"
SIGNED = r"D:\deepseekharrnes\work\mm\Ohide-v1.0.apk"
KS = r"D:\deepseekharrnes\work\mm\session_20261222-merge\ohide-merge-test.p12"
BT = r"C:\Users\xiaom\AppData\Local\Android\Sdk\build-tools\37.0.0"


def u16(b, o):
    return struct.unpack_from("<H", b, o)[0]


def u32(b, o):
    return struct.unpack_from("<I", b, o)[0]


def parse_string_pool(b, off):
    typ, hs, size = u16(b, off), u16(b, off + 2), u32(b, off + 4)
    sc, stylec, flags, strings_start, styles_start = struct.unpack_from("<IIIII", b, off + 8)
    utf8 = bool(flags & 0x100)
    offs = [u32(b, off + hs + i * 4) for i in range(sc)]
    base = off + strings_start
    out = []
    for o in offs:
        p = base + o
        if utf8:
            n = b[p]
            p += 1
            if n & 0x80:
                p += 1
            n = b[p]
            p += 1
            if n & 0x80:
                n = ((n & 0x7f) << 8) | b[p]
                p += 1
            out.append((b[p:p + n].decode("utf-8", "replace"), p, n, True))
        else:
            n = u16(b, p)
            p += 2
            if n & 0x8000:
                n = ((n & 0x7fff) << 16) | u16(b, p)
                p += 2
            out.append((b[p:p + n * 2].decode("utf-16le", "replace"), p, n * 2, False))
    return out


def patch_manifest(b):
    b = bytearray(b)
    # 找 string pool
    off = 8
    pool = None
    pool_off = None
    while off < len(b):
        typ, hs, size = u16(b, off), u16(b, off + 2), u32(b, off + 4)
        if typ == 0x0001:
            pool = parse_string_pool(b, off)
            pool_off = off
            break
        off += size
    assert pool is not None, "no string pool"
    names = [s for s, _, _, _ in pool]
    idx_code = names.index("versionCode")
    idx_name = names.index("versionName")
    # 找 start element chunk（manifest）
    off = pool_off
    patched_code = patched_name = False
    while off < len(b):
        typ, hs, size = u16(b, off), u16(b, off + 2), u32(b, off + 4)
        if typ == 0x0102:
            # ResXMLTree_node(16) + attrExt(ns,name,attributeStart,attributeSize,attributeCount,...)
            ns, name = u32(b, off + 16), u32(b, off + 20)
            attr_start, attr_size, attr_count = u16(b, off + 24), u16(b, off + 26), u16(b, off + 28)
            a = off + 16 + attr_start
            for i in range(attr_count):
                p = a + i * attr_size
                aname = u32(b, p + 4)
                rawval = u32(b, p + 8)
                dt = b[p + 15]
                data = u32(b, p + 16)
                if aname == idx_code and dt == 0x10:
                    print("versionCode:", data, "-> 1")
                    struct.pack_into("<I", b, p + 16, 1)
                    patched_code = True
                elif aname == idx_name:
                    old = names[data] if data < len(names) else None
                    print("versionName:", old, "-> 1.0")
                    assert old == "1.7", old
                    s, sp, ln, utf8 = pool[data]
                    if utf8:
                        assert ln == 3
                        b[sp:sp + 3] = b"1.0"
                    else:
                        assert ln == 6
                        b[sp:sp + 6] = "1.0".encode("utf-16le")
                    patched_name = True
            break
        off += size
    assert patched_code and patched_name, (patched_code, patched_name)
    return bytes(b)


zin = zipfile.ZipFile(SRC)
man = patch_manifest(zin.read("AndroidManifest.xml"))
with zipfile.ZipFile(OUT, "w") as zout:
    for i in zin.infolist():
        up = i.filename.upper()
        if up.startswith("META-INF/") and up.endswith((".SF", ".MF", ".RSA", ".EC", ".DSA")):
            continue
        data = man if i.filename == "AndroidManifest.xml" else zin.read(i.filename)
        zout.writestr(i, data)
subprocess.run([os.path.join(BT, "zipalign.exe"), "-f", "-P", "16", "4", OUT, ALIGNED], check=True)
subprocess.run([os.path.join(BT, "apksigner.bat"), "sign", "--ks", KS, "--ks-key-alias", "test",
                "--ks-pass", "pass:android", "--out", SIGNED, ALIGNED], check=True)
subprocess.run([os.path.join(BT, "apksigner.bat"), "verify", "--print-certs", SIGNED], check=True)
r = subprocess.run([os.path.join(BT, "aapt2.exe"), "dump", "badging", SIGNED], capture_output=True, text=True)
print(r.stdout.splitlines()[0])
print("OUT", SIGNED, os.path.getsize(SIGNED), hashlib.sha256(open(SIGNED, "rb").read()).hexdigest())
