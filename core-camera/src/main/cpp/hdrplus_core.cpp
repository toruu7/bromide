#include "hdrplus_core.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <thread>

namespace openfilm {

namespace {

constexpr float kPi = 3.14159265358979323846f;

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline int clampi(int v, int lo, int hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// Map (x & 1, y & 1) under CFA pattern -> 0:R, 1:Gr, 2:Gb, 3:B
inline int cfaChannelAt(int x, int y, int cfaPattern) {
    const int p = ((y & 1) << 1) | (x & 1);
    // Patterns:
    // 0 RGGB: (0,0)=R(0), (1,0)=Gr(1), (0,1)=Gb(2), (1,1)=B(3)
    // 1 GRBG: (0,0)=Gr(1), (1,0)=R(0), (0,1)=B(3), (1,1)=Gb(2)
    // 2 GBRG: (0,0)=Gb(2), (1,0)=B(3), (0,1)=R(0), (1,1)=Gr(1)
    // 3 BGGR: (0,0)=B(3), (1,0)=Gb(2), (0,1)=Gr(1), (1,1)=R(0)
    static constexpr int kLut[4][4] = {
        {0, 1, 2, 3},
        {1, 0, 3, 2},
        {2, 3, 0, 1},
        {3, 2, 1, 0}
    };
    return kLut[cfaPattern & 3][p];
}

// Returns offsets (rx,ry), (grx,gry), (gbx,gby), (bx,by) within a 2x2 Bayer quad
struct QuadOffsets {
    int rx, ry;
    int grx, gry;
    int gbx, gby;
    int bx, by;
};

inline QuadOffsets getQuadOffsets(int cfaPattern) {
    switch (cfaPattern & 3) {
        case 0: return {0, 0, 1, 0, 0, 1, 1, 1}; // RGGB
        case 1: return {1, 0, 0, 0, 1, 1, 0, 1}; // GRBG
        case 2: return {0, 1, 1, 1, 0, 0, 1, 0}; // GBRG
        default: return {1, 1, 0, 1, 1, 0, 0, 0}; // BGGR
    }
}

void buildHalfResLuma(
    const RawFrameInput& frame,
    int halfW,
    int halfH,
    float invWhite,
    std::vector<float>& outLuma
) {
    outLuma.resize(static_cast<size_t>(halfW) * halfH);
    const int stride = frame.rowStrideSamples;
    for (int y = 0; y < halfH; ++y) {
        const uint16_t* r0 = frame.data + static_cast<size_t>(2 * y) * stride;
        const uint16_t* r1 = frame.data + static_cast<size_t>(2 * y + 1) * stride;
        float* dst = outLuma.data() + static_cast<size_t>(y) * halfW;
        for (int x = 0; x < halfW; ++x) {
            const int x2 = x * 2;
            const float sum = static_cast<float>(r0[x2] + r0[x2 + 1] + r1[x2] + r1[x2 + 1]);
            dst[x] = sum * (0.25f * invWhite);
        }
    }
}

double scoreSharpness(const std::vector<float>& luma, int w, int h) {
    const int x0 = w / 5;
    const int x1 = w - w / 5;
    const int y0 = h / 5;
    const int y1 = h - h / 5;
    double accum = 0.0;
    for (int y = std::max(1, y0); y < std::min(h - 1, y1); y += 2) {
        const float* prev = luma.data() + static_cast<size_t>(y - 1) * w;
        const float* curr = luma.data() + static_cast<size_t>(y) * w;
        const float* next = luma.data() + static_cast<size_t>(y + 1) * w;
        for (int x = std::max(1, x0); x < std::min(w - 1, x1); x += 2) {
            const float gx = curr[x + 1] - curr[x - 1];
            const float gy = next[x] - prev[x];
            accum += static_cast<double>(gx * gx + gy * gy);
        }
    }
    return accum;
}

void downsample2x(const std::vector<float>& src, int sw, int sh, std::vector<float>& dst, int& dw, int& dh) {
    dw = std::max(1, sw / 2);
    dh = std::max(1, sh / 2);
    dst.resize(static_cast<size_t>(dw) * dh);
    for (int y = 0; y < dh; ++y) {
        const int sy0 = clampi(y * 2, 0, sh - 1);
        const int sy1 = clampi(y * 2 + 1, 0, sh - 1);
        const float* r0 = src.data() + static_cast<size_t>(sy0) * sw;
        const float* r1 = src.data() + static_cast<size_t>(sy1) * sw;
        float* out = dst.data() + static_cast<size_t>(y) * dw;
        for (int x = 0; x < dw; ++x) {
            const int sx0 = clampi(x * 2, 0, sw - 1);
            const int sx1 = clampi(x * 2 + 1, 0, sw - 1);
            out[x] = 0.25f * (r0[sx0] + r0[sx1] + r1[sx0] + r1[sx1]);
        }
    }
}

struct LumaPyramid {
    std::vector<float> lvl[3];
    int w[3] = {0, 0, 0};
    int h[3] = {0, 0, 0};
};

LumaPyramid makePyramid(std::vector<float>&& base, int bw, int bh) {
    LumaPyramid p;
    p.w[0] = bw;
    p.h[0] = bh;
    p.lvl[0] = std::move(base);
    downsample2x(p.lvl[0], p.w[0], p.h[0], p.lvl[1], p.w[1], p.h[1]);
    downsample2x(p.lvl[1], p.w[1], p.h[1], p.lvl[2], p.w[2], p.h[2]);
    return p;
}

// Fast separable 8x8 orthonormal 2D DCT-II and inverse DCT-III
struct Dct8Tables {
    float c[8][8];
    Dct8Tables() {
        for (int u = 0; u < 8; ++u) {
            const float alpha = (u == 0) ? std::sqrt(1.0f / 8.0f) : std::sqrt(2.0f / 8.0f);
            for (int x = 0; x < 8; ++x) {
                c[u][x] = alpha * std::cos((2.0f * x + 1.0f) * u * kPi / 16.0f);
            }
        }
    }
};

const Dct8Tables& dct8() {
    static const Dct8Tables tables;
    return tables;
}

void forwardDct8x8(const float in[64], float out[64]) {
    const auto& t = dct8().c;
    float tmp[64];
    for (int y = 0; y < 8; ++y) {
        const float* row = in + y * 8;
        float* dst = tmp + y * 8;
        for (int u = 0; u < 8; ++u) {
            float sum = 0.0f;
            for (int x = 0; x < 8; ++x) sum += t[u][x] * row[x];
            dst[u] = sum;
        }
    }
    for (int x = 0; x < 8; ++x) {
        for (int v = 0; v < 8; ++v) {
            float sum = 0.0f;
            for (int y = 0; y < 8; ++y) sum += t[v][y] * tmp[y * 8 + x];
            out[v * 8 + x] = sum;
        }
    }
}

void inverseDct8x8(const float in[64], float out[64]) {
    const auto& t = dct8().c;
    float tmp[64];
    for (int y = 0; y < 8; ++y) {
        const float* row = in + y * 8;
        float* dst = tmp + y * 8;
        for (int x = 0; x < 8; ++x) {
            float sum = 0.0f;
            for (int u = 0; u < 8; ++u) sum += t[u][x] * row[u];
            dst[x] = sum;
        }
    }
    for (int x = 0; x < 8; ++x) {
        for (int y = 0; y < 8; ++y) {
            float sum = 0.0f;
            for (int v = 0; v < 8; ++v) sum += t[v][y] * tmp[v * 8 + x];
            out[y * 8 + x] = sum;
        }
    }
}

void searchBlockL1(
    const float* refImg,
    const float* altImg,
    int w,
    int h,
    int bx,
    int by,
    int blockSize,
    int initDx,
    int initDy,
    int radius,
    int& bestDx,
    int& bestDy
) {
    float bestCost = 1e30f;
    bestDx = initDx;
    bestDy = initDy;

    const int maxX = w - blockSize;
    const int maxY = h - blockSize;
    const int rx0 = clampi(bx, 0, std::max(0, maxX));
    const int ry0 = clampi(by, 0, std::max(0, maxY));

    for (int dy = initDy - radius; dy <= initDy + radius; ++dy) {
        const int ay0 = ry0 + dy;
        if (ay0 < 0 || ay0 > maxY) continue;
        for (int dx = initDx - radius; dx <= initDx + radius; ++dx) {
            const int ax0 = rx0 + dx;
            if (ax0 < 0 || ax0 > maxX) continue;
            float cost = 0.0f;
            for (int j = 0; j < blockSize; ++j) {
                const float* rRow = refImg + static_cast<size_t>(ry0 + j) * w + rx0;
                const float* aRow = altImg + static_cast<size_t>(ay0 + j) * w + ax0;
                for (int i = 0; i < blockSize; ++i) {
                    cost += std::fabs(rRow[i] - aRow[i]);
                }
                if (cost >= bestCost) break;
            }
            if (cost < bestCost) {
                bestCost = cost;
                bestDx = dx;
                bestDy = dy;
            }
        }
    }
}

inline float sampleLsc(
    const float* lscMap,
    int lscW,
    int lscH,
    float u,
    float v,
    int channel
) {
    if (!lscMap || lscW <= 0 || lscH <= 0) return 1.0f;
    const float fx = clampf(u * static_cast<float>(lscW - 1), 0.0f, static_cast<float>(lscW - 1));
    const float fy = clampf(v * static_cast<float>(lscH - 1), 0.0f, static_cast<float>(lscH - 1));
    const int x0 = static_cast<int>(fx);
    const int y0 = static_cast<int>(fy);
    const int x1 = std::min(x0 + 1, lscW - 1);
    const int y1 = std::min(y0 + 1, lscH - 1);
    const float tx = fx - x0;
    const float ty = fy - y0;

    const float g00 = lscMap[(y0 * lscW + x0) * 4 + channel];
    const float g10 = lscMap[(y0 * lscW + x1) * 4 + channel];
    const float g01 = lscMap[(y1 * lscW + x0) * 4 + channel];
    const float g11 = lscMap[(y1 * lscW + x1) * 4 + channel];

    const float top = g00 + tx * (g10 - g00);
    const float bot = g01 + tx * (g11 - g01);
    const float val = top + ty * (bot - top);
    return std::isfinite(val) ? clampf(val, 0.5f, 8.0f) : 1.0f;
}

template <typename Fn>
void parallelForRows(int totalRows, Fn&& fn) {
    const unsigned hw = std::thread::hardware_concurrency();
    const int numThreads = clampi(static_cast<int>(hw > 0 ? hw : 4), 1, 6);
    if (numThreads <= 1 || totalRows < 32) {
        fn(0, totalRows);
        return;
    }
    std::vector<std::thread> workers;
    workers.reserve(numThreads);
    const int chunk = (totalRows + numThreads - 1) / numThreads;
    for (int t = 0; t < numThreads; ++t) {
        const int y0 = t * chunk;
        const int y1 = std::min(totalRows, y0 + chunk);
        if (y0 >= y1) break;
        workers.emplace_back([&, y0, y1]() { fn(y0, y1); });
    }
    for (auto& w : workers) w.join();
}

} // namespace

uint16_t floatToHalf(float value) {
    if (!std::isfinite(value)) return 0x0000;
    uint32_t f;
    std::memcpy(&f, &value, sizeof(uint32_t));
    const uint32_t sign = (f >> 16) & 0x8000u;
    int32_t exp = static_cast<int32_t>((f >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = f & 0x007FFFFFu;

    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x00800000u;
        const uint32_t shift = static_cast<uint32_t>(14 - exp);
        return static_cast<uint16_t>(sign | (mant >> shift));
    } else if (exp >= 31) {
        // Clamp to finite max half-float (65504.0) instead of Inf/NaN
        return static_cast<uint16_t>(sign | 0x7BFFu);
    }
    return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | (mant >> 13));
}

float halfToFloat(uint16_t h) {
    const uint32_t sign = (static_cast<uint32_t>(h & 0x8000u)) << 16;
    const uint32_t exp = (h >> 10) & 0x1Fu;
    const uint32_t mant = h & 0x03FFu;
    uint32_t f = 0;
    if (exp == 0) {
        if (mant == 0) {
            f = sign;
        } else {
            uint32_t m = mant;
            int32_t e = -14;
            while ((m & 0x0400u) == 0) {
                m <<= 1;
                --e;
            }
            m &= 0x03FFu;
            f = sign | (static_cast<uint32_t>(e + 127) << 23) | (m << 13);
        }
    } else if (exp == 31) {
        f = sign | 0x7F800000u | (mant << 13);
    } else {
        f = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    float out;
    std::memcpy(&out, &f, sizeof(float));
    return out;
}

HdrPlusResult processRawBurstToLinearRgba16f(
    const std::vector<RawFrameInput>& frames,
    const HdrPlusParams& params
) {
    HdrPlusResult res;
    if (frames.empty() || params.width < 16 || params.height < 16) {
        res.errorMessage = "Empty burst or invalid dimensions";
        return res;
    }

    const int W = params.width & ~1;
    const int H = params.height & ~1;
    const int halfW = W / 2;
    const int halfH = H / 2;
    const int N = static_cast<int>(frames.size());
    const float whiteLevel = std::max(params.whiteLevel, 255.0f);
    const float invWhite = 1.0f / whiteLevel;

    // 1. Build half-resolution Bayer-quad luma planes & select sharpest anchor frame
    std::vector<LumaPyramid> pyramids(N);
    int anchorIdx = 0;
    double bestSharpness = -1.0;

    for (int i = 0; i < N; ++i) {
        std::vector<float> base;
        buildHalfResLuma(frames[i], halfW, halfH, invWhite, base);
        const double sharp = scoreSharpness(base, halfW, halfH);
        if (sharp > bestSharpness) {
            bestSharpness = sharp;
            anchorIdx = i;
        }
        if (N > 1) {
            pyramids[i] = makePyramid(std::move(base), halfW, halfH);
        }
    }

    // 2. Multi-frame Coarse-to-Fine Alignment + 2D DCT Wiener Frequency Merge
    // Produces a normalized [0..~1.5+] merged Bayer plane in linear sensor units.
    std::vector<float> mergedBayer(static_cast<size_t>(W) * H, 0.0f);
    const RawFrameInput& refFrame = frames[anchorIdx];
    const QuadOffsets qOff = getQuadOffsets(params.cfaPattern);

    float invRange[4];
    for (int c = 0; c < 4; ++c) {
        invRange[c] = 1.0f / std::max(1.0f, whiteLevel - params.blackLevel[c]);
    }

    std::atomic<uint64_t> totalFreqBins{0};
    std::atomic<uint64_t> rejectedFreqBins{0};

    if (N == 1) {
        parallelForRows(H, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const uint16_t* src = refFrame.data + static_cast<size_t>(y) * refFrame.rowStrideSamples;
                float* dst = mergedBayer.data() + static_cast<size_t>(y) * W;
                for (int x = 0; x < W; ++x) {
                    const int c = cfaChannelAt(x, y, params.cfaPattern);
                    const float norm = (static_cast<float>(src[x]) - params.blackLevel[c]) * invRange[c];
                    dst[x] = norm;
                }
            }
        });
    } else {
        // Tile grid in Bayer-quad coordinates: 8x8 Bayer quads = 16x16 full-res pixels
        constexpr int kTileQuads = 8;
        const int tilesX = (halfW + kTileQuads - 1) / kTileQuads;
        const int tilesY = (halfH + kTileQuads - 1) / kTileQuads;
        const LumaPyramid& refPyr = pyramids[anchorIdx];

        const int cOffX[4] = {qOff.rx, qOff.grx, qOff.gbx, qOff.bx};
        const int cOffY[4] = {qOff.ry, qOff.gry, qOff.gby, qOff.by};

        parallelForRows(tilesY, [&](int ty0, int ty1) {
            uint64_t localBins = 0;
            uint64_t localRejected = 0;
            std::vector<int> dxAlt(N, 0);
            std::vector<int> dyAlt(N, 0);

            float refPatch[64];
            float refDct[64];
            float altPatch[64];
            float altDct[64];
            float accumDct[64];
            float mergedPatch[64];

            for (int ty = ty0; ty < ty1; ++ty) {
                const int qy0 = std::min(ty * kTileQuads, std::max(0, halfH - kTileQuads));
                for (int tx = 0; tx < tilesX; ++tx) {
                    const int qx0 = std::min(tx * kTileQuads, std::max(0, halfW - kTileQuads));

                    // Coarse-to-fine alignment for every alternate frame on this tile
                    for (int k = 0; k < N; ++k) {
                        if (k == anchorIdx) continue;
                        const LumaPyramid& altPyr = pyramids[k];
                        int dx = 0, dy = 0;
                        // Level 2 (1/4 quads -> 1/8 full res)
                        searchBlockL1(refPyr.lvl[2].data(), altPyr.lvl[2].data(),
                                      refPyr.w[2], refPyr.h[2], qx0 / 4, qy0 / 4, 4, 0, 0, 4, dx, dy);
                        // Level 1 (1/2 quads)
                        searchBlockL1(refPyr.lvl[1].data(), altPyr.lvl[1].data(),
                                      refPyr.w[1], refPyr.h[1], qx0 / 2, qy0 / 2, 6, dx * 2, dy * 2, 2, dx, dy);
                        // Level 0 (full Bayer quads)
                        searchBlockL1(refPyr.lvl[0].data(), altPyr.lvl[0].data(),
                                      refPyr.w[0], refPyr.h[0], qx0, qy0, kTileQuads, dx * 2, dy * 2, 2, dx, dy);
                        dxAlt[k] = dx;
                        dyAlt[k] = dy;
                    }

                    // Merge each of the 4 Bayer sub-channels independently in 8x8 2D DCT domain
                    for (int c = 0; c < 4; ++c) {
                        const int ox = cOffX[c];
                        const int oy = cOffY[c];
                        const float blk = params.blackLevel[c];
                        const float invR = invRange[c];

                        float patchMean = 0.0f;
                        for (int j = 0; j < 8; ++j) {
                            const int py = clampi((qy0 + j) * 2 + oy, 0, H - 1);
                            const uint16_t* row = refFrame.data + static_cast<size_t>(py) * refFrame.rowStrideSamples;
                            for (int i = 0; i < 8; ++i) {
                                const int px = clampi((qx0 + i) * 2 + ox, 0, W - 1);
                                const float val = (static_cast<float>(row[px]) - blk) * invR;
                                refPatch[j * 8 + i] = val;
                                patchMean += std::max(0.0f, val);
                            }
                        }
                        patchMean *= (1.0f / 64.0f);

                        forwardDct8x8(refPatch, refDct);
                        std::memcpy(accumDct, refDct, sizeof(accumDct));

                        // Noise variance scaled to 8x8 DCT energy
                        const float sigma2 = std::max(
                            1e-7f,
                            (params.noiseShotScale * patchMean + params.noiseReadVar) * params.wienerTau * 8.0f
                        );

                        for (int k = 0; k < N; ++k) {
                            if (k == anchorIdx) continue;
                            const RawFrameInput& altFrame = frames[k];
                            const int adx = dxAlt[k];
                            const int ady = dyAlt[k];
                            for (int j = 0; j < 8; ++j) {
                                const int py = clampi((qy0 + ady + j) * 2 + oy, 0, H - 1);
                                const uint16_t* row = altFrame.data + static_cast<size_t>(py) * altFrame.rowStrideSamples;
                                for (int i = 0; i < 8; ++i) {
                                    const int px = clampi((qx0 + adx + i) * 2 + ox, 0, W - 1);
                                    altPatch[j * 8 + i] = (static_cast<float>(row[px]) - blk) * invR;
                                }
                            }
                            forwardDct8x8(altPatch, altDct);

                            for (int b = 0; b < 64; ++b) {
                                const float diff = altDct[b] - refDct[b];
                                const float d2 = diff * diff;
                                // Wiener shrinkage: weight approaches 1 (reject alt) when d2 >> sigma2
                                const float rejectW = d2 / (d2 + sigma2);
                                const float acceptW = 1.0f - rejectW;
                                accumDct[b] += refDct[b] + acceptW * diff;
                                localBins++;
                                if (rejectW > 0.65f) localRejected++;
                            }
                        }

                        const float invN = 1.0f / static_cast<float>(N);
                        for (int b = 0; b < 64; ++b) accumDct[b] *= invN;
                        inverseDct8x8(accumDct, mergedPatch);

                        for (int j = 0; j < 8; ++j) {
                            const int qy = ty * kTileQuads + j;
                            if (qy >= halfH) continue;
                            const int py = qy * 2 + oy;
                            const int patchRow = (qy - qy0);
                            if (patchRow < 0 || patchRow >= 8) continue;
                            for (int i = 0; i < 8; ++i) {
                                const int qx = tx * kTileQuads + i;
                                if (qx >= halfW) continue;
                                const int px = qx * 2 + ox;
                                const int patchCol = (qx - qx0);
                                if (patchCol < 0 || patchCol >= 8) continue;
                                mergedBayer[static_cast<size_t>(py) * W + px] =
                                    std::max(0.0f, mergedPatch[patchRow * 8 + patchCol]);
                            }
                        }
                    }
                }
            }
            totalFreqBins.fetch_add(localBins, std::memory_order_relaxed);
            rejectedFreqBins.fetch_add(localRejected, std::memory_order_relaxed);
        });
    }

    // Alignment pyramids (~1.3x a quarter-res float plane per frame) are no longer needed
    pyramids.clear();
    pyramids.shrink_to_fit();

    // 3. Apply Lens Shading Correction + Preserve Raw Saturation Mask for Highlight Reconstruction
    // Normalize WB gains relative to minimum gain so highlights stay >= 1.0 in linear light!
    const float rawWbR = std::max(0.25f, params.wbGains[0]);
    const float rawWbG = std::max(0.25f, params.wbGains[1]);
    const float rawWbB = std::max(0.25f, params.wbGains[2]);
    const float minWb = std::min(rawWbR, std::min(rawWbG, rawWbB));
    const float wbR = rawWbR / minWb;
    const float wbG = rawWbG / minWb;
    const float wbB = rawWbB / minWb;

    // Track unscaled pre-WB sensor values for smooth magenta-free highlight reconstruction
    std::vector<float> bayerCal(static_cast<size_t>(W) * H);
    const float invWm1 = 1.0f / std::max(1, W - 1);
    const float invHm1 = 1.0f / std::max(1, H - 1);

    parallelForRows(H, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float v = static_cast<float>(y) * invHm1;
            const float* src = mergedBayer.data() + static_cast<size_t>(y) * W;
            float* dst = bayerCal.data() + static_cast<size_t>(y) * W;
            for (int x = 0; x < W; ++x) {
                const int c = cfaChannelAt(x, y, params.cfaPattern);
                const float lsc = sampleLsc(params.lensShadingMap, params.lscWidth, params.lscHeight,
                                            static_cast<float>(x) * invWm1, v, c);
                const float gain = (c == 0) ? wbR : ((c == 3) ? wbB : wbG);
                float val = std::max(0.0f, src[x]) * lsc * gain;
                if (!std::isfinite(val)) val = 0.0f;
                dst[x] = val;
            }
        }
    });

    // Release uncalibrated Bayer plane immediately to keep peak RAM low
    mergedBayer.clear();
    mergedBayer.shrink_to_fit();

    // 4. Edge-Aware Malvar-He-Cutler 5x5 Demosaicing + Highlight Reconstruction + CCM
    // Row-normalize CCM so neutral white stays neutral
    float ccm[9];
    for (int r = 0; r < 3; ++r) {
        const float sum = params.ccm[r * 3] + params.ccm[r * 3 + 1] + params.ccm[r * 3 + 2];
        const float inv = (std::fabs(sum) > 1e-4f) ? (1.0f / sum) : 1.0f;
        for (int k = 0; k < 3; ++k) ccm[r * 3 + k] = params.ccm[r * 3 + k] * inv;
    }

    std::vector<float> linearRgb(static_cast<size_t>(W) * H * 3);

    auto at = [&](int x, int y) -> float {
        return bayerCal[static_cast<size_t>(clampi(y, 0, H - 1)) * W + clampi(x, 0, W - 1)];
    };

    const float satThresh = 0.96f; // channel clip threshold in pre-WB normalized units

    parallelForRows(H, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* outRow = linearRgb.data() + static_cast<size_t>(y) * W * 3;
            for (int x = 0; x < W; ++x) {
                const int c = cfaChannelAt(x, y, params.cfaPattern);
                const float p = at(x, y);
                float R = 0.0f, G = 0.0f, B = 0.0f;

                if (c == 0 || c == 3) {
                    // At R (0) or B (3) site
                    const float gH = at(x - 1, y) + at(x + 1, y);
                    const float gV = at(x, y - 1) + at(x, y + 1);
                    const float cCross = at(x - 2, y) + at(x + 2, y) + at(x, y - 2) + at(x, y + 2);
                    const float gEst = (4.0f * p + 2.0f * (gH + gV) - cCross) * 0.125f;

                    const float diag = at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1);
                    const float oppEst = (6.0f * p + 2.0f * diag - 1.5f * cCross) * 0.125f;

                    if (c == 0) {
                        R = p;
                        G = std::max(0.0f, gEst);
                        B = std::max(0.0f, oppEst);
                    } else {
                        R = std::max(0.0f, oppEst);
                        G = std::max(0.0f, gEst);
                        B = p;
                    }
                } else {
                    // At Gr (1) or Gb (2) site
                    const float horiz = at(x - 1, y) + at(x + 1, y);
                    const float vert = at(x, y - 1) + at(x, y + 1);
                    const float dDiag = at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1);
                    const float h2 = at(x - 2, y) + at(x + 2, y);
                    const float v2 = at(x, y - 2) + at(x, y + 2);

                    const float estH = (5.0f * p + 4.0f * horiz - dDiag - h2 + 0.5f * v2) * 0.125f;
                    const float estV = (5.0f * p + 4.0f * vert - dDiag - v2 + 0.5f * h2) * 0.125f;

                    G = p;
                    if (c == 1) {
                        // Gr: R is horizontal neighbors, B is vertical neighbors
                        R = std::max(0.0f, estH);
                        B = std::max(0.0f, estV);
                    } else {
                        // Gb: B is horizontal neighbors, R is vertical neighbors
                        R = std::max(0.0f, estV);
                        B = std::max(0.0f, estH);
                    }
                }

                // Smooth highlight desaturation when green saturates so bright lights stay white (no pink cast)
                const float preR = R / wbR;
                const float preG = G / wbG;
                const float preB = B / wbB;
                const float maxPre = std::max(preR, std::max(preG, preB));
                if (maxPre > satThresh) {
                    const float blend = clampf((maxPre - satThresh) / (1.0f - satThresh + 0.08f), 0.0f, 1.0f);
                    const float lumPeak = std::max(R, std::max(G, B));
                    R = R + blend * (lumPeak - R);
                    G = G + blend * (lumPeak - G);
                    B = B + blend * (lumPeak - B);
                }

                // Sensor RGB -> Linear sRGB via CCM
                const float lr = std::max(0.0f, ccm[0] * R + ccm[1] * G + ccm[2] * B);
                const float lg = std::max(0.0f, ccm[3] * R + ccm[4] * G + ccm[5] * B);
                const float lb = std::max(0.0f, ccm[6] * R + ccm[7] * G + ccm[8] * B);

                outRow[x * 3 + 0] = lr;
                outRow[x * 3 + 1] = lg;
                outRow[x * 3 + 2] = lb;
            }
        }
    });

    bayerCal.clear();
    bayerCal.shrink_to_fit();

    // 5. Light Shadow-Weighted YCbCr Chroma Denoise (eliminates deep-shadow color blotches)
    if (params.chromaDenoiseStrength > 0.01f) {
        const float cStrength = clampf(params.chromaDenoiseStrength, 0.0f, 1.0f);
        std::vector<float> chromaClean(linearRgb.size());
        parallelForRows(H, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                for (int x = 0; x < W; ++x) {
                    const size_t idx = (static_cast<size_t>(y) * W + x) * 3;
                    const float r0 = linearRgb[idx + 0];
                    const float g0 = linearRgb[idx + 1];
                    const float b0 = linearRgb[idx + 2];
                    const float y0Lum = 0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0;
                    // Only filter deep shadows / mid-shadows where sensor chroma noise lives
                    const float shadowMask = clampf(1.0f - y0Lum / 0.22f, 0.0f, 1.0f) * cStrength;
                    if (shadowMask <= 0.02f || x < 2 || x >= W - 2 || y < 2 || y >= H - 2) {
                        chromaClean[idx + 0] = r0;
                        chromaClean[idx + 1] = g0;
                        chromaClean[idx + 2] = b0;
                        continue;
                    }
                    float sumCb = 0.0f, sumCr = 0.0f, sumW = 0.0f;
                    for (int dy = -2; dy <= 2; dy += 2) {
                        for (int dx = -2; dx <= 2; dx += 2) {
                            const size_t nIdx = (static_cast<size_t>(y + dy) * W + (x + dx)) * 3;
                            const float nr = linearRgb[nIdx + 0];
                            const float ng = linearRgb[nIdx + 1];
                            const float nb = linearRgb[nIdx + 2];
                            const float ny = 0.2126f * nr + 0.7152f * ng + 0.0722f * nb;
                            const float dl = ny - y0Lum;
                            const float w = std::exp(-(dl * dl) / (0.0004f + 0.02f * y0Lum * y0Lum));
                            sumCb += w * (nb - ny);
                            sumCr += w * (nr - ny);
                            sumW += w;
                        }
                    }
                    const float invW = 1.0f / std::max(1e-5f, sumW);
                    const float avgCb = sumCb * invW;
                    const float avgCr = sumCr * invW;
                    const float curCb = b0 - y0Lum;
                    const float curCr = r0 - y0Lum;
                    const float newCb = curCb + shadowMask * (avgCb - curCb);
                    const float newCr = curCr + shadowMask * (avgCr - curCr);

                    const float nr = std::max(0.0f, y0Lum + newCr);
                    const float nb = std::max(0.0f, y0Lum + newCb);
                    const float ng = std::max(0.0f, (y0Lum - 0.2126f * nr - 0.0722f * nb) / 0.7152f);
                    chromaClean[idx + 0] = nr;
                    chromaClean[idx + 1] = ng;
                    chromaClean[idx + 2] = nb;
                }
            }
        });
        linearRgb.swap(chromaClean);
    }

    // 6. Scene-Referred Exposure Normalization + Local Shadow Recovery (preserving L > 1.0 highlights!)
    // Build a coarse 1/16 log-luminance map for natural local shadow lift without halos.
    const int gridW = std::max(4, W / 16);
    const int gridH = std::max(4, H / 16);
    std::vector<float> coarseLogLum(static_cast<size_t>(gridW) * gridH, 0.0f);
    double sumLogLum = 0.0;
    int logCount = 0;

    for (int gy = 0; gy < gridH; ++gy) {
        const int py = clampi(gy * 16 + 8, 0, H - 1);
        for (int gx = 0; gx < gridW; ++gx) {
            const int px = clampi(gx * 16 + 8, 0, W - 1);
            const size_t idx = (static_cast<size_t>(py) * W + px) * 3;
            const float lum = 0.2126f * linearRgb[idx] + 0.7152f * linearRgb[idx + 1] + 0.0722f * linearRgb[idx + 2];
            const float ll = std::log2(std::max(1e-4f, lum));
            coarseLogLum[static_cast<size_t>(gy) * gridW + gx] = ll;
            sumLogLum += ll;
            logCount++;
        }
    }

    // Smooth coarse log-luminance map (2-pass separable box blur)
    std::vector<float> smoothLog(coarseLogLum.size());
    for (int pass = 0; pass < 2; ++pass) {
        for (int y = 0; y < gridH; ++y) {
            for (int x = 0; x < gridW; ++x) {
                float s = 0.0f;
                int cnt = 0;
                for (int d = -2; d <= 2; ++d) {
                    const int nx = clampi(x + d, 0, gridW - 1);
                    s += coarseLogLum[static_cast<size_t>(y) * gridW + nx];
                    cnt++;
                }
                smoothLog[static_cast<size_t>(y) * gridW + x] = s / static_cast<float>(cnt);
            }
        }
        for (int y = 0; y < gridH; ++y) {
            for (int x = 0; x < gridW; ++x) {
                float s = 0.0f;
                int cnt = 0;
                for (int d = -2; d <= 2; ++d) {
                    const int ny = clampi(y + d, 0, gridH - 1);
                    s += smoothLog[static_cast<size_t>(ny) * gridW + x];
                    cnt++;
                }
                coarseLogLum[static_cast<size_t>(y) * gridW + x] = s / static_cast<float>(cnt);
            }
        }
    }

    // Auto-exposure anchor: params.exposureScale already compensates intentional HDR+ burst underexposure.
    // Measure scene geometric mean AFTER exposureScale so we never double-gain into washed-out highlights!
    const float expScale = clampf(params.exposureScale, 0.25f, 4.0f);
    const float geoMeanLum = std::exp2(static_cast<float>(sumLogLum / std::max(1, logCount)));
    const float exposedGeoMean = geoMeanLum * expScale;
    // Target 0.145 linear middle grey (~0.42 sRGB): rich film density with preserved highlight headroom > 1.0.
    const float targetGrey = 0.145f * std::exp2(clampf(params.targetEvBias, -3.0f, 3.0f));
    const float autoGain = clampf(targetGrey / std::max(0.035f, exposedGeoMean), 0.68f, 1.48f);
    const float globalScale = expScale * autoGain;
    const float shadowBoost = clampf(params.shadowBoost, 0.0f, 1.0f);

    // 7. Pack into Canonical RGBA16F + Sanity Audit
    res.width = W;
    res.height = H;
    res.anchorFrameIndex = anchorIdx;
    res.mergedFrames = N;
    const uint64_t bins = totalFreqBins.load();
    res.alignmentRejectionRatio = bins > 0 ? static_cast<float>(rejectedFreqBins.load()) / static_cast<float>(bins) : 0.0f;
    res.rgba16f.resize(static_cast<size_t>(W) * H * 4);

    std::atomic<int> nanCount{0};
    std::atomic<uint64_t> clippedCount{0};
    std::atomic<double> lumAccum{0.0};
    std::atomic<float> peakLum{0.0f};

    const float inv16 = 1.0f / 16.0f;
    parallelForRows(H, [&](int y0, int y1) {
        int localNans = 0;
        uint64_t localClipped = 0;
        double localLumSum = 0.0;
        float localPeak = 0.0f;

        for (int y = y0; y < y1; ++y) {
            const float fy = clampf(y * inv16 - 0.5f, 0.0f, static_cast<float>(gridH - 1));
            const int gy0 = static_cast<int>(fy);
            const int gy1 = std::min(gy0 + 1, gridH - 1);
            const float ty = fy - gy0;

            for (int x = 0; x < W; ++x) {
                const float fx = clampf(x * inv16 - 0.5f, 0.0f, static_cast<float>(gridW - 1));
                const int gx0 = static_cast<int>(fx);
                const int gx1 = std::min(gx0 + 1, gridW - 1);
                const float tx = fx - gx0;

                const float l00 = coarseLogLum[static_cast<size_t>(gy0) * gridW + gx0];
                const float l10 = coarseLogLum[static_cast<size_t>(gy0) * gridW + gx1];
                const float l01 = coarseLogLum[static_cast<size_t>(gy1) * gridW + gx0];
                const float l11 = coarseLogLum[static_cast<size_t>(gy1) * gridW + gx1];
                const float baseLog = (l00 + tx * (l10 - l00)) * (1.0f - ty) + (l01 + tx * (l11 - l01)) * ty;
                const float baseLum = std::exp2(baseLog) * globalScale;

                // Gentle deep-shadow rescue ONLY below 0.16 linear so blacks stay rich and punchy like film!
                float localGain = 1.0f;
                if (shadowBoost > 0.01f && baseLum < 0.16f) {
                    const float deficit = clampf((0.16f - baseLum) / 0.16f, 0.0f, 1.0f);
                    localGain = 1.0f + shadowBoost * 0.52f * deficit * deficit;
                }

                const float scale = globalScale * localGain;
                const size_t sIdx = (static_cast<size_t>(y) * W + x) * 3;
                float r = linearRgb[sIdx + 0] * scale;
                float g = linearRgb[sIdx + 1] * scale;
                float b = linearRgb[sIdx + 2] * scale;

                if (!std::isfinite(r) || !std::isfinite(g) || !std::isfinite(b)) {
                    localNans++;
                    r = std::isfinite(r) ? r : 0.0f;
                    g = std::isfinite(g) ? g : 0.0f;
                    b = std::isfinite(b) ? b : 0.0f;
                }

                // Cap extreme values well above 1.0 (e.g., 8.0) to prevent FP16 overflow while preserving true halation headroom
                r = clampf(r, 0.0f, 8.0f);
                g = clampf(g, 0.0f, 8.0f);
                b = clampf(b, 0.0f, 8.0f);

                const float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                localLumSum += lum;
                if (lum > localPeak) localPeak = lum;
                if (lum > 1.0f) localClipped++;

                const size_t dIdx = (static_cast<size_t>(y) * W + x) * 4;
                res.rgba16f[dIdx + 0] = floatToHalf(r);
                res.rgba16f[dIdx + 1] = floatToHalf(g);
                res.rgba16f[dIdx + 2] = floatToHalf(b);
                res.rgba16f[dIdx + 3] = 0x3C00u; // 1.0h
            }
        }

        nanCount.fetch_add(localNans, std::memory_order_relaxed);
        clippedCount.fetch_add(localClipped, std::memory_order_relaxed);
        double oldSum = lumAccum.load(std::memory_order_relaxed);
        while (!lumAccum.compare_exchange_weak(oldSum, oldSum + localLumSum, std::memory_order_relaxed)) {}
        float oldPeak = peakLum.load(std::memory_order_relaxed);
        while (localPeak > oldPeak && !peakLum.compare_exchange_weak(oldPeak, localPeak, std::memory_order_relaxed)) {}
    });

    const double totalPx = static_cast<double>(W) * H;
    res.nanPixelCount = nanCount.load();
    res.meanLuminance = static_cast<float>(lumAccum.load() / std::max(1.0, totalPx));
    res.peakLuminance = peakLum.load();
    res.clippedWhiteRatio = static_cast<float>(clippedCount.load() / std::max(1.0, totalPx));
    res.ok = true;
    return res;
}

} // namespace openfilm
