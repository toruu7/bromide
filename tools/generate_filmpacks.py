#!/usr/bin/env python3
"""
Clean-room 33x33x33 .cube 3D LUT generator for OpenFilm.
Maps canonical OpenFilm Shaper [0..1] (s = ln(1 + 24*L) / ln(193), where L in [0..8] linear sRGB)
to display-referred filmic sRGB [0..1] with per-stock sensitometric shoulder roll-off,
split-tone shadow/mid/highlight curves, selective hue/saturation matrices, and skin-tone preservation.
"""

import math
import os

LUT_SIZE = 33
SHAPER_K = 24.0
SHAPER_LN_MAX = math.log(1.0 + SHAPER_K * 8.0)  # ln(193)


def clamp(v: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return lo if v < lo else (hi if v > hi else v)


def shaper_to_linear(s: float) -> float:
    return (math.exp(s * SHAPER_LN_MAX) - 1.0) / SHAPER_K


def linear_to_srgb(x: float) -> float:
    x = clamp(x, 0.0, 1.0)
    return 12.92 * x if x <= 0.0031308 else 1.055 * (x ** (1.0 / 2.4)) - 0.055


def rgb_to_hsv(r: float, g: float, b: float):
    mx = max(r, g, b)
    mn = min(r, g, b)
    d = mx - mn
    if d < 1e-6:
        h = 0.0
    elif mx == r:
        h = ((g - b) / d) % 6.0
    elif mx == g:
        h = (b - r) / d + 2.0
    else:
        h = (r - g) / d + 4.0
    h *= 60.0
    s = 0.0 if mx < 1e-6 else d / mx
    return h, s, mx


def hsv_to_rgb(h: float, s: float, v: float):
    h = (h % 360.0) / 60.0
    i = int(math.floor(h))
    f = h - i
    p = v * (1.0 - s)
    q = v * (1.0 - s * f)
    t = v * (1.0 - s * (1.0 - f))
    if i == 0:
        return v, t, p
    if i == 1:
        return q, v, p
    if i == 2:
        return p, v, t
    if i == 3:
        return p, q, v
    if i == 4:
        return t, p, v
    return v, p, q


def aces_filmic_channel(x: float, contrast: float, shoulder: float) -> float:
    """Smooth filmic tone curve preserving extended linear highlights [0..8] -> [0..1]."""
    x = max(0.0, x)
    # Apply contrast pivoted around linear middle grey (0.18)
    if x > 1e-6:
        x = 0.18 * ((x / 0.18) ** contrast)
    # Parametric filmic shoulder (Narkowicz/Hable-inspired smooth curve)
    a = 2.51 * shoulder
    b = 0.03
    c = 2.43 * shoulder
    d = 0.59
    e = 0.14
    num = x * (a * x + b)
    den = x * (c * x + d) + e
    return clamp(num / max(1e-6, den), 0.0, 1.0)


def smooth_bell(hue: float, center: float, width: float) -> float:
    diff = abs(((hue - center + 180.0) % 360.0) - 180.0)
    if diff >= width:
        return 0.0
    t = diff / width
    return 0.5 * (1.0 + math.cos(math.pi * t))


def apply_stock(r_lin: float, g_lin: float, b_lin: float, cfg: dict):
    # 1. Pre-curve linear color cross-talk matrix (simulates dye coupler absorption)
    m = cfg.get("matrix", (1, 0, 0, 0, 1, 0, 0, 0, 1))
    r = max(0.0, m[0] * r_lin + m[1] * g_lin + m[2] * b_lin)
    g = max(0.0, m[3] * r_lin + m[4] * g_lin + m[5] * b_lin)
    b = max(0.0, m[6] * r_lin + m[7] * g_lin + m[8] * b_lin)

    # 2. Gentle highlight desaturation before curve (authentic silver-halide highlight roll-off)
    lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
    if lum > 0.75:
        desat = clamp((lum - 0.75) / 3.5, 0.0, 0.55) * cfg.get("hl_desat", 0.75)
        r = r + desat * (lum - r)
        g = g + desat * (lum - g)
        b = b + desat * (lum - b)

    # 3. Per-channel filmic curve with subtle channel gamma skew (emulates paper print balance)
    c_base = cfg.get("contrast", 1.06)
    sh = cfg.get("shoulder", 1.0)
    cg = cfg.get("chan_gamma", (1.0, 1.0, 1.0))
    r = aces_filmic_channel(r * cfg.get("pre_gain", (1.0, 1.0, 1.0))[0], c_base * cg[0], sh)
    g = aces_filmic_channel(g * cfg.get("pre_gain", (1.0, 1.0, 1.0))[1], c_base * cg[1], sh)
    b = aces_filmic_channel(b * cfg.get("pre_gain", (1.0, 1.0, 1.0))[2], c_base * cg[2], sh)

    # Convert to display-referred sRGB space for print split-toning & selective hue tweaks
    r = linear_to_srgb(r)
    g = linear_to_srgb(g)
    b = linear_to_srgb(b)

    # 4. Monochrome channel mixer if B&W stock
    if cfg.get("bw_mix") is not None:
        wr, wg, wb = cfg["bw_mix"]
        y = clamp(wr * r + wg * g + wb * b, 0.0, 1.0)
        # S-curve punch on silver print
        y = clamp(y + 0.06 * math.sin(2.0 * math.pi * (y - 0.5)) * -1.0, 0.0, 1.0)
        tint = cfg.get("bw_tint", (1.0, 1.0, 1.0))
        r, g, b = clamp(y * tint[0]), clamp(y * tint[1]), clamp(y * tint[2])
    else:
        # 5. Selective hue & saturation shaping (sky cyan/cobalt, foliage emerald/olive, warm skin protection)
        h, s, v = rgb_to_hsv(r, g, b)
        sat_mult = cfg.get("sat", 1.0)
        h_shift = 0.0

        # Foliage greens (80..160 deg)
        w_green = smooth_bell(h, 120.0, 48.0)
        h_shift += w_green * cfg.get("green_hue", 0.0)
        sat_mult += w_green * cfg.get("green_sat", 0.0)

        # Sky blues (195..255 deg)
        w_blue = smooth_bell(h, 215.0, 45.0)
        h_shift += w_blue * cfg.get("blue_hue", 0.0)
        sat_mult += w_blue * cfg.get("blue_sat", 0.0)

        # Reds / warm oranges (0..45 deg)
        w_red = smooth_bell(h, 12.0, 34.0)
        h_shift += w_red * cfg.get("red_hue", 0.0)
        sat_mult += w_red * cfg.get("red_sat", 0.0)

        # Skin-tone safety damping (20..42 deg)
        w_skin = smooth_bell(h, 28.0, 18.0)
        if w_skin > 0.0:
            sat_mult = sat_mult * (1.0 - 0.35 * w_skin) + 1.0 * (0.35 * w_skin)

        s = clamp(s * max(0.0, sat_mult), 0.0, 1.0)
        r, g, b = hsv_to_rgb(h + h_shift, s, v)

    # 6. Split-tone shadows / midtones / highlights + faded black toe
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    sh_w = (1.0 - luma) ** 2.2
    hl_w = luma ** 2.0
    mid_w = 4.0 * luma * (1.0 - luma)

    sh_tint = cfg.get("shadow_tint", (0.0, 0.0, 0.0))
    mid_tint = cfg.get("mid_tint", (0.0, 0.0, 0.0))
    hl_tint = cfg.get("hl_tint", (0.0, 0.0, 0.0))

    r += sh_w * sh_tint[0] + mid_w * mid_tint[0] + hl_w * hl_tint[0]
    g += sh_w * sh_tint[1] + mid_w * mid_tint[1] + hl_w * hl_tint[1]
    b += sh_w * sh_tint[2] + mid_w * mid_tint[2] + hl_w * hl_tint[2]

    # Black toe lift (classic film fade) & highlight white point roll
    toe = cfg.get("toe_lift", 0.0)
    ceil_val = cfg.get("white_ceil", 0.995)
    r = toe + clamp(r) * (ceil_val - toe)
    g = toe + clamp(g) * (ceil_val - toe)
    b = toe + clamp(b) * (ceil_val - toe)

    return clamp(r), clamp(g), clamp(b)


STOCKS = {
    "solaris_35": {
        "contrast": 1.06, "shoulder": 1.02, "sat": 1.05, "toe_lift": 0.018, "white_ceil": 0.988,
        "pre_gain": (1.04, 1.00, 0.94),
        "shadow_tint": (-0.012, 0.012, 0.008), "mid_tint": (0.014, 0.004, -0.014), "hl_tint": (0.025, 0.010, -0.022),
        "green_hue": 8.0, "green_sat": -0.05, "blue_hue": -6.0, "red_hue": 4.0, "red_sat": 0.06,
    },
    "amber_classic": {
        "contrast": 1.03, "shoulder": 0.98, "sat": 0.96, "toe_lift": 0.028, "white_ceil": 0.980,
        "pre_gain": (1.05, 1.01, 0.90),
        "shadow_tint": (-0.015, 0.020, 0.004), "mid_tint": (0.018, 0.008, -0.016), "hl_tint": (0.026, 0.014, -0.028),
        "green_hue": -8.0, "green_sat": -0.08, "blue_hue": -12.0, "blue_sat": -0.10,
    },
    "velvet_u": {
        "contrast": 1.08, "shoulder": 1.04, "sat": 1.03, "toe_lift": 0.012, "white_ceil": 0.992,
        "pre_gain": (0.99, 1.01, 1.02),
        "shadow_tint": (-0.008, 0.010, 0.014), "hl_tint": (0.010, 0.004, -0.006),
        "green_hue": 10.0, "green_sat": 0.04, "blue_hue": -5.0,
    },
    "pocket_fun": {
        "contrast": 1.11, "shoulder": 1.00, "sat": 1.08, "toe_lift": 0.036, "white_ceil": 0.975,
        "pre_gain": (1.00, 1.04, 0.96),
        "shadow_tint": (0.005, 0.024, 0.012), "mid_tint": (0.008, 0.010, -0.010), "hl_tint": (0.018, 0.012, -0.018),
        "green_hue": 12.0, "green_sat": 0.12, "blue_hue": -10.0, "red_sat": 0.10,
    },
    "quartz_400": {
        "contrast": 1.10, "shoulder": 1.06, "sat": 0.95, "toe_lift": 0.014, "white_ceil": 0.990,
        "pre_gain": (0.97, 1.00, 1.04),
        "shadow_tint": (-0.014, 0.004, 0.024), "hl_tint": (0.016, 0.008, -0.010),
        "green_hue": 14.0, "green_sat": -0.10, "blue_hue": -4.0,
    },
    "cine_800t": {
        "contrast": 1.12, "shoulder": 1.05, "sat": 1.06, "toe_lift": 0.016, "white_ceil": 0.992,
        "pre_gain": (0.94, 1.01, 1.10),
        "shadow_tint": (-0.024, 0.014, 0.032), "mid_tint": (-0.008, 0.004, 0.010), "hl_tint": (0.030, 0.006, -0.024),
        "green_hue": 18.0, "green_sat": -0.06, "blue_hue": -10.0, "blue_sat": 0.10, "red_sat": 0.12,
    },
    "mono_400": {
        "contrast": 1.18, "shoulder": 1.08, "toe_lift": 0.010, "white_ceil": 0.992,
        "bw_mix": (0.34, 0.56, 0.10), "bw_tint": (1.00, 0.995, 0.985),
    },
    "crimson_ir": {
        "contrast": 1.10, "shoulder": 1.02, "sat": 1.12, "toe_lift": 0.014, "white_ceil": 0.988,
        "pre_gain": (1.06, 0.96, 1.02),
        "shadow_tint": (0.010, -0.012, 0.018), "hl_tint": (0.024, -0.008, 0.008),
        "red_sat": 0.18, "blue_hue": -6.0, "blue_sat": 0.12,
    },
    "chrome_slide": {
        "contrast": 1.17, "shoulder": 1.12, "sat": 1.16, "toe_lift": 0.004, "white_ceil": 0.996,
        "pre_gain": (1.02, 1.00, 1.02),
        "shadow_tint": (-0.008, -0.004, 0.016), "hl_tint": (0.014, 0.006, -0.008),
        "red_sat": 0.14, "blue_sat": 0.14, "green_sat": 0.08,
    },
    "sprocket_135": {
        "contrast": 1.07, "shoulder": 1.00, "sat": 1.03, "toe_lift": 0.022, "white_ceil": 0.984,
        "pre_gain": (1.04, 1.00, 0.94),
        "shadow_tint": (-0.010, 0.014, 0.008), "hl_tint": (0.020, 0.010, -0.018),
        "green_hue": 6.0, "blue_hue": -8.0,
    },
    "street_grd": {
        "contrast": 1.16, "shoulder": 1.10, "sat": 0.91, "toe_lift": 0.006, "white_ceil": 0.995,
        "pre_gain": (0.99, 1.00, 1.02),
        "shadow_tint": (-0.010, 0.002, 0.014), "hl_tint": (0.006, 0.004, 0.000),
        "green_sat": -0.14, "blue_sat": 0.04, "red_sat": -0.06,
    },
    "ccd_2004": {
        "contrast": 1.09, "shoulder": 1.04, "sat": 1.11, "toe_lift": 0.012, "white_ceil": 0.996,
        "pre_gain": (0.98, 1.02, 1.06),
        "shadow_tint": (-0.010, 0.008, 0.022), "hl_tint": (0.020, 0.012, -0.012),
        "blue_hue": -12.0, "blue_sat": 0.18, "green_hue": 10.0, "red_sat": 0.08,
    },
    "chrome_fx": {
        "contrast": 1.10, "shoulder": 1.06, "sat": 0.88, "toe_lift": 0.012, "white_ceil": 0.990,
        "pre_gain": (0.99, 1.01, 1.00),
        "shadow_tint": (-0.012, 0.008, 0.014), "hl_tint": (0.014, 0.008, -0.010),
        "red_hue": 6.0, "red_sat": -0.18, "blue_hue": -14.0, "blue_sat": -0.12, "green_hue": 14.0, "green_sat": -0.10,
    },
    "velvia_fq": {
        "contrast": 1.13, "shoulder": 1.08, "sat": 1.18, "toe_lift": 0.004, "white_ceil": 0.996,
        "pre_gain": (1.01, 1.02, 1.03),
        "shadow_tint": (-0.006, 0.004, 0.012),
        "green_hue": 8.0, "green_sat": 0.16, "blue_hue": 4.0, "blue_sat": 0.16, "red_sat": 0.10,
    },
    "cine_om": {
        "contrast": 1.07, "shoulder": 1.00, "sat": 1.02, "toe_lift": 0.014, "white_ceil": 0.988,
        "pre_gain": (1.03, 1.00, 0.96),
        "shadow_tint": (-0.012, 0.010, 0.012), "mid_tint": (0.010, 0.002, -0.010), "hl_tint": (0.022, 0.008, -0.016),
        "green_hue": 10.0, "blue_hue": -8.0, "red_hue": 3.0,
    },
    "gold_kv": {
        "contrast": 1.05, "shoulder": 0.99, "sat": 1.04, "toe_lift": 0.018, "white_ceil": 0.986,
        "pre_gain": (1.06, 1.01, 0.91),
        "shadow_tint": (-0.004, 0.010, -0.004), "mid_tint": (0.020, 0.010, -0.018), "hl_tint": (0.032, 0.018, -0.028),
        "green_hue": -10.0, "blue_hue": -10.0, "red_hue": 5.0,
    },
    "pastel_pf": {
        "contrast": 0.95, "shoulder": 0.94, "sat": 0.93, "toe_lift": 0.038, "white_ceil": 0.984,
        "pre_gain": (1.02, 1.01, 0.99),
        "shadow_tint": (0.012, 0.016, 0.018), "mid_tint": (0.012, 0.006, 0.004), "hl_tint": (0.014, 0.010, 0.006),
        "green_hue": 12.0, "green_sat": -0.14, "red_sat": -0.08,
    },
    "pure_raw": {
        "contrast": 1.02, "shoulder": 1.02, "sat": 1.00, "toe_lift": 0.002, "white_ceil": 0.998,
        "pre_gain": (1.00, 1.00, 1.00),
    },
    "medium_66": {
        "contrast": 1.04, "shoulder": 1.00, "sat": 1.00, "toe_lift": 0.016, "white_ceil": 0.988,
        "pre_gain": (1.02, 1.00, 0.97),
        "shadow_tint": (-0.006, 0.008, 0.008), "hl_tint": (0.016, 0.008, -0.012),
        "green_hue": 6.0, "blue_hue": -4.0,
    },
    "toy_pincush": {
        "contrast": 1.14, "shoulder": 1.02, "sat": 1.08, "toe_lift": 0.030, "white_ceil": 0.972,
        "pre_gain": (1.04, 1.00, 0.92),
        "shadow_tint": (0.008, 0.018, 0.016), "mid_tint": (0.016, 0.004, -0.016), "hl_tint": (0.028, 0.014, -0.026),
        "green_hue": -12.0, "blue_hue": -14.0, "red_sat": 0.12,
    },
    "studio_67": {
        "contrast": 1.03, "shoulder": 0.98, "sat": 0.97, "toe_lift": 0.018, "white_ceil": 0.988,
        "pre_gain": (1.03, 1.00, 0.96),
        "shadow_tint": (-0.004, 0.008, 0.006), "mid_tint": (0.012, 0.004, -0.008), "hl_tint": (0.018, 0.010, -0.014),
        "green_hue": 6.0, "green_sat": -0.08, "blue_hue": -6.0, "blue_sat": -0.06,
    },
    "instant_classic": {
        "contrast": 0.94, "shoulder": 0.92, "sat": 0.86, "toe_lift": 0.056, "white_ceil": 0.968,
        "pre_gain": (1.01, 1.02, 0.95),
        "shadow_tint": (-0.014, 0.026, 0.022), "mid_tint": (0.012, 0.010, -0.012), "hl_tint": (0.026, 0.020, -0.018),
        "green_hue": 14.0, "green_sat": -0.15, "blue_hue": -16.0, "blue_sat": -0.12,
    },
    "instant_wide": {
        "contrast": 0.98, "shoulder": 0.95, "sat": 0.93, "toe_lift": 0.042, "white_ceil": 0.978,
        "pre_gain": (1.00, 1.01, 1.02),
        "shadow_tint": (-0.008, 0.016, 0.024), "hl_tint": (0.014, 0.010, -0.006),
        "green_hue": 10.0, "green_sat": -0.10, "blue_hue": -8.0,
    },
    "half_frame": {
        "contrast": 1.08, "shoulder": 1.01, "sat": 1.04, "toe_lift": 0.022, "white_ceil": 0.985,
        "pre_gain": (1.04, 1.00, 0.94),
        "shadow_tint": (-0.010, 0.014, 0.006), "mid_tint": (0.014, 0.006, -0.012), "hl_tint": (0.022, 0.010, -0.020),
        "green_hue": 8.0, "blue_hue": -8.0,
    },
    # Liit-inspired Glow & Mist clean-room film stocks
    "glow_400": {
        "contrast": 1.02, "shoulder": 0.95, "sat": 1.04, "toe_lift": 0.024, "white_ceil": 0.990,
        "pre_gain": (1.05, 1.01, 0.92),
        "shadow_tint": (-0.008, 0.012, 0.006), "mid_tint": (0.018, 0.008, -0.016), "hl_tint": (0.032, 0.016, -0.024),
        "green_hue": 6.0, "green_sat": -0.06, "blue_hue": -10.0, "red_hue": 4.0, "red_sat": 0.08,
    },
    "mist_portra": {
        "contrast": 0.95, "shoulder": 0.92, "sat": 0.95, "toe_lift": 0.038, "white_ceil": 0.986,
        "pre_gain": (1.03, 1.01, 0.97),
        "shadow_tint": (0.006, 0.014, 0.012), "mid_tint": (0.014, 0.006, -0.004), "hl_tint": (0.022, 0.014, -0.008),
        "green_hue": 10.0, "green_sat": -0.14, "blue_hue": -6.0, "blue_sat": -0.08,
    },
    "neon_mist": {
        "contrast": 1.11, "shoulder": 1.02, "sat": 1.08, "toe_lift": 0.018, "white_ceil": 0.994,
        "pre_gain": (0.93, 1.02, 1.11),
        "shadow_tint": (-0.028, 0.016, 0.036), "mid_tint": (-0.008, 0.006, 0.012), "hl_tint": (0.036, 0.008, -0.026),
        "green_hue": 20.0, "green_sat": -0.06, "blue_hue": -12.0, "blue_sat": 0.14, "red_sat": 0.16,
    },
    "kfsf_fade": {
        "contrast": 0.97, "shoulder": 0.94, "sat": 0.89, "toe_lift": 0.046, "white_ceil": 0.976,
        "pre_gain": (1.01, 1.02, 0.95),
        "shadow_tint": (-0.014, 0.024, 0.016), "mid_tint": (0.008, 0.008, -0.008), "hl_tint": (0.020, 0.014, -0.016),
        "green_hue": 14.0, "green_sat": -0.16, "blue_hue": -14.0, "blue_sat": -0.12, "red_sat": -0.06,
    },
    "velvet_dream": {
        "contrast": 0.93, "shoulder": 0.90, "sat": 0.94, "toe_lift": 0.044, "white_ceil": 0.984,
        "pre_gain": (1.04, 1.00, 0.98),
        "shadow_tint": (0.012, 0.010, 0.020), "mid_tint": (0.016, 0.004, 0.006), "hl_tint": (0.028, 0.012, 0.004),
        "green_hue": 10.0, "green_sat": -0.18, "red_hue": -4.0, "red_sat": 0.06,
    },
    "noir_mist": {
        "contrast": 1.15, "shoulder": 1.04, "toe_lift": 0.022, "white_ceil": 0.992,
        "bw_mix": (0.30, 0.58, 0.12), "bw_tint": (0.99, 0.995, 1.01),
    },
}


def write_cube(path: str, title: str, cfg: dict):
    lines = [
        f'TITLE "{title}"',
        "# Clean-room OpenFilm 3D LUT (GPL-3.0)",
        "# Input: OpenFilm Shaper [0..1] (s = ln(1 + 24*L) / ln(193))",
        "# Output: Display-referred Filmic sRGB [0..1]",
        f"LUT_3D_SIZE {LUT_SIZE}",
        "DOMAIN_MIN 0.0 0.0 0.0",
        "DOMAIN_MAX 1.0 1.0 1.0",
    ]
    inv = 1.0 / (LUT_SIZE - 1)
    # Standard .cube order: R varies fastest, then G, then B
    for bi in range(LUT_SIZE):
        sb = bi * inv
        lb = shaper_to_linear(sb)
        for gi in range(LUT_SIZE):
            sg = gi * inv
            lg = shaper_to_linear(sg)
            for ri in range(LUT_SIZE):
                sr = ri * inv
                lr = shaper_to_linear(sr)
                out_r, out_g, out_b = apply_stock(lr, lg, lb, cfg)
                lines.append(f"{out_r:.5f} {out_g:.5f} {out_b:.5f}")
    with open(path, "w", encoding="ascii", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


def main():
    script_dir = os.path.dirname(os.path.abspath(__file__))
    out_dir = os.path.normpath(os.path.join(script_dir, "..", "app", "src", "main", "assets", "filmpacks", "luts"))
    os.makedirs(out_dir, exist_ok=True)
    for stock_id, cfg in STOCKS.items():
        out_path = os.path.join(out_dir, f"{stock_id}.cube")
        write_cube(out_path, f"OpenFilm {stock_id}", cfg)
    print(f"Generated {len(STOCKS)} clean-room 33x33x33 .cube 3D LUTs in {out_dir}")


if __name__ == "__main__":
    main()
