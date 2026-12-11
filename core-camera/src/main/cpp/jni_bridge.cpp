#include <jni.h>
#include <android/log.h>
#include <cerrno>
#include <cstdio>
#include <fcntl.h>
#include <unistd.h>
#include <cstring>
#include <string>
#include <vector>

#include "hdrplus_core.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "OpenFilmHdrPlus", __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "OpenFilmHdrPlus", __VA_ARGS__)

namespace {

// Writes rows of the "OF16" negative straight to disk as the core produces them, so the full
// RGBA16F image never has to sit in memory. Header: magic "OF16", width, height, format(1=RGBA16F).
class Of16StreamWriter {
public:
    Of16StreamWriter(const char* path, int width, int height) : width_(width) {
        fd_ = ::open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (fd_ < 0) return;
        const uint32_t header[4] = {0x3631464Fu, static_cast<uint32_t>(width), static_cast<uint32_t>(height), 1u};
        ok_ = writeAll(header, sizeof(header), 0);
    }
    ~Of16StreamWriter() {
        if (fd_ >= 0) ::close(fd_);
    }
    bool ok() const { return fd_ >= 0 && ok_; }
    bool writeRows(int y0, int rows, const uint16_t* rgba) const {
        const size_t rowBytes = static_cast<size_t>(width_) * 4 * sizeof(uint16_t);
        const off_t offset = static_cast<off_t>(kHeaderBytes + static_cast<size_t>(y0) * rowBytes);
        return writeAll(rgba, rowBytes * static_cast<size_t>(rows), offset);
    }
    bool finish() {
        if (fd_ < 0) return false;
        const bool closed = ::close(fd_) == 0;
        fd_ = -1;
        return ok_ && closed;
    }

private:
    static constexpr size_t kHeaderBytes = 16;
    bool writeAll(const void* data, size_t bytes, off_t offset) const {
        const auto* p = static_cast<const uint8_t*>(data);
        while (bytes > 0) {
            const ssize_t n = ::pwrite(fd_, p, bytes, offset);
            if (n < 0) {
                if (errno == EINTR) continue;
                return false;
            }
            p += n;
            bytes -= static_cast<size_t>(n);
            offset += n;
        }
        return true;
    }
    int fd_ = -1;
    int width_ = 0;
    bool ok_ = false;
};

} // namespace

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_toruu7_openfilm_camera_NativeHdrPlusBridge_nativeMergeRawBurstToFile(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray frameBuffers,
    jintArray rowStridesBytes,
    jint width,
    jint height,
    jint cfaPattern,
    jfloat whiteLevel,
    jfloatArray blackLevelArr,
    jfloatArray wbGainsArr,
    jfloatArray ccmArr,
    jfloatArray lscMapArr,
    jint lscWidth,
    jint lscHeight,
    jfloat noiseShotScale,
    jfloat noiseReadVar,
    jfloat exposureScale,
    jfloat shadowBoost,
    jfloat chromaDenoise,
    jfloat targetEvBias,
    jstring outputPathStr
) {
    // Returns float[8]: [ok(1/0), anchorIdx, mergedFrames, rejectionRatio, nanCount, meanLum, peakLum, clippedRatio]
    jfloat stats[8] = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f};
    jfloatArray outArr = env->NewFloatArray(8);
    if (!outArr) return nullptr; // OutOfMemoryError already pending

    const jsize frameCount = env->GetArrayLength(frameBuffers);
    if (frameCount <= 0 || width < 16 || height < 16 ||
        !rowStridesBytes || env->GetArrayLength(rowStridesBytes) < frameCount) {
        env->SetFloatArrayRegion(outArr, 0, 8, stats);
        return outArr;
    }

    jint* strides = env->GetIntArrayElements(rowStridesBytes, nullptr);
    std::vector<openfilm::RawFrameInput> inputs;
    inputs.reserve(frameCount);

    for (jsize i = 0; i < frameCount; ++i) {
        jobject bufObj = env->GetObjectArrayElement(frameBuffers, i);
        if (!bufObj) continue;
        auto* ptr = static_cast<const uint16_t*>(env->GetDirectBufferAddress(bufObj));
        const jlong capacityBytes = env->GetDirectBufferCapacity(bufObj);
        // The merge reads `height` rows of `width` samples at `rowStride` bytes apart; reject buffers
        // that are too small so a stride/size mismatch can't turn into an out-of-bounds native read.
        const int64_t neededBytes = static_cast<int64_t>(strides[i]) * (height - 1) + static_cast<int64_t>(width) * 2;
        if (!ptr || strides[i] < width * 2 || capacityBytes < neededBytes) {
            LOGE("Skipping RAW frame %d: buffer %lld bytes, stride %d, need %lld",
                 static_cast<int>(i), static_cast<long long>(capacityBytes), static_cast<int>(strides[i]),
                 static_cast<long long>(neededBytes));
            env->DeleteLocalRef(bufObj);
            continue;
        }
        openfilm::RawFrameInput inp;
        inp.data = ptr;
        inp.width = width;
        inp.height = height;
        inp.rowStrideSamples = strides[i] / 2;
        inputs.push_back(inp);
        env->DeleteLocalRef(bufObj);
    }
    env->ReleaseIntArrayElements(rowStridesBytes, strides, JNI_ABORT);

    if (inputs.empty()) {
        LOGE("No valid direct RAW buffers passed to JNI");
        env->SetFloatArrayRegion(outArr, 0, 8, stats);
        return outArr;
    }

    openfilm::HdrPlusParams params;
    params.width = width;
    params.height = height;
    params.cfaPattern = cfaPattern;
    params.whiteLevel = whiteLevel;
    params.noiseShotScale = noiseShotScale;
    params.noiseReadVar = noiseReadVar;
    params.exposureScale = exposureScale;
    params.shadowBoost = shadowBoost;
    params.chromaDenoiseStrength = chromaDenoise;
    params.targetEvBias = targetEvBias;

    if (blackLevelArr && env->GetArrayLength(blackLevelArr) >= 4) {
        env->GetFloatArrayRegion(blackLevelArr, 0, 4, params.blackLevel);
    }
    if (wbGainsArr && env->GetArrayLength(wbGainsArr) >= 3) {
        env->GetFloatArrayRegion(wbGainsArr, 0, 3, params.wbGains);
    }
    if (ccmArr && env->GetArrayLength(ccmArr) >= 9) {
        env->GetFloatArrayRegion(ccmArr, 0, 9, params.ccm);
    }

    jfloat* lscPtr = nullptr;
    if (lscMapArr && lscWidth > 0 && lscHeight > 0 &&
        env->GetArrayLength(lscMapArr) >= lscWidth * lscHeight * 4) {
        lscPtr = env->GetFloatArrayElements(lscMapArr, nullptr);
        params.lensShadingMap = lscPtr;
        params.lscWidth = lscWidth;
        params.lscHeight = lscHeight;
    }

    const char* outPath = env->GetStringUTFChars(outputPathStr, nullptr);
    if (!outPath) {
        if (lscPtr) env->ReleaseFloatArrayElements(lscMapArr, lscPtr, JNI_ABORT);
        env->SetFloatArrayRegion(outArr, 0, 8, stats);
        return outArr;
    }
    Of16StreamWriter writer(outPath, width & ~1, height & ~1);
    env->ReleaseStringUTFChars(outputPathStr, outPath);

    openfilm::HdrPlusResult result;
    if (writer.ok()) {
        result = openfilm::processRawBurst(inputs, params, [&writer](int y0, int rows, const uint16_t* rgba) {
            return writer.writeRows(y0, rows, rgba);
        });
    } else {
        result.errorMessage = "Could not open output file";
    }
    const bool written = writer.finish() && result.ok;

    if (lscPtr) {
        env->ReleaseFloatArrayElements(lscMapArr, lscPtr, JNI_ABORT);
    }

    if (written) {
        stats[0] = 1.0f;
        stats[1] = static_cast<float>(result.anchorFrameIndex);
        stats[2] = static_cast<float>(result.mergedFrames);
        stats[3] = result.alignmentRejectionRatio;
        stats[4] = static_cast<float>(result.nanPixelCount);
        stats[5] = result.meanLuminance;
        stats[6] = result.peakLuminance;
        stats[7] = result.clippedWhiteRatio;
        LOGI("HDR+ merged %d frames (%dx%d) anchor=%d reject=%.2f mean=%.3f peak=%.2f",
             result.mergedFrames, result.width, result.height, result.anchorFrameIndex,
             result.alignmentRejectionRatio, result.meanLuminance, result.peakLuminance);
    } else {
        LOGE("HDR+ processing failed: %s", result.errorMessage.empty() ? "write error" : result.errorMessage.c_str());
    }

    env->SetFloatArrayRegion(outArr, 0, 8, stats);
    return outArr;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_toruu7_openfilm_camera_NativeHdrPlusBridge_nativeConvertYuv420ToOf08File(
    JNIEnv* env,
    jobject /* thiz */,
    jobject yBufObj,
    jobject uBufObj,
    jobject vBufObj,
    jint yRowStride,
    jint uvRowStride,
    jint uvPixelStride,
    jint width,
    jint height,
    jstring outputPathStr
) {
    auto* yPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(yBufObj));
    auto* uPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(uBufObj));
    auto* vPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(vBufObj));
    if (!yPtr || !uPtr || !vPtr || width <= 0 || height <= 0) return -1.0f;
    {
        // Bounds-check every plane against the strides we are about to walk
        const int64_t chromaRows = (height + 1) / 2;
        const int64_t chromaLast = static_cast<int64_t>((width - 1) >> 1) * uvPixelStride + 1;
        const int64_t needY = static_cast<int64_t>(yRowStride) * (height - 1) + width;
        const int64_t needUv = static_cast<int64_t>(uvRowStride) * (chromaRows - 1) + chromaLast;
        if (yRowStride < width || uvPixelStride < 1 ||
            env->GetDirectBufferCapacity(yBufObj) < needY ||
            env->GetDirectBufferCapacity(uBufObj) < needUv ||
            env->GetDirectBufferCapacity(vBufObj) < needUv) {
            LOGE("YUV plane buffers smaller than strides imply; refusing conversion");
            return -1.0f;
        }
    }

    const size_t totalPixels = static_cast<size_t>(width) * static_cast<size_t>(height);
    std::vector<uint8_t> rgba(totalPixels * 4);
    double lumSum = 0.0;

    for (int y = 0; y < height; ++y) {
        const uint8_t* yRow = yPtr + static_cast<size_t>(y) * yRowStride;
        const uint8_t* uRow = uPtr + static_cast<size_t>(y >> 1) * uvRowStride;
        const uint8_t* vRow = vPtr + static_cast<size_t>(y >> 1) * uvRowStride;
        uint8_t* dst = rgba.data() + static_cast<size_t>(y) * width * 4;

        for (int x = 0; x < width; ++x) {
            const int yVal = yRow[x];
            const int uvOff = (x >> 1) * uvPixelStride;
            const int uVal = static_cast<int>(uRow[uvOff]) - 128;
            const int vVal = static_cast<int>(vRow[uvOff]) - 128;

            // Integer fixed-point BT.601/709 fast conversion (~15ms for 12MP on ARM64)
            const int r = (yVal * 256 + 359 * vVal) >> 8;
            const int g = (yVal * 256 - 88 * uVal - 183 * vVal) >> 8;
            const int b = (yVal * 256 + 454 * uVal) >> 8;

            dst[0] = static_cast<uint8_t>(r < 0 ? 0 : (r > 255 ? 255 : r));
            dst[1] = static_cast<uint8_t>(g < 0 ? 0 : (g > 255 ? 255 : g));
            dst[2] = static_cast<uint8_t>(b < 0 ? 0 : (b > 255 ? 255 : b));
            dst[3] = 255;
            dst += 4;
            lumSum += yVal;
        }
    }

    const char* outPath = env->GetStringUTFChars(outputPathStr, nullptr);
    FILE* f = std::fopen(outPath, "wb");
    env->ReleaseStringUTFChars(outputPathStr, outPath);
    if (!f) return -1.0f;

    // Header: magic "OF08", width, height, format(2=RGBA8)
    const uint32_t header[4] = {0x3830464Fu, static_cast<uint32_t>(width), static_cast<uint32_t>(height), 2u};
    bool ok = (std::fwrite(header, sizeof(uint32_t), 4, f) == 4) &&
              (std::fwrite(rgba.data(), 1, rgba.size(), f) == rgba.size());
    std::fclose(f);
    if (!ok) return -1.0f;
    return static_cast<float>(lumSum / (255.0 * static_cast<double>(totalPixels)));
}
