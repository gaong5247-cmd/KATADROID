#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/distribution
for profile in full lite cpu; do
    label="${profile^}"
    [[ "$profile" != cpu ]] || label=CPU
    input="app/build/outputs/apk/$profile/release/app-$profile-release.apk"
    output="build/distribution/KataGo-Mobile-$label-arm64.apk"
    python3 tools/verify_apk.py "$profile" "$input"
    cp "$input" "$output"
done
(cd build/distribution && sha256sum -- *.apk > SHA256SUMS)
