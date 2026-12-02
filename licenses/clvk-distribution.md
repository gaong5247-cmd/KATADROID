# clvk Android distribution

The bundled `libkatago_clvk.so` is an unmodified byte-for-byte copy of
`lib/arm64-v8a/libOpenCL.so` from the public built-in release of
ChuiShui233/KataGO_Android v1.0.4.

- Release: https://github.com/ChuiShui233/KataGO_Android/releases/tag/v1.0.4
- Published APK SHA-256: 8b8fcd51af2447c6e1aebf47f10a74e4de69ffe76478e2f2c51aad075c7235df
- Extracted driver SHA-256: 04bdbd77f4d4c24c41a6f55bf21a6fcd9bed049ea7cd10d6c1269b3ea2924085
- clvk source and license as distributed by that project:
  https://github.com/ChuiShui233/KataGO_Android/tree/0117c944e05a138a03bc846867f8056fd01ffde6/vulkan-build/clvk
- Upstream: https://github.com/kpet/clvk (Apache-2.0).
- Companion compiler: https://github.com/google/clspv
- LLVM: https://github.com/llvm/llvm-project
- SPIR-V tools: https://github.com/KhronosGroup/SPIRV-Tools
- SPIR-V headers: https://github.com/KhronosGroup/SPIRV-Headers
- SPIR-V LLVM translator: https://github.com/KhronosGroup/SPIRV-LLVM-Translator

The companion license files are included alongside this notice. Exact compiler
revision and a bit-for-bit reproducible upstream rebuild have not been established.
The extracted library is not rebuilt or modified by this project.
