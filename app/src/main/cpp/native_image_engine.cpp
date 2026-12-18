#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <new>
#include <thread>
#include <vector>

#define LOG_TAG "LuminaNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

inline float clampf(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}

inline uint8_t toByte(float v) {
    int iv = static_cast<int>(std::lround(clampf(v, 0.0f, 255.0f)));
    return static_cast<uint8_t>(iv);
}

inline float lumaFromRgba(uint32_t px) {
    float r = static_cast<float>(px & 0xFF);
    float g = static_cast<float>((px >> 8) & 0xFF);
    float b = static_cast<float>((px >> 16) & 0xFF);
    return 0.299f * r + 0.587f * g + 0.114f * b;
}

template <typename Func>
void parallelForRows(int height, Func fn) {
    unsigned int numThreads = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
    if (height < 64 || numThreads == 1) {
        fn(0, height);
        return;
    }
    std::vector<std::thread> workers;
    workers.reserve(numThreads);
    int chunk = (height + static_cast<int>(numThreads) - 1) / static_cast<int>(numThreads);
    for (unsigned int t = 0; t < numThreads; ++t) {
        int yStart = static_cast<int>(t) * chunk;
        int yEnd = std::min(height, yStart + chunk);
        if (yStart >= yEnd) break;
        workers.emplace_back(fn, yStart, yEnd);
    }
    for (auto& th : workers) th.join();
}

// Lookup tables for ultra-fast sRGB <-> Linear gamma 2.2 conversion in exposure-normalized anti-ghosting
struct GammaLuts {
    float srgbToLin[256];
    GammaLuts() {
        for (int i = 0; i < 256; ++i) {
            srgbToLin[i] = std::pow(static_cast<float>(i) / 255.0f, 2.2f);
        }
    }
};
const GammaLuts& getGammaLuts() {
    static const GammaLuts luts;
    return luts;
}

inline float linToSrgb255(float lin) {
    if (lin <= 0.0f) return 0.0f;
    if (lin >= 1.0f) return 255.0f;
    return std::pow(lin, 1.0f / 2.2f) * 255.0f;
}

double computeSharpnessScore(const uint32_t* pixels, int w, int h) {
    int x0 = w / 5, x1 = (4 * w) / 5;
    int y0 = h / 5, y1 = (4 * h) / 5;
    double sum = 0.0;
    double sumSq = 0.0;
    int count = 0;

    for (int y = y0 + 1; y < y1 - 1; y += 2) {
        for (int x = x0 + 1; x < x1 - 1; x += 2) {
            float c = lumaFromRgba(pixels[y * w + x]);
            float lap = -4.0f * c
                        + lumaFromRgba(pixels[y * w + (x - 1)])
                        + lumaFromRgba(pixels[y * w + (x + 1)])
                        + lumaFromRgba(pixels[(y - 1) * w + x])
                        + lumaFromRgba(pixels[(y + 1) * w + x]);
            sum += lap;
            sumSq += static_cast<double>(lap) * lap;
            count++;
        }
    }
    if (count == 0) return 0.0;
    double mean = sum / count;
    return (sumSq / count) - (mean * mean);
}

// Compute normalized Sobel gradient magnitude map (exposure-invariant structural edges!)
void computeNormalizedGradient(const uint32_t* pixels, int w, int h, std::vector<float>& outGrad) {
    outGrad.assign(w * h, 0.0f);
    std::vector<float> luma(w * h);
    for (int i = 0; i < w * h; ++i) {
        luma[i] = lumaFromRgba(pixels[i]);
    }

    double sumGrad = 0.0;
    int count = 0;
    for (int y = 1; y < h - 1; ++y) {
        const float* rPrev = &luma[(y - 1) * w];
        const float* rCurr = &luma[y * w];
        const float* rNext = &luma[(y + 1) * w];
        float* dst = &outGrad[y * w];
        for (int x = 1; x < w - 1; ++x) {
            float gx = -rPrev[x - 1] + rPrev[x + 1]
                       - 2.0f * rCurr[x - 1] + 2.0f * rCurr[x + 1]
                       - rNext[x - 1] + rNext[x + 1];
            float gy = -rPrev[x - 1] - 2.0f * rPrev[x] - rPrev[x + 1]
                       + rNext[x - 1] + 2.0f * rNext[x] + rNext[x + 1];
            float mag = std::sqrt(gx * gx + gy * gy);
            dst[x] = mag;
            sumGrad += mag;
            count++;
        }
    }

    // Normalize by mean gradient so -2EV dark frames and +2EV bright frames have matching edge strength!
    float mean = (count > 0) ? static_cast<float>(sumGrad / count) : 1.0f;
    float invMean = 1.0f / std::max(1.0f, mean);
    for (int i = 0; i < w * h; ++i) {
        outGrad[i] = clampf(outGrad[i] * invMean, 0.0f, 6.0f);
    }
}

void estimateSubpixelShift(
        const std::vector<float>& refMap,
        const std::vector<float>& curMap,
        int w, int h,
        int maxShift,
        float& outDx, float& outDy,
        float& outConfidence) {

    int startX = w / 6;
    int startY = h / 6;
    int endX = (5 * w) / 6;
    int endY = (5 * h) / 6;
    int step = std::max(2, w / 220);

    int bestDx = 0, bestDy = 0;
    double bestSad = 1e30;
    double zeroSad = 1e30;

    // Coarse search (step 2)
    for (int dy = -maxShift; dy <= maxShift; dy += 2) {
        for (int dx = -maxShift; dx <= maxShift; dx += 2) {
            double sad = 0.0;
            int samples = 0;
            for (int y = startY; y < endY; y += step * 2) {
                int ry = y + dy;
                if (ry < 1 || ry >= h - 1) continue;
                for (int x = startX; x < endX; x += step * 2) {
                    int rx = x + dx;
                    if (rx < 1 || rx >= w - 1) continue;
                    sad += std::fabs(refMap[y * w + x] - curMap[ry * w + rx]);
                    samples++;
                }
            }
            if (samples > 0) {
                double normSad = sad / samples;
                if (dx == 0 && dy == 0) zeroSad = normSad;
                if (normSad < bestSad) {
                    bestSad = normSad;
                    bestDx = dx;
                    bestDy = dy;
                }
            }
        }
    }

    // Fine 1-pixel refinement around coarse minimum
    double sadGrid[3][3] = {};
    int centerDx = bestDx;
    int centerDy = bestDy;
    bestSad = 1e30;

    for (int oy = -1; oy <= 1; ++oy) {
        for (int ox = -1; ox <= 1; ++ox) {
            int dx = centerDx + ox;
            int dy = centerDy + oy;
            double sad = 0.0;
            int samples = 0;
            for (int y = startY; y < endY; y += step) {
                int ry = y + dy;
                if (ry < 1 || ry >= h - 1) continue;
                for (int x = startX; x < endX; x += step) {
                    int rx = x + dx;
                    if (rx < 1 || rx >= w - 1) continue;
                    sad += std::fabs(refMap[y * w + x] - curMap[ry * w + rx]);
                    samples++;
                }
            }
            double normSad = (samples > 0) ? (sad / samples) : 1e6;
            sadGrid[oy + 1][ox + 1] = normSad;
            if (normSad < bestSad) {
                bestSad = normSad;
                bestDx = dx;
                bestDy = dy;
            }
        }
    }

    // Parabolic sub-pixel interpolation
    float subX = 0.0f;
    float subY = 0.0f;
    if (bestDx == centerDx && bestDy == centerDy) {
        double denomX = (sadGrid[1][0] - 2.0 * sadGrid[1][1] + sadGrid[1][2]);
        if (std::fabs(denomX) > 1e-4) {
            subX = clampf(static_cast<float>(0.5 * (sadGrid[1][0] - sadGrid[1][2]) / denomX), -0.5f, 0.5f);
        }
        double denomY = (sadGrid[0][1] - 2.0 * sadGrid[1][1] + sadGrid[2][1]);
        if (std::fabs(denomY) > 1e-4) {
            subY = clampf(static_cast<float>(0.5 * (sadGrid[0][1] - sadGrid[2][1]) / denomY), -0.5f, 0.5f);
        }
    }

    outDx = static_cast<float>(bestDx) + subX;
    outDy = static_cast<float>(bestDy) + subY;
    outConfidence = clampf(static_cast<float>(1.0 - (bestSad / std::max(0.5, zeroSad * 1.4))), 0.1f, 1.0f);
}

inline void sampleBilinearRgba(
        const uint32_t* pixels, int w, int h,
        float fx, float fy,
        float& r, float& g, float& b) {
    fx = clampf(fx, 0.0f, static_cast<float>(w - 1));
    fy = clampf(fy, 0.0f, static_cast<float>(h - 1));
    int x0 = static_cast<int>(fx);
    int y0 = static_cast<int>(fy);
    int x1 = std::min(x0 + 1, w - 1);
    int y1 = std::min(y0 + 1, h - 1);
    float wx = fx - x0;
    float wy = fy - y0;

    uint32_t p00 = pixels[y0 * w + x0];
    uint32_t p10 = pixels[y0 * w + x1];
    uint32_t p01 = pixels[y1 * w + x0];
    uint32_t p11 = pixels[y1 * w + x1];

    float w00 = (1.0f - wx) * (1.0f - wy);
    float w10 = wx * (1.0f - wy);
    float w01 = (1.0f - wx) * wy;
    float w11 = wx * wy;

    r = (p00 & 0xFF) * w00 + (p10 & 0xFF) * w10 + (p01 & 0xFF) * w01 + (p11 & 0xFF) * w11;
    g = ((p00 >> 8) & 0xFF) * w00 + ((p10 >> 8) & 0xFF) * w10 + ((p01 >> 8) & 0xFF) * w01 + ((p11 >> 8) & 0xFF) * w11;
    b = ((p00 >> 16) & 0xFF) * w00 + ((p10 >> 16) & 0xFF) * w10 + ((p01 >> 16) & 0xFF) * w01 + ((p11 >> 16) & 0xFF) * w11;
}

inline float catmullRomWeight(float t) {
    float a = std::fabs(t);
    if (a < 1.0f) return (1.5f * a - 2.5f) * a * a + 1.0f;
    if (a < 2.0f) return ((-0.5f * a + 2.5f) * a - 4.0f) * a + 2.0f;
    return 0.0f;
}

// Crisp 4x4 Catmull-Rom Bicubic sampler for genuine sub-pixel Super-Resolution upscaling
inline void sampleBicubicRgba(
        const uint32_t* pixels, int w, int h,
        float fx, float fy,
        float& outR, float& outG, float& outB) {
    int ix = static_cast<int>(std::floor(fx));
    int iy = static_cast<int>(std::floor(fy));
    if (ix < 1 || iy < 1 || ix >= w - 2 || iy >= h - 2) {
        sampleBilinearRgba(pixels, w, h, fx, fy, outR, outG, outB);
        return;
    }

    float dx = fx - ix;
    float dy = fy - iy;
    float wx[4] = {
        catmullRomWeight(dx + 1.0f),
        catmullRomWeight(dx),
        catmullRomWeight(1.0f - dx),
        catmullRomWeight(2.0f - dx)
    };
    float wy[4] = {
        catmullRomWeight(dy + 1.0f),
        catmullRomWeight(dy),
        catmullRomWeight(1.0f - dy),
        catmullRomWeight(2.0f - dy)
    };

    float r = 0.0f, g = 0.0f, b = 0.0f;
    for (int j = -1; j <= 2; ++j) {
        const uint32_t* row = &pixels[(iy + j) * w];
        float rowR = 0.0f, rowG = 0.0f, rowB = 0.0f;
        for (int i = -1; i <= 2; ++i) {
            uint32_t p = row[ix + i];
            float wi = wx[i + 1];
            rowR += static_cast<float>(p & 0xFF) * wi;
            rowG += static_cast<float>((p >> 8) & 0xFF) * wi;
            rowB += static_cast<float>((p >> 16) & 0xFF) * wi;
        }
        float wj = wy[j + 1];
        r += rowR * wj;
        g += rowG * wj;
        b += rowB * wj;
    }
    outR = clampf(r, 0.0f, 255.0f);
    outG = clampf(g, 0.0f, 255.0f);
    outB = clampf(b, 0.0f, 255.0f);
}

// =============================================================================
// STREAMING FULL-SENSOR HDR + SUPER-RESOLUTION ACCUMULATOR (COMPACT 8.75 B/PX!)
// Handles 50MP / 64MP / 108MP safely on Android native heap without OOM!
// =============================================================================
struct HdrMfsrSession {
    int outW = 0;
    int outH = 0;
    int refHalfW = 0;
    int refHalfH = 0;
    bool hasReference = false;
    int accumulatedFrames = 0;

    // Q8 fixed-point running weighted average (0..65280 represents 0.0..255.0)
    std::vector<uint16_t> curR;
    std::vector<uint16_t> curG;
    std::vector<uint16_t> curB;
    std::vector<uint16_t> sumW;

    // 1/2-resolution anchor reference for exposure-normalized anti-ghosting
    std::vector<uint8_t> refR;
    std::vector<uint8_t> refG;
    std::vector<uint8_t> refB;

    bool init(int w, int h) {
        outW = w;
        outH = h;
        refHalfW = std::max(1, (w + 1) / 2);
        refHalfH = std::max(1, (h + 1) / 2);
        const size_t totalPx = static_cast<size_t>(w) * static_cast<size_t>(h);
        const size_t refPx = static_cast<size_t>(refHalfW) * static_cast<size_t>(refHalfH);
        try {
            curR.assign(totalPx, 0);
            curG.assign(totalPx, 0);
            curB.assign(totalPx, 0);
            sumW.assign(totalPx, 0);
            refR.assign(refPx, 0);
            refG.assign(refPx, 0);
            refB.assign(refPx, 0);
            return true;
        } catch (const std::bad_alloc&) {
            LOGE("HdrMfsrSession allocation failed for %dx%d", w, h);
            return false;
        }
    }
};

void boxBlurFloat(const std::vector<float>& src, std::vector<float>& dst, int w, int h, int radius) {
    if (radius <= 0) {
        dst = src;
        return;
    }
    std::vector<float> temp(w * h, 0.0f);
    dst.assign(w * h, 0.0f);
    float inv = 1.0f / static_cast<float>(2 * radius + 1);

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            const float* row = &src[y * w];
            float* out = &temp[y * w];
            float acc = 0.0f;
            for (int k = -radius; k <= radius; ++k) {
                acc += row[std::max(0, std::min(w - 1, k))];
            }
            for (int x = 0; x < w; ++x) {
                out[x] = acc * inv;
                int addIdx = std::min(w - 1, x + radius + 1);
                int subIdx = std::max(0, x - radius);
                acc += row[addIdx] - row[subIdx];
            }
        }
    });

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            for (int x = 0; x < w; ++x) {
                float acc = 0.0f;
                for (int k = -radius; k <= radius; ++k) {
                    int ry = std::max(0, std::min(h - 1, y + k));
                    acc += temp[ry * w + x];
                }
                dst[y * w + x] = acc * inv;
            }
        }
    });
}

void guidedFilterAlpha(
        const std::vector<float>& guideLuma,
        const std::vector<float>& coarseMask,
        std::vector<float>& refinedAlpha,
        int w, int h,
        int radius,
        float eps) {

    const int n = w * h;
    std::vector<float> meanI, meanP, corrI(n), corrIP(n), meanII, meanIP;
    for (int i = 0; i < n; ++i) {
        corrI[i] = guideLuma[i] * guideLuma[i];
        corrIP[i] = guideLuma[i] * coarseMask[i];
    }

    boxBlurFloat(guideLuma, meanI, w, h, radius);
    boxBlurFloat(coarseMask, meanP, w, h, radius);
    boxBlurFloat(corrI, meanII, w, h, radius);
    boxBlurFloat(corrIP, meanIP, w, h, radius);

    std::vector<float> a(n), b(n), meanA, meanB;
    for (int i = 0; i < n; ++i) {
        float varI = std::max(0.0f, meanII[i] - meanI[i] * meanI[i]);
        float covIP = meanIP[i] - meanI[i] * meanP[i];
        a[i] = covIP / (varI + eps);
        b[i] = meanP[i] - a[i] * meanI[i];
    }

    boxBlurFloat(a, meanA, w, h, radius);
    boxBlurFloat(b, meanB, w, h, radius);

    refinedAlpha.resize(n);
    for (int i = 0; i < n; ++i) {
        float q = meanA[i] * guideLuma[i] + meanB[i];
        q = clampf((q - 0.04f) / 0.92f, 0.0f, 1.0f);
        refinedAlpha[i] = q;
    }
}

} // namespace

extern "C" {

// =============================================================================
// PART 2: STREAMING FULL-SENSOR HDR + SUPER-RESOLUTION ENGINE
// =============================================================================

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeComputeSharpnessAndExposure(
        JNIEnv* env,
        jobject /* thiz */,
        jobject proxyBitmap,
        jfloatArray outMetrics) {

    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, proxyBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    void* raw = nullptr;
    if (AndroidBitmap_lockPixels(env, proxyBitmap, &raw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    auto* px = static_cast<uint32_t*>(raw);
    const int w = static_cast<int>(info.width);
    const int h = static_cast<int>(info.height);

    double sharpness = computeSharpnessScore(px, w, h);
    double sumLuma = 0.0;
    int clippedHigh = 0;
    int crushedLow = 0;
    int total = 0;

    for (int y = 0; y < h; y += 2) {
        for (int x = 0; x < w; x += 2) {
            uint32_t p = px[y * w + x];
            float r = static_cast<float>(p & 0xFF);
            float g = static_cast<float>((p >> 8) & 0xFF);
            float b = static_cast<float>((p >> 16) & 0xFF);
            float l = (0.299f * r + 0.587f * g + 0.114f * b) / 255.0f;
            float maxC = std::max(r, std::max(g, b)) / 255.0f;
            sumLuma += l;
            if (maxC > 0.96f) clippedHigh++;
            if (l < 0.05f) crushedLow++;
            total++;
        }
    }
    AndroidBitmap_unlockPixels(env, proxyBitmap);

    float metrics[4] = {
        static_cast<float>(sharpness),
        (total > 0) ? static_cast<float>(sumLuma / total) : 0.5f,
        (total > 0) ? static_cast<float>(clippedHigh) / total : 0.0f,
        (total > 0) ? static_cast<float>(crushedLow) / total : 0.0f
    };
    env->SetFloatArrayRegion(outMetrics, 0, 4, metrics);
    return JNI_TRUE;
}

JNIEXPORT jfloat JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeEstimateGradientShift(
        JNIEnv* env,
        jobject /* thiz */,
        jobject refProxy,
        jobject curProxy,
        jfloatArray outShiftXY) {

    AndroidBitmapInfo refInfo{}, curInfo{};
    if (AndroidBitmap_getInfo(env, refProxy, &refInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, curProxy, &curInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return 0.0f;
    }
    if (refInfo.width != curInfo.width || refInfo.height != curInfo.height) return 0.0f;

    void* refRaw = nullptr;
    void* curRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, refProxy, &refRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return 0.0f;
    if (AndroidBitmap_lockPixels(env, curProxy, &curRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, refProxy);
        return 0.0f;
    }

    const int w = static_cast<int>(refInfo.width);
    const int h = static_cast<int>(refInfo.height);
    std::vector<float> refGrad, curGrad;
    computeNormalizedGradient(static_cast<const uint32_t*>(refRaw), w, h, refGrad);
    computeNormalizedGradient(static_cast<const uint32_t*>(curRaw), w, h, curGrad);

    AndroidBitmap_unlockPixels(env, refProxy);
    AndroidBitmap_unlockPixels(env, curProxy);

    float dx = 0.0f, dy = 0.0f, conf = 0.0f;
    int maxShift = std::max(8, std::min(20, w / 48));
    estimateSubpixelShift(refGrad, curGrad, w, h, maxShift, dx, dy, conf);

    float outArr[2] = { dx, dy };
    env->SetFloatArrayRegion(outShiftXY, 0, 2, outArr);
    LOGI("GradientAlign: shift=(%.2f, %.2f) conf=%.2f", dx, dy, conf);
    return conf;
}

JNIEXPORT jlong JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeCreateHdrMfsrSession(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jint outWidth,
        jint outHeight) {
    if (outWidth <= 0 || outHeight <= 0) return 0L;
    auto* session = new (std::nothrow) HdrMfsrSession();
    if (!session) return 0L;
    if (!session->init(outWidth, outHeight)) {
        delete session;
        return 0L;
    }
    LOGI("Created HdrMfsrSession: %dx%d (%.1f MP)", outWidth, outHeight, (outWidth * (double)outHeight) / 1e6);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeAccumulateHdrFrame(
        JNIEnv* env,
        jobject /* thiz */,
        jlong sessionHandle,
        jobject frameBitmap,
        jfloat shiftX,
        jfloat shiftY,
        jfloat exposureRatio,
        jboolean isReference) {

    auto* s = reinterpret_cast<HdrMfsrSession*>(sessionHandle);
    if (!s) return JNI_FALSE;

    AndroidBitmapInfo srcInfo{};
    if (AndroidBitmap_getInfo(env, frameBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    void* srcRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, frameBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;

    const auto* srcPixels = static_cast<const uint32_t*>(srcRaw);
    const int srcW = static_cast<int>(srcInfo.width);
    const int srcH = static_cast<int>(srcInfo.height);
    const int outW = s->outW;
    const int outH = s->outH;
    const float scaleX = static_cast<float>(srcW) / static_cast<float>(outW);
    const float scaleY = static_cast<float>(srcH) / static_cast<float>(outH);
    const bool useBicubic = (outW > srcW + 64 || outH > srcH + 64);
    const bool isRef = (isReference == JNI_TRUE);
    const float safeExpRatio = clampf(exposureRatio, 0.12f, 8.0f);
    const GammaLuts& gammaLuts = getGammaLuts();

    // If this is the sharp 0-EV reference anchor frame, store compact 1/2-res reference first
    if (isRef) {
        const int rw = s->refHalfW;
        const int rh = s->refHalfH;
        parallelForRows(rh, [&](int yStart, int yEnd) {
            for (int ry = yStart; ry < yEnd; ++ry) {
                float sy = clampf((static_cast<float>(ry * 2) + 0.5f) * scaleY - 0.5f, 0.0f, static_cast<float>(srcH - 1));
                for (int rx = 0; rx < rw; ++rx) {
                    float sx = clampf((static_cast<float>(rx * 2) + 0.5f) * scaleX - 0.5f, 0.0f, static_cast<float>(srcW - 1));
                    float rr, rg, rb;
                    sampleBilinearRgba(srcPixels, srcW, srcH, sx, sy, rr, rg, rb);
                    size_t rIdx = static_cast<size_t>(ry) * rw + rx;
                    s->refR[rIdx] = toByte(rr);
                    s->refG[rIdx] = toByte(rg);
                    s->refB[rIdx] = toByte(rb);
                }
            }
        });
        s->hasReference = true;
    }

    // Stream-fuse every pixel using Mertens Exposure Quality (Well-Exposedness * Contrast * Saturation)
    // combined with Exposure-Normalized Anti-Ghosting that NEVER blocks highlight/shadow rescue!
    const float invTwoSigmaSq = 1.0f / (2.0f * 0.22f * 0.22f);

    parallelForRows(outH, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float sy = (static_cast<float>(y) + 0.5f) * scaleY - 0.5f + shiftY;
            int iy = std::max(1, std::min(srcH - 2, static_cast<int>(std::lround(sy))));
            int refY = std::min(s->refHalfH - 1, y >> 1);
            size_t outRow = static_cast<size_t>(y) * outW;
            size_t refRow = static_cast<size_t>(refY) * s->refHalfW;

            for (int x = 0; x < outW; ++x) {
                float sx = (static_cast<float>(x) + 0.5f) * scaleX - 0.5f + shiftX;
                float r, g, b;
                if (useBicubic) {
                    sampleBicubicRgba(srcPixels, srcW, srcH, sx, sy, r, g, b);
                } else {
                    sampleBilinearRgba(srcPixels, srcW, srcH, sx, sy, r, g, b);
                }

                float rn = r * (1.0f / 255.0f);
                float gn = g * (1.0f / 255.0f);
                float bn = b * (1.0f / 255.0f);

                // 1. Mertens Well-Exposedness Weight (Gaussian centered at 0.5 mid-gray)
                float dr = rn - 0.5f;
                float dg = gn - 0.5f;
                float db = bn - 0.5f;
                float wExp = std::exp(-(dr * dr + dg * dg + db * db) * invTwoSigmaSq);

                // 2. Local Micro-Contrast / Detail Weight (Laplacian energy around sample point)
                int ix = std::max(1, std::min(srcW - 2, static_cast<int>(std::lround(sx))));
                float lCenter = 0.299f * r + 0.587f * g + 0.114f * b;
                float lNeighbors = 0.25f * (
                    lumaFromRgba(srcPixels[(iy - 1) * srcW + ix]) +
                    lumaFromRgba(srcPixels[(iy + 1) * srcW + ix]) +
                    lumaFromRgba(srcPixels[iy * srcW + (ix - 1)]) +
                    lumaFromRgba(srcPixels[iy * srcW + (ix + 1)])
                );
                float wContrast = clampf(std::fabs(lCenter - lNeighbors) * (1.0f / 32.0f), 0.0f, 1.5f);

                // 3. Color Saturation Weight (rich unclipped colors outweigh washed-out channels)
                float meanC = (rn + gn + bn) * 0.333333f;
                float sat = std::sqrt(
                    ((rn - meanC) * (rn - meanC) +
                     (gn - meanC) * (gn - meanC) +
                     (bn - meanC) * (bn - meanC)) * 0.333333f
                );
                float wSat = clampf(sat * 2.2f, 0.0f, 1.0f);

                // Base Mertens quality weight
                float qualityW = wExp * (0.45f + 0.55f * wContrast) * (0.55f + 0.45f * wSat);

                // 4. Exposure-Aware Highlight Rescue, Shadow Rescue & Anti-Ghosting
                float wGhost = 1.0f;
                float rescueBoost = 1.0f;

                if (s->hasReference && !isRef) {
                    size_t refIdx = refRow + std::min(s->refHalfW - 1, x >> 1);
                    uint8_t rr = s->refR[refIdx];
                    uint8_t rg = s->refG[refIdx];
                    uint8_t rb = s->refB[refIdx];
                    float refMax = static_cast<float>(std::max(rr, std::max(rg, rb)));
                    float refLuma = 0.299f * rr + 0.587f * rg + 0.114f * rb;
                    float curMax = std::max(r, std::max(g, b));

                    bool refHighlightClipped = (refMax > 236.0f);
                    bool refShadowCrushed = (refLuma < 42.0f);

                    if (refHighlightClipped && safeExpRatio < 0.85f && curMax < 238.0f) {
                        // Frame 2 (-EV) FIXES blown-out highlights in Frame 1!
                        rescueBoost = 3.4f;
                        wGhost = 1.0f;
                    } else if (refShadowCrushed && safeExpRatio > 1.18f && lCenter > 24.0f && curMax < 242.0f) {
                        // Frame 3 (+EV) FIXES dark crushed shadows in Frame 1 & 2!
                        rescueBoost = 3.0f;
                        wGhost = 1.0f;
                    } else if (!refHighlightClipped && !refShadowCrushed && curMax < 244.0f && lCenter > 14.0f) {
                        // Exposure-normalized predicted RGB check (prevents ghosting of moving subjects!)
                        float predR = linToSrgb255(gammaLuts.srgbToLin[rr] * safeExpRatio);
                        float predG = linToSrgb255(gammaLuts.srgbToLin[rg] * safeExpRatio);
                        float predB = linToSrgb255(gammaLuts.srgbToLin[rb] * safeExpRatio);
                        float diff = (std::fabs(r - predR) + std::fabs(g - predG) + std::fabs(b - predB)) * 0.333333f;
                        wGhost = 1.0f / (1.0f + (diff * diff) / 520.0f);
                    }
                } else if (isRef) {
                    // Anchor frame gets balanced stability weight (still yielding clipped areas to -EV/+EV frames!)
                    float curMax = std::max(r, std::max(g, b));
                    if (curMax < 236.0f && lCenter > 36.0f) {
                        rescueBoost = 1.35f;
                    }
                }

                float totalW = qualityW * rescueBoost * wGhost + 0.002f;
                uint32_t addW = static_cast<uint32_t>(clampf(totalW * 1600.0f, 1.0f, 3600.0f));
                uint32_t rQ8 = static_cast<uint32_t>(clampf(r * 256.0f, 0.0f, 65280.0f));
                uint32_t gQ8 = static_cast<uint32_t>(clampf(g * 256.0f, 0.0f, 65280.0f));
                uint32_t bQ8 = static_cast<uint32_t>(clampf(b * 256.0f, 0.0f, 65280.0f));

                size_t idx = outRow + x;
                uint32_t oldW = s->sumW[idx];
                if (oldW == 0) {
                    s->curR[idx] = static_cast<uint16_t>(rQ8);
                    s->curG[idx] = static_cast<uint16_t>(gQ8);
                    s->curB[idx] = static_cast<uint16_t>(bQ8);
                    s->sumW[idx] = static_cast<uint16_t>(addW);
                } else {
                    uint32_t newW = oldW + addW;
                    if (newW > 65000u) {
                        oldW >>= 1;
                        addW = std::max(1u, addW >> 1);
                        newW = oldW + addW;
                    }
                    uint32_t half = newW >> 1;
                    s->curR[idx] = static_cast<uint16_t>((static_cast<uint32_t>(s->curR[idx]) * oldW + rQ8 * addW + half) / newW);
                    s->curG[idx] = static_cast<uint16_t>((static_cast<uint32_t>(s->curG[idx]) * oldW + gQ8 * addW + half) / newW);
                    s->curB[idx] = static_cast<uint16_t>((static_cast<uint32_t>(s->curB[idx]) * oldW + bQ8 * addW + half) / newW);
                    s->sumW[idx] = static_cast<uint16_t>(newW);
                }
            }
        }
    });

    s->accumulatedFrames++;
    AndroidBitmap_unlockPixels(env, frameBitmap);
    LOGI("Accumulated HDR frame #%d (src=%dx%d, shift=(%.2f,%.2f), expRatio=%.2f, ref=%d)",
         s->accumulatedFrames, srcW, srcH, shiftX, shiftY, safeExpRatio, isRef ? 1 : 0);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeFinalizeHdrMfsrSession(
        JNIEnv* env,
        jobject /* thiz */,
        jlong sessionHandle,
        jobject outputBitmap,
        jfloat detailStrength,
        jfloat localToneBoost) {

    auto* s = reinterpret_cast<HdrMfsrSession*>(sessionHandle);
    if (!s || s->accumulatedFrames <= 0) return JNI_FALSE;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (static_cast<int>(outInfo.width) != s->outW || static_cast<int>(outInfo.height) != s->outH) return JNI_FALSE;

    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, outputBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    auto* outPixels = static_cast<uint32_t*>(outRaw);

    const int w = s->outW;
    const int h = s->outH;
    const float amt = clampf(detailStrength, 0.2f, 2.0f);
    const float toneBoost = clampf(localToneBoost, 0.0f, 0.6f);
    const float inv256 = 1.0f / 256.0f;

    // Multi-threaded Finalization: Noise-Gated Deconvolution + Filmic Highlight/Shadow Polish
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int ym = std::max(0, y - 1);
            int yp = std::min(h - 1, y + 1);
            size_t rowM = static_cast<size_t>(ym) * w;
            size_t rowC = static_cast<size_t>(y) * w;
            size_t rowP = static_cast<size_t>(yp) * w;

            for (int x = 0; x < w; ++x) {
                int xm = std::max(0, x - 1);
                int xp = std::min(w - 1, x + 1);
                size_t idx = rowC + x;

                auto deconvolve = [&](const std::vector<uint16_t>& ch) -> float {
                    float c = static_cast<float>(ch[idx]) * inv256;
                    float blur = (
                        static_cast<float>(ch[rowM + xm]) + 2.0f * static_cast<float>(ch[rowM + x]) + static_cast<float>(ch[rowM + xp]) +
                        2.0f * static_cast<float>(ch[rowC + xm]) + 4.0f * static_cast<float>(ch[idx]) + 2.0f * static_cast<float>(ch[rowC + xp]) +
                        static_cast<float>(ch[rowP + xm]) + 2.0f * static_cast<float>(ch[rowP + x]) + static_cast<float>(ch[rowP + xp])
                    ) * (inv256 * (1.0f / 16.0f));
                    float detail = c - blur;
                    // Noise-gated deconvolution: keeps skies & skin silky smooth, sharpens genuine edges
                    if (std::fabs(detail) < 1.1f) detail *= 0.3f;
                    return c + detail * amt;
                };

                float r = deconvolve(s->curR);
                float g = deconvolve(s->curG);
                float b = deconvolve(s->curB);

                // Subtle Apple/Leica filmic micro-contrast S-curve so HDR fusion never looks flat or washed out!
                if (toneBoost > 0.01f) {
                    float rn = clampf(r / 255.0f, 0.0f, 1.0f);
                    float gn = clampf(g / 255.0f, 0.0f, 1.0f);
                    float bn = clampf(b / 255.0f, 0.0f, 1.0f);
                    float luma = 0.299f * rn + 0.587f * gn + 0.114f * bn;
                    // Smooth S-curve around 0.5 while protecting deep shadows and highlight roll-off
                    float sCurve = luma * luma * (3.0f - 2.0f * luma);
                    float targetLuma = luma + (sCurve - luma) * toneBoost;
                    float ratio = targetLuma / std::max(0.002f, luma);
                    // Gentle saturation preservation
                    r = clampf(rn * ratio, 0.0f, 1.0f) * 255.0f;
                    g = clampf(gn * ratio, 0.0f, 1.0f) * 255.0f;
                    b = clampf(bn * ratio, 0.0f, 1.0f) * 255.0f;
                }

                outPixels[idx] = (0xFFu << 24) |
                                 (static_cast<uint32_t>(toByte(b)) << 16) |
                                 (static_cast<uint32_t>(toByte(g)) << 8) |
                                 static_cast<uint32_t>(toByte(r));
            }
        }
    });

    AndroidBitmap_unlockPixels(env, outputBitmap);
    LOGI("Finalized HdrMfsrSession: %dx%d from %d merged frames", w, h, s->accumulatedFrames);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeDestroyHdrMfsrSession(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong sessionHandle) {
    auto* s = reinterpret_cast<HdrMfsrSession*>(sessionHandle);
    delete s;
}

// =============================================================================
// LEGACY IN-MEMORY SUPER-RES ENTRY POINT
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeSuperResolveBurst(
        JNIEnv* env,
        jobject /* thiz */,
        jobjectArray inputBitmaps,
        jobject outputBitmap,
        jfloat detailStrength) {

    jsize frameCount = env->GetArrayLength(inputBitmaps);
    if (frameCount <= 0) return JNI_FALSE;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;

    auto* session = new (std::nothrow) HdrMfsrSession();
    if (!session || !session->init(static_cast<int>(outInfo.width), static_cast<int>(outInfo.height))) {
        delete session;
        return JNI_FALSE;
    }

    jlong handle = reinterpret_cast<jlong>(session);
    for (jsize i = 0; i < frameCount; ++i) {
        jobject bmp = env->GetObjectArrayElement(inputBitmaps, i);
        Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeAccumulateHdrFrame(
            env, nullptr, handle, bmp, 0.0f, 0.0f, 1.0f, (i == 0) ? JNI_TRUE : JNI_FALSE
        );
        env->DeleteLocalRef(bmp);
    }

    jboolean ok = Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeFinalizeHdrMfsrSession(
        env, nullptr, handle, outputBitmap, detailStrength, 0.18f
    );
    delete session;
    return ok;
}

// =============================================================================
// 2. 8-FRAME PRO PORTRAIT ENGINE (4 HIGH-RES + 4 DEPTH + HAIR-STRAND MATTING)
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeProcessPortrait8Frame(
        JNIEnv* env,
        jobject /* thiz */,
        jobjectArray hiResFrames,
        jobjectArray depthFrames,
        jfloatArray maskData,
        jint maskWidth,
        jint maskHeight,
        jobject outputBitmap,
        jfloat fStop) {

    jsize hiCount = env->GetArrayLength(hiResFrames);
    jsize dpCount = env->GetArrayLength(depthFrames);
    if (hiCount <= 0) return JNI_FALSE;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    const int w = static_cast<int>(outInfo.width);
    const int h = static_cast<int>(outInfo.height);
    const int totalPx = w * h;

    std::vector<jobject> hiRefs;
    std::vector<uint32_t*> hiPtrs;
    for (jsize i = 0; i < hiCount; ++i) {
        jobject ref = env->GetObjectArrayElement(hiResFrames, i);
        AndroidBitmapInfo info{};
        void* ptr = nullptr;
        if (AndroidBitmap_getInfo(env, ref, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
            static_cast<int>(info.width) == w && static_cast<int>(info.height) == h &&
            AndroidBitmap_lockPixels(env, ref, &ptr) == ANDROID_BITMAP_RESULT_SUCCESS) {
            hiRefs.push_back(ref);
            hiPtrs.push_back(static_cast<uint32_t*>(ptr));
        } else {
            env->DeleteLocalRef(ref);
        }
    }

    if (hiPtrs.empty()) return JNI_FALSE;

    std::vector<jobject> dpRefs;
    std::vector<uint32_t*> dpPtrs;
    for (jsize i = 0; i < dpCount; ++i) {
        jobject ref = env->GetObjectArrayElement(depthFrames, i);
        AndroidBitmapInfo info{};
        void* ptr = nullptr;
        if (AndroidBitmap_getInfo(env, ref, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
            static_cast<int>(info.width) == w && static_cast<int>(info.height) == h &&
            AndroidBitmap_lockPixels(env, ref, &ptr) == ANDROID_BITMAP_RESULT_SUCCESS) {
            dpRefs.push_back(ref);
            dpPtrs.push_back(static_cast<uint32_t*>(ptr));
        } else {
            env->DeleteLocalRef(ref);
        }
    }

    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, outputBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        for (size_t i = 0; i < hiRefs.size(); ++i) { AndroidBitmap_unlockPixels(env, hiRefs[i]); env->DeleteLocalRef(hiRefs[i]); }
        for (size_t i = 0; i < dpRefs.size(); ++i) { AndroidBitmap_unlockPixels(env, dpRefs[i]); env->DeleteLocalRef(dpRefs[i]); }
        return JNI_FALSE;
    }
    auto* outPixels = static_cast<uint32_t*>(outRaw);

    std::vector<float> refLuma(totalPx);
    for (int i = 0; i < totalPx; ++i) refLuma[i] = lumaFromRgba(hiPtrs[0][i]);

    std::vector<float> shiftX(hiPtrs.size(), 0.0f), shiftY(hiPtrs.size(), 0.0f);
    std::vector<float> curLuma(totalPx);
    for (size_t i = 1; i < hiPtrs.size(); ++i) {
        for (int p = 0; p < totalPx; ++p) curLuma[p] = lumaFromRgba(hiPtrs[i][p]);
        float conf = 0.0f;
        estimateSubpixelShift(refLuma, curLuma, w, h, 10, shiftX[i], shiftY[i], conf);
    }

    std::vector<float> sharpR(totalPx), sharpG(totalPx), sharpB(totalPx), guideLuma(totalPx);
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            for (int x = 0; x < w; ++x) {
                int idx = y * w + x;
                uint32_t p0 = hiPtrs[0][idx];
                float r0 = static_cast<float>(p0 & 0xFF);
                float g0 = static_cast<float>((p0 >> 8) & 0xFF);
                float b0 = static_cast<float>((p0 >> 16) & 0xFF);

                float sR = r0 * 1.2f, sG = g0 * 1.2f, sB = b0 * 1.2f, sW = 1.2f;
                for (size_t f = 1; f < hiPtrs.size(); ++f) {
                    float r, g, b;
                    sampleBilinearRgba(hiPtrs[f], w, h, x + shiftX[f], y + shiftY[f], r, g, b);
                    float diff = (std::fabs(r - r0) + std::fabs(g - g0) + std::fabs(b - b0)) * 0.3333f;
                    float wg = 1.0f / (1.0f + (diff * diff) / 280.0f);
                    sR += r * wg;
                    sG += g * wg;
                    sB += b * wg;
                    sW += wg;
                }
                sharpR[idx] = sR / sW;
                sharpG[idx] = sG / sW;
                sharpB[idx] = sB / sW;
                guideLuma[idx] = (0.299f * sharpR[idx] + 0.587f * sharpG[idx] + 0.114f * sharpB[idx]) / 255.0f;
            }
        }
    });

    std::vector<float> depthMap(totalPx, 1.0f);
    if (!dpPtrs.empty()) {
        parallelForRows(h, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                for (int x = 0; x < w; ++x) {
                    int idx = y * w + x;
                    float meanL = 0.0f;
                    for (size_t d = 0; d < dpPtrs.size(); ++d) {
                        meanL += lumaFromRgba(dpPtrs[d][idx]);
                    }
                    meanL /= static_cast<float>(dpPtrs.size());
                    float varL = 0.0f;
                    for (size_t d = 0; d < dpPtrs.size(); ++d) {
                        float dl = lumaFromRgba(dpPtrs[d][idx]) - meanL;
                        varL += dl * dl;
                    }
                    float verticalDepth = clampf(1.15f - (static_cast<float>(y) / static_cast<float>(h)) * 0.45f, 0.55f, 1.15f);
                    float focusDelta = clampf(std::sqrt(varL / static_cast<float>(dpPtrs.size())) / 24.0f, 0.0f, 0.4f);
                    depthMap[idx] = clampf(verticalDepth + focusDelta * 0.5f, 0.5f, 1.35f);
                }
            }
        });
    }

    jfloat* maskRaw = env->GetFloatArrayElements(maskData, nullptr);
    std::vector<float> coarseMask(totalPx, 0.0f);
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float my = (static_cast<float>(y) / static_cast<float>(h)) * (maskHeight - 1);
            int my0 = static_cast<int>(my);
            int my1 = std::min(my0 + 1, maskHeight - 1);
            float wy = my - my0;
            for (int x = 0; x < w; ++x) {
                float mx = (static_cast<float>(x) / static_cast<float>(w)) * (maskWidth - 1);
                int mx0 = static_cast<int>(mx);
                int mx1 = std::min(mx0 + 1, maskWidth - 1);
                float wx = mx - mx0;

                float m00 = maskRaw[my0 * maskWidth + mx0];
                float m10 = maskRaw[my0 * maskWidth + mx1];
                float m01 = maskRaw[my1 * maskWidth + mx0];
                float m11 = maskRaw[my1 * maskWidth + mx1];

                coarseMask[y * w + x] =
                    m00 * (1 - wx) * (1 - wy) + m10 * wx * (1 - wy) +
                    m01 * (1 - wx) * wy + m11 * wx * wy;
            }
        }
    });
    env->ReleaseFloatArrayElements(maskData, maskRaw, JNI_ABORT);

    std::vector<float> hairAlpha;
    int guideRadius = std::max(6, std::min(18, w / 90));
    guidedFilterAlpha(guideLuma, coarseMask, hairAlpha, w, h, guideRadius, 0.0018f);

    float maxBlurRadius = clampf((16.0f - fStop) / 14.6f, 0.0f, 1.0f) * std::max(8.0f, w * 0.022f);

    constexpr int NUM_TAPS = 24;
    float tapX[NUM_TAPS], tapY[NUM_TAPS];
    constexpr float GOLDEN_ANGLE = 2.39996323f;
    for (int t = 0; t < NUM_TAPS; ++t) {
        float rad = std::sqrt((static_cast<float>(t) + 0.5f) / static_cast<float>(NUM_TAPS));
        float ang = static_cast<float>(t) * GOLDEN_ANGLE;
        tapX[t] = std::cos(ang) * rad;
        tapY[t] = std::sin(ang) * rad;
    }

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            for (int x = 0; x < w; ++x) {
                int idx = y * w + x;
                float alpha = hairAlpha[idx];

                float fgR = sharpR[idx];
                float fgG = sharpG[idx];
                float fgB = sharpB[idx];

                if (alpha > 0.985f || maxBlurRadius < 0.8f) {
                    outPixels[idx] = (0xFFu << 24) |
                                     (static_cast<uint32_t>(toByte(fgB)) << 16) |
                                     (static_cast<uint32_t>(toByte(fgG)) << 8) |
                                     static_cast<uint32_t>(toByte(fgR));
                    continue;
                }

                float localRadius = maxBlurRadius * depthMap[idx];
                float bgSumR = 0.0f, bgSumG = 0.0f, bgSumB = 0.0f, bgSumW = 0.0f;

                for (int t = 0; t < NUM_TAPS; ++t) {
                    int sx = std::max(0, std::min(w - 1, static_cast<int>(std::lround(x + tapX[t] * localRadius))));
                    int sy = std::max(0, std::min(h - 1, static_cast<int>(std::lround(y + tapY[t] * localRadius))));
                    int sIdx = sy * w + sx;

                    float bgWeight = (1.0f - hairAlpha[sIdx]) + 0.04f;
                    float sr = sharpR[sIdx];
                    float sg = sharpG[sIdx];
                    float sb = sharpB[sIdx];

                    float luma = (0.299f * sr + 0.587f * sg + 0.114f * sb) / 255.0f;
                    float specularBoost = 1.0f + (luma > 0.72f ? std::pow((luma - 0.72f) / 0.28f, 2.0f) * 2.4f : 0.0f);

                    float wTotal = bgWeight * specularBoost;
                    bgSumR += sr * wTotal;
                    bgSumG += sg * wTotal;
                    bgSumB += sb * wTotal;
                    bgSumW += wTotal;
                }

                float bgR = bgSumR / std::max(0.001f, bgSumW);
                float bgG = bgSumG / std::max(0.001f, bgSumW);
                float bgB = bgSumB / std::max(0.001f, bgSumW);

                float outR = fgR * alpha + bgR * (1.0f - alpha);
                float outG = fgG * alpha + bgG * (1.0f - alpha);
                float outB = fgB * alpha + bgB * (1.0f - alpha);

                outPixels[idx] = (0xFFu << 24) |
                                 (static_cast<uint32_t>(toByte(outB)) << 16) |
                                 (static_cast<uint32_t>(toByte(outG)) << 8) |
                                 static_cast<uint32_t>(toByte(outR));
            }
        }
    });

    AndroidBitmap_unlockPixels(env, outputBitmap);
    for (size_t i = 0; i < hiRefs.size(); ++i) {
        AndroidBitmap_unlockPixels(env, hiRefs[i]);
        env->DeleteLocalRef(hiRefs[i]);
    }
    for (size_t i = 0; i < dpRefs.size(); ++i) {
        AndroidBitmap_unlockPixels(env, dpRefs[i]);
        env->DeleteLocalRef(dpRefs[i]);
    }
    return JNI_TRUE;
}

// =============================================================================
// 3. NON-DESTRUCTIVE COLOR GRADING & LEICA/APPLE LUT ENGINE
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeApplyColorGrade(
        JNIEnv* env,
        jobject /* thiz */,
        jobject srcBitmap,
        jobject dstBitmap,
        jfloat exposure,
        jfloat contrast,
        jfloat highlights,
        jfloat shadows,
        jfloat temperature,
        jfloat tint,
        jfloat saturation,
        jfloat vibrance,
        jfloat sharpness,
        jfloat vignette,
        jint lutPreset) {

    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, srcBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    void* srcRaw = nullptr;
    void* dstRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, srcBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, dstBitmap, &dstRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, srcBitmap);
        return JNI_FALSE;
    }

    auto* src = static_cast<uint32_t*>(srcRaw);
    auto* dst = static_cast<uint32_t*>(dstRaw);
    const int w = static_cast<int>(info.width);
    const int h = static_cast<int>(info.height);

    const float expMult = std::pow(2.0f, exposure);
    const float contrastFactor = 1.0f + contrast;
    const float invHalfW = 2.0f / static_cast<float>(std::max(1, w));
    const float invHalfH = 2.0f / static_cast<float>(std::max(1, h));

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float ny = static_cast<float>(y) * invHalfH - 1.0f;
            for (int x = 0; x < w; ++x) {
                int idx = y * w + x;
                uint32_t px = src[idx];
                float r = static_cast<float>(px & 0xFF) / 255.0f;
                float g = static_cast<float>((px >> 8) & 0xFF) / 255.0f;
                float b = static_cast<float>((px >> 16) & 0xFF) / 255.0f;

                r *= expMult;
                g *= expMult;
                b *= expMult;

                r += temperature * 0.14f + tint * 0.06f;
                g -= tint * 0.08f;
                b -= temperature * 0.14f + tint * 0.04f;

                float luma = 0.299f * r + 0.587f * g + 0.114f * b;
                float shadowMask = std::pow(clampf(1.0f - luma, 0.0f, 1.0f), 2.0f);
                float highMask = std::pow(clampf(luma, 0.0f, 1.0f), 2.0f);
                float toneShift = shadows * 0.28f * shadowMask + highlights * 0.28f * highMask;
                r += toneShift;
                g += toneShift;
                b += toneShift;

                r = (r - 0.5f) * contrastFactor + 0.5f;
                g = (g - 0.5f) * contrastFactor + 0.5f;
                b = (b - 0.5f) * contrastFactor + 0.5f;

                switch (lutPreset) {
                    case 1:
                        r *= 1.04f; g *= 1.02f; b *= 1.05f;
                        break;
                    case 2:
                        r = std::pow(clampf(r, 0.0f, 1.0f), 1.06f) * 1.03f;
                        g = std::pow(clampf(g, 0.0f, 1.0f), 1.08f);
                        b = std::pow(clampf(b, 0.0f, 1.0f), 1.10f) * 0.97f;
                        break;
                    case 3:
                        r = (r - 0.5f) * 1.18f + 0.5f;
                        g = (g - 0.5f) * 1.18f + 0.5f;
                        b = (b - 0.5f) * 1.18f + 0.5f;
                        break;
                    case 4: {
                        float l = clampf(0.299f * r + 0.587f * g + 0.114f * b, 0.0f, 1.0f);
                        r += l * 0.07f - (1.0f - l) * 0.05f;
                        g += (1.0f - l) * 0.02f;
                        b += (1.0f - l) * 0.09f - l * 0.04f;
                        break;
                    }
                    case 5: {
                        float bw = 0.25f * r + 0.62f * g + 0.13f * b;
                        bw = (bw - 0.5f) * 1.28f + 0.5f;
                        r = g = b = bw;
                        break;
                    }
                    default:
                        break;
                }

                float l2 = 0.299f * r + 0.587f * g + 0.114f * b;
                float maxC = std::max(r, std::max(g, b));
                float minC = std::min(r, std::min(g, b));
                float curSat = maxC - minC;
                float satMult = (1.0f + saturation) + vibrance * (1.0f - curSat);
                r = l2 + (r - l2) * satMult;
                g = l2 + (g - l2) * satMult;
                b = l2 + (b - l2) * satMult;

                float totalVig = vignette + (lutPreset == 2 ? 0.22f : 0.0f);
                if (totalVig > 0.001f) {
                    float nx = static_cast<float>(x) * invHalfW - 1.0f;
                    float distSq = nx * nx + ny * ny;
                    float vigFactor = clampf(1.0f - distSq * totalVig * 0.42f, 0.25f, 1.0f);
                    r *= vigFactor;
                    g *= vigFactor;
                    b *= vigFactor;
                }

                if (sharpness > 0.01f && x > 0 && x < w - 1 && y > 0 && y < h - 1) {
                    float centerL = 0.299f * r + 0.587f * g + 0.114f * b;
                    float avgNeighbor = (
                        lumaFromRgba(src[(y - 1) * w + x]) +
                        lumaFromRgba(src[(y + 1) * w + x]) +
                        lumaFromRgba(src[y * w + (x - 1)]) +
                        lumaFromRgba(src[y * w + (x + 1)])
                    ) / (4.0f * 255.0f);
                    float edge = (centerL - avgNeighbor) * sharpness * 0.7f;
                    r += edge; g += edge; b += edge;
                }

                dst[idx] = (0xFFu << 24) |
                           (static_cast<uint32_t>(toByte(b * 255.0f)) << 16) |
                           (static_cast<uint32_t>(toByte(g * 255.0f)) << 8) |
                           static_cast<uint32_t>(toByte(r * 255.0f));
            }
        }
    });

    AndroidBitmap_unlockPixels(env, srcBitmap);
    AndroidBitmap_unlockPixels(env, dstBitmap);
    return JNI_TRUE;
}

} // extern "C"
