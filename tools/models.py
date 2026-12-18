#!/usr/bin/env python3
"""Build APK model assets using official compressed files and a checked-in lock."""
import argparse
import hashlib
import json
import re
import shutil
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SOURCE = "https://katagotraining.org/networks/"
BUNDLES = {
    "full": ("maximum", "lite", "ultra-lite"),
    "lite": ("lite", "ultra-lite"),
    "cpu": ("ultra-lite",),
}


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers={
        "User-Agent": "KataGo-Mobile/0.1"
    }), timeout=90)


def verified(path, model):
    if not path.is_file() or path.stat().st_size != model["bytes"]:
        return False
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest() == model["sha256"]


def download(cache, model):
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / model["url"].rsplit("/", 1)[1]
    if verified(path, model):
        return path
    with tempfile.NamedTemporaryFile(dir=cache, delete=False) as temp:
        candidate = Path(temp.name)
        try:
            with fetch(model["url"]) as response:
                remaining = model["bytes"]
                while chunk := response.read(min(remaining + 1, 1024 * 1024)):
                    remaining -= len(chunk)
                    if remaining < 0:
                        raise ValueError(f"File too large: {model['name']}")
                    temp.write(chunk)
            temp.flush()
            if not verified(candidate, model):
                raise ValueError(f"Integrity check failed: {model['name']}")
            candidate.replace(path)
        finally:
            candidate.unlink(missing_ok=True)
    return path


def verify_catalog(maximum):
    with fetch(SOURCE) as response:
        page = response.read().decode("utf-8")
    match = re.search(r"Strongest confidently-rated network:</span>\s*<a[^>]+>([^<]+)", page)
    if not match:
        raise ValueError("Strongest confidently-rated network missing from the official catalog")
    if match[1] != maximum["name"]:
        # Keep GPU regression builds reproducible with the reported network.
        # Rankings change independently of the locked file and its digest.
        if maximum["name"] not in page:
            raise ValueError("Pinned Maximum model missing from the official catalog")
        print(f"::warning::Official strongest model changed to {match[1]}. Verifying the locked Maximum model.")
    with fetch(f"https://katagotraining.org/api/networks/{maximum['name']}/") as response:
        official = json.load(response)
    if (official["model_file_sha256"], official["model_file_bytes"]) != (maximum["sha256"], maximum["bytes"]):
        raise ValueError("Pinned Maximum model hash or size changed")
    print(f"{maximum['name']} {maximum['sha256']} ({maximum['elo']}, {maximum['games']} games)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("verify-catalog")
    bundle = commands.add_parser("bundle")
    bundle.add_argument("distribution", choices=BUNDLES)
    bundle.add_argument("cache", type=Path)
    bundle.add_argument("output", type=Path)
    args = parser.parse_args()
    models = json.loads((ROOT / "models.lock.json").read_text())
    if args.command == "verify-catalog":
        verify_catalog(models[0])
        return
    included = BUNDLES[args.distribution]
    folder = args.output / "models"
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    for model in models:
        model["bundled"] = model["profile"] in included
        if model["bundled"]:
            path = download(args.cache, model)
            # Android packages files ending in .gz by inflating them and stripping
            # the suffix. The extra extension preserves the official bytes.
            shutil.copyfile(path, folder / (path.name + ".asset"))
    (folder / "catalog.json").write_text(json.dumps({"default": included[0], "models": models}))
    shutil.copytree(ROOT.parent / "licenses", args.output / "licenses", dirs_exist_ok=True)


if __name__ == "__main__":
    main()
