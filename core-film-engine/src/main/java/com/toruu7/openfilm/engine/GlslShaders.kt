package com.toruu7.openfilm.engine

/**
 * Battle-tested GLSL ES 3.20 shaders following cross-driver Adreno/Mali invariants:
 * - `#version 320 es` starts strictly at byte 0 (no leading newline)
 * - Explicit `precision highp float`, `precision highp int`, `precision highp sampler2D`, `precision highp sampler3D`
 * - Manual trilinear `texelFetch` on 3D LUTs for deterministic cross-GPU precision
 * - Explicit NaN/Inf clamping before every blur/pyramid stage
 * - Physically ordered passes: IDT/Orient -> Linear Optics -> Linear Emulsion (Dual Kawase Halation + Star) -> Filmic Shaper + 3D LUT -> Grain/Jitter/Timestamp
 */
object GlslShaders {

    val FULLSCREEN_VERT = """#version 320 es
precision highp float;
precision highp int;
out vec2 vUv;
void main() {
    // Fullscreen triangle covering [-1, 1] without VBO allocation
    float x = float((gl_VertexID & 1) << 2) - 1.0;
    float y = float((gl_VertexID & 2) << 1) - 1.0;
    vUv = vec2(x * 0.5 + 0.5, y * 0.5 + 0.5);
    gl_Position = vec4(x, y, 0.0, 1.0);
}
"""

    /**
     * Pass 0: Tier-specific Input Device Transform (IDT) + Upright Orientation + Crop + Optional Double Exposure Blend.
     * Emits canonical RGBA16F scene-referred Linear sRGB [0..8.0] with middle grey near 0.18.
     */
    val IDT_INGEST_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;

in vec2 vUv;
out vec4 fragColor;

uniform highp sampler2D uPrimaryTex;
uniform highp sampler2D uSecondTex;
uniform int uIsDisplayReferred;
uniform int uRotationQuad;    // 0=0deg, 1=90deg CW, 2=180deg, 3=270deg CW
uniform int uFrontMirror;
uniform vec4 uSensorCrop;     // (left, top, right, bottom) normalized in sensor space
uniform vec4 uAspectCrop;     // (left, top, right, bottom) normalized in upright space
uniform float uExposureScale;
uniform float uWarmthShift;
uniform float uTintShift;
uniform float uHighlights;
uniform float uShadows;
uniform float uSdrIdtMix;       // 1.0 = camera YUV scene expansion, 0.0 = exact 1:1 Darkroom sRGB linear
uniform int uHasSecondFrame;
uniform int uDoubleExpMode;   // 0=SCREEN, 1=ADDITIVE, 2=LIGHTEN
uniform int uSecondDisplayReferred;
uniform int uSecondRotationQuad;
uniform int uSecondFrontMirror;
uniform vec4 uSecondSensorCrop;
uniform vec4 uSecondAspectCrop;

vec3 sanitize(vec3 c) {
    bvec3 bad = bvec3(isnan(c.r) || isinf(c.r), isnan(c.g) || isinf(c.g), isnan(c.b) || isinf(c.b));
    return clamp(mix(c, vec3(0.0), bad), 0.0, 8.0);
}

vec3 srgbToLinear(vec3 s) {
    vec3 c = clamp(s, 0.0, 1.0);
    vec3 lo = c / 12.92;
    vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
    return mix(lo, hi, greaterThan(c, vec3(0.04045)));
}

// Converts display-referred OEM YUV into canonical scene-referred linear working space
// with crisp shadow preservation and soft specular shoulder expansion above 0.78.
vec3 idtFromDisplaySdr(vec3 srgb) {
    vec3 lin = srgbToLinear(srgb);
    lin = pow(max(lin, vec3(0.0)), vec3(0.97));
    // Smooth specular headroom expansion [0.78..1.0] -> [0.78..2.45]
    vec3 excess = max(lin - vec3(0.78), vec3(0.0));
    vec3 normEx = excess / 0.22;
    vec3 expanded = lin + excess * (1.15 + 4.8 * pow(normEx, vec3(1.8)));
    return clamp(expanded * 0.98, 0.0, 6.0);
}

vec2 mapUprightToSensorUv(vec2 glUv, int rotQuad, int frontMirror, vec4 sensorCrop, vec4 aspectCrop) {
    // Convert OpenGL bottom-up UV (y=1 top) into visual top-down coordinates (y=0 top)
    vec2 topDown = vec2(glUv.x, 1.0 - glUv.y);
    // Apply aspect crop in visual top-down upright coordinates
    vec2 u = vec2(
        mix(aspectCrop.x, aspectCrop.z, topDown.x),
        mix(aspectCrop.y, aspectCrop.w, topDown.y)
    );
    if (frontMirror == 1) {
        u.x = 1.0 - u.x;
    }
    vec2 r;
    if (rotQuad == 1) {
        // 90 deg CW: upright top-down (x,y) -> sensor top-down (y, 1-x)
        r = vec2(u.y, 1.0 - u.x);
    } else if (rotQuad == 2) {
        r = vec2(1.0 - u.x, 1.0 - u.y);
    } else if (rotQuad == 3) {
        // 270 deg CW: upright top-down (x,y) -> sensor top-down (1-y, x)
        r = vec2(1.0 - u.y, u.x);
    } else {
        r = u;
    }
    // Apply SCALER_CROP_REGION in native sensor top-down coordinates (row 0 at tex t=0)
    return vec2(
        mix(sensorCrop.x, sensorCrop.z, r.x),
        mix(sensorCrop.y, sensorCrop.w, r.y)
    );
}

void main() {
    vec2 sensorUv = mapUprightToSensorUv(vUv, uRotationQuad, uFrontMirror, uSensorCrop, uAspectCrop);
    vec3 raw1 = texture(uPrimaryTex, sensorUv).rgb;
    vec3 lin;
    if (uIsDisplayReferred == 1) {
        vec3 exactLin = srgbToLinear(raw1);
        vec3 expandedLin = idtFromDisplaySdr(raw1);
        lin = mix(exactLin, expandedLin, clamp(uSdrIdtMix, 0.0, 1.0));
    } else {
        lin = sanitize(raw1);
    }

    // Exposure + Temperature/Tint white balance in linear light
    lin *= uExposureScale;
    lin.r *= (1.0 + uWarmthShift * 0.55 + uTintShift * 0.16);
    lin.g *= (1.0 - uTintShift * 0.24);
    lin.b *= (1.0 - uWarmthShift * 0.55 + uTintShift * 0.16);
    lin = max(lin, vec3(0.0));

    // Smooth linear Highlights & Shadows tonal shaping (preserves midtones & skin tones)
    if (abs(uHighlights) > 0.001 || abs(uShadows) > 0.001) {
        float lum = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        float shMask = pow(clamp(1.0 - lum / 0.38, 0.0, 1.0), 1.8);
        float hlMask = smoothstep(0.35, 1.15, lum);
        float toneMult = exp2(uShadows * 0.85 * shMask + uHighlights * 0.75 * hlMask);
        lin *= toneMult;
    }

    // Optional Double Exposure linear blend (maps Shot 1 with its own latched orientation/crop!)
    if (uHasSecondFrame == 1) {
        vec2 secondUv = mapUprightToSensorUv(vUv, uSecondRotationQuad, uSecondFrontMirror, uSecondSensorCrop, uSecondAspectCrop);
        vec3 raw2 = texture(uSecondTex, secondUv).rgb;
        vec3 lin2 = (uSecondDisplayReferred == 1) ? idtFromDisplaySdr(raw2) : sanitize(raw2);
        if (uDoubleExpMode == 1) {
            // Additive film double exposure (0.65 energy balance prevents runaway clipping)
            lin = (lin + lin2) * 0.68;
        } else if (uDoubleExpMode == 2) {
            // Lighten
            lin = max(lin, lin2);
        } else {
            // Screen blend generalized to linear HDR
            vec3 a = lin / (1.0 + lin);
            vec3 b = lin2 / (1.0 + lin2);
            vec3 sc = 1.0 - (1.0 - a) * (1.0 - b);
            lin = sc / max(vec3(0.08), 1.0 - sc);
        }
    }

    fragColor = vec4(sanitize(lin), 1.0);
}
"""

    /**
     * Pass 1: Linear Optics (Fisheye F/W, HOGA Pincushion + Radial Edge Blur, Prism RGB Split, Faux-IR Foliage Swap, Optical Vignette).
     * Runs strictly in linear light BEFORE halation, LUT, and film grain.
     */
    val LINEAR_OPTICS_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;

in vec2 vUv;
out vec4 fragColor;

uniform highp sampler2D uLinearTex;
uniform vec2 uResolution;
uniform int uFisheyeMode;        // 0=NONE, 1=FULL_CIRCLE, 2=WIDE_FULL
uniform float uPincushionK1;
uniform float uEdgeBlurStrength;
uniform int uPrismEnabled;
uniform int uFauxIrEnabled;
uniform float uVignetteStrength;
uniform float uVignetteMidpoint;
uniform float uMicroClarity;

vec3 sanitize(vec3 c) {
    bvec3 bad = bvec3(isnan(c.r) || isinf(c.r), isnan(c.g) || isinf(c.g), isnan(c.b) || isinf(c.b));
    return clamp(mix(c, vec3(0.0), bad), 0.0, 8.0);
}

vec2 warpUv(vec2 uv, float extraBarrel, out float circleMask) {
    circleMask = 1.0;
    float aspect = uResolution.x / max(1.0, uResolution.y);
    vec2 p = (uv - 0.5) * 2.0;
    vec2 pa = vec2(p.x * aspect, p.y);
    float r = length(pa);

    if (uFisheyeMode == 1) {
        // Fisheye F: Full circular 180-deg hemisphere inside frame short edge
        float maxR = min(aspect, 1.0) * 0.96;
        float rn = r / maxR;
        circleMask = 1.0 - smoothstep(0.985, 1.015, rn);
        if (rn >= 1.02) return vec2(-1.0);
        float theta = clamp(rn, 0.0, 1.0) * 1.48;
        float scale = (rn > 1e-4) ? (tan(theta * 0.52) / max(1e-4, rn)) * 0.72 : 1.0;
        vec2 warped = pa * scale;
        return vec2(warped.x / aspect, warped.y) * 0.5 + 0.5;
    } else if (uFisheyeMode == 2) {
        // Fisheye W: Wide full-frame barrel distortion
        float k = 0.28 + extraBarrel;
        float factor = 1.0 / (1.0 + k * r * r);
        vec2 warped = pa * factor * 1.16;
        return vec2(warped.x / aspect, warped.y) * 0.5 + 0.5;
    } else if (abs(uPincushionK1) > 0.001 || abs(extraBarrel) > 0.001) {
        float k = uPincushionK1 - extraBarrel;
        float factor = 1.0 + k * r * r;
        vec2 warped = pa * factor / (1.0 + max(0.0, k) * 0.45);
        return vec2(warped.x / aspect, warped.y) * 0.5 + 0.5;
    }
    return uv;
}

vec3 sampleLinearSafe(vec2 uv) {
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return vec3(0.0);
    return sanitize(texture(uLinearTex, uv).rgb);
}

vec3 applyFauxIr(vec3 lin) {
    float mx = max(lin.r, max(lin.g, lin.b));
    float mn = min(lin.r, min(lin.g, lin.b));
    float sat = (mx > 1e-4) ? (mx - mn) / mx : 0.0;
    // Detect green chlorophyll reflectance (G dominates R and B)
    float greenDom = clamp((lin.g - max(lin.r, lin.b) * 0.88) / max(0.02, mx), 0.0, 1.0);
    float mask = smoothstep(0.08, 0.45, greenDom) * smoothstep(0.12, 0.35, sat);
    vec3 aerochrome = vec3(lin.g * 1.45 + lin.r * 0.25, lin.r * 0.42 + lin.b * 0.18, lin.b * 0.85 + lin.g * 0.28);
    // Deepen blue skies slightly like yellow-filtered IR film
    float blueDom = clamp((lin.b - max(lin.r, lin.g)) / max(0.02, mx), 0.0, 1.0);
    vec3 base = lin * mix(vec3(1.0), vec3(0.75, 0.82, 0.92), blueDom * 0.55);
    return mix(base, aerochrome, mask * 0.92);
}

void main() {
    float maskG;
    vec2 uvG = warpUv(vUv, 0.0, maskG);
    if (maskG <= 0.001) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    vec3 col;
    if (uPrismEnabled == 1) {
        float mR, mB;
        vec2 dir = vUv - 0.5;
        float dist = length(dir);
        vec2 shift = normalize(dir + vec2(1e-5)) * (0.004 + 0.016 * dist * dist);
        vec2 uvR = warpUv(vUv + shift, 0.012, mR);
        vec2 uvB = warpUv(vUv - shift, -0.012, mB);
        float r = sampleLinearSafe(uvR).r;
        float g = sampleLinearSafe(uvG).g;
        float b = sampleLinearSafe(uvB).b;
        // Subtle secondary prism refraction ghost
        vec3 ghost = sampleLinearSafe(uvG + vec2(0.026, -0.012) * dist) * vec3(1.15, 0.85, 1.25);
        col = vec3(r, g, b) * 0.84 + ghost * 0.22;
    } else {
        col = sampleLinearSafe(uvG);
        // Halo-free optical micro-clarity restores prime-lens MTF after Bayer demosaic without OEM edge crunch
        if (uMicroClarity > 0.001) {
            vec2 stepPx = vec2(1.15) / max(vec2(1.0), uResolution);
            vec3 avg = 0.25 * (
                sampleLinearSafe(uvG + vec2( stepPx.x, 0.0)) +
                sampleLinearSafe(uvG + vec2(-stepPx.x, 0.0)) +
                sampleLinearSafe(uvG + vec2(0.0,  stepPx.y)) +
                sampleLinearSafe(uvG + vec2(0.0, -stepPx.y))
            );
            vec3 detail = col - avg;
            // Soft-limit high-contrast edge deltas so no bright/dark digital ringing halos ever appear
            vec3 softDetail = detail / (vec3(1.0) + abs(detail) * 4.5);
            col = max(vec3(0.0), col + softDetail * uMicroClarity);
        }
    }

    // Radial variable-radius optical edge blur (HOGA / Disposable lens softness)
    if (uEdgeBlurStrength > 0.01) {
        float edgeR = smoothstep(0.32, 0.92, length((vUv - 0.5) * 1.4142));
        if (edgeR > 0.01) {
            float shortEdge = min(uResolution.x, uResolution.y);
            float rad = uEdgeBlurStrength * edgeR * (shortEdge * 0.0065);
            vec2 px = vec2(rad) / max(vec2(1.0), uResolution);
            vec3 acc = col * 0.24;
            acc += sampleLinearSafe(uvG + vec2( px.x,  0.0)) * 0.11;
            acc += sampleLinearSafe(uvG + vec2(-px.x,  0.0)) * 0.11;
            acc += sampleLinearSafe(uvG + vec2( 0.0,  px.y)) * 0.11;
            acc += sampleLinearSafe(uvG + vec2( 0.0, -px.y)) * 0.11;
            acc += sampleLinearSafe(uvG + vec2( px.x,  px.y) * 0.707) * 0.08;
            acc += sampleLinearSafe(uvG + vec2(-px.x,  px.y) * 0.707) * 0.08;
            acc += sampleLinearSafe(uvG + vec2( px.x, -px.y) * 0.707) * 0.08;
            acc += sampleLinearSafe(uvG + vec2(-px.x, -px.y) * 0.707) * 0.08;
            col = acc;
        }
    }

    if (uFauxIrEnabled == 1) {
        col = applyFauxIr(col);
    }

    // Optical radial vignette in linear light (natural cos^4 falloff through film toe)
    if (uVignetteStrength > 0.001) {
        float dist = length((vUv - 0.5) * 1.4142);
        float vig = 1.0 - smoothstep(uVignetteMidpoint * 0.55, 1.15, dist) * uVignetteStrength;
        col *= max(0.08, vig);
    }

    col *= maskG;
    fragColor = vec4(sanitize(col), maskG);
}
"""

    /**
     * Pass 2a: Peak-aware Karis-weighted Bright Highlight Extraction for Optical Pro-Mist, Dream Glow & Cine Halation.
     */
    val BRIGHT_EXTRACT_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;

in vec2 vUv;
out vec4 fragColor;

uniform highp sampler2D uLinearTex;
uniform float uThreshold;
uniform float uKnee;
uniform float uChromaBoost;

void main() {
    vec3 c = clamp(texture(uLinearTex, vUv).rgb, 0.0, 8.0);
    // Peak-aware highlight energy so rich red/blue neon lights & golden sunsets bloom as cleanly as white bulbs,
    // while shadows and skin midtones strictly stay 0.000!
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float peak = max(c.r, max(c.g, c.b));
    float lum = mix(luma, peak, 0.42);
    float knee = max(0.04, uKnee);
    float soft = clamp(lum - uThreshold + knee, 0.0, 2.0 * knee);
    soft = (soft * soft) / (4.0 * knee);
    float excess = max(soft, lum - uThreshold);
    float contrib = excess / max(1e-4, lum);
    // Gentle Karis suppression prevents single-pixel fireflies without starving wide specular halos
    float karis = 1.0 / (1.0 + excess * 0.22);
    vec3 outC = c * contrib * karis;
    if (abs(uChromaBoost - 1.0) > 0.01) {
        float oLum = dot(outC, vec3(0.2126, 0.7152, 0.0722));
        outC = max(vec3(0.0), mix(vec3(oLum), outC, uChromaBoost));
    }
    fragColor = vec4(clamp(outC, 0.0, 8.0), 1.0);
}
"""

    /**
     * Pass 2b: Dual Kawase Downsample (5-tap smooth anti-aliased mip reduction).
     */
    val KAWASE_DOWN_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;

in vec2 vUv;
out vec4 fragColor;

uniform highp sampler2D uSrcTex;
uniform vec2 uHalfPixel;

void main() {
    vec3 sum = texture(uSrcTex, vUv).rgb * 4.0;
    sum += texture(uSrcTex, vUv - uHalfPixel).rgb;
    sum += texture(uSrcTex, vUv + uHalfPixel).rgb;
    sum += texture(uSrcTex, vUv + vec2(uHalfPixel.x, -uHalfPixel.y)).rgb;
    sum += texture(uSrcTex, vUv - vec2(uHalfPixel.x, -uHalfPixel.y)).rgb;
    fragColor = vec4(clamp(sum * 0.125, 0.0, 8.0), 1.0);
}
"""

    /**
     * Pass 2c: Energy-Balanced Dual Kawase Upsample (8-tap tent filter weighting wide optical radii over tight blur).
     */
    val KAWASE_UP_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;

in vec2 vUv;
out vec4 fragColor;

uniform highp sampler2D uSrcTex;
uniform highp sampler2D uPrevMipTex;
uniform vec2 uHalfPixel;
uniform float uPrevWeight;
uniform float uUpWeight;

void main() {
    vec3 sum = vec3(0.0);
    sum += texture(uSrcTex, vUv + vec2(-uHalfPixel.x * 2.0, 0.0)).rgb;
    sum += texture(uSrcTex, vUv + vec2(-uHalfPixel.x, uHalfPixel.y)).rgb * 2.0;
    sum += texture(uSrcTex, vUv + vec2(0.0, uHalfPixel.y * 2.0)).rgb;
    sum += texture(uSrcTex, vUv + vec2(uHalfPixel.x, uHalfPixel.y)).rgb * 2.0;
    sum += texture(uSrcTex, vUv + vec2(uHalfPixel.x * 2.0, 0.0)).rgb;
    sum += texture(uSrcTex, vUv + vec2(uHalfPixel.x, -uHalfPixel.y)).rgb * 2.0;
    sum += texture(uSrcTex, vUv + vec2(0.0, -uHalfPixel.y * 2.0)).rgb;
    sum += texture(uSrcTex, vUv + vec2(-uHalfPixel.x, -uHalfPixel.y)).rgb * 2.0;
    vec3 up = sum / 12.0;
    vec3 prev = texture(uPrevMipTex, vUv).rgb;
    fragColor = vec4(clamp(prev * uPrevWeight + up * uUpWeight, 0.0, 8.0), 1.0);
}
"""

    /**
     * Pass 2d: Directional 4-ray or 6-ray Star Glare Diffraction Filter (runs at 1/4 res on bright points).
     */
    val STAR_STREAKS_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;

in vec2 vUv;
out vec4 fragColor;

uniform highp sampler2D uBrightTex;
uniform vec2 uTexelSize;
uniform int uStarRays; // 4 or 6

void main() {
    int axes = (uStarRays >= 6) ? 3 : 2;
    vec3 acc = vec3(0.0);
    for (int a = 0; a < 3; ++a) {
        if (a >= axes) break;
        float angle = (axes == 2) ? (0.785398 + float(a) * 1.570796) : (float(a) * 1.0471975);
        vec2 dir = vec2(cos(angle), sin(angle)) * uTexelSize * 2.2;
        for (int s = -12; s <= 12; ++s) {
            float d = abs(float(s)) / 12.0;
            float w = pow(1.0 - d, 2.2) * 0.095;
            // Subtle spectral rainbow shimmer along diffraction spike
            vec3 tint = mix(vec3(1.0), vec3(1.05, 0.96, 0.92 + 0.14 * sin(float(s) * 0.7)), d);
            acc += texture(uBrightTex, vUv + dir * float(s)).rgb * w * tint;
        }
    }
    fragColor = vec4(clamp(acc, 0.0, 6.0), 1.0);
}
"""

    /**
     * Pass 3+4: Emulsion Composite (Halation + Star + Light Leak + Flash C Gel) ->
     * OpenFilm Shaper -> Manual Trilinear 33x33x33 3D LUT ->
     * Diagonal-Normalized Silver-Halide Grain + Still Jitter + Crisp 7-Segment Retro Timestamp.
     */
    val SENSITOMETRY_AND_FINISH_FRAG = """#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler3D;

in vec2 vUv;
layout(location = 0) out vec4 fragColor;
// Ultra HDR gain map: log2(gain) / log2(GAIN_MAP_MAX_RATIO), only read back when a gain map is requested
layout(location = 1) out vec4 gainOut;

uniform highp sampler2D uLinearTex;
uniform highp sampler2D uHalationTex;
uniform highp sampler2D uGlowTex;
uniform highp sampler2D uStarTex;
uniform highp sampler3D uLutTex;

uniform vec2 uResolution;
uniform int uLutSize;
uniform int uHasLut;
uniform int uLutInputSrgb;   // 0 = OpenFilm log shaper (built-in looks), 1 = display sRGB (imported .cube LUTs)
uniform vec3 uLutDomainMin;  // .cube DOMAIN_MIN / LUT_3D_INPUT_RANGE
uniform vec3 uLutDomainMax;
uniform float uFilterIntensity;

// Optical Glow / Black & White Pro-Mist + Halation + Star + Flash Gel + Light Leak
uniform int uGlowMode; // 0=NONE, 1=BLACK_MIST_14, 2=BLACK_MIST_12, 3=WHITE_MIST, 4=DREAM_GLOW
uniform float uGlowStrength;
uniform float uGlowVeilLift;
uniform vec3 uGlowTint;
uniform float uHalationStrength;
uniform vec3 uHalationTint;
uniform float uStarStrength;
uniform float uLightLeakStrength;
uniform float uLightLeakSeed;
uniform int uFlashGelEnabled;
uniform vec3 uFlashGelRgb;
uniform int uNdEnabled;

// Look & Darkroom tonal adjustments
uniform float uContrast;
uniform float uSaturation;
uniform float uShadowLift;
uniform float uFade;

// Procedural grain, analog dust/scratches & jitter
uniform float uGrainIntensity;
uniform float uGrainSizeNorm;
uniform float uGrainShadowWeight;
uniform float uChromaGrain;
uniform float uGrainSeed;
uniform float uDustIntensity;
uniform int uJitterEnabled;

// Crisp 7-segment retro date stamp ('YY MM DD)
uniform int uTimestampEnabled;
uniform int uDateDigits[8]; // [Y1, Y2, M1, M2, D1, D2, -, -]
uniform vec3 uTimestampColor;

const float SHAPER_K = 24.0;
const float SHAPER_INV_LN_MAX = 0.19001614; // 1.0 / ln(193.0)

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 hash32(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yzz) * p3.zyx);
}

// Deterministic manual trilinear 3D LUT lookup via texelFetch (immune to GPU float3D filter bugs)
vec3 sampleLut3DTrilinear(vec3 coord01) {
    float maxIdx = float(uLutSize - 1);
    vec3 scaled = clamp(coord01, 0.0, 1.0) * maxIdx;
    ivec3 i0 = ivec3(floor(scaled));
    ivec3 i1 = min(i0 + ivec3(1), ivec3(uLutSize - 1));
    vec3 f = scaled - vec3(i0);

    vec3 c000 = texelFetch(uLutTex, ivec3(i0.x, i0.y, i0.z), 0).rgb;
    vec3 c100 = texelFetch(uLutTex, ivec3(i1.x, i0.y, i0.z), 0).rgb;
    vec3 c010 = texelFetch(uLutTex, ivec3(i0.x, i1.y, i0.z), 0).rgb;
    vec3 c110 = texelFetch(uLutTex, ivec3(i1.x, i1.y, i0.z), 0).rgb;
    vec3 c001 = texelFetch(uLutTex, ivec3(i0.x, i0.y, i1.z), 0).rgb;
    vec3 c101 = texelFetch(uLutTex, ivec3(i1.x, i0.y, i1.z), 0).rgb;
    vec3 c011 = texelFetch(uLutTex, ivec3(i0.x, i1.y, i1.z), 0).rgb;
    vec3 c111 = texelFetch(uLutTex, ivec3(i1.x, i1.y, i1.z), 0).rgb;

    vec3 c00 = mix(c000, c100, f.x);
    vec3 c10 = mix(c010, c110, f.x);
    vec3 c01 = mix(c001, c101, f.x);
    vec3 c11 = mix(c011, c111, f.x);
    vec3 c0 = mix(c00, c10, f.y);
    vec3 c1 = mix(c01, c11, f.y);
    return mix(c0, c1, f.z);
}

// 7-segment SDF helper for crisp resolution-independent retro LED date stamp
float segDist(vec2 p, vec2 a, vec2 b) {
    vec2 pa = p - a, ba = b - a;
    float h = clamp(dot(pa, ba) / max(1e-5, dot(ba, ba)), 0.0, 1.0);
    return length(pa - ba * h);
}

// Segments bitmask: 0=top, 1=tr, 2=br, 3=bot, 4=bl, 5=tl, 6=mid
int digitMask(int d) {
    if (d == 0) return 63;  // 0111111
    if (d == 1) return 6;   // 0000110
    if (d == 2) return 91;  // 1011011
    if (d == 3) return 79;  // 1001111
    if (d == 4) return 102; // 1100110
    if (d == 5) return 109; // 1101101
    if (d == 6) return 125; // 1111101
    if (d == 7) return 7;   // 0000111
    if (d == 8) return 127; // 1111111
    if (d == 9) return 111; // 1101111
    return 0;
}

float evalSevenSegmentDigit(vec2 p, int d) {
    int m = digitMask(d);
    float dist = 10.0;
    if ((m & 1)  != 0) dist = min(dist, segDist(p, vec2(0.18, 0.90), vec2(0.82, 0.90)));
    if ((m & 2)  != 0) dist = min(dist, segDist(p, vec2(0.86, 0.85), vec2(0.86, 0.54)));
    if ((m & 4)  != 0) dist = min(dist, segDist(p, vec2(0.86, 0.46), vec2(0.86, 0.15)));
    if ((m & 8)  != 0) dist = min(dist, segDist(p, vec2(0.18, 0.10), vec2(0.82, 0.10)));
    if ((m & 16) != 0) dist = min(dist, segDist(p, vec2(0.14, 0.46), vec2(0.14, 0.15)));
    if ((m & 32) != 0) dist = min(dist, segDist(p, vec2(0.14, 0.85), vec2(0.14, 0.54)));
    if ((m & 64) != 0) dist = min(dist, segDist(p, vec2(0.20, 0.50), vec2(0.80, 0.50)));
    return dist;
}

vec2 evalTimestampMask(vec2 uv) {
    // Place "'YY MM DD" cleanly in bottom-right safe area relative to frame aspect
    float aspect = uResolution.x / max(1.0, uResolution.y);
    float charH = 0.036;
    float charW = charH * 0.58 / max(0.5, aspect);
    float totalW = charW * 9.8;
    vec2 origin = vec2(0.945 - totalW, 0.055);
    vec2 rel = uv - origin;
    if (rel.x < -charW || rel.x > totalW + charW || rel.y < -charH * 0.5 || rel.y > charH * 1.5) {
        return vec2(0.0);
    }
    float minD = 10.0;
    // Apostrophe before YY
    vec2 ap = vec2((rel.x) / charW, rel.y / charH);
    if (ap.x > -0.3 && ap.x < 1.1 && ap.y > -0.2 && ap.y < 1.2) {
        minD = min(minD, segDist(ap, vec2(0.55, 0.94), vec2(0.45, 0.68)));
    }
    // Slot positions for Y1 Y2 [gap] M1 M2 [gap] D1 D2
    float slots[6];
    slots[0] = 0.9;
    slots[1] = 2.05;
    slots[2] = 3.75;
    slots[3] = 4.90;
    slots[4] = 6.60;
    slots[5] = 7.75;
    for (int i = 0; i < 6; ++i) {
        vec2 lp = vec2((rel.x - slots[i] * charW) / charW, rel.y / charH);
        if (lp.x > -0.35 && lp.x < 1.35 && lp.y > -0.35 && lp.y < 1.35) {
            minD = min(minD, evalSevenSegmentDigit(lp, uDateDigits[i]));
        }
    }
    float core = 1.0 - smoothstep(0.055, 0.115, minD);
    float glow = exp(-minD * 5.2) * 0.65;
    return vec2(core, glow);
}

vec3 linearToSrgb(vec3 x) {
    vec3 c = clamp(x, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, greaterThan(c, vec3(0.0031308)));
}

vec3 srgbToLinearFinish(vec3 s) {
    vec3 c = clamp(s, 0.0, 1.0);
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), greaterThan(c, vec3(0.04045)));
}

// Resolution-independent scanned-negative analog dust specks, micro-lint & hairline scratches
vec2 evalDustAndScratches(vec2 uv, float seed) {
    float aspect = uResolution.x / max(1.0, uResolution.y);
    vec2 p = vec2(uv.x * aspect, uv.y);

    float brightMask = 0.0;
    float darkMask = 0.0;

    // Layer 1: Fine organic bright film-base dust specks
    vec2 g1 = p * 54.0 + vec2(seed * 19.3, seed * 7.1);
    vec2 c1 = floor(g1);
    vec2 f1 = fract(g1);
    vec3 r1 = hash32(c1 + vec2(seed * 31.0, 4.7));
    if (r1.x > 0.968) {
        vec2 center = 0.22 + 0.56 * r1.yz;
        vec2 d = f1 - center;
        float rad = mix(0.035, 0.11, fract(r1.x * 91.7));
        float speck = 1.0 - smoothstep(rad * 0.35, rad, length(d));
        brightMask = max(brightMask, speck * (0.55 + 0.45 * r1.y));
    }

    // Layer 2: Sparse medium soft dust flecks & tiny lint fibers
    vec2 g2 = p * 18.0 + vec2(seed * 11.7, seed * 29.3);
    vec2 c2 = floor(g2);
    vec2 f2 = fract(g2);
    vec3 r2 = hash32(c2 + vec2(17.1, seed * 43.0));
    if (r2.x > 0.955) {
        vec2 center = 0.25 + 0.5 * r2.yz;
        float ang = r2.y * 6.28318;
        vec2 dir = vec2(cos(ang), sin(ang)) * mix(0.06, 0.18, r2.z);
        float fiberD = segDist(f2, center - dir, center + dir);
        float fiber = 1.0 - smoothstep(0.008, 0.028, fiberD);
        if (r2.z > 0.45) {
            brightMask = max(brightMask, fiber * 0.55);
        } else {
            darkMask = max(darkMask, fiber * 0.42);
        }
    }

    // Layer 3: Subtle vertical film-transport hairline scratches
    for (int i = 0; i < 3; ++i) {
        float fi = float(i);
        float sx = fract(hash12(vec2(seed * 13.7 + fi * 5.3, fi * 19.1 + 1.7))) * aspect;
        float dx = abs(p.x - sx);
        float width = mix(0.00055, 0.0013, fract(sx * 37.3));
        if (dx < width * 2.5) {
            float segNoise = sin(p.y * (14.0 + fi * 7.0) + seed * 25.0) * 0.5 + 0.5;
            float breakMask = smoothstep(0.35, 0.72, segNoise);
            float line = (1.0 - smoothstep(width * 0.3, width, dx)) * breakMask;
            brightMask = max(brightMask, line * 0.34);
        }
    }

    return vec2(brightMask, darkMask);
}

void main() {
    vec2 sampleUv = vUv;
    if (uJitterEnabled == 1) {
        // Controlled film-gate frame micro-shift
        vec2 gateShift = (hash32(vec2(uGrainSeed, 17.3)).xy - 0.5) * 0.0045;
        sampleUv = clamp(vUv + gateShift, vec2(0.001), vec2(0.999));
    }

    vec4 srcSample = texture(uLinearTex, sampleUv);
    float shapeMask = srcSample.a;
    vec3 lin = srcSample.rgb;

    if (uJitterEnabled == 1) {
        // Subtle RGB color-coupler micro misregistration
        vec2 offR = vec2(0.0014, -0.0008);
        vec2 offB = vec2(-0.0012, 0.0010);
        lin.r = texture(uLinearTex, clamp(sampleUv + offR, 0.0, 1.0)).r;
        lin.b = texture(uLinearTex, clamp(sampleUv + offB, 0.0, 1.0)).b;
    }

    // 1a. Physically Modeled Optical Pro-Mist & Liit Orton Dream Glow (6-level wide-radius Kawase pyramid)
    if (uGlowStrength > 0.001 && uGlowMode > 0) {
        vec3 rawBloom = texture(uGlowTex, sampleUv).rgb;
        float bloomLum = dot(rawBloom, vec3(0.2126, 0.7152, 0.0722));
        vec3 tintedBloom = rawBloom * uGlowTint * shapeMask;

        if (uGlowMode == 1 || uGlowMode == 2) {
            // Black Pro-Mist 1/4 & 1/2: Deep blacks stay 100% crisp & un-fogged while bright lights bloom cleanly outward
            float gain = (uGlowMode == 2) ? 0.88 : 0.72;
            vec3 softBloom = tintedBloom * (gain * uGlowStrength);
            // Highlight-preserving compression so light bulbs turn creamy instead of harsh digital clip
            vec3 damp = 1.0 / (1.0 + lin * 0.55);
            lin += softBloom * (0.45 + 0.55 * damp);
        } else if (uGlowMode == 3) {
            // White Pro-Mist: Wide airy highlight scatter + localized light-adjacent pastel veil (never flat mud on dark blacks)
            vec3 softBloom = tintedBloom * (0.78 * uGlowStrength);
            vec3 damp = 1.0 / (1.0 + lin * 0.60);
            lin += softBloom * (0.48 + 0.52 * damp);
            float localScatter = clamp(bloomLum * 1.45, 0.0, 1.0);
            float veilAmt = clamp(uGlowVeilLift * uGlowStrength * (0.28 + 0.72 * localScatter), 0.0, 0.16) * shapeMask;
            lin = mix(lin, lin + vec3(0.032) * uGlowTint + tintedBloom * 0.22, veilAmt);
        } else {
            // Liit Dream Glow (Orton-inspired cinema aura): Chroma-rich wide halo blended via filmic screen wrap
            vec3 compressedBloom = (tintedBloom * (1.05 * uGlowStrength)) / (vec3(1.0) + tintedBloom * 0.42);
            // Filmic soft-screen blend in linear light keeps underlying faces/detail crisp while wrapping highlights in silky glow
            vec3 screenLift = compressedBloom * (1.0 / (1.0 + lin * 0.48));
            lin += screenLift;
            // Subtle warm dream wrap strictly proportional to scattered light energy
            float auraMask = smoothstep(0.01, 0.45, bloomLum) * clamp(uGlowStrength * 0.18, 0.0, 0.20) * shapeMask;
            lin = mix(lin, lin * 0.94 + compressedBloom * 0.42, auraMask);
        }
    }

    // 1b. Two-Tone Physical Linear-Light Cine Halation (warm amber core -> deep scarlet-crimson outer skirt)
    if (uHalationStrength > 0.001) {
        vec3 halo = texture(uHalationTex, sampleUv).rgb;
        float haloLum = dot(halo, vec3(0.2126, 0.7152, 0.0722));
        vec3 outerScarlet = vec3(uHalationTint.r, uHalationTint.g * 0.46, uHalationTint.b * 0.42);
        vec3 twoToneTint = mix(outerScarlet, uHalationTint * 1.18, smoothstep(0.03, 0.52, haloLum));
        lin += halo * twoToneTint * uHalationStrength * 0.92 * shapeMask;
    }

    // 2. Additive Linear-Light Star Glare Diffraction Streaks
    if (uStarStrength > 0.001) {
        vec3 star = texture(uStarTex, sampleUv).rgb;
        lin += star * uStarStrength * shapeMask;
    }

    // 3. Linear-Light Procedural Warm Film Light Leak (edge organic exposure flare)
    if (uLightLeakStrength > 0.001) {
        float side = (fract(uLightLeakSeed * 3.7) > 0.5) ? sampleUv.x : (1.0 - sampleUv.x);
        float vertical = sin(sampleUv.y * 3.14159 + uLightLeakSeed * 6.283) * 0.5 + 0.5;
        float leakProfile = pow(clamp(1.0 - side * 2.4, 0.0, 1.0), 2.1) * (0.45 + 0.55 * vertical);
        float leakBand = exp(-pow((side - 0.14) * 9.0, 2.0)) * 0.65;
        vec3 leakColor = mix(vec3(1.4, 0.32, 0.06), vec3(1.6, 0.72, 0.14), vertical);
        lin += leakColor * (leakProfile + leakBand) * uLightLeakStrength * 0.75 * shapeMask;
    }

    // 4. Flash C Color Gel Cast (luminance-weighted foreground/highlight gel wash)
    if (uFlashGelEnabled == 1) {
        float lum = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        float fgWeight = smoothstep(0.06, 0.75, lum);
        vec3 gelTint = mix(vec3(1.0), uFlashGelRgb * 1.45, 0.55 * fgWeight + 0.18);
        lin *= gelTint;
    }

    // 5. ND Highlight Recovery / Shadow Lift when ND mode is enabled
    if (uNdEnabled == 1) {
        float lum = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        float shadowRecovery = 1.0 + 0.35 * pow(clamp(1.0 - lum / 0.25, 0.0, 1.0), 2.0);
        lin *= shadowRecovery;
    }

    // 6. Sensitometry Stage: Canonical OpenFilm Log Shaper [0..8] -> [0..1] -> 33x33x33 3D LUT with Filter Intensity blend
    // Soft highlight shoulder compression when linear > 0.80 so Pro-Mist bloom rolls off like film instead of clipping white
    vec3 rolledLin = lin / (1.0 + max(vec3(0.0), lin - 0.80) * 0.78);
    vec3 neutralSrgb = linearToSrgb(rolledLin);
    vec3 graded;
    if (uHasLut == 1 && uFilterIntensity > 0.001) {
        // Built-in looks are baked against the OpenFilm shaper; third-party .cube files expect
        // display-referred sRGB, the same encoding they were authored on in Lightroom / Resolve.
        vec3 lutIn = (uLutInputSrgb == 1)
            ? linearToSrgb(lin)
            : log(1.0 + SHAPER_K * clamp(lin, 0.0, 8.0)) * SHAPER_INV_LN_MAX;
        lutIn = (lutIn - uLutDomainMin) / max(uLutDomainMax - uLutDomainMin, vec3(1e-5));
        vec3 lutOut = sampleLut3DTrilinear(lutIn);
        graded = mix(neutralSrgb, lutOut, clamp(uFilterIntensity, 0.0, 1.0));
    } else {
        graded = neutralSrgb;
    }

    // Fine LookManifest & Darkroom contrast / saturation / shadow lift / analog fade modulation
    graded = clamp((graded - 0.5) * uContrast + 0.5, 0.0, 1.0);
    float gLum = dot(graded, vec3(0.2126, 0.7152, 0.0722));
    graded = clamp(mix(vec3(gLum), graded, uSaturation), 0.0, 1.0);
    float totalLift = clamp(uShadowLift + uFade, 0.0, 0.45);
    graded = clamp(totalLift + graded * (1.0 - totalLift), 0.0, 1.0);

    // 7. Frame-Diagonal-Normalized Luminance-Weighted Silver-Halide Film Grain
    if (uGrainIntensity > 0.001 && shapeMask > 0.5) {
        float diag = length(uResolution);
        float scale = (diag / 5000.0) * max(0.5, uGrainSizeNorm);
        vec2 grainCoord = floor((vUv * uResolution) / max(0.75, scale));
        vec3 rnd = hash32(grainCoord + vec2(uGrainSeed * 97.1, uGrainSeed * 53.7)) - 0.5;
        vec3 rnd2 = hash32(grainCoord * 0.5 + vec2(uGrainSeed * 31.3, 11.7)) - 0.5;
        // Two-octave organic clumped silver grain
        vec3 n = rnd * 0.72 + rnd2 * 0.28;
        float monoNoise = n.x;
        vec3 grainVec = mix(vec3(monoNoise), n, uChromaGrain);
        // Stronger in midtones/shadows, tapering smoothly at pure black and pure highlight white
        float density = 4.0 * gLum * (1.0 - gLum);
        float shadowBias = mix(density, (1.0 - gLum) * smoothstep(0.0, 0.14, gLum), uGrainShadowWeight * 0.5);
        graded = clamp(graded + grainVec * uGrainIntensity * 0.24 * (0.35 + 1.15 * shadowBias), 0.0, 1.0);
    }

    // 7b. Organic Scanned-Negative Dust & Hairline Scratches
    if (uDustIntensity > 0.001 && shapeMask > 0.5) {
        vec2 ds = evalDustAndScratches(vUv, uGrainSeed);
        vec3 warmDustCol = vec3(0.96, 0.94, 0.90);
        graded = mix(graded, warmDustCol, clamp(ds.x * uDustIntensity * 0.82, 0.0, 0.85));
        graded = mix(graded, vec3(0.08, 0.07, 0.06), clamp(ds.y * uDustIntensity * 0.55, 0.0, 0.55));
    }

    // Re-apply circular Fisheye F mask cleanly after grain & dust
    graded *= shapeMask;

    // 8. Crisp 7-Segment Retro Timestamp Burn-In
    if (uTimestampEnabled == 1) {
        vec2 ts = evalTimestampMask(vUv);
        vec3 tsCoreCol = mix(uTimestampColor, vec3(1.0, 0.92, 0.75), 0.35);
        graded = clamp(graded + uTimestampColor * ts.y * 0.85, 0.0, 1.0);
        graded = mix(graded, tsCoreCol, ts.x * 0.96);
    }

    fragColor = vec4(clamp(graded, 0.0, 1.0), 1.0);

    // Ultra HDR gain map: how much brighter the scene really was than this SDR pixel. Only the
    // highlights the film shoulder rolled off get a gain; midtones and shadows stay at 1x so HDR
    // displays keep the film look and simply let bright lights glow past SDR white.
    float sceneLum = dot(max(lin, vec3(0.0)), vec3(0.2126, 0.7152, 0.0722)) * shapeMask;
    float sdrLum = dot(srgbToLinearFinish(graded), vec3(0.2126, 0.7152, 0.0722));
    float gain = clamp(sceneLum / max(sdrLum, 0.02), 1.0, 4.0);
    gain = mix(1.0, gain, smoothstep(0.55, 0.92, sdrLum));
    gainOut = vec4(vec3(log2(gain) * 0.5), 1.0);
}
"""
}
