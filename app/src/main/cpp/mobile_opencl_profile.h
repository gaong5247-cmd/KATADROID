#pragma once
#include "neuralnet/opencltuner.h"

// The generic test profile gives a single work-item the whole 8x8 GEMM tile.
// Distribute it across 64 lanes to bound per-invocation work and register use.
inline OpenCLTuneParams mobileOpenCLProfile() {
    OpenCLTuneParams p;
    auto& direct = p.xGemmDirect;
    direct.MDIMCD = direct.NDIMCD = direct.MDIMAD = direct.NDIMBD = 8;
    auto& gemm = p.xGemm;
    gemm.MDIMC = gemm.NDIMC = gemm.MDIMA = gemm.NDIMB = 8;
    auto tile = [](auto& conv) {
        conv.transLocalSize0 = 8;
        conv.transLocalSize1 = 4;
        conv.untransLocalSize0 = 4;
        conv.untransLocalSize1 = 4;
        conv.untransLocalSize2 = 2;
    };
    tile(p.conv3x3);
    tile(p.conv5x5);
    p.gPool.XYSTRIDE = 32;
    // Keep the K/V working set small even with FP32 weights.
    p.transformer.ATTN_BLOCK_KV = 8;
    return p;
}
