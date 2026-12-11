<p align="center">
  <img src="docs/assets/bromide-logo.svg" width="120" height="120" alt="Bromide Logo" />
</p>

<h1 align="center">Bromide</h1>

<p align="center">
  <strong>Open-source film camera and GPU darkroom for Android.</strong><br/>
  C++20 RAW HDR+ burst merge, multi-lens rangefinder crop zoom, and an OpenGL ES 3.2 pipeline for Pro-Mist glow, halation, and 3D LUT film emulation.
</p>

<p align="center">
  <a href="https://github.com/toruu7/bromide/releases/latest"><img src="https://img.shields.io/badge/Download-v0.2.0%20Universal%20APK-FFB300?style=flat-square&logo=android&logoColor=000000" alt="Download APK" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-1C1C1E?style=flat-square" alt="GPL-3.0 License" /></a>
  <img src="https://img.shields.io/badge/Android-11%20to%2017%20(API%2030%2B)-1C1C1E?style=flat-square" alt="Android 11+" />
  <img src="https://img.shields.io/badge/ABIs-arm64%20%7C%20armv7%20%7C%20x86__64-1C1C1E?style=flat-square" alt="Universal ABIs" />
  <img src="https://img.shields.io/badge/OpenGL%20ES-3.2%20RGBA16F-1C1C1E?style=flat-square" alt="GLES 3.2" />
</p>

---

## Screenshots

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/viewfinder-rangefinder.png" alt="Rangefinder 35mm Viewfinder" /><br/>
      <sub><strong>Rangefinder Viewfinder</strong><br/>White frame-line <code>mm</code> crop</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/camera-shelf.png" alt="30 Built-In Cameras" /><br/>
      <sub><strong>30 Built-In Cameras</strong><br/>Film, digital, instant &amp; mist</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/filters-optics.png" alt="Filters and Optics Sheet" /><br/>
      <sub><strong>Filters &amp; Optics</strong><br/>Pro-Mist, halation &amp; lenses</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/darkroom-studio.png" alt="GPU Darkroom Editor" /><br/>
      <sub><strong>Darkroom Editor</strong><br/>Live GPU glow, LUTs &amp; grading</sub>
    </td>
  </tr>
</table>

---

## Download

Get the signed universal APK (works on `arm64-v8a`, `armeabi-v7a`, and `x86_64` devices running **Android 11 / API 30 or newer**):

- **Direct APK:** [`Bromide-v0.2.0-universal.apk`](https://github.com/toruu7/bromide/releases/download/v0.2.0/Bromide-v0.2.0-universal.apk) (~50 MB)
- **Releases page:** [github.com/toruu7/bromide/releases](https://github.com/toruu7/bromide/releases)

Install over ADB:

```bash
adb install -r Bromide-v0.2.0-universal.apk
```

---

## What It Does

### RAW HDR+ Capture (`:core-camera`)
- Captures 10/12-bit `RAW_SENSOR` bursts through Camera2 and merges them natively in C++20 using each sensor's black level, lens shading map, DNG noise profile, and color calibration matrix.
- Alignment uses overlapping tiles with a raised-cosine merge window, so moving subjects no longer leave block seams, and the merged frame streams to disk in strips instead of one full-size float buffer. Monochrome sensors are handled without demosaicing.
- Burst exposure is locked from the metered (or manual) shutter and ISO, and the HDR underexposure is recovered from that known offset.
- **Manual exposure:** the dial has `S` and `ISO` tabs in third stops on cameras that report `MANUAL_SENSOR`; tap-to-focus also meters the tapped point.
- The shutter unlocks right after the burst finishes while merging and GPU film rendering run in the background queue.
- Devices or lenses without RAW support fall back automatically from `HDR+ RAW` to `Single RAW`, `10-bit YUV`, `OEM YUV`, or `Safe YUV`, with a per-sensor circuit breaker so failing paths are skipped on future shots.
- All Camera2 open, close, pause, and lens-switch calls run on a dedicated worker thread (`OpenFilmCam2Ops`) instead of the main UI thread. Rapid taps coalesce through a conflated channel, backgrounding or camera eviction releases hardware cleanly, and a 1.8 s frame watchdog recovers if a vendor HAL stalls silently.

### Multi-Camera & Rangefinder Crop Zoom
- Probes cameras at runtime with no hardcoded IDs, supporting phones with 1 to 5+ cameras (`ULTRAWIDE`, `MAIN_WIDE`, `TELEPHOTO`, and `SUPER_TELEPHOTO` for 5x/10x periscope sensors). Optical labels (`0.5x`, `0.6x`, `1x`, `2x`, `3x`, `5x`, `10x`) are calculated from each sensor's focal ratio, with a `< 1.0x` logical zoom fallback on devices that hide physical ultrawide IDs.
- Works on both rear and front cameras via the `mm` pill or pinch-to-zoom across 35mm-equivalent focal lengths (`14mm` to `135mm`, and up to `200mm`/`300mm` on periscope phones).
- Picking a focal length switches to the closest physical lens at or below that value. Any zoom past the optical lens is drawn as a white rangefinder crop box with a floating `mm` label, and the renderer crops native pixels instead of stretching the image.

### Optical Glow, Halation & Accessories (`:core-film-engine`)
- Runs 6-level Karis Dual Kawase diffusion pyramids in 16-bit linear float (`RGBA16F`) before the LUT pass for **Black Pro-Mist 1/4 & 1/2**, **White Mist**, **Dream Glow**, and **Cine Halation** with adjustable strength and warmth.
- Built-in accessories: **Fisheye F** (circular), **Fisheye W** (wide full-frame), **Prism**, **Star** 4/6-ray streaks, **ND -1.5 EV**, **Flash color gels** (plus front screen-fill gels), **Double Exposure** (with a Shot-1 ghost preview), **Half-Frame Diptych**, **Light Leaks**, **Gate Jitter**, **Dust & Scratches**, toggleable **Polaroid / 135 borders**, and a **quartz date stamp**.
- **Live film look:** the viewfinder can show the selected stock's LUT, contrast and saturation in real time through a GL preview pass (toggle in the overflow menu).
- **Ultra HDR:** on Android 14+ single-frame shots get an embedded gain map, so bright highlights display brighter on HDR screens while staying correct on SDR ones.
- **Full-resolution export** (optional) saves at sensor resolution instead of 3600 px, and **location tags** (opt-in) write GPS EXIF.
- Selected camera, focal length, EV/WB dials, timestamp toggle, border toggle, grid/level tools, and accessories are all saved in `SharedPreferences` across restarts.

### Darkroom & 120 Hz Film Roll (`:app`)
- Edit any shot from the Film Roll or import photos from your Gallery. The Darkroom runs on its own EGL thread and reuses uploaded source textures, 3D LUT textures, and preview FBOs for fast scrubbing. Supports all 30 built-in stocks, custom `.cube` LUT imports, glow/halation/texture tools, standard tonal adjustments, and hold-to-compare against the original photo.
- Undo/redo, copy/paste of edits, and **Paste Edit** in the Film Roll to apply one edit to many selected photos. Saved edits keep the original capture date, camera and GPS EXIF.
- Imported `.cube` files can also be used as camera looks from the shelf ("My LUTs"), with long-press to delete.
- The 3-column Film Roll caches thumbnails in a bounded 28 MB `LruCache` using Android's `loadThumbnail` and single-pass `ImageDecoder`, supports multi-select batch share/delete, swipe lightbox browsing, and optional RAW `.dng` saving.
- Requests the highest display refresh mode (`120 Hz` on supported screens, opting out of Android 15+ VRR downclocking) and releases Camera2 while Film Roll, Lightbox, or Darkroom are open so UI overlays run at full 120 Hz even on OEMs that lock active camera streams to 60 Hz.

---

## Built-In Cameras (30)

All 30 stocks are original `33x33x33` 3D LUTs built in log-shaper space and stored as compact 16-bit binary `.lut5` files (~210 KB each, ~1 ms load time, `1.5e-5` max quantization error).

<details>
<summary><strong>View all 30 cameras</strong></summary>

#### 35mm & Disposable (10)
| Camera | Ratio | Look |
| :--- | :---: | :--- |
| **CPM35** | 3:2 | Warm everyday 35mm negative with golden highlights and light halation |
| **Classic U** | 3:2 | Neutral daylight 35mm stock with clean greens and natural skin tones |
| **D FunS** | 3:2 | Disposable flash look with heavy grain, teal shadows, and date stamp |
| **D Classic** | 3:2 | 90s consumer print film with warm amber mids and soft green shadows |
| **CT2F** | 3:2 | Tungsten 800T night stock with cyan shadows and red-orange halation |
| **135 NE** | 3:2 | 35mm negative with a toggleable black sprocket filmstrip border |
| **135 SR** | 3:2 | E-6 slide film with strong saturation and deep shadow contrast |
| **NT16** | 3:2 | Cool-shadow 400-speed street film with tight highlights |
| **GR F** | 3:2 | High-contrast black-and-white street film with deep blacks |
| **IR** | 3:2 | False-color infrared shifting green foliage toward red and magenta |

#### Digital & RAW "R" (8)
| Camera | Ratio | Look |
| :--- | :---: | :--- |
| **CCD R** | 4:3 | Early-2000s compact CCD color with cyan skies and flash bloom |
| **FXN R** | 3:2 | Muted reds and cool documentary shadows *(DNG enabled by default)* |
| **GRD R** | 3:2 | High-contrast street digital look without OEM oversharpening *(DNG on)* |
| **FQS R** | 3:2 | Saturated landscape colors with deep blues and greens |
| **OFM** | 3:2 | Cinema linear RAW profile with gentle highlight roll-off *(DNG on)* |
| **KV88** | 3:2 | Warm golden-hour profile with amber midtones |
| **PF** | 3:2 | Bright pastel portrait profile with lifted shadows |
| **Pure R** | 4:3 | Unsharpened HDR+ linear negative with neutral sensor color *(DNG on)* |

#### Glow & Mist (6)
| Camera | Ratio | Look |
| :--- | :---: | :--- |
| **Glow 400** | 3:2 | Warm 400 stock paired with Black Pro-Mist 1/4 bloom and halation |
| **Mist P** | 3:2 | Soft portrait negative with White Mist diffusion |
| **Neon Mist** | 3:2 | Night-street stock with Black Mist 1/2 glow and red streetlight halation |
| **KFS** | 3:2 | Muted green film fade with matte blacks, light mist, and dust |
| **Dream** | 3:2 | Soft Orton highlight glow with warm rose tint and lifted shadows |
| **Noir Mist** | 3:2 | Black-and-white stock with Black Mist 1/2 highlight halos |

#### Medium Format, Instant & Half-Frame (6)
| Camera | Ratio | Look |
| :--- | :---: | :--- |
| **Inst C** | 4:3 | Instant print with pastel fade and toggleable white border |
| **Inst SQC** | 1:1 | Square instant print with toggleable cream paper frame |
| **S 67** | 6:7 | 6x7 portrait medium format with warm skin tones and soft shadows |
| **Hoga** | 1:1 | Toy plastic lens with pincushion distortion, edge blur, and heavy vignette |
| **DQS** | 1:1 | Square 120 medium-format negative with smooth tonal roll-off |
| **D Half** | 4:3 | Captures two sequential frames and stitches them side by side |

</details>

---

## Pipeline & Modules

```text
Camera2 (RAW_SENSOR burst / YUV)
   |
   v  Native C++20 JNI (:core-camera)
HDR+ Align & Merge -> Linear RGBA16F Negative (BLC, LSC, WB, CCM)
   |
   v  Dedicated EGL 3.2 Thread (:core-film-engine)
Pass 0: IDT Ingest, Orientation, Aspect & Rangefinder Crop (+ Double Exposure)
Pass 1: Linear Optics (Fisheye, Pincushion, Prism, Faux-IR, Vignette, Clarity)
Pass 2: Dual Kawase RGBA16F Pyramids (Halation, Pro-Mist / Dream Glow, Star)
Pass 3: Log-Shaper 33x33x33 LUT (.lut5 / .cube), Grain, Dust, Leaks & Date Stamp
   |
   v  (:core-session)
Optional Border -> MediaStore (DCIM/OpenFilm) + Film Roll LruCache
```

```text
bromide/
├── core-capture-contract/   # Capture tiers, lens descriptors, and negative models
├── core-camera/             # Off-main Camera2 engine, multi-cam probe, C++20 HDR+ JNI
├── core-filmpack/           # 30 camera profiles, binary .lut5 & ASCII .cube parser + tests
├── core-film-engine/        # GLES 3.2 RGBA16F shaders, FBO/texture pool, Darkroom worker
├── core-session/            # Serial EGL render queue, two-shot drafts, MediaStore saver
├── app/                     # Jetpack Compose UI, viewfinder, Film Roll, Darkroom editor
├── tools/                   # Python 33x33x33 .lut5 / .cube LUT generator
└── docs/                    # Brand logo and device screenshots
```

---

## Compatibility

| Area | Details |
| :--- | :--- |
| **Android** | Android 11 to 17 (`minSdk = 30`, `compileSdk = 36`) |
| **ABIs** | Universal APK: `arm64-v8a`, `armeabi-v7a`, `x86_64` (`16 KB` page-aligned on 64-bit) |
| **GPU** | OpenGL ES 3.2 (`RGBA16F` float targets when supported, automatic fallback otherwise) |
| **Cameras** | `LEVEL_3`, `FULL`, `LIMITED`, and `LEGACY` devices with 1 to 5+ cameras |
| **Refresh Rate** | `120 Hz` in Film Roll, Lightbox, and Darkroom; adaptive `60 fps` camera preview (some OEMs like Samsung One UI cap the screen to `60 Hz` while any Camera2 stream is open) |

---

## Build from Source

**Requirements:** JDK 21, Android SDK (API 36), Android NDK 27 (`27.2.12479018`), CMake 3.22+, and Python 3.9+ (only needed if regenerating LUTs).

```bash
# Regenerate all 30 binary .lut5 stocks (pass --cube to also write ASCII .cube files)
python tools/generate_filmpacks.py

# Run unit tests and build a debug APK
./gradlew testDebugUnitTest :app:assembleDebug

# Install on a connected phone
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Signed Release Build

Release signing reads keystore values from environment variables:

```bash
export BROMIDE_KEYSTORE_PATH="/path/to/release.keystore"
export BROMIDE_KEY_ALIAS="bromide"
export BROMIDE_KEYSTORE_PASS="your-store-password"
export BROMIDE_KEY_PASS="your-key-password"

./gradlew :app:assembleRelease
```

---

## About the Name

**Silver bromide (`AgBr`)** is the primary light-sensitive compound coated on analog film and darkroom enlarging paper ("bromide paper"). When light hits the emulsion, silver bromide crystals record the latent image before chemical development.

---

## License

All camera profiles, 3D LUTs, shaders, icons, and illustrations in Bromide are original works with no third-party proprietary assets.

Licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE).  
Built by **[@toruu7](https://github.com/toruu7)**.
