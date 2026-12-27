#!/usr/bin/env python3
"""Package the pure-script Ohide property bridge module into Ohide-props.zip.

Enforces Unix LF line endings and POSIX permissions (0755 for .sh, 0644 for module.prop).
No Android NDK or compiler required.
"""

import hashlib
import zipfile
from pathlib import Path

MODULE_DIR = Path(__file__).resolve().parent / "module"
OUT_ZIP = Path(__file__).resolve().parent / "Ohide-props.zip"
FILES = [
    ("module.prop", 0o644),
    ("post-fs-data.sh", 0o755),
    ("service.sh", 0o755),
]


def main() -> None:
    with zipfile.ZipFile(OUT_ZIP, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, mode in FILES:
            src = MODULE_DIR / name
            data = src.read_bytes().replace(b"\r\n", b"\n")
            zi = zipfile.ZipInfo(name)
            zi.create_system = 3  # Unix
            zi.external_attr = (0o100000 | mode) << 16
            zi.compress_type = zipfile.ZIP_DEFLATED
            zf.writestr(zi, data)
    digest = hashlib.sha256(OUT_ZIP.read_bytes()).hexdigest()
    print(f"Built {OUT_ZIP} ({OUT_ZIP.stat().st_size} bytes)")
    print(f"SHA-256: {digest}")


if __name__ == "__main__":
    main()
