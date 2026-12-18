#!/usr/bin/env python3
"""Host-side checks for the mobile OpenCL profile and bundled clvk ABI."""
import pathlib
import re
import subprocess
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
VENDOR = ROOT / "build/vendor"
source = ROOT / "app/src/main/cpp/opencl_loader.cpp"
driver = VENDOR / "clvk-jni/arm64-v8a/libkatago_clvk.so"
required = set(re.findall(r'resolve<decltype\(&\w+\)>\("(\w+)"\)', source.read_text()))
assert required, "No OpenCL calls found"
symbols = subprocess.check_output(["readelf", "--dyn-syms", "--wide", str(driver)], text=True)
missing = [s for s in required if not re.search(r"\b" + s + r"(?:@|\s|$)", symbols)]
assert not missing, f"Missing OpenCL entry points: {missing}"
print(f"clvk exports all {len(required)} required OpenCL entry points", flush=True)
kata = VENDOR / "katago-mobile/cpp"
with tempfile.TemporaryDirectory() as temp:
    program = pathlib.Path(temp) / "check.cpp"
    executable = pathlib.Path(temp) / "check"
    program.write_text("""
#include "mobile_opencl_profile.h"
int main() {
    auto p = mobileOpenCLProfile();
    if(p.xGemmDirect.MDIMCD * p.xGemmDirect.NDIMCD != 64 || p.xGemm.MDIMC * p.xGemm.NDIMC != 64) return 2;
    return p.isValid() && !p.shouldUseFP16Storage && !p.shouldUseFP16Compute &&
        !p.shouldUseFP16TensorCores && !p.shouldUseFP16TensorCoresFor1x1 ? 0 : 1;
}
""")
    subprocess.run(["g++", "-std=c++17", "-O1", "-DUSE_OPENCL_BACKEND",
                    "-DCL_TARGET_OPENCL_VERSION=120", "-I" + str(kata), "-I" + str(source.parent),
                    "-I" + str(VENDOR / "opencl"), "-ffunction-sections",
                    "-fdata-sections", "-Wl,--gc-sections", str(program),
                    str(kata / "neuralnet/opencltuner.cpp"), "-o", str(executable)],
                   check=True)
    subprocess.run([str(executable)], check=True)
print("Mobile FP32 kernel parameters validated (host only)")
