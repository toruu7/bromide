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

// L1 cost between an 8x8-ish block of the reference at (rx0, ry0) and the alternate at (rx0+dx, ry0+dy).
// Returns a huge value when the displaced block falls outside the image.
float blockCostL1(const float* refImg, const float* altImg, int w, int h,
                  int rx0, int ry0, int blockSize, int dx, int dy) {
    const int ax0 = rx0 + dx;
    const int ay0 = ry0 + dy;
    if (ax0 < 0 || ay0 < 0 || ax0 + blockSize > w || ay0 + blockSize > h ||
        rx0 < 0 || ry0 < 0 || rx0 + blockSize > w || ry0 + blockSize > h) {
        return 1e30f;
    }
    float cost = 0.0f;
    for (int j = 0; j < blockSize; ++j) {
        const float* rRow = refImg + static_cast<size_t>(ry0 + j) * w + rx0;
        const float* aRow = altImg + static_cast<size_t>(ay0 + j) * w + ax0;
        for (int i = 0; i < blockSize; ++i) cost += std::fabs(rRow[i] - aRow[i]);
    }
    return cost;
}

inline int floorDiv(int a, int b) {
    return (a >= 0) ? (a / b) : -((-a + b - 1) / b);
}

struct TileShift {
    int16_t dx = 0;
    int16_t dy = 0;
};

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

HdrPlusResult processRawBurst(
    const std::vector<RawFrameInput>& frames,
    const HdrPlusParams& params,
    const Rgba16fRowSink& sink
) {
    HdrPlusResult res;
    if (frames.empty() || params.width < 16 || params.height < 16) {
        res.errorMessage = "Empty burst or invalid dimensions";
        return res;
    }
    if (!sink) {
        res.errorMessage = "Missing output sink";
        return res;
    }

    const int W = params.width & ~1;
    const int H = params.height & ~1;
    const int halfW = W / 2;
    const int halfH = H / 2;
    const int N = static_cast<int>(frames.size());
    const float whiteLevel = std::max(params.whiteLevel, 255.0f);
    const float invWhite = 1.0f / whiteLevel;
    // Monochrome / NIR sensors (and the exotic per-pixel RGB arrangement) carry no colour mosaic:
    // every photosite is the same channel, black levels are positional, and there is nothing to demosaic.
    const bool mono = params.cfaPattern < 0 || params.cfaPattern > 3;
    auto chanAt = [&](int x, int y) -> int {
        return mono ? (((y & 1) << 1) | (x & 1)) : cfaChannelAt(x, y, params.cfaPattern);
    };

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

    const RawFrameInput& refFrame = frames[anchorIdx];
    const QuadOffsets qOff = getQuadOffsets(mono ? 0 : params.cfaPattern);
    // Offsets of channel c inside a 2x2 quad. For mono sensors channel == position.
    const int cOffX[4] = {mono ? 0 : qOff.rx, mono ? 1 : qOff.grx, mono ? 0 : qOff.gbx, mono ? 1 : qOff.bx};
    const int cOffY[4] = {mono ? 0 : qOff.ry, mono ? 0 : qOff.gry, mono ? 1 : qOff.gby, mono ? 1 : qOff.by};

    float invRange[4];
    for (int c = 0; c < 4; ++c) {
        invRange[c] = 1.0f / std::max(1.0f, whiteLevel - params.blackLevel[c]);
    }

    // 2. Alignment. Coarse-to-fine search on a non-overlapping 8x8-quad grid, then each half-step
    // overlapping merge tile picks the best of its neighbouring grid vectors. All vectors are resolved
    // before the merge so the pyramids can be released before the merged plane is allocated.
    constexpr int kTile = 8;
    constexpr int kStep = kTile / 2;
    const int gridX = (halfW + kTile - 1) / kTile;
    const int gridY = (halfH + kTile - 1) / kTile;
    // Overlapping tiles start at quad -kStep so every quad is covered by exactly two tiles per axis.
    const int otX = (halfW - 1) / kStep + 2;
    const int otY = (halfH - 1) / kStep + 2;
    std::vector<TileShift> tileShift;

    if (N > 1) {
        const LumaPyramid& refPyr = pyramids[anchorIdx];
        std::vector<TileShift> gridShift(static_cast<size_t>(N) * gridX * gridY);
        parallelForRows(gridY, [&](int gy0, int gy1) {
            for (int gy = gy0; gy < gy1; ++gy) {
                const int qy0 = std::min(gy * kTile, std::max(0, halfH - kTile));
                for (int gx = 0; gx < gridX; ++gx) {
                    const int qx0 = std::min(gx * kTile, std::max(0, halfW - kTile));
                    for (int k = 0; k < N; ++k) {
                        if (k == anchorIdx) continue;
                        const LumaPyramid& altPyr = pyramids[k];
                        int dx = 0, dy = 0;
                        searchBlockL1(refPyr.lvl[2].data(), altPyr.lvl[2].data(),
                                      refPyr.w[2], refPyr.h[2], qx0 / 4, qy0 / 4, 4, 0, 0, 4, dx, dy);
                        searchBlockL1(refPyr.lvl[1].data(), altPyr.lvl[1].data(),
                                      refPyr.w[1], refPyr.h[1], qx0 / 2, qy0 / 2, 6, dx * 2, dy * 2, 2, dx, dy);
                        searchBlockL1(refPyr.lvl[0].data(), altPyr.lvl[0].data(),
                                      refPyr.w[0], refPyr.h[0], qx0, qy0, kTile, dx * 2, dy * 2, 2, dx, dy);
                        TileShift& ts = gridShift[(static_cast<size_t>(k) * gridY + gy) * gridX + gx];
                        ts.dx = static_cast<int16_t>(dx);
                        ts.dy = static_cast<int16_t>(dy);
                    }
                }
            }
        });

        tileShift.resize(static_cast<size_t>(N) * otX * otY);
        parallelForRows(otY, [&](int ty0, int ty1) {
            for (int ty = ty0; ty < ty1; ++ty) {
                const int oy = ty * kStep - kStep;
                const int by = clampi(oy, 0, std::max(0, halfH - kTile));
                const int gyLo = clampi(floorDiv(oy, kTile), 0, gridY - 1);
                const int gyHi = clampi(floorDiv(oy, kTile) + 1, 0, gridY - 1);
                for (int tx = 0; tx < otX; ++tx) {
                    const int ox = tx * kStep - kStep;
                    const int bx = clampi(ox, 0, std::max(0, halfW - kTile));
                    const int gxLo = clampi(floorDiv(ox, kTile), 0, gridX - 1);
                    const int gxHi = clampi(floorDiv(ox, kTile) + 1, 0, gridX - 1);
                    for (int k = 0; k < N; ++k) {
                        if (k == anchorIdx) continue;
                        const LumaPyramid& altPyr = pyramids[k];
                        const int gys[2] = {gyLo, gyHi};
                        const int gxs[2] = {gxLo, gxHi};
                        TileShift best = gridShift[(static_cast<size_t>(k) * gridY + gyLo) * gridX + gxLo];
                        float bestCost = 1e31f;
                        for (int a = 0; a < 2; ++a) {
                            for (int b = 0; b < 2; ++b) {
                                const TileShift cand = gridShift[(static_cast<size_t>(k) * gridY + gys[a]) * gridX + gxs[b]];
                                const float cost = blockCostL1(refPyr.lvl[0].data(), altPyr.lvl[0].data(),
                                                               refPyr.w[0], refPyr.h[0], bx, by, kTile, cand.dx, cand.dy);
                                if (cost < bestCost) {
                                    bestCost = cost;
                                    best = cand;
                                }
                            }
                        }
                        tileShift[(static_cast<size_t>(k) * otY + ty) * otX + tx] = best;
                    }
                }
            }
        });
    }

    // Alignment pyramids (~1.3x a quarter-res float plane per frame) are no longer needed
    pyramids.clear();
    pyramids.shrink_to_fit();

    // 3. 2D DCT Wiener frequency merge with half-overlapping, sin^2-windowed tiles (no block seams).
    // Produces a normalized [0..~1.5+] merged Bayer plane in linear sensor units.
    std::vector<float> mergedBayer(static_cast<size_t>(W) * H, 0.0f);
    std::atomic<uint64_t> totalFreqBins{0};
    std::atomic<uint64_t> rejectedFreqBins{0};

    if (N == 1) {
        parallelForRows(H, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const uint16_t* src = refFrame.data + static_cast<size_t>(y) * refFrame.rowStrideSamples;
                float* dst = mergedBayer.data() + static_cast<size_t>(y) * W;
                for (int x = 0; x < W; ++x) {
                    const int c = chanAt(x, y);
                    dst[x] = (static_cast<float>(src[x]) - params.blackLevel[c]) * invRange[c];
                }
            }
        });
    } else {
        // sin^2 window: w(i) + w(i + 4) == 1, so two half-overlapping tiles per axis sum to exactly 1.
        float win[kTile];
        for (int i = 0; i < kTile; ++i) {
            const float s = std::sin(kPi * (static_cast<float>(i) + 0.5f) / static_cast<float>(kTile));
            win[i] = s * s;
        }

        // Even and odd tile rows overlap each other, so process them in two separate parallel phases:
        // inside one phase, tile rows are a full tile apart and never touch the same output rows.
        for (int phase = 0; phase < 2; ++phase) {
            const int rowsInPhase = (otY - phase + 1) / 2;
            parallelForRows(rowsInPhase, [&](int r0, int r1) {
                uint64_t localBins = 0;
                uint64_t localRejected = 0;
                float refPatch[64];
                float refDct[64];
                float altPatch[64];
                float altDct[64];
                float accumDct[64];
                float mergedPatch[64];

                for (int r = r0; r < r1; ++r) {
                    const int ty = r * 2 + phase;
                    const int oy = ty * kStep - kStep;
                    for (int tx = 0; tx < otX; ++tx) {
                        const int ox = tx * kStep - kStep;
                        for (int c = 0; c < 4; ++c) {
                            const int cx = cOffX[c];
                            const int cy = cOffY[c];
                            const float blk = params.blackLevel[c];
                            const float invR = invRange[c];

                            float patchMean = 0.0f;
                            for (int j = 0; j < 8; ++j) {
                                const int py = clampi(oy + j, 0, halfH - 1) * 2 + cy;
                                const uint16_t* row = refFrame.data + static_cast<size_t>(py) * refFrame.rowStrideSamples;
                                for (int i = 0; i < 8; ++i) {
                                    const int px = clampi(ox + i, 0, halfW - 1) * 2 + cx;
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
                                const TileShift ts = tileShift[(static_cast<size_t>(k) * otY + ty) * otX + tx];
                                for (int j = 0; j < 8; ++j) {
                                    const int py = clampi(oy + ts.dy + j, 0, halfH - 1) * 2 + cy;
                                    const uint16_t* row = altFrame.data + static_cast<size_t>(py) * altFrame.rowStrideSamples;
                                    for (int i = 0; i < 8; ++i) {
                                        const int px = clampi(ox + ts.dx + i, 0, halfW - 1) * 2 + cx;
                                        altPatch[j * 8 + i] = (static_cast<float>(row[px]) - blk) * invR;
                                    }
                                }
                                forwardDct8x8(altPatch, altDct);

                                for (int b = 0; b < 64; ++b) {
                                    const float diff = altDct[b] - refDct[b];
                                    const float d2 = diff * diff;
                                    // Wiener shrinkage: weight approaches 1 (reject alt) when d2 >> sigma2
                                    const float rejectW = d2 / (d2 + sigma2);
                                    accumDct[b] += refDct[b] + (1.0f - rejectW) * diff;
                                    localBins++;
                                    if (rejectW > 0.65f) localRejected++;
                                }
                            }

                            const float invN = 1.0f / static_cast<float>(N);
                            for (int b = 0; b < 64; ++b) accumDct[b] *= invN;
                            inverseDct8x8(accumDct, mergedPatch);

                            for (int j = 0; j < 8; ++j) {
                                const int qy = oy + j;
                                if (qy < 0 || qy >= halfH) continue;
                                float* dstRow = mergedBayer.data() + static_cast<size_t>(qy * 2 + cy) * W;
                                for (int i = 0; i < 8; ++i) {
                                    const int qx = ox + i;
                                    if (qx < 0 || qx >= halfW) continue;
                                    dstRow[qx * 2 + cx] += win[j] * win[i] * std::max(0.0f, mergedPatch[j * 8 + i]);
                                }
                            }
                        }
                    }
                }
                totalFreqBins.fetch_add(localBins, std::memory_order_relaxed);
                rejectedFreqBins.fetch_add(localRejected, std::memory_order_relaxed);
            });
        }
    }
    tileShift.clear();
    tileShift.shrink_to_fit();

    // 4. Lens shading correction + white balance, in place.
    // Normalize WB gains relative to minimum gain so highlights stay >= 1.0 in linear light.
    const float rawWbR = std::max(0.25f, params.wbGains[0]);
    const float rawWbG = std::max(0.25f, params.wbGains[1]);
    const float rawWbB = std::max(0.25f, params.wbGains[2]);
    const float minWb = std::min(rawWbR, std::min(rawWbG, rawWbB));
    const float wbR = mono ? 1.0f : rawWbR / minWb;
    const float wbG = mono ? 1.0f : rawWbG / minWb;
    const float wbB = mono ? 1.0f : rawWbB / minWb;
    const float invWm1 = 1.0f / std::max(1, W - 1);
    const float invHm1 = 1.0f / std::max(1, H - 1);

    parallelForRows(H, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float v = static_cast<float>(y) * invHm1;
            float* row = mergedBayer.data() + static_cast<size_t>(y) * W;
            for (int x = 0; x < W; ++x) {
                const int c = chanAt(x, y);
                const float lsc = sampleLsc(params.lensShadingMap, params.lscWidth, params.lscHeight,
                                            static_cast<float>(x) * invWm1, v, c);
                const float gain = (c == 0) ? wbR : ((c == 3) ? wbB : wbG);
                float val = std::max(0.0f, row[x]) * lsc * gain;
                if (!std::isfinite(val)) val = 0.0f;
                row[x] = val;
            }
        }
    });
    const std::vector<float>& bayerCal = mergedBayer;

    // 5. Pointwise Malvar-He-Cutler 5x5 demosaic + highlight reconstruction + CCM.
    // Row-normalize CCM so neutral white stays neutral
    float ccm[9];
    for (int r = 0; r < 3; ++r) {
        const float sum = params.ccm[r * 3] + params.ccm[r * 3 + 1] + params.ccm[r * 3 + 2];
        const float inv = (std::fabs(sum) > 1e-4f) ? (1.0f / sum) : 1.0f;
        for (int k = 0; k < 3; ++k) ccm[r * 3 + k] = params.ccm[r * 3 + k] * inv;
    }
    auto at = [&](int x, int y) -> float {
        return bayerCal[static_cast<size_t>(clampi(y, 0, H - 1)) * W + clampi(x, 0, W - 1)];
    };
    const float satThresh = 0.96f; // channel clip threshold in pre-WB normalized units

    auto demosaicAt = [&](int x, int y, float* out) {
        const float p = at(x, y);
        if (mono) {
            out[0] = out[1] = out[2] = p;
            return;
        }
        const int c = cfaChannelAt(x, y, params.cfaPattern);
        float R = 0.0f, G = 0.0f, B = 0.0f;
        if (c == 0 || c == 3) {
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
            const float horiz = at(x - 1, y) + at(x + 1, y);
            const float vert = at(x, y - 1) + at(x, y + 1);
            const float dDiag = at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1);
            const float h2 = at(x - 2, y) + at(x + 2, y);
            const float v2 = at(x, y - 2) + at(x, y + 2);
            const float estH = (5.0f * p + 4.0f * horiz - dDiag - h2 + 0.5f * v2) * 0.125f;
            const float estV = (5.0f * p + 4.0f * vert - dDiag - v2 + 0.5f * h2) * 0.125f;
            G = p;
            if (c == 1) {
                R = std::max(0.0f, estH); // Gr: R horizontal, B vertical
                B = std::max(0.0f, estV);
            } else {
                R = std::max(0.0f, estV); // Gb: B horizontal, R vertical
                B = std::max(0.0f, estH);
            }
        }

        // Smooth highlight desaturation when a channel saturates so bright lights stay white (no pink cast)
        const float maxPre = std::max(R / wbR, std::max(G / wbG, B / wbB));
        if (maxPre > satThresh) {
            const float blend = clampf((maxPre - satThresh) / (1.0f - satThresh + 0.08f), 0.0f, 1.0f);
            const float lumPeak = std::max(R, std::max(G, B));
            R = R + blend * (lumPeak - R);
            G = G + blend * (lumPeak - G);
            B = B + blend * (lumPeak - B);
        }

        out[0] = std::max(0.0f, ccm[0] * R + ccm[1] * G + ccm[2] * B);
        out[1] = std::max(0.0f, ccm[3] * R + ccm[4] * G + ccm[5] * B);
        out[2] = std::max(0.0f, ccm[6] * R + ccm[7] * G + ccm[8] * B);
    };

    // 6. Coarse 1/16 log-luminance map from point samples (for exposure and local shadow lift)
    const int gridW = std::max(4, W / 16);
    const int gridH = std::max(4, H / 16);
    std::vector<float> coarseLogLum(static_cast<size_t>(gridW) * gridH, 0.0f);
    double sumLogLum = 0.0;
    for (int gy = 0; gy < gridH; ++gy) {
        const int py = clampi(gy * 16 + 8, 0, H - 1);
        for (int gx = 0; gx < gridW; ++gx) {
            const int px = clampi(gx * 16 + 8, 0, W - 1);
            float rgb[3];
            demosaicAt(px, py, rgb);
            const float lum = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
            const float ll = std::log2(std::max(1e-4f, lum));
            coarseLogLum[static_cast<size_t>(gy) * gridW + gx] = ll;
            sumLogLum += ll;
        }
    }
    const int logCount = gridW * gridH;

    // Smooth coarse log-luminance map (2-pass separable box blur)
    std::vector<float> smoothLog(coarseLogLum.size());
    for (int pass = 0; pass < 2; ++pass) {
        for (int y = 0; y < gridH; ++y) {
            for (int x = 0; x < gridW; ++x) {
                float s = 0.0f;
                for (int d = -2; d <= 2; ++d) s += coarseLogLum[static_cast<size_t>(y) * gridW + clampi(x + d, 0, gridW - 1)];
                smoothLog[static_cast<size_t>(y) * gridW + x] = s / 5.0f;
            }
        }
        for (int y = 0; y < gridH; ++y) {
            for (int x = 0; x < gridW; ++x) {
                float s = 0.0f;
                for (int d = -2; d <= 2; ++d) s += smoothLog[static_cast<size_t>(clampi(y + d, 0, gridH - 1)) * gridW + x];
                coarseLogLum[static_cast<size_t>(y) * gridW + x] = s / 5.0f;
            }
        }
    }

    // Auto-exposure anchor: params.exposureScale already compensates intentional HDR+ burst underexposure.
    // Measure scene geometric mean AFTER exposureScale so we never double-gain into washed-out highlights.
    const float expScale = clampf(params.exposureScale, 0.25f, 4.0f);
    const float geoMeanLum = std::exp2(static_cast<float>(sumLogLum / std::max(1, logCount)));
    const float exposedGeoMean = geoMeanLum * expScale;
    // Target 0.145 linear middle grey (~0.42 sRGB), shifted by the user's own exposure bias.
    const float targetGrey = 0.145f * std::exp2(clampf(params.targetEvBias, -3.0f, 3.0f));
    const float autoGain = clampf(targetGrey / std::max(0.035f, exposedGeoMean), 0.68f, 1.48f);
    const float globalScale = expScale * autoGain;
    const float shadowBoost = clampf(params.shadowBoost, 0.0f, 1.0f);
    const bool denoise = !mono && params.chromaDenoiseStrength > 0.01f;
    const float cStrength = clampf(params.chromaDenoiseStrength, 0.0f, 1.0f);

    // 7. Strip pass: demosaic (with a 2-row apron) -> shadow chroma denoise -> exposure -> RGBA16F -> sink
    res.width = W;
    res.height = H;
    res.anchorFrameIndex = anchorIdx;
    res.mergedFrames = N;
    const uint64_t bins = totalFreqBins.load();
    res.alignmentRejectionRatio = bins > 0 ? static_cast<float>(rejectedFreqBins.load()) / static_cast<float>(bins) : 0.0f;

    std::atomic<int> nanCount{0};
    std::atomic<uint64_t> clippedCount{0};
    std::atomic<double> lumAccum{0.0};
    std::atomic<float> peakLum{0.0f};
    std::atomic<bool> sinkFailed{false};

    constexpr int kStrip = 32;
    constexpr int kApron = 2;
    const float inv16 = 1.0f / 16.0f;
    parallelForRows(H, [&](int y0, int y1) {
        int localNans = 0;
        uint64_t localClipped = 0;
        double localLumSum = 0.0;
        float localPeak = 0.0f;
        std::vector<float> rgbBuf(static_cast<size_t>(kStrip + 2 * kApron) * W * 3);
        std::vector<uint16_t> outBuf(static_cast<size_t>(kStrip) * W * 4);

        for (int s0 = y0; s0 < y1 && !sinkFailed.load(std::memory_order_relaxed); s0 += kStrip) {
            const int s1 = std::min(y1, s0 + kStrip);
            const int r0 = std::max(0, s0 - kApron);
            const int r1 = std::min(H, s1 + kApron);
            for (int y = r0; y < r1; ++y) {
                float* dst = rgbBuf.data() + static_cast<size_t>(y - r0) * W * 3;
                for (int x = 0; x < W; ++x) demosaicAt(x, y, dst + x * 3);
            }
            auto rgbAt = [&](int x, int y) -> const float* {
                return rgbBuf.data() + (static_cast<size_t>(y - r0) * W + x) * 3;
            };

            for (int y = s0; y < s1; ++y) {
                const float fy = clampf(y * inv16 - 0.5f, 0.0f, static_cast<float>(gridH - 1));
                const int gy0 = static_cast<int>(fy);
                const int gy1 = std::min(gy0 + 1, gridH - 1);
                const float ty = fy - gy0;
                uint16_t* outRow = outBuf.data() + static_cast<size_t>(y - s0) * W * 4;

                for (int x = 0; x < W; ++x) {
                    const float* px = rgbAt(x, y);
                    float r = px[0], g = px[1], b = px[2];

                    // Light shadow-weighted YCbCr chroma denoise (removes deep-shadow colour blotches)
                    if (denoise && x >= 2 && x < W - 2 && y >= 2 && y < H - 2) {
                        const float y0Lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                        const float shadowMask = clampf(1.0f - y0Lum / 0.22f, 0.0f, 1.0f) * cStrength;
                        if (shadowMask > 0.02f) {
                            float sumCb = 0.0f, sumCr = 0.0f, sumW = 0.0f;
                            for (int dy = -2; dy <= 2; dy += 2) {
                                for (int dx = -2; dx <= 2; dx += 2) {
                                    const float* n = rgbAt(x + dx, y + dy);
                                    const float ny = 0.2126f * n[0] + 0.7152f * n[1] + 0.0722f * n[2];
                                    const float dl = ny - y0Lum;
                                    const float w = std::exp(-(dl * dl) / (0.0004f + 0.02f * y0Lum * y0Lum));
                                    sumCb += w * (n[2] - ny);
                                    sumCr += w * (n[0] - ny);
                                    sumW += w;
                                }
                            }
                            const float invW = 1.0f / std::max(1e-5f, sumW);
                            const float curCb = b - y0Lum;
                            const float curCr = r - y0Lum;
                            const float newCb = curCb + shadowMask * (sumCb * invW - curCb);
                            const float newCr = curCr + shadowMask * (sumCr * invW - curCr);
                            r = std::max(0.0f, y0Lum + newCr);
                            b = std::max(0.0f, y0Lum + newCb);
                            g = std::max(0.0f, (y0Lum - 0.2126f * r - 0.0722f * b) / 0.7152f);
                        }
                    }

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

                    // Gentle deep-shadow rescue ONLY below 0.16 linear so blacks stay rich like film
                    float localGain = 1.0f;
                    if (shadowBoost > 0.01f && baseLum < 0.16f) {
                        const float deficit = clampf((0.16f - baseLum) / 0.16f, 0.0f, 1.0f);
                        localGain = 1.0f + shadowBoost * 0.52f * deficit * deficit;
                    }
                    const float scale = globalScale * localGain;
                    r *= scale;
                    g *= scale;
                    b *= scale;

                    if (!std::isfinite(r) || !std::isfinite(g) || !std::isfinite(b)) {
                        localNans++;
                        r = std::isfinite(r) ? r : 0.0f;
                        g = std::isfinite(g) ? g : 0.0f;
                        b = std::isfinite(b) ? b : 0.0f;
                    }
                    // Cap well above 1.0 to prevent FP16 overflow while preserving halation headroom
                    r = clampf(r, 0.0f, 8.0f);
                    g = clampf(g, 0.0f, 8.0f);
                    b = clampf(b, 0.0f, 8.0f);

                    const float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                    localLumSum += lum;
                    if (lum > localPeak) localPeak = lum;
                    if (lum > 1.0f) localClipped++;

                    outRow[x * 4 + 0] = floatToHalf(r);
                    outRow[x * 4 + 1] = floatToHalf(g);
                    outRow[x * 4 + 2] = floatToHalf(b);
                    outRow[x * 4 + 3] = 0x3C00u; // 1.0h
                }
            }
            if (!sink(s0, s1 - s0, outBuf.data())) {
                sinkFailed.store(true, std::memory_order_relaxed);
            }
        }

        nanCount.fetch_add(localNans, std::memory_order_relaxed);
        clippedCount.fetch_add(localClipped, std::memory_order_relaxed);
        double oldSum = lumAccum.load(std::memory_order_relaxed);
        while (!lumAccum.compare_exchange_weak(oldSum, oldSum + localLumSum, std::memory_order_relaxed)) {}
        float oldPeak = peakLum.load(std::memory_order_relaxed);
        while (localPeak > oldPeak && !peakLum.compare_exchange_weak(oldPeak, localPeak, std::memory_order_relaxed)) {}
    });

    if (sinkFailed.load()) {
        res.errorMessage = "Output sink failed";
        return res;
    }
    const double totalPx = static_cast<double>(W) * H;
    res.nanPixelCount = nanCount.load();
    res.meanLuminance = static_cast<float>(lumAccum.load() / std::max(1.0, totalPx));
    res.peakLuminance = peakLum.load();
    res.clippedWhiteRatio = static_cast<float>(clippedCount.load() / std::max(1.0, totalPx));
    res.ok = true;
    return res;
}

HdrPlusResult processRawBurstToLinearRgba16f(
    const std::vector<RawFrameInput>& frames,
    const HdrPlusParams& params
) {
    std::vector<uint16_t> image;
    const int W = params.width & ~1;
    if (W > 0 && params.height > 0) image.resize(static_cast<size_t>(W) * (params.height & ~1) * 4);
    auto sink = [&](int y0, int rows, const uint16_t* rgba) -> bool {
        std::memcpy(image.data() + static_cast<size_t>(y0) * W * 4, rgba,
                    static_cast<size_t>(rows) * W * 4 * sizeof(uint16_t));
        return true;
    };
    HdrPlusResult res = processRawBurst(frames, params, sink);
    if (res.ok) res.rgba16f = std::move(image);
    return res;
}

} // namespace openfilm
