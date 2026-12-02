#!/usr/bin/env python3
"""Verify generated APK assets and ABI before publishing."""
import argparse
import hashlib
import json
from prepare_clvk import DRIVER_SHA
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

PROFILES = {"full": ("maximum", "lite", "ultra-lite"), "lite": ("lite", "ultra-lite"),
            "cpu": ("ultra-lite",)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=PROFILES)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    models = json.loads(Path(__file__).with_name("models.lock.json").read_text())
    with ZipFile(args.apk) as apk:
        native = [path for path in apk.namelist() if path.startswith("lib/") and path.endswith(".so")]
        assert native and {p.split("/")[1] for p in native} == {"arm64-v8a"}
        assert any(p.endswith("/libkatago_cpu.so") for p in native)
        if args.profile == "cpu":
            assert not any(any(name in p for name in ("gpu", "vulkan", "clvk", "Qnn", "onnx")) for p in native)
        else:
            assert any(p.endswith("/libkatago_gpu.so") for p in native)
            assert any(p.endswith("/libkatago_vulkan.so") for p in native)
            with apk.open("lib/arm64-v8a/libkatago_clvk.so") as driver:
                assert hashlib.file_digest(driver, "sha256").hexdigest() == DRIVER_SHA
            print("Vulkan clvk driver SHA-256 verified")
        catalog = json.loads(apk.read("assets/models/catalog.json"))
        assert catalog["default"] == PROFILES[args.profile][0]
        for model in models:
            asset = "assets/models/" + model["url"].rsplit("/", 1)[1] + ".asset"
            if model["profile"] not in PROFILES[args.profile]:
                assert asset not in apk.namelist()
                continue
            info = apk.getinfo(asset)
            assert info.compress_type == ZIP_STORED and info.file_size == model["bytes"]
            with apk.open(info) as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
            assert digest == model["sha256"], f"Model digest mismatch: {asset}"
            print(f"{model['profile']} {info.file_size} {digest}")
    print(f"{args.apk.name}: {args.apk.stat().st_size} bytes, arm64-v8a")


if __name__ == "__main__":
    main()
