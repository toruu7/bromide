// Host-side regression tests for the HDR+ merge core. Build and run on any C++20 compiler:
//   g++ -std=c++20 -O2 -pthread -Icore-camera/src/main/cpp
//       core-camera/src/test/cpp/hdrplus_core_test.cpp core-camera/src/main/cpp/hdrplus_core.cpp -o hdrplus_test
//   ./hdrplus_test
#include "hdrplus_core.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <random>
#include <vector>

using namespace openfilm;

static int gFailures = 0;
#define CHECK(cond, ...)                                                   \
    do {                                                                   \
        if (!(cond)) {                                                     \
            std::printf("FAIL %s:%d: %s -- ", __FILE__, __LINE__, #cond); \
            std::printf(__VA_ARGS__);                                      \
            std::printf("\n");                                             \
            ++gFailures;                                                   \
        }                                                                  \
    } while (0)

static float lumAt(const HdrPlusResult& r, int x, int y) {
    const size_t i = (static_cast<size_t>(y) * r.width + x) * 4;
    return 0.2126f * halfToFloat(r.rgba16f[i]) + 0.7152f * halfToFloat(r.rgba16f[i + 1]) +
           0.0722f * halfToFloat(r.rgba16f[i + 2]);
}

static float meanLum(const HdrPlusResult& r) {
    double s = 0;
    for (int y = 0; y < r.height; ++y)
        for (int x = 0; x < r.width; ++x) s += lumAt(r, x, y);
    return static_cast<float>(s / (static_cast<double>(r.width) * r.height));
}

struct Burst {
    int w, h, stride;
    std::vector<std::vector<uint16_t>> frames;
    std::vector<RawFrameInput> inputs() const {
        std::vector<RawFrameInput> in;
        for (auto& f : frames) in.push_back({f.data(), w, h, stride});
        return in;
    }
};

// Scene function in [0,1] relative units; frames are shifted by whole Bayer quads (2 px)
template <typename Scene>
static Burst makeBurst(int w, int h, int n, float gain, float noiseSigma, Scene scene, unsigned seed = 7) {
    Burst b{w, h, w + 8, {}};
    std::mt19937 rng(seed);
    std::normal_distribution<float> noise(0.f, noiseSigma);
    b.frames.assign(n, std::vector<uint16_t>(static_cast<size_t>(b.stride) * h));
    for (int k = 0; k < n; ++k) {
        const int sx = (k % 2) * 2, sy = ((k / 2) % 2) * 2;
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const float v = 64 + scene(x + sx, y + sy) * gain * (1023 - 64) + noise(rng);
                b.frames[k][static_cast<size_t>(y) * b.stride + x] = static_cast<uint16_t>(std::clamp(v, 0.f, 1023.f));
            }
    }
    return b;
}

static HdrPlusParams baseParams(int w, int h) {
    HdrPlusParams p;
    p.width = w;
    p.height = h;
    p.whiteLevel = 1023;
    p.wbGains[0] = p.wbGains[1] = p.wbGains[2] = 1.0f;
    return p;
}

static void testHalfFloat() {
    for (float v : {0.0f, 1e-5f, 0.18f, 1.0f, 3.7f, 8.0f}) {
        const float back = halfToFloat(floatToHalf(v));
        CHECK(std::fabs(back - v) <= std::max(1e-6f, v * 1e-3f), "half round trip %f -> %f", v, back);
    }
    CHECK(halfToFloat(floatToHalf(70000.0f)) == 65504.0f, "overflow clamps to max half");
}

static void testTargetEvBias() {
    auto scene = [](int x, int y) { return 0.06f + 0.04f * std::sin(x * 0.07f) * std::cos(y * 0.05f); };
    auto run = [&](float ev) {
        Burst b = makeBurst(256, 192, 4, std::exp2(ev), 4.f, scene);
        HdrPlusParams p = baseParams(b.w, b.h);
        p.targetEvBias = ev;
        HdrPlusResult r = processRawBurstToLinearRgba16f(b.inputs(), p);
        CHECK(r.ok && r.mergedFrames == 4 && r.nanPixelCount == 0, "merge ok");
        return r.ok ? meanLum(r) : 0.f;
    };
    const float m0 = run(0), mp = run(1), mm = run(-1);
    std::printf("ev bias: 0EV=%.4f +1EV x%.2f -1EV x%.2f\n", m0, mp / m0, mm / m0);
    CHECK(mp / m0 > 1.7f && mp / m0 < 2.3f, "+1 EV should roughly double, got x%.2f", mp / m0);
    CHECK(mm / m0 > 0.43f && mm / m0 < 0.6f, "-1 EV should roughly halve, got x%.2f", mm / m0);
}

// Overlapping windowed tiles must not leave a 16 px block grid. Alternate frames carry a smooth local
// difference (like slight motion) so the Wiener merge accepts them to a different degree per tile; with
// non-overlapping tiles that shows up as steps at every tile edge.
static void testNoBlockSeams() {
    const int w = 512, h = 384, n = 4;
    const float A = 30.f;
    std::mt19937 rng(5);
    std::normal_distribution<float> nd(0, 3.f);
    std::vector<std::vector<uint16_t>> fr(n, std::vector<uint16_t>(static_cast<size_t>(w) * h));
    for (int k = 0; k < n; ++k)
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const float local = k ? A * std::sin(x * 0.045f + k) * std::cos(y * 0.037f - k) : 0.f;
                const float v = 64 + 0.2f * 959 + local + nd(rng);
                fr[k][static_cast<size_t>(y) * w + x] = static_cast<uint16_t>(std::clamp(v, 0.f, 1023.f));
            }
    std::vector<RawFrameInput> in;
    for (auto& f : fr) in.push_back({f.data(), w, h, w});
    HdrPlusParams p = baseParams(w, h);
    p.chromaDenoiseStrength = 0.0f;
    p.shadowBoost = 0.0f;
    HdrPlusResult r = processRawBurstToLinearRgba16f(in, p);
    CHECK(r.ok, "merge ok");
    if (!r.ok) return;
    // Step across a vertical line (2-column means over a 16-row band, minus the local slope), at old
    // tile edges (x = 16k) versus tile centres (x = 16k + 8).
    auto colSum = [&](int x, int y0) {
        double s = 0;
        for (int y = y0; y < y0 + 16; ++y) s += lumAt(r, x, y) + lumAt(r, x + 1, y);
        return s;
    };
    double edge = 0, centre = 0;
    long nEdge = 0, nCentre = 0;
    for (int by = 1; by < h / 16 - 1; ++by) {
        for (int bx = 1; bx < w / 16 - 1; ++bx) {
            for (int off : {0, 8}) {
                const int x = bx * 16 + off;
                const double L2 = colSum(x - 4, by * 16), L = colSum(x - 2, by * 16);
                const double R = colSum(x, by * 16), R2 = colSum(x + 2, by * 16);
                const double d = std::fabs((R - L) - 0.5 * ((R2 - R) + (L - L2)));
                if (off == 0) { edge += d; ++nEdge; } else { centre += d; ++nCentre; }
            }
        }
    }
    const double ratio = (edge / nEdge) / (centre / nCentre);
    std::printf("seams: tile-edge/tile-centre step ratio = %.3f\n", ratio);
    CHECK(ratio < 1.3, "visible tile seams, ratio %.3f", ratio);
}

// Merging a static burst must reduce noise compared to the single anchor frame.
static void testMergeDenoises() {
    auto scene = [](int, int) { return 0.2f; };
    Burst b = makeBurst(256, 192, 6, 1.0f, 12.f, scene, 3);
    HdrPlusParams p = baseParams(b.w, b.h);
    p.chromaDenoiseStrength = 0.0f;
    p.shadowBoost = 0.0f;
    auto stddev = [](const HdrPlusResult& r) {
        double s = 0, s2 = 0;
        long n = 0;
        for (int y = 8; y < r.height - 8; ++y)
            for (int x = 8; x < r.width - 8; ++x) {
                const double v = lumAt(r, x, y);
                s += v; s2 += v * v; ++n;
            }
        const double m = s / n;
        return std::sqrt(std::max(0.0, s2 / n - m * m)) / m;
    };
    HdrPlusResult merged = processRawBurstToLinearRgba16f(b.inputs(), p);
    std::vector<RawFrameInput> single = {b.inputs()[0]};
    HdrPlusResult one = processRawBurstToLinearRgba16f(single, p);
    CHECK(merged.ok && one.ok, "merge ok");
    if (!merged.ok || !one.ok) return;
    const double sm = stddev(merged), s1 = stddev(one);
    std::printf("denoise: single cv=%.4f merged cv=%.4f\n", s1, sm);
    CHECK(sm < s1 * 0.7, "merge should cut noise (%.4f vs %.4f)", sm, s1);
}

// Monochrome sensors: positional black levels, no demosaic, neutral grey output with no 2x2 pattern.
static void testMonochrome() {
    const int w = 128, h = 96, stride = w;
    const float blacks[4] = {60.f, 64.f, 68.f, 72.f};
    std::vector<uint16_t> f(static_cast<size_t>(stride) * h);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            f[static_cast<size_t>(y) * stride + x] = static_cast<uint16_t>(blacks[((y & 1) << 1) | (x & 1)] + 300);
    std::vector<RawFrameInput> in = {{f.data(), w, h, stride}, {f.data(), w, h, stride}};
    HdrPlusParams p = baseParams(w, h);
    p.cfaPattern = 5; // MONO
    std::copy(blacks, blacks + 4, p.blackLevel);
    p.wbGains[0] = 2.0f; p.wbGains[2] = 1.5f; // must be ignored for mono
    HdrPlusResult r = processRawBurstToLinearRgba16f(in, p);
    CHECK(r.ok, "mono merge ok");
    if (!r.ok) return;
    float lo = 1e9f, hi = -1e9f, maxChroma = 0.f;
    for (int y = 4; y < h - 4; ++y)
        for (int x = 4; x < w - 4; ++x) {
            const size_t i = (static_cast<size_t>(y) * w + x) * 4;
            const float R = halfToFloat(r.rgba16f[i]), G = halfToFloat(r.rgba16f[i + 1]), B = halfToFloat(r.rgba16f[i + 2]);
            maxChroma = std::max(maxChroma, std::max(std::fabs(R - G), std::fabs(B - G)));
            lo = std::min(lo, G);
            hi = std::max(hi, G);
        }
    std::printf("mono: G range %.4f..%.4f, max chroma %.5f\n", lo, hi, maxChroma);
    CHECK(maxChroma < 1e-3f, "mono output must be neutral, chroma %.5f", maxChroma);
    CHECK((hi - lo) < 0.02f * hi, "positional black levels must flatten the 2x2 pattern (%.4f..%.4f)", lo, hi);
}

// The streaming sink must see every row exactly once, and a failing sink must abort.
static void testStreamingSink() {
    auto scene = [](int x, int y) { return 0.1f + 0.05f * std::sin(x * 0.1f + y * 0.03f); };
    Burst b = makeBurst(200, 150, 3, 1.0f, 5.f, scene);
    HdrPlusParams p = baseParams(b.w, b.h);
    HdrPlusResult whole = processRawBurstToLinearRgba16f(b.inputs(), p);
    std::vector<int> seen(b.h, 0);
    std::vector<uint16_t> img(static_cast<size_t>(b.w) * b.h * 4);
    std::mutex m;
    HdrPlusResult streamed = processRawBurst(b.inputs(), p, [&](int y0, int rows, const uint16_t* rgba) {
        std::lock_guard<std::mutex> lock(m);
        for (int r = 0; r < rows; ++r) seen[y0 + r]++;
        std::copy(rgba, rgba + static_cast<size_t>(rows) * b.w * 4, img.begin() + static_cast<size_t>(y0) * b.w * 4);
        return true;
    });
    CHECK(streamed.ok && whole.ok, "both ok");
    CHECK(std::all_of(seen.begin(), seen.end(), [](int c) { return c == 1; }), "every row exactly once");
    CHECK(img == whole.rgba16f, "streamed image equals collected image");
    HdrPlusResult aborted = processRawBurst(b.inputs(), p, [](int, int, const uint16_t*) { return false; });
    CHECK(!aborted.ok, "failing sink aborts");
}

int main() {
    testHalfFloat();
    testTargetEvBias();
    testNoBlockSeams();
    testMergeDenoises();
    testMonochrome();
    testStreamingSink();
    if (gFailures == 0) {
        std::puts("ALL OK");
        return 0;
    }
    std::printf("%d check(s) failed\n", gFailures);
    return 1;
}
