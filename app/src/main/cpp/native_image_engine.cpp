#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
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

double computeSharpnessScore(const uint32_t* pixels, int w, int h) {
    int x0 = w / 4, x1 = (3 * w) / 4;
    int y0 = h / 4, y1 = (3 * h) / 4;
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

void estimateSubpixelShift(
        const std::vector<float>& refLuma,
        const std::vector<float>& curLuma,
        int w, int h,
        float& outDx, float& outDy) {

    int startX = w / 4;
    int startY = h / 4;
    int endX = (3 * w) / 4;
    int endY = (3 * h) / 4;
    int step = std::max(2, w / 200);

    int bestDx = 0, bestDy = 0;
    double bestSad = 1e30;
    const int maxShift = 10;

    for (int dy = -maxShift; dy <= maxShift; dy += 2) {
        for (int dx = -maxShift; dx <= maxShift; dx += 2) {
            double sad = 0.0;
            for (int y = startY; y < endY; y += step * 2) {
                int ry = y + dy;
                if (ry < 0 || ry >= h) continue;
                for (int x = startX; x < endX; x += step * 2) {
                    int rx = x + dx;
                    if (rx < 0 || rx >= w) continue;
                    sad += std::fabs(refLuma[y * w + x] - curLuma[ry * w + rx]);
                }
            }
            if (sad < bestSad) {
                bestSad = sad;
                bestDx = dx;
                bestDy = dy;
            }
        }
    }

    double sadGrid[3][3];
    int centerDx = bestDx;
    int centerDy = bestDy;
    bestSad = 1e30;

    for (int oy = -1; oy <= 1; ++oy) {
        for (int ox = -1; ox <= 1; ++ox) {
            int dx = centerDx + ox;
            int dy = centerDy + oy;
            double sad = 0.0;
            for (int y = startY; y < endY; y += step) {
                int ry = y + dy;
                if (ry < 0 || ry >= h) continue;
                for (int x = startX; x < endX; x += step) {
                    int rx = x + dx;
                    if (rx < 0 || rx >= w) continue;
                    sad += std::fabs(refLuma[y * w + x] - curLuma[ry * w + rx]);
                }
            }
            sadGrid[oy + 1][ox + 1] = sad;
            if (sad < bestSad) {
                bestSad = sad;
                bestDx = dx;
                bestDy = dy;
            }
        }
    }

    float subX = 0.0f;
    float subY = 0.0f;
    if (bestDx == centerDx && bestDy == centerDy) {
        double denomX = (sadGrid[1][0] - 2.0 * sadGrid[1][1] + sadGrid[1][2]);
        if (std::fabs(denomX) > 1e-3) {
            subX = clampf(static_cast<float>(0.5 * (sadGrid[1][0] - sadGrid[1][2]) / denomX), -0.5f, 0.5f);
        }
        double denomY = (sadGrid[0][1] - 2.0 * sadGrid[1][1] + sadGrid[2][1]);
        if (std::fabs(denomY) > 1e-3) {
            subY = clampf(static_cast<float>(0.5 * (sadGrid[0][1] - sadGrid[2][1]) / denomY), -0.5f, 0.5f);
        }
    }

    outDx = static_cast<float>(bestDx) + subX;
    outDy = static_cast<float>(bestDy) + subY;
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
// 1. TRUE MULTI-FRAME SUPER-RESOLUTION ENGINE (UP TO 20 FRAMES -> 2x / 8K)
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
    if (AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("Failed to get output bitmap info");
        return JNI_FALSE;
    }

    std::vector<jobject> frameRefs;
    std::vector<uint32_t*> framePtrs;
    AndroidBitmapInfo srcInfo{};
    bool hasSrcInfo = false;

    for (jsize i = 0; i < frameCount; ++i) {
        jobject ref = env->GetObjectArrayElement(inputBitmaps, i);
        AndroidBitmapInfo info{};
        if (AndroidBitmap_getInfo(env, ref, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
            env->DeleteLocalRef(ref);
            continue;
        }
        if (!hasSrcInfo) {
            srcInfo = info;
            hasSrcInfo = true;
        } else if (info.width != srcInfo.width || info.height != srcInfo.height) {
            env->DeleteLocalRef(ref);
            continue;
        }
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, ref, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
            env->DeleteLocalRef(ref);
            continue;
        }
        frameRefs.push_back(ref);
        framePtrs.push_back(static_cast<uint32_t*>(pixels));
    }

    const size_t validFrames = framePtrs.size();
    if (validFrames == 0) return JNI_FALSE;

    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, outputBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        for (size_t i = 0; i < validFrames; ++i) {
            AndroidBitmap_unlockPixels(env, frameRefs[i]);
            env->DeleteLocalRef(frameRefs[i]);
        }
        return JNI_FALSE;
    }
    auto* outPixels = static_cast<uint32_t*>(outRaw);

    const int srcW = static_cast<int>(srcInfo.width);
    const int srcH = static_cast<int>(srcInfo.height);
    const int outW = static_cast<int>(outInfo.width);
    const int outH = static_cast<int>(outInfo.height);

    // Pick sharpest frame as reference via Laplacian variance
    size_t bestRefIdx = 0;
    double bestSharpness = -1.0;
    for (size_t i = 0; i < validFrames; ++i) {
        double score = computeSharpnessScore(framePtrs[i], srcW, srcH);
        if (score > bestSharpness) {
            bestSharpness = score;
            bestRefIdx = i;
        }
    }
    LOGI("MFSR: %zu frames (%dx%d -> %dx%d), ref=%zu", validFrames, srcW, srcH, outW, outH, bestRefIdx);

    std::vector<float> refLuma(srcW * srcH);
    for (int i = 0; i < srcW * srcH; ++i) refLuma[i] = lumaFromRgba(framePtrs[bestRefIdx][i]);

    std::vector<float> shiftX(validFrames, 0.0f);
    std::vector<float> shiftY(validFrames, 0.0f);
    std::vector<float> curLuma(srcW * srcH);

    for (size_t i = 0; i < validFrames; ++i) {
        if (i == bestRefIdx) continue;
        for (int p = 0; p < srcW * srcH; ++p) curLuma[p] = lumaFromRgba(framePtrs[i][p]);
        estimateSubpixelShift(refLuma, curLuma, srcW, srcH, shiftX[i], shiftY[i]);
    }

    std::vector<float> accR(outW * outH, 0.0f);
    std::vector<float> accG(outW * outH, 0.0f);
    std::vector<float> accB(outW * outH, 0.0f);

    const float scaleX = static_cast<float>(srcW) / static_cast<float>(outW);
    const float scaleY = static_cast<float>(srcH) / static_cast<float>(outH);
    const uint32_t* refPtr = framePtrs[bestRefIdx];

    parallelForRows(outH, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float baseSy = (static_cast<float>(y) + 0.5f) * scaleY - 0.5f;
            for (int x = 0; x < outW; ++x) {
                float baseSx = (static_cast<float>(x) + 0.5f) * scaleX - 0.5f;

                float refR, refG, refB;
                sampleBilinearRgba(refPtr, srcW, srcH, baseSx, baseSy, refR, refG, refB);

                float sumR = refR * 1.4f;
                float sumG = refG * 1.4f;
                float sumB = refB * 1.4f;
                float sumW = 1.4f;

                for (size_t f = 0; f < validFrames; ++f) {
                    if (f == bestRefIdx) continue;
                    float r, g, b;
                    sampleBilinearRgba(framePtrs[f], srcW, srcH, baseSx + shiftX[f], baseSy + shiftY[f], r, g, b);

                    float diff = (std::fabs(r - refR) + std::fabs(g - refG) + std::fabs(b - refB)) * 0.3333f;
                    float wGhost = 1.0f / (1.0f + (diff * diff) / 320.0f);
                    sumR += r * wGhost;
                    sumG += g * wGhost;
                    sumB += b * wGhost;
                    sumW += wGhost;
                }

                int idx = y * outW + x;
                accR[idx] = sumR / sumW;
                accG[idx] = sumG / sumW;
                accB[idx] = sumB / sumW;
            }
        }
    });

    const float amt = clampf(detailStrength, 0.2f, 2.0f);
    parallelForRows(outH, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int ym = std::max(0, y - 1);
            int yp = std::min(outH - 1, y + 1);
            for (int x = 0; x < outW; ++x) {
                int xm = std::max(0, x - 1);
                int xp = std::min(outW - 1, x + 1);
                int idx = y * outW + x;

                auto sharpenCh = [&](const std::vector<float>& ch) -> uint8_t {
                    float c = ch[idx];
                    float blur = (
                        ch[ym * outW + xm] + 2.0f * ch[ym * outW + x] + ch[ym * outW + xp] +
                        2.0f * ch[y * outW + xm] + 4.0f * c + 2.0f * ch[y * outW + xp] +
                        ch[yp * outW + xm] + 2.0f * ch[yp * outW + x] + ch[yp * outW + xp]
                    ) * (1.0f / 16.0f);
                    float detail = c - blur;
                    if (std::fabs(detail) < 1.2f) detail *= 0.35f;
                    return toByte(c + detail * amt);
                };

                uint8_t r = sharpenCh(accR);
                uint8_t g = sharpenCh(accG);
                uint8_t b = sharpenCh(accB);
                outPixels[idx] = (0xFFu << 24) | (static_cast<uint32_t>(b) << 16) |
                                 (static_cast<uint32_t>(g) << 8) | static_cast<uint32_t>(r);
            }
        }
    });

    AndroidBitmap_unlockPixels(env, outputBitmap);
    for (size_t i = 0; i < validFrames; ++i) {
        AndroidBitmap_unlockPixels(env, frameRefs[i]);
        env->DeleteLocalRef(frameRefs[i]);
    }
    return JNI_TRUE;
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

    // Step 1: Align & Merge the 4 High-Res Detail Frames
    std::vector<float> refLuma(totalPx);
    for (int i = 0; i < totalPx; ++i) refLuma[i] = lumaFromRgba(hiPtrs[0][i]);

    std::vector<float> shiftX(hiPtrs.size(), 0.0f), shiftY(hiPtrs.size(), 0.0f);
    std::vector<float> curLuma(totalPx);
    for (size_t i = 1; i < hiPtrs.size(); ++i) {
        for (int p = 0; p < totalPx; ++p) curLuma[p] = lumaFromRgba(hiPtrs[i][p]);
        estimateSubpixelShift(refLuma, curLuma, w, h, shiftX[i], shiftY[i]);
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

    // Step 2: Estimate Multi-Frame Depth Gradient from the 4 Depth Bracket Frames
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

    // Step 3: Guided Hair-Strand Alpha Matting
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

    // Step 4: Physical Variable-Aperture Disc Bokeh with Specular Highlight Bloom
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
