#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
vendor="$PWD/build/vendor"
mkdir -p "$vendor"
fetch_git() {
    local url="$1" tag="$2" expected="$3" path="$4"
    if [[ ! -d "$path/.git" ]]; then
        git clone --depth 1 --branch "$tag" "$url" "$path"
    fi
    [[ "$(git -C "$path" rev-parse HEAD)" == "$expected" ]]
    [[ -z "$(git -C "$path" status --porcelain --untracked-files=no)" ]]
}
fetch_git https://github.com/lightvector/KataGo.git v1.18.2 \
    fd0723fdbc0e9d82cf269c9630af8c27c57c07c4 "$vendor/katago"
fetch_git https://github.com/KhronosGroup/OpenCL-Headers.git v2025.07.22 \
    8a97ebc88daa3495d6f57ec10bb515224400186f "$vendor/opencl"
if [[ ! -f "$vendor/eigen/Eigen/Core" ]]; then
    tmp="$(mktemp -d "$vendor/eigen.XXXXXX")"
    trap 'rm -rf "$tmp"' EXIT
    curl --fail --location --retry 3 \
        https://gitlab.com/libeigen/eigen/-/archive/3.4.0/eigen-3.4.0.tar.gz -o "$tmp/eigen.tar.gz"
    printf '%s  %s\n' 8586084f71f9bde545ee7fa6d00288b264a2b7ac3607b974e54d13e7162c1c72 "$tmp/eigen.tar.gz" | sha256sum -c -
    tar -xzf "$tmp/eigen.tar.gz" -C "$tmp"
    mv "$tmp/eigen-3.4.0" "$vendor/eigen"
fi
mobile="$vendor/katago-mobile"
if [[ ! -e "$mobile/.git" ]]; then
    git -C "$vendor/katago" worktree add --detach "$mobile" fd0723fdbc0e9d82cf269c9630af8c27c57c07c4
fi
[[ "$(git -C "$mobile" rev-parse HEAD)" == fd0723fdbc0e9d82cf269c9630af8c27c57c07c4 ]]
for patch in "$PWD"/tools/patches/*.patch; do
    if ! git -C "$mobile" apply --reverse --check "$patch" 2>/dev/null; then
        git -C "$mobile" apply "$patch"
    fi
done
if [[ "${1:-}" == "--onnx" ]]; then
    fetch_git https://github.com/protocolbuffers/protobuf.git v3.21.12 \
        f0dc78d7e6e331b8c6bb2d5283e06aa26883ca7c "$vendor/protobuf"
    download_checked() {
        local url="$1" expected="$2" archive="$3"
        if [[ -f "$archive" ]] && printf '%s  %s\n' "$expected" "$archive" | sha256sum -c -; then
            return
        fi
        local candidates=("$url")
        # Maven Central has redundant public endpoints. All candidates must
        # deliver the exact same pinned artifact, including on rate limits.
        if [[ "$url" == https://repo.maven.apache.org/maven2/* ]]; then
            candidates+=("${url/https:\/\/repo.maven.apache.org/https:\/\/repo1.maven.org}")
            candidates+=("https://maven-central.storage-download.googleapis.com/maven2/${url#*/maven2/}")
        fi
        local candidate
        for candidate in "${candidates[@]}"; do
            if curl --fail --location --retry 3 --retry-delay 5 --connect-timeout 20 "$candidate" -o "$archive.tmp" &&
                printf '%s  %s\n' "$expected" "$archive.tmp" | sha256sum -c -; then
                mv "$archive.tmp" "$archive"
                return
            fi
        done
        rm -f "$archive.tmp"
        echo "Unable to fetch verified artifact: $url" >&2
        return 1
    }
    mkdir -p "$vendor/ort-android" "$vendor/protoc"
    if [[ ! -f "$vendor/ort-android/headers/onnxruntime_c_api.h" ]]; then
        download_checked \
            https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.29.0/onnxruntime-android-qnn-1.29.0.aar \
            cc4cfd72a47703aee65d8e6ce7448fa7488e3fff6556f9d6d354ec1687347cfd "$vendor/ort.aar"
        unzip -qo "$vendor/ort.aar" -d "$vendor/ort-android"
    fi
    if [[ ! -x "$vendor/protoc/protoc" ]]; then
        if [[ "$(uname -s)-$(uname -m)" != "Linux-x86_64" ]]; then
            echo "Populate build/vendor/protoc/protoc with protoc 3.21.12 for your host." >&2
            exit 1
        fi
        download_checked https://github.com/protocolbuffers/protobuf/releases/download/v21.12/protoc-21.12-linux-x86_64.zip \
            3a4c1e5f2516c639d3079b1586e703fc7bcfa2136d58bda24d1d54f949c315e8 "$vendor/protoc.zip"
        unzip -jo "$vendor/protoc.zip" bin/protoc -d "$vendor/protoc"
    fi
fi
