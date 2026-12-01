<p align="center">
  <img src="docs/assets/bromide-logo.svg" width="120" height="120" alt="Bromide Logo" />
</p>

<h1 align="center">Bromide</h1>

<p align="center">
  <strong>Open-source computational film camera and optical darkroom for Android.</strong><br/>
  C++20 RAW HDR+ burst merge, multi-lens rangefinder crop zoom, and linear-light OpenGL ES 3.2 Pro-Mist glow, halation, and 3D LUT film emulation.
</p>

<p align="center">
  <a href="https://github.com/toruu7/bromide/releases/latest"><img src="https://img.shields.io/badge/Download-v0.1.0%20Universal%20APK-FFB300?style=flat-square&logo=android&logoColor=000000" alt="Download APK" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-1C1C1E?style=flat-square" alt="GPL-3.0 License" /></a>
  <img src="https://img.shields.io/badge/Android-11%E2%80%9317%20(API%2030%E2%80%9337)-1C1C1E?style=flat-square" alt="Android 11 to 17" />
  <img src="https://img.shields.io/badge/ABIs-arm64%20%7C%20armv7%20%7C%20x86__64-1C1C1E?style=flat-square" alt="Universal ABIs" />
  <img src="https://img.shields.io/badge/OpenGL%20ES-3.2%20RGBA16F-1C1C1E?style=flat-square" alt="GLES 3.2" />
</p>

---

## Screenshots

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/viewfinder-rangefinder.png" alt="Rangefinder 35mm Bright-Line Viewfinder" /><br/>
      <sub><strong>Rangefinder Viewfinder</strong><br/>Bright-line <code>mm</code> crop framing</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/camera-shelf.png" alt="30 Illustrated Film Cameras" /><br/>
      <sub><strong>30 Camera Bodies</strong><br/>5 analog, digital &amp; glow families</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/filters-optics.png" alt="Optical Filters and Pro-Mist Diffusion" /><br/>
      <sub><strong>Filters &amp; Optics</strong><br/>Pro-Mist, halation &amp; accessories</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/darkroom-studio.png" alt="Real-Time GPU Darkroom Studio" /><br/>
      <sub><strong>Darkroom Studio</strong><br/>Live GPU glow, LUTs &amp; grading</sub>
    </td>
  </tr>
</table>

---

## Download & Install

Grab the signed universal APK (supports `arm64-v8a`, `armeabi-v7a`, and `x86_64` on **Android 11+ / API 30+**):

- **Latest Release:** [`Bromide-v0.1.0-universal.apk`](https://github.com/toruu7/bromide/releases/download/v0.1.0/Bromide-v0.1.0-universal.apk) (`~50 MB`, uncompressed `.lut5` & `.so` assets)
- **All Releases:** [github.com/toruu7/bromide/releases](https://github.com/toruu7/bromide/releases)

Or install directly over ADB:

```bash
adb install -r Bromide-v0.1.0-universal.apk
```

---

## Key Features

### Computational RAW HDR+ Engine (`:core-camera`)
- **Multi-frame C++20 RAW merge:** Acquires 10/12-bit `RAW_SENSOR` bursts through Camera2, then aligns and merges frames natively off the shutter thread with per-sensor black-level subtraction, lens-shading correction (LSC), DNG noise-profile weighting, color calibration matrices (CCM), and shadow recovery.
- **Zero-shutter-lock workflow:** Preview and shutter unlock immediately after burst acquisition while native merge and GPU film development complete in the background queue.
- **Automatic hardware fallback ladder:** Gracefully adapts to any Android device via `HDR+ RAW → Single RAW → 10-bit YUV → OEM YUV → Safe YUV` with a persistent per-sensor circuit breaker (`TierCircuitBreaker`).
- **Off-main Camera2 control:** All Camera2 open, close, reconfigure, and pause operations execute on a dedicated `OpenFilmCam2Ops` thread with conflated lens-switch queuing, generation preemption, pause/eviction recovery, and a 1.8 s preview frame-delivery watchdog.

### Multi-Camera & Rangefinder Focal-Length Zoom
- **Adapts to 1 to 5+ cameras automatically:** Dynamically probes physical rear sub-cameras and standalone sensors (`ULTRAWIDE`, `MAIN_WIDE`, `TELEPHOTO`, and `SUPER_TELEPHOTO` for 5×/10× periscope flagships), computes accurate optical zoom badges (`0.5x`, `0.6x`, `1x`, `2x`, `3x`, `5x`, `10x`), and supports `<1.0x` `CONTROL_ZOOM_RATIO` ultrawide on OEMs that hide physical sub-camera IDs.
- **True rangefinder crop framing (Rear & Front):** Tap the focal-length pill or pinch-to-zoom across real 35mm-equivalent focal lengths (`14mm`, `24mm`, `28mm`, `35mm`, `50mm`, `69mm`, `85mm`, `105mm`, `135mm`, and up to `200mm`/`300mm` on periscope devices). Bromide automatically binds the closest physical lens `<=` target mm and frames digital zoom as a crisp white bright-line crop box with a floating `mm` label, cropping native un-upscaled pixels in OpenGL instead of blurry digital magnification.

### Linear-Light Optical Diffusion, Halation & Accessories (`:core-film-engine`)
- **6-level Karis Dual Kawase diffusion pyramids** executed in 16-bit floating-point (`RGBA16F`) linear light before film sensitometry:
  - **Black Pro-Mist 1/4 & 1/2**, **White Mist**, **Dream Glow**, and **2-tone Cine Halation** with tunable warmth and strength.
- **Mountable camera accessories:**
  - **Fisheye F** (circular) & **Fisheye W** (wide full-frame), **Prism** split refraction, **Star** 4/6-ray diffraction streaks, **ND -1.5 EV**, **Flash C** color gels (plus front screen-fill gels), **Double Exposure** (with live Shot-1 ghost overlay), **Half-Frame Diptych**, **Light Leaks**, **Gate Jitter**, **Analog Dust & Scratches**, toggleable **Polaroid / 135 sprocket frames**, and an SDF **7-segment quartz date stamp**.
- **Full state persistence:** Selected camera, focal length, EV/WB dials, timestamp preference, frame border toggle, grid/horizon tools, and accessories persist reliably across restarts.

### Interactive GPU Darkroom & 120 Hz Film Roll (`:app`)
- **Real-time GPU Darkroom Studio:** Open any Film Roll photo or **import any image from your Gallery**. Includes pooled GLES textures/FBOs for smooth scrubbing across `Filters` (all 30 built-in stocks + custom `.cube` 3D LUT import + intensity slider), `Glow / Mist / Halation`, `Texture / Dust / Light Leaks / Frames`, and `Adjust` (exposure, lightness, contrast, highlights, shadows, fade, temperature, tint, saturation, vignette), plus press-and-hold **Original** comparison.
- **Apple-inspired Film Roll & Lightbox:** 3-column contact sheet backed by a bounded `LruCache` + single-pass `ImageDecoder` / OS `loadThumbnail`, `HorizontalPager` swipe lightbox, multi-select batch share/delete, and optional RAW `.dng` export.
- **120 Hz display support:** Requests the highest native display refresh mode (with Android 15+ VRR opt-out), enables adaptive 60 fps viewfinder preview where supported, and releases Camera2 while full-screen Film Roll / Lightbox / Darkroom overlays are open to unlock true `120.00 Hz` UI rendering (even on OEMs like Samsung One UI that cap active camera streams to 60 Hz).

---

## Built-In Camera Catalog (30 Stocks)

Every stock uses an original clean-room `33×33×33` 3D LUT built in canonical log-shaper space and stored as a compact 16-bit binary `.lut5` asset (~210 KB each, ~1 ms load, `1.5e-5` max quantization error).

<details>
<summary><strong>View all 30 cameras across 5 families</strong></summary>

#### 35mm & Disposable (10)
| Camera | Ratio | Character |
| :--- | :---: | :--- |
| **CPM35** | 3:2 | Warm everyday 35mm negative with golden highlights & subtle halation |
| **Classic U** | 3:2 | Balanced daylight 35mm film with crisp greens & clean skin tones |
| **D FunS** | 3:2 | Disposable flash camera with coarse grain, teal shadows & date stamp |
| **D Classic** | 3:2 | 90s consumer print film with warm amber highlights & soft green lows |
| **CT2F** | 3:2 | Tungsten night cinema 800T with deep crimson-orange neon halation |
| **135 NE** | 3:2 | 35mm negative framed in a toggleable perforated sprocket filmstrip border |
| **135 SR** | 3:2 | Rich E-6 positive slide film with bold color & deep shadow contrast |
| **NT16** | 3:2 | Cool-shadow street 400 film with crisp contrast & tight highlights |
| **GR F** | 3:2 | High-contrast silver-halide monochrome street film with punchy blacks |
| **IR** | 3:2 | Aerochrome faux-infrared remapping green foliage to vivid crimson |

#### Digital & RAW "R" (8)
| Camera | Ratio | Character |
| :--- | :---: | :--- |
| **CCD R** | 4:3 | 2000s compact CCD with luminous cyan skies & crisp flash bloom |
| **FXN R** | 3:2 | Classic muted-red documentary digital profile with cool shadows *(DNG on)* |
| **GRD R** | 3:2 | Crisp high-contrast street digital with zero OEM oversharpening *(DNG on)* |
| **FQS R** | 3:2 | Vibrant landscape digital profile with deep cobalt blues & greens |
| **OFM** | 3:2 | Cinema linear RAW negative with smooth highlight roll-off *(DNG on)* |
| **KV88** | 3:2 | Warm golden-hour digital negative with silky amber midtones |
| **PF** | 3:2 | Airy pastel portrait profile with lifted shadows & soft skin tones |
| **Pure R** | 4:3 | Clean unsharpened HDR+ linear negative with natural sensor color *(DNG on)* |

#### Glow & Mist Series (6)
| Camera | Ratio | Character |
| :--- | :---: | :--- |
| **Glow 400** | 3:2 | Warm golden Pro-Mist 1/4 bloom with cine halation & honey highlights |
| **Mist P** | 3:2 | Airy White Mist diffusion with creamy highlights & soft skin tones |
| **Neon Mist** | 3:2 | Night-street Black Mist 1/2 glow with vivid crimson streetlight halation |
| **KFS** | 3:2 | Muted sage-emerald film fade with matte blacks, subtle mist & dust |
| **Dream** | 3:2 | Lush cinema Orton glow with rose-amber aura & lifted dreamy shadows |
| **Noir Mist** | 3:2 | Silver-halide monochrome with glowing Black Mist 1/2 white highlights |

#### Medium Format, Instant & Half-Frame (6)
| Camera | Ratio | Character |
| :--- | :---: | :--- |
| **Inst C** | 4:3 | Crisp white-bordered instant print with bright pastel fade *(frame toggleable)* |
| **Inst SQC** | 1:1 | Soft integral square instant print in cream paper *(frame toggleable)* |
| **S 67** | 6:7 | 6×7 portrait medium format with silky warm skin & soft shadows |
| **Hoga** | 1:1 | Plastic medium-format lens with pincushion warp, edge blur & vignette |
| **DQS** | 1:1 | Square 120 medium-format negative with fine tonal graduation |
| **D Half** | 4:3 | Half-frame diptych capturing two sequential frames stitched side-by-side |

</details>

---

## Rendering Pipeline & Module Architecture

```text
Camera2 (RAW_SENSOR burst / YUV)
   │
   ▼  Off-lock native C++20 JNI (:core-camera)
HDR+ Align & Merge ──► Linear RGBA16F Negative (BLC · LSC · WB · CCM)
   │
   ▼  Dedicated EGL 3.2 Thread (:core-film-engine)
Pass 0: IDT Ingest, Orientation, Aspect & Rangefinder Digital Crop (+ Double Exposure)
Pass 1: Linear Optics (Fisheye · Pincushion · Prism · Faux-IR · Vignette · Micro-Clarity)
Pass 2: Dual Kawase RGBA16F Pyramids (Cine Halation · Pro-Mist / Dream Glow · Star Streaks)
Pass 3: Log-Shaper 33³ 3D LUT (.lut5 / .cube) + Film Grain + Dust + Light Leaks + Quartz Stamp
   │
   ▼  (:core-session)
Optional Film / Polaroid Border ──► MediaStore (DCIM/OpenFilm) + Film Roll LruCache
```

```text
bromide/
├── core-capture-contract/   # Pure Kotlin capture tiers, lens descriptors & negative contracts
├── core-camera/             # Off-main Camera2 engine, multi-cam probe & C++20 NDK HDR+ JNI
├── core-filmpack/           # 30 camera profiles, binary .lut5 & ASCII .cube LUT parser + tests
├── core-film-engine/        # GLES 3.2 RGBA16F shader pipeline, FBO/texture pool & Darkroom worker
├── core-session/            # Serial single-thread EGL render queue, two-shot drafts & MediaStore
├── app/                     # Jetpack Compose UI, optical viewfinder, Film Roll, Darkroom Studio
├── tools/                   # Clean-room Python 33x33x33 .lut5 / .cube 3D LUT generator
└── docs/                    # Vector brand mark & device screenshots
```

---

## Device Compatibility

| Area | Details |
| :--- | :--- |
| **Android Versions** | Android 11 – Android 17 (`minSdk = 30`, `compileSdk = 36`) |
| **CPU Architectures** | Universal APK: `arm64-v8a`, `armeabi-v7a`, `x86_64` (`16 KB` ELF page-aligned on 64-bit ABIs) |
| **Graphics** | OpenGL ES 3.2 (`RGBA16F` float FBOs where supported, automatic fallback otherwise) |
| **Camera Hardware** | Works on `LEVEL_3`, `FULL`, `LIMITED`, and `LEGACY` devices with 1 to 5+ cameras; automatically selects RAW HDR+, Single RAW, or YUV per lens |
| **Display Refresh Rate** | `120 Hz` in Film Roll, Lightbox, and Darkroom; adaptive `60 fps` camera preview (some OEMs such as Samsung One UI cap display refresh to `60 Hz` while any Camera2 stream is active) |

---

## Build from Source

**Prerequisites:** JDK 21, Android SDK (API 36), Android NDK 27 (`27.2.12479018`), CMake 3.22+, Python 3.9+ (only if regenerating LUTs).

```bash
# 1. Regenerate all 30 clean-room binary .lut5 stocks (optional; add --cube for ASCII .cube exports)
python tools/generate_filmpacks.py

# 2. Run unit tests & build a debug APK
./gradlew testDebugUnitTest :app:assembleDebug

# 3. Install on a connected Android device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Building a Signed Release APK

Release signing reads credentials exclusively from environment variables (never committed to source):

```bash
export BROMIDE_KEYSTORE_PATH="/path/to/release.keystore"
export BROMIDE_KEY_ALIAS="bromide"
export BROMIDE_KEYSTORE_PASS="your-store-password"
export BROMIDE_KEY_PASS="your-key-password"

./gradlew :app:assembleRelease
```

---

## Clean-Room Policy & License

Every camera profile, `33×33×33` 3D LUT, GLSL shader, icon, and illustrated camera body in Bromide is original clean-room work with zero proprietary assets or trademarks.

Licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).  
Created by **[@toruu7](https://github.com/toruu7)**.
