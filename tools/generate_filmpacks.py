#!/usr/bin/env python3
"""
Clean-room 33x33x33 .cube 3D LUT generator for Bromide / OpenFilm (v2 Color Science).
Maps canonical OpenFilm Shaper [0..1] (s = ln(1 + 24*L) / ln(193), where L in [0..8] linear sRGB)
to display-referred filmic sRGB [0..1] with:
  - Per-stock 3x3 linear dye-coupler absorption matrices
  - Subtractive film-emulsion density saturation (rich deep colors without neon clipping)
  - Sensitometric film-print S-curve with per-channel gamma crossover & creamy highlight roll-off
  - 6-band selective HSL shaping (red, yellow, green, cyan, blue, skin-tone protection)
  - Authentic split-toning, black toe density, and highlight paper tint
"""

import argparse
import math
import os
import struct

LUT_SIZE = 33
LUT5_MAGIC = 0x3554554C  # "LUT5" little-endian (compact 16-bit fixed-point RGB in [0..2.0])
LUT5_MAX_VALUE = 2.0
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


def film_print_curve(x: float, contrast: float, shoulder: float, toe_slope: float = 1.0) -> float:
    """
    Rich Kodak 2383 / Fuji Frontier inspired sensitometric curve mapping linear [0..8] -> [0..1].
    Keeps deep velvety shadows, dense punchy midtones, and creamy highlight roll-off.
    """
    x = max(0.0, x)
    # Pivot cleanly at 0.16 linear middle grey for dense photographic midtones
    if x > 1e-6:
        # Subtle shadow toe density shaping before midtone contrast
        toe_weight = 1.0 / (1.0 + (x / 0.10) ** 2.0)
        eff_gamma = contrast * (1.0 + (toe_slope - 1.0) * toe_weight * 0.45)
        x = 0.16 * ((x / 0.16) ** eff_gamma)
    # Smooth high-latitude shoulder (preserves warm highlight roll-off up to L=8.0)
    a = 2.65 * shoulder
    b = 0.024
    c = 2.52 * shoulder
    d = 0.56
    e = 0.125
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
    # 1. Pre-curve 3x3 linear dye-coupler cross-talk matrix (rows sum ~1.0 for neutral white stability)
    m = cfg.get("matrix", (1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
    r = max(0.0, m[0] * r_lin + m[1] * g_lin + m[2] * b_lin)
    g = max(0.0, m[3] * r_lin + m[4] * g_lin + m[5] * b_lin)
    b = max(0.0, m[6] * r_lin + m[7] * g_lin + m[8] * b_lin)

    # 2. Authentic silver-halide highlight desaturation above L=0.85 so bright speculars go creamy
    lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
    if lum > 0.85:
        desat = clamp((lum - 0.85) / 3.8, 0.0, 0.58) * cfg.get("hl_desat", 0.72)
        r = r + desat * (lum - r)
        g = g + desat * (lum - g)
        b = b + desat * (lum - b)

    # 3. Per-channel filmic curve with dye-layer gamma crossover
    c_base = cfg.get("contrast", 1.08)
    sh = cfg.get("shoulder", 1.02)
    toe_sl = cfg.get("toe_slope", 1.04)
    cg = cfg.get("chan_gamma", (1.0, 1.0, 1.0))
    pg = cfg.get("pre_gain", (1.0, 1.0, 1.0))
    r = film_print_curve(r * pg[0], c_base * cg[0], sh, toe_sl)
    g = film_print_curve(g * pg[1], c_base * cg[1], sh, toe_sl)
    b = film_print_curve(b * pg[2], c_base * cg[2], sh, toe_sl)

    # Convert to display-referred sRGB for subtractive density, selective HSL & print toning
    r = linear_to_srgb(r)
    g = linear_to_srgb(g)
    b = linear_to_srgb(b)

    # 4. Monochrome silver-halide channel mixer + rich paper S-curve
    if cfg.get("bw_mix") is not None:
        wr, wg, wb = cfg["bw_mix"]
        y = clamp(wr * r + wg * g + wb * b, 0.0, 1.0)
        bw_punch = cfg.get("bw_punch", 0.085)
        y = clamp(y - bw_punch * math.sin(2.0 * math.pi * (y - 0.5)), 0.0, 1.0)
        tint = cfg.get("bw_tint", (1.0, 1.0, 1.0))
        r, g, b = clamp(y * tint[0]), clamp(y * tint[1]), clamp(y * tint[2])
    else:
        # 5. Subtractive emulsion density + 6-band selective HSL (protects natural luminous skin tones)
        h, s, v = rgb_to_hsv(r, g, b)
        sat_mult = cfg.get("sat", 1.06)
        h_shift = 0.0
        v_mult = 1.0

        # Reds & warm crimsons (0..38 deg)
        w_red = smooth_bell(h, 8.0, 32.0)
        h_shift += w_red * cfg.get("red_hue", 0.0)
        sat_mult += w_red * cfg.get("red_sat", 0.0)
        v_mult += w_red * cfg.get("red_val", 0.0)

        # Warm yellows / golden hour (42..82 deg)
        w_yel = smooth_bell(h, 58.0, 34.0)
        h_shift += w_yel * cfg.get("yellow_hue", 0.0)
        sat_mult += w_yel * cfg.get("yellow_sat", 0.0)

        # Foliage greens (85..158 deg)
        w_green = smooth_bell(h, 122.0, 44.0)
        h_shift += w_green * cfg.get("green_hue", 0.0)
        sat_mult += w_green * cfg.get("green_sat", 0.0)
        v_mult += w_green * cfg.get("green_val", 0.0)

        # Cyans / aquas (165..205 deg)
        w_cyan = smooth_bell(h, 185.0, 32.0)
        h_shift += w_cyan * cfg.get("cyan_hue", 0.0)
        sat_mult += w_cyan * cfg.get("cyan_sat", 0.0)

        # Sky blues / cobalts (200..260 deg)
        w_blue = smooth_bell(h, 224.0, 44.0)
        h_shift += w_blue * cfg.get("blue_hue", 0.0)
        sat_mult += w_blue * cfg.get("blue_sat", 0.0)
        v_mult += w_blue * cfg.get("blue_val", 0.0)

        # Skin-tone safety band (18..42 deg): keeps portraits flattering & luminous
        w_skin = smooth_bell(h, 28.0, 17.0)
        if w_skin > 0.0:
            sat_mult = sat_mult * (1.0 - 0.40 * w_skin) + max(0.95, min(1.08, sat_mult)) * (0.40 * w_skin)

        s_new = clamp(s * max(0.0, sat_mult), 0.0, 1.0)
        # Subtractive film print density: richer chroma deepens value slightly (like real Kodak/Fuji dyes)
        sub_density = cfg.get("subtractive", 0.13)
        density_drop = sub_density * (s_new ** 1.45) * (0.28 + 0.72 * v) * (1.0 - 0.65 * w_skin)
        v_new = clamp(v * v_mult * (1.0 - density_drop), 0.0, 1.0)
        r, g, b = hsv_to_rgb(h + h_shift, s_new, v_new)

    # 6. Print Split-Toning (shadows / midtones / highlights) + Film Base Black Toe & Paper White Ceiling
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    sh_w = (1.0 - luma) ** 2.35
    hl_w = luma ** 1.85
    mid_w = 4.0 * luma * (1.0 - luma)

    sh_tint = cfg.get("shadow_tint", (0.0, 0.0, 0.0))
    mid_tint = cfg.get("mid_tint", (0.0, 0.0, 0.0))
    hl_tint = cfg.get("hl_tint", (0.0, 0.0, 0.0))

    r += sh_w * sh_tint[0] + mid_w * mid_tint[0] + hl_w * hl_tint[0]
    g += sh_w * sh_tint[1] + mid_w * mid_tint[1] + hl_w * hl_tint[1]
    b += sh_w * sh_tint[2] + mid_w * mid_tint[2] + hl_w * hl_tint[2]

    toe = cfg.get("toe_lift", 0.0)
    ceil_val = cfg.get("white_ceil", 0.992)
    r = toe + clamp(r) * (ceil_val - toe)
    g = toe + clamp(g) * (ceil_val - toe)
    b = toe + clamp(b) * (ceil_val - toe)

    return clamp(r), clamp(g), clamp(b)


# 30 Distinct Clean-Room Film & Digital Color Profiles (matched to Bromide / Dazz / Liit camera personalities)
STOCKS = {
    # CPM35: Flagship warm everyday 35mm (Kodak Portra/Gold fusion — honey skin, emerald-teal shadows, warm cream whites)
    "solaris_35": {
        "matrix": (1.04, 0.02, -0.06, -0.02, 1.03, -0.01, -0.03, 0.05, 0.98),
        "chan_gamma": (0.97, 1.00, 1.05),
        "contrast": 1.09, "shoulder": 1.02, "toe_slope": 1.08, "sat": 1.12, "subtractive": 0.16,
        "toe_lift": 0.016, "white_ceil": 0.986,
        "pre_gain": (1.07, 1.00, 0.91),
        "shadow_tint": (-0.022, 0.018, 0.014), "mid_tint": (0.022, 0.006, -0.020), "hl_tint": (0.040, 0.018, -0.036),
        "green_hue": 14.0, "green_sat": -0.08, "green_val": -0.05,
        "blue_hue": -12.0, "blue_sat": 0.06, "blue_val": -0.06,
        "red_hue": 6.0, "red_sat": 0.12, "yellow_hue": -8.0, "yellow_sat": 0.10,
    },
    # D Classic: 90s nostalgic consumer Kodak Gold 200 — sun-baked amber mids, warm olive foliage, soft nostalgic fade
    "amber_classic": {
        "matrix": (1.06, 0.03, -0.09, 0.01, 1.02, -0.03, -0.04, 0.07, 0.97),
        "chan_gamma": (0.95, 0.99, 1.08),
        "contrast": 1.05, "shoulder": 0.97, "toe_slope": 1.02, "sat": 1.06, "subtractive": 0.15,
        "toe_lift": 0.028, "white_ceil": 0.976,
        "pre_gain": (1.09, 1.01, 0.87),
        "shadow_tint": (-0.024, 0.028, 0.004), "mid_tint": (0.028, 0.012, -0.026), "hl_tint": (0.045, 0.024, -0.042),
        "green_hue": -14.0, "green_sat": -0.10, "green_val": -0.04,
        "blue_hue": -18.0, "blue_sat": -0.14, "yellow_hue": -10.0, "yellow_sat": 0.14,
    },
    # Classic U: Crisp Fuji Superia / C200 daylight — signature jade-emerald greens, clean porcelain highlights, cherry reds
    "velvet_u": {
        "matrix": (1.01, -0.02, 0.01, -0.03, 1.05, -0.02, 0.01, 0.04, 0.95),
        "chan_gamma": (1.02, 0.98, 1.01),
        "contrast": 1.11, "shoulder": 1.05, "toe_slope": 1.10, "sat": 1.11, "subtractive": 0.16,
        "toe_lift": 0.010, "white_ceil": 0.992,
        "pre_gain": (0.98, 1.02, 1.02),
        "shadow_tint": (-0.016, 0.020, 0.022), "mid_tint": (-0.004, 0.006, 0.002), "hl_tint": (0.018, 0.008, -0.010),
        "green_hue": 18.0, "green_sat": 0.12, "green_val": -0.06,
        "blue_hue": -10.0, "blue_sat": 0.10, "blue_val": -0.05,
        "red_hue": -4.0, "red_sat": 0.14, "cyan_sat": 0.10,
    },
    # D FunS: Iconic Fuji QuickSnap disposable — vivid teal-green shadow crossover, bold flash contrast, energetic pop
    "pocket_fun": {
        "matrix": (1.02, -0.03, 0.01, -0.02, 1.07, -0.05, -0.02, 0.08, 0.94),
        "chan_gamma": (1.01, 0.95, 1.06),
        "contrast": 1.14, "shoulder": 1.00, "toe_slope": 1.06, "sat": 1.18, "subtractive": 0.18,
        "toe_lift": 0.032, "white_ceil": 0.974,
        "pre_gain": (1.00, 1.06, 0.94),
        "shadow_tint": (-0.018, 0.038, 0.024), "mid_tint": (0.010, 0.016, -0.014), "hl_tint": (0.032, 0.022, -0.028),
        "green_hue": 20.0, "green_sat": 0.20, "blue_hue": -16.0, "blue_sat": 0.12,
        "red_sat": 0.18, "yellow_sat": 0.12,
    },
    # NT16: Cool-shadow Tokyo street 400 — crisp steel-blue shadows, muted foliage, silver-warm highlights
    "quartz_400": {
        "matrix": (0.98, 0.02, 0.00, -0.02, 1.01, 0.01, 0.02, 0.04, 0.94),
        "chan_gamma": (1.03, 1.01, 0.96),
        "contrast": 1.13, "shoulder": 1.06, "toe_slope": 1.12, "sat": 0.98, "subtractive": 0.16,
        "toe_lift": 0.014, "white_ceil": 0.990,
        "pre_gain": (0.96, 1.00, 1.06),
        "shadow_tint": (-0.024, 0.008, 0.038), "mid_tint": (-0.008, 0.002, 0.012), "hl_tint": (0.024, 0.012, -0.014),
        "green_hue": 22.0, "green_sat": -0.18, "blue_hue": -8.0, "blue_sat": 0.14, "blue_val": -0.06,
    },
    # CT2F: CineStill 800T tungsten cinema — unmistakable icy teal-cyan shadows + amber-crimson neon highlights!
    "cine_800t": {
        "matrix": (0.97, -0.01, 0.04, -0.04, 1.03, 0.01, 0.02, 0.07, 0.91),
        "chan_gamma": (1.04, 1.00, 0.93),
        "contrast": 1.15, "shoulder": 1.06, "toe_slope": 1.12, "sat": 1.14, "subtractive": 0.18,
        "toe_lift": 0.016, "white_ceil": 0.992,
        "pre_gain": (0.91, 1.01, 1.14),
        "shadow_tint": (-0.038, 0.022, 0.048), "mid_tint": (-0.014, 0.008, 0.018), "hl_tint": (0.048, 0.012, -0.036),
        "green_hue": 26.0, "green_sat": -0.12, "cyan_sat": 0.18,
        "blue_hue": -16.0, "blue_sat": 0.18, "red_hue": -4.0, "red_sat": 0.22,
    },
    # GR F: Tri-X / HP5 dramatic street B&W — orange-red filter sky drama + rich deep silver blacks
    "mono_400": {
        "contrast": 1.24, "shoulder": 1.10, "toe_slope": 1.20, "toe_lift": 0.008, "white_ceil": 0.992,
        "bw_mix": (0.42, 0.50, 0.08), "bw_punch": 0.11, "bw_tint": (1.00, 0.994, 0.982),
    },
    # IR: Kodak Aerochrome false-color infrared — rich magenta/crimson foliage + deep indigo-teal skies
    "crimson_ir": {
        "matrix": (1.08, -0.04, -0.04, -0.03, 0.98, 0.05, 0.02, -0.02, 1.00),
        "chan_gamma": (0.96, 1.04, 0.98),
        "contrast": 1.14, "shoulder": 1.04, "sat": 1.22, "subtractive": 0.16,
        "toe_lift": 0.012, "white_ceil": 0.990,
        "pre_gain": (1.08, 0.95, 1.03),
        "shadow_tint": (0.016, -0.018, 0.026), "hl_tint": (0.034, -0.012, 0.014),
        "red_hue": -8.0, "red_sat": 0.26, "blue_hue": -10.0, "blue_sat": 0.20, "blue_val": -0.10,
    },
    # 135 SR: Ektachrome / Provia E-6 positive slide — punchy contrast, deep jewel colors, crisp blacks
    "chrome_slide": {
        "matrix": (1.05, -0.03, -0.02, -0.02, 1.04, -0.02, -0.01, -0.02, 1.03),
        "chan_gamma": (1.00, 1.00, 0.99),
        "contrast": 1.20, "shoulder": 1.12, "toe_slope": 1.18, "sat": 1.24, "subtractive": 0.20,
        "toe_lift": 0.003, "white_ceil": 0.996,
        "pre_gain": (1.03, 1.00, 1.03),
        "shadow_tint": (-0.014, -0.006, 0.024), "hl_tint": (0.020, 0.008, -0.010),
        "red_sat": 0.20, "blue_sat": 0.22, "blue_val": -0.08, "green_hue": 8.0, "green_sat": 0.14,
    },
    # 135 NE: Classic 35mm color negative print — warm sun-washed nostalgia paired with sprocket border
    "sprocket_135": {
        "matrix": (1.04, 0.02, -0.06, -0.01, 1.02, -0.01, -0.03, 0.05, 0.98),
        "chan_gamma": (0.98, 1.00, 1.04),
        "contrast": 1.10, "shoulder": 1.00, "toe_slope": 1.06, "sat": 1.09, "subtractive": 0.15,
        "toe_lift": 0.022, "white_ceil": 0.982,
        "pre_gain": (1.06, 1.00, 0.92),
        "shadow_tint": (-0.018, 0.020, 0.012), "mid_tint": (0.016, 0.006, -0.016), "hl_tint": (0.032, 0.016, -0.028),
        "green_hue": 10.0, "blue_hue": -12.0, "red_sat": 0.10,
    },
    # GRD R: Ricoh GR Positive Film — bold architectural street blacks, cool muted greens, punchy crisp highlights
    "street_grd": {
        "matrix": (1.01, 0.01, -0.02, -0.01, 1.00, 0.01, 0.01, 0.03, 0.96),
        "chan_gamma": (1.02, 1.01, 0.98),
        "contrast": 1.20, "shoulder": 1.12, "toe_slope": 1.22, "sat": 0.94, "subtractive": 0.19,
        "toe_lift": 0.004, "white_ceil": 0.996,
        "pre_gain": (0.99, 1.00, 1.03),
        "shadow_tint": (-0.016, 0.004, 0.022), "hl_tint": (0.010, 0.006, 0.000),
        "green_hue": 16.0, "green_sat": -0.22, "green_val": -0.08,
        "blue_hue": -6.0, "blue_sat": 0.08, "blue_val": -0.08, "red_sat": -0.08,
    },
    # CCD R: Iconic 2004 Sony/Canon compact CCD — luminous electric cyan-cobalt skies, vivid skin pop, crisp cool whites!
    "ccd_2004": {
        "matrix": (1.04, -0.04, 0.00, -0.03, 1.05, -0.02, 0.02, 0.05, 0.93),
        "chan_gamma": (1.00, 0.99, 0.96),
        "contrast": 1.12, "shoulder": 1.06, "toe_slope": 1.10, "sat": 1.20, "subtractive": 0.12,
        "toe_lift": 0.010, "white_ceil": 0.998,
        "pre_gain": (0.99, 1.02, 1.08),
        "shadow_tint": (-0.016, 0.012, 0.032), "mid_tint": (0.004, 0.004, 0.006), "hl_tint": (0.022, 0.014, -0.008),
        "blue_hue": -18.0, "blue_sat": 0.28, "cyan_sat": 0.24,
        "green_hue": 14.0, "green_sat": 0.12, "red_hue": -6.0, "red_sat": 0.16,
    },
    # FXN R: Fujifilm Classic Chrome — editorial muted terracotta reds, deep slate-cyan skies, rich documentary shadows!
    "chrome_fx": {
        "matrix": (0.97, 0.05, -0.02, -0.02, 1.02, 0.00, 0.01, 0.06, 0.93),
        "chan_gamma": (1.02, 1.00, 0.98),
        "contrast": 1.14, "shoulder": 1.08, "toe_slope": 1.16, "sat": 0.88, "subtractive": 0.20,
        "toe_lift": 0.010, "white_ceil": 0.990,
        "pre_gain": (0.99, 1.01, 1.00),
        "shadow_tint": (-0.020, 0.012, 0.022), "mid_tint": (0.004, 0.002, -0.006), "hl_tint": (0.022, 0.012, -0.016),
        "red_hue": 10.0, "red_sat": -0.26, "red_val": -0.06,
        "blue_hue": -22.0, "blue_sat": -0.14, "blue_val": -0.10,
        "green_hue": 20.0, "green_sat": -0.18, "green_val": -0.07, "yellow_hue": -6.0,
    },
    # FQS R: Fujifilm Velvia 50 — lush jewel emerald landscapes, deep royal blue skies, glowing sunset reds
    "velvia_fq": {
        "matrix": (1.05, -0.04, -0.01, -0.03, 1.06, -0.03, -0.01, -0.02, 1.03),
        "chan_gamma": (1.00, 0.99, 0.98),
        "contrast": 1.16, "shoulder": 1.10, "toe_slope": 1.14, "sat": 1.26, "subtractive": 0.21,
        "toe_lift": 0.003, "white_ceil": 0.996,
        "pre_gain": (1.02, 1.03, 1.04),
        "shadow_tint": (-0.010, 0.006, 0.018),
        "green_hue": 12.0, "green_sat": 0.24, "green_val": -0.06,
        "blue_hue": 6.0, "blue_sat": 0.24, "blue_val": -0.10, "red_sat": 0.16,
    },
    # OFM: Kodak Vision3 250D cinema negative — balanced teal-amber cinema separation with silky highlight latitude
    "cine_om": {
        "matrix": (1.03, 0.01, -0.04, -0.03, 1.03, 0.00, 0.00, 0.05, 0.95),
        "chan_gamma": (0.99, 1.00, 1.02),
        "contrast": 1.10, "shoulder": 1.00, "toe_slope": 1.08, "sat": 1.08, "subtractive": 0.17,
        "toe_lift": 0.014, "white_ceil": 0.988,
        "pre_gain": (1.04, 1.00, 0.96),
        "shadow_tint": (-0.022, 0.016, 0.022), "mid_tint": (0.016, 0.004, -0.016), "hl_tint": (0.034, 0.012, -0.026),
        "green_hue": 16.0, "green_sat": -0.08, "blue_hue": -14.0, "blue_sat": 0.10, "red_hue": 4.0, "red_sat": 0.10,
    },
    # KV88: Golden-hour amber film negative — glowing sunset golds, warm honey skin, deep bronze shadows
    "gold_kv": {
        "matrix": (1.07, 0.03, -0.10, 0.00, 1.03, -0.03, -0.04, 0.06, 0.98),
        "chan_gamma": (0.94, 0.99, 1.09),
        "contrast": 1.08, "shoulder": 0.99, "toe_slope": 1.06, "sat": 1.12, "subtractive": 0.16,
        "toe_lift": 0.016, "white_ceil": 0.986,
        "pre_gain": (1.10, 1.01, 0.87),
        "shadow_tint": (-0.010, 0.014, -0.008), "mid_tint": (0.032, 0.014, -0.030), "hl_tint": (0.052, 0.026, -0.046),
        "green_hue": -16.0, "green_sat": -0.08, "blue_hue": -16.0, "red_hue": 8.0, "yellow_sat": 0.16,
    },
    # PF: Japanese airy pastel portrait (Pro 400H overexposed look) — bright delicate mint-cyan & soft blush highlights
    "pastel_pf": {
        "matrix": (1.01, 0.01, -0.02, -0.01, 1.02, -0.01, 0.01, 0.03, 0.96),
        "chan_gamma": (0.98, 0.99, 1.00),
        "contrast": 0.96, "shoulder": 0.94, "toe_slope": 0.92, "sat": 0.96, "subtractive": 0.06,
        "toe_lift": 0.036, "white_ceil": 0.986,
        "pre_gain": (1.06, 1.05, 1.04),
        "shadow_tint": (0.014, 0.022, 0.026), "mid_tint": (0.016, 0.008, 0.006), "hl_tint": (0.020, 0.014, 0.008),
        "green_hue": 18.0, "green_sat": -0.18, "cyan_sat": 0.10, "red_sat": -0.08,
    },
    # Pure R: Clean neutral photographic RAW baseline (crisp accurate color, smooth roll-off, zero gimmicks)
    "pure_raw": {
        "contrast": 1.04, "shoulder": 1.03, "toe_slope": 1.04, "sat": 1.04, "subtractive": 0.08,
        "toe_lift": 0.002, "white_ceil": 0.998,
        "pre_gain": (1.00, 1.00, 1.00),
    },
    # DQS: Medium-format 120 Portra 160 — silky smooth tonal transitions, refined warm ivory highlights
    "medium_66": {
        "matrix": (1.03, 0.01, -0.04, -0.01, 1.02, -0.01, -0.02, 0.03, 0.99),
        "chan_gamma": (0.98, 1.00, 1.03),
        "contrast": 1.06, "shoulder": 0.99, "toe_slope": 1.04, "sat": 1.05, "subtractive": 0.13,
        "toe_lift": 0.016, "white_ceil": 0.988,
        "pre_gain": (1.04, 1.00, 0.95),
        "shadow_tint": (-0.012, 0.012, 0.012), "mid_tint": (0.012, 0.004, -0.010), "hl_tint": (0.026, 0.014, -0.020),
        "green_hue": 10.0, "green_sat": -0.08, "blue_hue": -8.0,
    },
    # Hoga: Holga 120N cross-processed toy camera — bold warm amber highlights, purple-teal shadow quirks, punchy lomo saturation
    "toy_pincush": {
        "matrix": (1.06, 0.02, -0.08, -0.02, 1.05, -0.03, 0.02, 0.05, 0.93),
        "chan_gamma": (0.96, 0.99, 1.07),
        "contrast": 1.18, "shoulder": 1.02, "toe_slope": 1.14, "sat": 1.18, "subtractive": 0.18,
        "toe_lift": 0.028, "white_ceil": 0.972,
        "pre_gain": (1.06, 1.01, 0.90),
        "shadow_tint": (0.014, 0.024, 0.028), "mid_tint": (0.024, 0.006, -0.022), "hl_tint": (0.044, 0.022, -0.038),
        "green_hue": -16.0, "blue_hue": -18.0, "red_sat": 0.20,
    },
    # S 67: Mamiya RZ67 studio portrait — luminous warm peach skin, soft refined shadows, delicate desaturated greens
    "studio_67": {
        "matrix": (1.03, 0.02, -0.05, -0.01, 1.01, 0.00, -0.02, 0.03, 0.99),
        "chan_gamma": (0.97, 1.00, 1.03),
        "contrast": 1.05, "shoulder": 0.97, "toe_slope": 1.02, "sat": 1.02, "subtractive": 0.12,
        "toe_lift": 0.018, "white_ceil": 0.988,
        "pre_gain": (1.05, 1.00, 0.94),
        "shadow_tint": (-0.008, 0.012, 0.010), "mid_tint": (0.018, 0.006, -0.012), "hl_tint": (0.028, 0.014, -0.020),
        "green_hue": 10.0, "green_sat": -0.14, "blue_hue": -10.0, "blue_sat": -0.08,
    },
    # Inst SQC: Polaroid 600 / SX-70 integral square print — unmistakable teal-green shadow base, creamy vintage ivory whites
    "instant_classic": {
        "matrix": (1.01, 0.02, -0.03, -0.02, 1.05, -0.03, -0.02, 0.08, 0.94),
        "chan_gamma": (0.98, 0.96, 1.05),
        "contrast": 0.97, "shoulder": 0.92, "toe_slope": 0.94, "sat": 0.92, "subtractive": 0.11,
        "toe_lift": 0.052, "white_ceil": 0.966,
        "pre_gain": (1.03, 1.03, 0.93),
        "shadow_tint": (-0.024, 0.038, 0.030), "mid_tint": (0.018, 0.014, -0.018), "hl_tint": (0.038, 0.028, -0.026),
        "green_hue": 20.0, "green_sat": -0.18, "blue_hue": -22.0, "blue_sat": -0.16, "red_hue": 6.0, "red_sat": -0.08,
    },
    # Inst C: Fujifilm Instax Wide/Mini — crisp cool-mint shadow base, bright airy white highlights, clean pastel color
    "instant_wide": {
        "matrix": (1.00, 0.00, 0.00, -0.02, 1.04, -0.02, 0.01, 0.05, 0.94),
        "chan_gamma": (1.01, 0.98, 0.99),
        "contrast": 1.02, "shoulder": 0.96, "toe_slope": 0.98, "sat": 1.00, "subtractive": 0.10,
        "toe_lift": 0.038, "white_ceil": 0.980,
        "pre_gain": (1.01, 1.02, 1.03),
        "shadow_tint": (-0.016, 0.024, 0.034), "hl_tint": (0.020, 0.014, -0.008),
        "green_hue": 16.0, "green_sat": -0.10, "blue_hue": -12.0, "cyan_sat": 0.12,
    },
    # D Half: Classic Olympus Pen half-frame 35mm — punchy warm Kodak Ultramax daylight storytelling
    "half_frame": {
        "matrix": (1.05, 0.02, -0.07, -0.02, 1.03, -0.01, -0.02, 0.05, 0.97),
        "chan_gamma": (0.97, 1.00, 1.05),
        "contrast": 1.11, "shoulder": 1.01, "toe_slope": 1.08, "sat": 1.10, "subtractive": 0.16,
        "toe_lift": 0.020, "white_ceil": 0.984,
        "pre_gain": (1.06, 1.00, 0.92),
        "shadow_tint": (-0.018, 0.020, 0.010), "mid_tint": (0.020, 0.008, -0.018), "hl_tint": (0.034, 0.016, -0.030),
        "green_hue": 12.0, "blue_hue": -12.0, "red_sat": 0.12,
    },
    # --- Liit-Inspired Glow & Mist Flagship Film Series ---
    # Glow 400: Rich golden-hour Kodak 400 paired with Black Pro-Mist 1/4 — deep blacks, glowing honey highlights!
    "glow_400": {
        "matrix": (1.06, 0.03, -0.09, -0.01, 1.03, -0.02, -0.03, 0.06, 0.97),
        "chan_gamma": (0.95, 0.99, 1.06),
        "contrast": 1.08, "shoulder": 0.96, "toe_slope": 1.08, "sat": 1.14, "subtractive": 0.15,
        "toe_lift": 0.014, "white_ceil": 0.990,
        "pre_gain": (1.08, 1.01, 0.89),
        "shadow_tint": (-0.016, 0.016, 0.008), "mid_tint": (0.026, 0.012, -0.024), "hl_tint": (0.048, 0.024, -0.038),
        "green_hue": 10.0, "green_sat": -0.06, "blue_hue": -14.0, "red_hue": 6.0, "red_sat": 0.14, "yellow_sat": 0.14,
    },
    # Mist P: Airy pastel Portra + White Mist — silky luminous skin, soft sage greens, creamy sunlit whites
    "mist_portra": {
        "matrix": (1.03, 0.02, -0.05, -0.01, 1.02, -0.01, -0.01, 0.04, 0.97),
        "chan_gamma": (0.97, 1.00, 1.02),
        "contrast": 0.99, "shoulder": 0.93, "toe_slope": 0.98, "sat": 1.02, "subtractive": 0.09,
        "toe_lift": 0.026, "white_ceil": 0.988,
        "pre_gain": (1.06, 1.02, 0.97),
        "shadow_tint": (0.008, 0.018, 0.016), "mid_tint": (0.020, 0.008, -0.006), "hl_tint": (0.032, 0.020, -0.012),
        "green_hue": 14.0, "green_sat": -0.16, "blue_hue": -10.0, "blue_sat": -0.08, "red_sat": 0.06,
    },
    # Neon Mist: Blade Runner / Wong Kar-Wai night street — deep emerald-cyan shadows + fiery crimson neon bloom!
    "neon_mist": {
        "matrix": (0.98, -0.02, 0.04, -0.04, 1.04, 0.00, 0.02, 0.08, 0.90),
        "chan_gamma": (1.03, 0.99, 0.92),
        "contrast": 1.15, "shoulder": 1.04, "toe_slope": 1.14, "sat": 1.18, "subtractive": 0.17,
        "toe_lift": 0.012, "white_ceil": 0.994,
        "pre_gain": (0.91, 1.02, 1.14),
        "shadow_tint": (-0.040, 0.026, 0.052), "mid_tint": (-0.012, 0.010, 0.018), "hl_tint": (0.054, 0.014, -0.036),
        "green_hue": 28.0, "green_sat": -0.06, "cyan_sat": 0.24,
        "blue_hue": -18.0, "blue_sat": 0.22, "red_hue": -4.0, "red_sat": 0.28,
    },
    # KFS: Iconic Liit/Dazz muted sage-emerald matte film fade — moody dark pine greens, velvety lifted charcoal shadows
    "kfsf_fade": {
        "matrix": (0.99, 0.03, -0.02, -0.02, 1.04, -0.02, -0.02, 0.07, 0.95),
        "chan_gamma": (1.01, 0.97, 1.03),
        "contrast": 1.03, "shoulder": 0.95, "toe_slope": 1.02, "sat": 0.93, "subtractive": 0.16,
        "toe_lift": 0.042, "white_ceil": 0.976,
        "pre_gain": (1.02, 1.03, 0.94),
        "shadow_tint": (-0.022, 0.034, 0.022), "mid_tint": (0.012, 0.012, -0.012), "hl_tint": (0.028, 0.020, -0.022),
        "green_hue": 20.0, "green_sat": -0.20, "green_val": -0.08,
        "blue_hue": -18.0, "blue_sat": -0.16, "red_sat": -0.08,
    },
    # Dream: Liit signature Orton Dream Glow stock — lush rose-amber highlight bloom with velvet plum-indigo shadows
    "velvet_dream": {
        "matrix": (1.05, 0.01, -0.06, -0.02, 1.00, 0.02, 0.01, 0.02, 0.97),
        "chan_gamma": (0.96, 1.01, 1.01),
        "contrast": 1.02, "shoulder": 0.92, "toe_slope": 1.02, "sat": 1.08, "subtractive": 0.12,
        "toe_lift": 0.028, "white_ceil": 0.986,
        "pre_gain": (1.06, 1.00, 0.98),
        "shadow_tint": (0.018, 0.008, 0.030), "mid_tint": (0.022, 0.004, 0.008), "hl_tint": (0.042, 0.018, 0.006),
        "green_hue": 14.0, "green_sat": -0.20, "red_hue": -8.0, "red_sat": 0.14, "yellow_hue": -6.0,
    },
    # Noir Mist: Dramatic cinema B&W with Black Mist 1/2 highlight halos — deep inky blacks + luminous selenium silver whites
    "noir_mist": {
        "contrast": 1.22, "shoulder": 1.06, "toe_slope": 1.18, "toe_lift": 0.014, "white_ceil": 0.992,
        "bw_mix": (0.36, 0.54, 0.10), "bw_punch": 0.10, "bw_tint": (0.985, 0.992, 1.015),
    },
}


def write_cube(path: str, title: str, cfg: dict):
    lines = [
        f'TITLE "{title}"',
        "# Clean-room Bromide/OpenFilm v2 3D LUT (GPL-3.0)",
        "# Input: OpenFilm Shaper [0..1] (s = ln(1 + 24*L) / ln(193))",
        "# Output: Display-referred Filmic sRGB [0..1]",
        f"LUT_3D_SIZE {LUT_SIZE}",
        "DOMAIN_MIN 0.0 0.0 0.0",
        "DOMAIN_MAX 1.0 1.0 1.0",
    ]
    inv = 1.0 / (LUT_SIZE - 1)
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


def write_lut5(path: str, cfg: dict):
    """Write compact 16-bit fixed-point binary .lut5 (~210 KB per 33x33x33 stock, max error ~1.5e-5)."""
    inv = 1.0 / (LUT_SIZE - 1)
    scale = 65535.0 / LUT5_MAX_VALUE
    qvals = []
    for bi in range(LUT_SIZE):
        lb = shaper_to_linear(bi * inv)
        for gi in range(LUT_SIZE):
            lg = shaper_to_linear(gi * inv)
            for ri in range(LUT_SIZE):
                lr = shaper_to_linear(ri * inv)
                out_r, out_g, out_b = apply_stock(lr, lg, lb, cfg)
                for v in (out_r, out_g, out_b):
                    c = clamp(v, 0.0, LUT5_MAX_VALUE)
                    q = int(c * scale + 0.5)
                    qvals.append(0 if q < 0 else (65535 if q > 65535 else q))
    with open(path, "wb") as f:
        f.write(struct.pack("<IIff", LUT5_MAGIC, LUT_SIZE, 0.0, 1.0))
        f.write(struct.pack(f"<{len(qvals)}H", *qvals))


def main():
    parser = argparse.ArgumentParser(description="Generate Bromide's 30 clean-room 33x33x33 3D film LUTs.")
    parser.add_argument(
        "--cube",
        action="store_true",
        help="Also emit human-readable ASCII .cube files alongside compact binary .lut5 assets."
    )
    args = parser.parse_args()

    script_dir = os.path.dirname(os.path.abspath(__file__))
    out_dir = os.path.normpath(os.path.join(script_dir, "..", "app", "src", "main", "assets", "filmpacks", "luts"))
    os.makedirs(out_dir, exist_ok=True)
    for stock_id, cfg in STOCKS.items():
        write_lut5(os.path.join(out_dir, f"{stock_id}.lut5"), cfg)
        if args.cube:
            write_cube(os.path.join(out_dir, f"{stock_id}.cube"), f"Bromide {stock_id}", cfg)
    fmt = ".lut5 + .cube" if args.cube else ".lut5"
    print(f"Generated {len(STOCKS)} clean-room v2 33x33x33 ({fmt}) 3D LUTs in {out_dir}")


if __name__ == "__main__":
    main()
