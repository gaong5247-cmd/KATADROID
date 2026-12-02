#!/usr/bin/env python3
"""Extract the clvk driver from a published, hash-pinned Android clvk distribution."""
import hashlib
import pathlib
import shutil
import tempfile
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
URL = "https://github.com/ChuiShui233/KataGO_Android/releases/download/v1.0.4/app-release-builtin-v1.0.4.apk"
APK_SHA = "8b8fcd51af2447c6e1aebf47f10a74e4de69ffe76478e2f2c51aad075c7235df"
DRIVER_SHA = "04bdbd77f4d4c24c41a6f55bf21a6fcd9bed049ea7cd10d6c1269b3ea2924085"
CACHE = ROOT / "build/vendor/clvk-release"
TARGET = ROOT / "build/vendor/clvk-jni/arm64-v8a/libkatago_clvk.so"


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def main():
    if TARGET.is_file() and digest(TARGET) == DRIVER_SHA:
        return
    CACHE.mkdir(parents=True, exist_ok=True)
    TARGET.parent.mkdir(parents=True, exist_ok=True)
    archive = CACHE / "reference.apk"
    if not archive.is_file() or digest(archive) != APK_SHA:
        with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as out:
            temporary = pathlib.Path(out.name)
            try:
                request = urllib.request.Request(URL, headers={"User-Agent": "KataGo-Mobile"})
                with urllib.request.urlopen(request, timeout=120) as response:
                    shutil.copyfileobj(response, out)
                out.flush()
                if digest(temporary) != APK_SHA:
                    raise ValueError("clvk distribution SHA-256 mismatch")
                temporary.replace(archive)
            finally:
                temporary.unlink(missing_ok=True)
    with zipfile.ZipFile(archive) as package, tempfile.NamedTemporaryFile(dir=TARGET.parent, delete=False) as out:
        temporary = pathlib.Path(out.name)
        try:
            with package.open("lib/arm64-v8a/libOpenCL.so") as source:
                shutil.copyfileobj(source, out)
            out.flush()
            if digest(temporary) != DRIVER_SHA:
                raise ValueError("clvk driver SHA-256 mismatch")
            temporary.replace(TARGET)
        finally:
            temporary.unlink(missing_ok=True)
    print(f"Verified Android clvk driver {DRIVER_SHA}")


if __name__ == "__main__":
    main()
