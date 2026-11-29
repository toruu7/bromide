<p align="center">
  <img src="docs/assets/bromide-logo.svg" width="128" height="128" alt="Bromide Logo" />
</p>

<h1 align="center">Bromide</h1>

<p align="center">
  <strong>Open-source computational film camera & optical darkroom for Android.</strong><br/>
  C++20 RAW HDR+ burst merge, exact physical multi-lens capture, and linear-light GLES 3.2 Pro-Mist glow, halation, and 3D LUT film emulation.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-FFB300?style=flat-square" alt="GPL-3.0 License" /></a>
  <img src="https://img.shields.io/badge/Android-11%2B%20(API%2030–36)-1C1C1E?style=flat-square" alt="Android 11+" />
  <img src="https://img.shields.io/badge/OpenGL%20ES-3.2%20RGBA16F-1C1C1E?style=flat-square" alt="GLES 3.2" />
  <img src="https://img.shields.io/badge/NDK-C%2B%2B20%2016KB%20ELF-1C1C1E?style=flat-square" alt="NDK C++20" />
</p>

---

## Why Bromide

Most Android vintage camera apps either apply heavy overlays on top of over-sharpened OEM JPEGs or capture noisy single-frame RAW files with slow CPU processing. **Bromide** pairs a native C++20 computational RAW pipeline with a physically ordered OpenGL ES 3.2 film and optical diffusion engine:

* **Computational RAW HDR+ Engine (`:core-camera`):** Captures 10/12-bit `RAW_SENSOR` bursts via Camera2, aligns and merges frames natively in C++20 with per-sensor black level, lens shading correction, DNG noise profile, color calibration matrix, and shadow recovery—decoupled off the shutter path so preview resumes immediately after frame acquisition.
* **Exact Physical Multi-Lens Switching (Zero `1x` Digital Cropping):** Probes physical sub-cameras inside the rear logical multi-camera (e.g., `0.6x` ultrawide, `1x` main, `3x` optical telephoto on Galaxy S24) and binds `OutputConfiguration.setPhysicalCameraId(...)` in-place on the open `CameraDevice`, keeping native RAW support on every lens with a blurred frozen-frame crossfade.
* **30 Calibrated Film & Glow/Mist Cameras (`:core-filmpack`):** Five camera families—**35mm & Disposable** (`CPM35`, `Classic U`, `D FunS`, `D Classic`, `CT2F`, `135 NE`, `135 SR`, `NT16`, `GR F`, `IR`), **Digital & RAW "R"** (`CCD R`, `FXN R`, `GRD R`, `FQS R`, `OFM`, `KV88`, `PF`, `Pure R`), **Medium Format & Instant** (`Inst C`, `Inst SQC`, `S 67`, `Hoga`, `DQS`), **Half-Frame Diptych** (`D Half`), and **Glow & Mist** (`Glow 400`, `Mist P`, `Neon Mist`, `KFS`, `Dream`, `Noir Mist`)—each backed by a clean-room `33×33×33` `.cube` 3D LUT in canonical log-shaper space.
* **Linear-Light Optical Glow, Halation & Accessories (`:core-film-engine`):**
  * 5-level Karis Dual Kawase **Black Pro-Mist 1/4 & 1/2**, **White Mist**, **Dream Glow**, and tunable **Cine Halation** pyramids composited in 16-bit linear light before film sensitometry.
  * Mountable **Fisheye F / W**, **Prism**, **Star 4/6-ray**, **ND -1.5 EV**, **Flash C Color Gels** (plus front screen-fill gels), **Double Exposure**, **Light Leaks**, **Gate Jitter**, **Analog Dust & Hairline Scratches**, and SDF **7-segment quartz date stamp**.
* **Interactive GPU Darkroom Studio (`:app`):** Edit any Film Roll capture or **import photos from your Gallery** with live GPU preview (`Filters` + intensity slider + custom `.cube` LUT import, `Glow / Mist / Halation`, `Texture / Dust / Frames`, and `Adjust` exposure/contrast/fade/highlights/shadows/warmth/tint/saturation) and press-and-hold **Original** comparison.

## Module Architecture

```
bromide/
├── core-capture-contract/   # Pure Kotlin capture tier, negative, and lens contracts
├── core-camera/             # Camera2 physical lens engine + C++20 NDK HDR+ & fast YUV JNI
├── core-filmpack/           # 30 clean-room camera manifests, .cube LUT parser & validator
├── core-film-engine/        # GLES 3.2 RGBA16F shader pipeline + Darkroom GPU worker
├── core-session/            # Dedicated single-thread EGL queue, foreground service, MediaStore
├── app/                     # Jetpack Compose UI, optical viewfinder, Darkroom Studio, assets
├── tools/                   # Clean-room Python 33x33x33 .cube 3D LUT generator
└── docs/assets/             # Vector brand mark (bromide-logo.svg)
```

## Build & Run

**Prerequisites:** JDK 21, Android SDK (API 36), NDK 27 (`16 KB` ELF page-aligned `arm64-v8a`), CMake 3.22+.

```bash
# Regenerate all 30 clean-room 3D LUTs (optional)
python tools/generate_filmpacks.py

# Run unit tests & build debug APK
./gradlew testDebugUnitTest assembleDebug

# Install onto a connected Android device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Clean-Room & License

Every camera profile, 33×33×33 3D LUT, shader, icon, and camera illustration in Bromide is original clean-room work with zero proprietary assets or trademarks.

Licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).  
Created by **[@toruu7](https://github.com/toruu7)**.
