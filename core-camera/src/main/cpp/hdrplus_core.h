#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace openfilm {

struct RawFrameInput {
    const uint16_t* data = nullptr;
    int width = 0;
    int height = 0;
    int rowStrideSamples = 0;
};

struct HdrPlusParams {
    int width = 0;
    int height = 0;
    // 0 = RGGB, 1 = GRBG, 2 = GBRG, 3 = BGGR
    int cfaPattern = 0;
    float whiteLevel = 1023.0f;
    // Ordered R, Gr, Gb, B
    float blackLevel[4] = {64.0f, 64.0f, 64.0f, 64.0f};
    // White-balance multipliers ordered R, G, B
    float wbGains[3] = {1.8f, 1.0f, 1.5f};
    // 3x3 row-major Sensor RGB -> Linear sRGB color correction matrix
    float ccm[9] = {
        1.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f,
        0.0f, 0.0f, 1.0f
    };
    // Optional 4-channel (R, Gr, Gb, B) lens shading correction gain grid
    const float* lensShadingMap = nullptr;
    int lscWidth = 0;
    int lscHeight = 0;

    // Noise model in normalized [0..1] signal units
    float noiseShotScale = 0.0008f;
    float noiseReadVar = 0.00001f;
    float wienerTau = 1.25f;

    // Exposure lift / local shadow lift while preserving L > 1.0 specular headroom
    float exposureScale = 1.0f;
    // Exposure bias the user dialed in (EV dial, ND filter), in stops. The sensor was already exposed
    // with this bias, so auto-exposure normalization must aim for a correspondingly shifted grey
    // instead of pulling the image back to the neutral target.
    float targetEvBias = 0.0f;
    float shadowBoost = 0.38f;
    float chromaDenoiseStrength = 0.35f;
};

struct HdrPlusResult {
    int width = 0;
    int height = 0;
    int anchorFrameIndex = 0;
    int mergedFrames = 0;
    float alignmentRejectionRatio = 0.0f;
    int nanPixelCount = 0;
    float meanLuminance = 0.0f;
    float peakLuminance = 0.0f;
    float clippedWhiteRatio = 0.0f;
    // Packed RGBA16F (4 uint16_t IEEE-754 half-floats per pixel)
    std::vector<uint16_t> rgba16f;
    bool ok = false;
    std::string errorMessage;
};

uint16_t floatToHalf(float value);
float halfToFloat(uint16_t h);

HdrPlusResult processRawBurstToLinearRgba16f(
    const std::vector<RawFrameInput>& frames,
    const HdrPlusParams& params
);

} // namespace openfilm
