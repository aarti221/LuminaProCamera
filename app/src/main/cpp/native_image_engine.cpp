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


// =============================================================================
// PART 3 HELPERS: 3-CHANNEL RGB COLOR GUIDED FILTER (HAIR-STRAND ALPHA MATTING)
// Solves exact 3x3 covariance matrix per pixel so wispy hair strands separate
// cleanly from colored backgrounds with zero cutout artifacts!
// =============================================================================
void colorGuidedFilterAlpha(
        const std::vector<float>& guideR, // 0..1
        const std::vector<float>& guideG, // 0..1
        const std::vector<float>& guideB, // 0..1
        const std::vector<float>& coarseP, // 0..1
        std::vector<float>& outAlpha,
        int w, int h,
        int radius,
        float eps) {

    const int n = w * h;
    std::vector<float> meanR, meanG, meanB, meanP;
    boxBlurFloat(guideR, meanR, w, h, radius);
    boxBlurFloat(guideG, meanG, w, h, radius);
    boxBlurFloat(guideB, meanB, w, h, radius);
    boxBlurFloat(coarseP, meanP, w, h, radius);

    std::vector<float> tmp(n);
    std::vector<float> corrRR, corrRG, corrRB, corrGG, corrGB, corrBB;
    std::vector<float> corrRP, corrGP, corrBP;

    auto blurProd = [&](const std::vector<float>& u, const std::vector<float>& v, std::vector<float>& dst) {
        parallelForRows(h, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                int row = y * w;
                for (int x = 0; x < w; ++x) {
                    int idx = row + x;
                    tmp[idx] = u[idx] * v[idx];
                }
            }
        });
        boxBlurFloat(tmp, dst, w, h, radius);
    };

    blurProd(guideR, guideR, corrRR);
    blurProd(guideR, guideG, corrRG);
    blurProd(guideR, guideB, corrRB);
    blurProd(guideG, guideG, corrGG);
    blurProd(guideG, guideB, corrGB);
    blurProd(guideB, guideB, corrBB);
    blurProd(guideR, coarseP, corrRP);
    blurProd(guideG, coarseP, corrGP);
    blurProd(guideB, coarseP, corrBP);

    std::vector<float> aR(n), aG(n), aB(n), bVal(n);
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int i = row + x;
                float mR = meanR[i], mG = meanG[i], mB = meanB[i], mP = meanP[i];

                // 3x3 symmetric covariance matrix Sigma + eps*I
                float sRR = corrRR[i] - mR * mR + eps;
                float sRG = corrRG[i] - mR * mG;
                float sRB = corrRB[i] - mR * mB;
                float sGG = corrGG[i] - mG * mG + eps;
                float sGB = corrGB[i] - mG * mB;
                float sBB = corrBB[i] - mB * mB + eps;

                float covRP = corrRP[i] - mR * mP;
                float covGP = corrGP[i] - mG * mP;
                float covBP = corrBP[i] - mB * mP;

                // Exact analytic 3x3 cofactors & inverse
                float c00 = sGG * sBB - sGB * sGB;
                float c01 = sGB * sRB - sRG * sBB;
                float c02 = sRG * sGB - sGG * sRB;
                float c11 = sRR * sBB - sRB * sRB;
                float c12 = sRB * sRG - sRR * sGB;
                float c22 = sRR * sGG - sRG * sRG;

                float det = sRR * c00 + sRG * c01 + sRB * c02;
                float invDet = 1.0f / std::max(1e-8f, det);

                float ar = (c00 * covRP + c01 * covGP + c02 * covBP) * invDet;
                float ag = (c01 * covRP + c11 * covGP + c12 * covBP) * invDet;
                float ab = (c02 * covRP + c12 * covGP + c22 * covBP) * invDet;

                aR[i] = ar;
                aG[i] = ag;
                aB[i] = ab;
                bVal[i] = mP - (ar * mR + ag * mG + ab * mB);
            }
        }
    });

    std::vector<float> meanAR, meanAG, meanAB, meanBVal;
    boxBlurFloat(aR, meanAR, w, h, radius);
    boxBlurFloat(aG, meanAG, w, h, radius);
    boxBlurFloat(aB, meanAB, w, h, radius);
    boxBlurFloat(bVal, meanBVal, w, h, radius);

    outAlpha.resize(n);
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int i = row + x;
                float q = meanAR[i] * guideR[i] + meanAG[i] * guideG[i] + meanAB[i] * guideB[i] + meanBVal[i];
                // Preserve true partial hair translucency while anchoring solid subject interior & clean background
                outAlpha[i] = clampf((q - 0.03f) / 0.94f, 0.0f, 1.0f);
            }
        }
    });
}

// Computes local Tenengrad focus sharpness energy map for Depth-from-Defocus (DFD)
void computeLocalFocusEnergyMap(
        const uint32_t* pixels, int w, int h,
        float shiftX, float shiftY,
        int blurRadius,
        std::vector<float>& outEnergy) {

    const int n = w * h;
    std::vector<float> luma(n);
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float fy = static_cast<float>(y) + shiftY;
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                float r, g, b;
                sampleBilinearRgba(pixels, w, h, static_cast<float>(x) + shiftX, fy, r, g, b);
                luma[row + x] = 0.299f * r + 0.587f * g + 0.114f * b;
            }
        }
    });

    std::vector<float> gradSq(n, 0.0f);
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = std::max(1, yStart); y < std::min(h - 1, yEnd); ++y) {
            const float* rPrev = &luma[(y - 1) * w];
            const float* rCurr = &luma[y * w];
            const float* rNext = &luma[(y + 1) * w];
            float* dst = &gradSq[y * w];
            for (int x = 1; x < w - 1; ++x) {
                float gx = -rPrev[x - 1] + rPrev[x + 1]
                           - 2.0f * rCurr[x - 1] + 2.0f * rCurr[x + 1]
                           - rNext[x - 1] + rNext[x + 1];
                float gy = -rPrev[x - 1] - 2.0f * rPrev[x] - rPrev[x + 1]
                           + rNext[x - 1] + 2.0f * rNext[x] + rNext[x + 1];
                // Compressed Tenengrad magnitude (resists specular outlier spikes)
                dst[x] = std::sqrt(gx * gx + gy * gy);
            }
        }
    });

    boxBlurFloat(gradSq, outEnergy, w, h, blurRadius);
}


// =============================================================================
// PART 5: STREAMING MULTI-FRAME NIGHT MODE ACCUMULATOR (LINEAR-LIGHT TEMPORAL DENOISE)
// Averages 12-16 handheld long-exposure frames in linear light to crush ISO grain
// by ~3.5x-4x while rescuing streetlamp/neon highlights from short -2EV frames!
// =============================================================================
struct NightStackSession {
    int outW = 0;
    int outH = 0;
    bool hasReference = false;
    int accumulatedFrames = 0;

    // Linear-light RGB weighted accumulation (float32 for deep shadow precision!)
    std::vector<float> sumLinR;
    std::vector<float> sumLinG;
    std::vector<float> sumLinB;
    std::vector<float> sumWeight;

    // Reference anchor for temporal bilateral anti-ghosting
    std::vector<uint8_t> refR;
    std::vector<uint8_t> refG;
    std::vector<uint8_t> refB;

    bool init(int w, int h) {
        outW = w;
        outH = h;
        const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
        try {
            sumLinR.assign(n, 0.0f);
            sumLinG.assign(n, 0.0f);
            sumLinB.assign(n, 0.0f);
            sumWeight.assign(n, 0.0f);
            refR.assign(n, 0);
            refG.assign(n, 0);
            refB.assign(n, 0);
            return true;
        } catch (const std::bad_alloc&) {
            LOGE("NightStackSession alloc failed for %dx%d", w, h);
            return false;
        }
    }
};


// =============================================================================
// PART 15: STREAMING LONG-EXPOSURE & LIGHT-TRAIL ND SIMULATOR (C++17 NDK)
// Mode 0 = Silky Water / Motion-Blur ND Stack (Temporal Average + Static Edge Lock)
// Mode 1 = Light Trails / Star Trails (Denoised Base + Peak-Lighten Chromatic Trails)
// =============================================================================
struct LongExpSession {
    int outW = 0;
    int outH = 0;
    int mode = 0; // 0 = Silky Water ND, 1 = Light Trails
    int frameCount = 0;

    std::vector<float> sumR;
    std::vector<float> sumG;
    std::vector<float> sumB;

    // Peak-Lighten buffers (used in mode == 1 for glowing headlight/sparkler trails)
    std::vector<float> peakR;
    std::vector<float> peakG;
    std::vector<float> peakB;
    std::vector<float> peakLuma;

    bool init(int w, int h, int m) {
        outW = w;
        outH = h;
        mode = m;
        const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
        try {
            sumR.assign(n, 0.0f);
            sumG.assign(n, 0.0f);
            sumB.assign(n, 0.0f);
            if (mode == 1) {
                peakR.assign(n, 0.0f);
                peakG.assign(n, 0.0f);
                peakB.assign(n, 0.0f);
                peakLuma.assign(n, 0.0f);
            }
            return true;
        } catch (const std::bad_alloc&) {
            LOGE("LongExpSession alloc failed for %dx%d", w, h);
            return false;
        }
    }
};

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
                    // Smooth S-curve around 0.5 + Chroma-Preserving Filmic Highlight Roll-Off
                    float sCurve = luma * luma * (3.0f - 2.0f * luma);
                    float targetLuma = luma + (sCurve - luma) * toneBoost;
                    float ratio = targetLuma / std::max(0.002f, luma);
                    float mr = rn * ratio;
                    float mg = gn * ratio;
                    float mb = bn * ratio;
                    // Soft shoulder above 0.90 prevents harsh sky/sunset channel clipping & hue shift
                    auto softRoll = [](float v) -> float {
                        if (v <= 0.90f) return clampf(v, 0.0f, 1.0f);
                        float over = v - 0.90f;
                        return clampf(0.90f + 0.10f * (over / (over + 0.10f)), 0.0f, 1.0f);
                    };
                    r = softRoll(mr) * 255.0f;
                    g = softRoll(mg) * 255.0f;
                    b = softRoll(mb) * 255.0f;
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
// PART 3: REAL HARDWARE 8-FRAME PRO PORTRAIT ENGINE
// (4 High-Res Sharp Detail Frames + 4 Physical Focus-Sweep Depth Frames)
// Outputs:
//  - outCleanSharpBitmap: Noise-free 4-frame merged sharp subject image
//  - outDepthAlphaBitmap: R = RGB-Guided Hair Alpha Matte (0..255)
//                         G = Physical Continuous Depth Map (0 = Subject, 255 = Far BG)
//                         B = Core Subject Confidence (0..255)
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeBuildPortrait8FrameMaps(
        JNIEnv* env,
        jobject /* thiz */,
        jobjectArray hiResFrames,
        jobjectArray depthFrames,
        jfloatArray depthDiopters,
        jfloat subjectDiopter,
        jfloatArray maskData,
        jint maskWidth,
        jint maskHeight,
        jboolean personDetected,
        jfloat tapFocusNormX,
        jfloat tapFocusNormY,
        jobject outCleanSharpBitmap,
        jobject outDepthAlphaBitmap) {

    jsize hiCount = env->GetArrayLength(hiResFrames);
    jsize dpCount = env->GetArrayLength(depthFrames);
    if (hiCount <= 0) return JNI_FALSE;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outCleanSharpBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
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

    void* sharpOutRaw = nullptr;
    void* depthOutRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, outCleanSharpBitmap, &sharpOutRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        for (size_t i = 0; i < hiRefs.size(); ++i) { AndroidBitmap_unlockPixels(env, hiRefs[i]); env->DeleteLocalRef(hiRefs[i]); }
        for (size_t i = 0; i < dpRefs.size(); ++i) { AndroidBitmap_unlockPixels(env, dpRefs[i]); env->DeleteLocalRef(dpRefs[i]); }
        return JNI_FALSE;
    }
    if (AndroidBitmap_lockPixels(env, outDepthAlphaBitmap, &depthOutRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, outCleanSharpBitmap);
        for (size_t i = 0; i < hiRefs.size(); ++i) { AndroidBitmap_unlockPixels(env, hiRefs[i]); env->DeleteLocalRef(hiRefs[i]); }
        for (size_t i = 0; i < dpRefs.size(); ++i) { AndroidBitmap_unlockPixels(env, dpRefs[i]); env->DeleteLocalRef(dpRefs[i]); }
        return JNI_FALSE;
    }

    auto* sharpOutPx = static_cast<uint32_t*>(sharpOutRaw);
    auto* depthOutPx = static_cast<uint32_t*>(depthOutRaw);

    // -------------------------------------------------------------------------
    // STEP 1: Pick Sharpest High-Res Frame & Sub-Pixel Merge all 4 High-Res Frames
    // -------------------------------------------------------------------------
    size_t bestRef = 0;
    double bestSharp = -1.0;
    for (size_t i = 0; i < hiPtrs.size(); ++i) {
        double sc = computeSharpnessScore(hiPtrs[i], w, h);
        if (sc > bestSharp) {
            bestSharp = sc;
            bestRef = i;
        }
    }

    std::vector<float> refGrad;
    computeNormalizedGradient(hiPtrs[bestRef], w, h, refGrad);

    std::vector<float> hiShiftX(hiPtrs.size(), 0.0f), hiShiftY(hiPtrs.size(), 0.0f);
    std::vector<float> curGrad;
    for (size_t i = 0; i < hiPtrs.size(); ++i) {
        if (i == bestRef) continue;
        computeNormalizedGradient(hiPtrs[i], w, h, curGrad);
        float conf = 0.0f;
        estimateSubpixelShift(refGrad, curGrad, w, h, 12, hiShiftX[i], hiShiftY[i], conf);
    }

    std::vector<float> sharpR(totalPx), sharpG(totalPx), sharpB(totalPx);
    std::vector<float> guideR(totalPx), guideG(totalPx), guideB(totalPx);

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int idx = row + x;
                uint32_t p0 = hiPtrs[bestRef][idx];
                float r0 = static_cast<float>(p0 & 0xFF);
                float g0 = static_cast<float>((p0 >> 8) & 0xFF);
                float b0 = static_cast<float>((p0 >> 16) & 0xFF);

                float sR = r0 * 1.4f, sG = g0 * 1.4f, sB = b0 * 1.4f, sW = 1.4f;
                for (size_t f = 0; f < hiPtrs.size(); ++f) {
                    if (f == bestRef) continue;
                    float r, g, b;
                    sampleBilinearRgba(hiPtrs[f], w, h, x + hiShiftX[f], y + hiShiftY[f], r, g, b);
                    float diff = (std::fabs(r - r0) + std::fabs(g - g0) + std::fabs(b - b0)) * 0.3333f;
                    // Anti-ghosting weight keeps fluttering hair & eyes razor sharp!
                    float wg = 1.0f / (1.0f + (diff * diff) / 240.0f);
                    sR += r * wg;
                    sG += g * wg;
                    sB += b * wg;
                    sW += wg;
                }

                float mr = sR / sW;
                float mg = sG / sW;
                float mb = sB / sW;
                sharpR[idx] = mr;
                sharpG[idx] = mg;
                sharpB[idx] = mb;
                guideR[idx] = mr * (1.0f / 255.0f);
                guideG[idx] = mg * (1.0f / 255.0f);
                guideB[idx] = mb * (1.0f / 255.0f);

                sharpOutPx[idx] = (0xFFu << 24) |
                                  (static_cast<uint32_t>(toByte(mb)) << 16) |
                                  (static_cast<uint32_t>(toByte(mg)) << 8) |
                                  static_cast<uint32_t>(toByte(mr));
            }
        }
    });

    // -------------------------------------------------------------------------
    // STEP 2: Real Optical Depth-from-Defocus (DFD) across the 4 Focus-Sweep Frames
    // Measures Tenengrad sharpness energy at each physical lens diopter plane!
    // -------------------------------------------------------------------------
    std::vector<float> diopters(dpPtrs.size(), 0.0f);
    if (depthDiopters != nullptr && env->GetArrayLength(depthDiopters) >= static_cast<jsize>(dpPtrs.size())) {
        jfloat* dRaw = env->GetFloatArrayElements(depthDiopters, nullptr);
        for (size_t i = 0; i < dpPtrs.size(); ++i) diopters[i] = dRaw[i];
        env->ReleaseFloatArrayElements(depthDiopters, dRaw, JNI_ABORT);
    }

    // Check if camera actually swept physical lens diopters
    float minD = 1e9f, maxD = -1e9f;
    for (float d : diopters) {
        minD = std::min(minD, d);
        maxD = std::max(maxD, d);
    }
    bool hasRealFocusSweep = (dpPtrs.size() >= 2 && (maxD - minD) > 0.12f);

    std::vector<float> dfdDepth(totalPx, 0.55f); // 0.0 = subject plane, 1.0 = far background
    std::vector<float> dfdConfidence(totalPx, 0.0f);

    if (!dpPtrs.empty()) {
        // Compute focus energy map at 1/2 resolution for speed & smooth noise-free DFD
        const int dw = std::max(64, w / 2);
        const int dh = std::max(64, h / 2);
        const int dn = dw * dh;
        const int energyRadius = std::max(6, dw / 42);

        std::vector<uint32_t> refHalf(dn);
        for (int y = 0; y < dh; ++y) {
            int sy = std::min(h - 1, y * 2);
            for (int x = 0; x < dw; ++x) {
                refHalf[y * dw + x] = sharpOutPx[sy * w + std::min(w - 1, x * 2)];
            }
        }
        std::vector<float> refHalfGrad;
        computeNormalizedGradient(refHalf.data(), dw, dh, refHalfGrad);

        std::vector<std::vector<float>> energies(dpPtrs.size());
        std::vector<uint32_t> dpHalf(dn);
        std::vector<float> dpHalfGrad;

        for (size_t d = 0; d < dpPtrs.size(); ++d) {
            for (int y = 0; y < dh; ++y) {
                int sy = std::min(h - 1, y * 2);
                for (int x = 0; x < dw; ++x) {
                    dpHalf[y * dw + x] = dpPtrs[d][sy * w + std::min(w - 1, x * 2)];
                }
            }
            computeNormalizedGradient(dpHalf.data(), dw, dh, dpHalfGrad);
            float dx = 0.0f, dy = 0.0f, conf = 0.0f;
            estimateSubpixelShift(refHalfGrad, dpHalfGrad, dw, dh, 10, dx, dy, conf);
            computeLocalFocusEnergyMap(dpHalf.data(), dw, dh, dx, dy, energyRadius, energies[d]);
        }

        // Convert multi-plane sharpness energies into physical normalized depth (0 = near/subject, 1 = far/infinity)
        float spanD = std::max(0.25f, maxD - minD);
        float subjNorm = hasRealFocusSweep
            ? clampf((maxD - subjectDiopter) / spanD, 0.0f, 0.85f)
            : 0.15f;

        std::vector<float> halfDepth(dn, 0.55f);
        std::vector<float> halfConf(dn, 0.0f);

        parallelForRows(dh, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                int row = y * dw;
                for (int x = 0; x < dw; ++x) {
                    int i = row + x;
                    float maxE = 0.0f, minE = 1e9f;
                    for (size_t d = 0; d < dpPtrs.size(); ++d) {
                        float e = energies[d][i];
                        if (e > maxE) maxE = e;
                        if (e < minE) minE = e;
                    }
                    float contrastRatio = (maxE - minE) / (maxE + 4.0f);
                    halfConf[i] = clampf(contrastRatio * 2.2f, 0.0f, 1.0f);

                    if (hasRealFocusSweep && maxE > 2.5f) {
                        // Soft-argmax across diopter planes weighted by cubic sharpness dominance
                        float sumPlane = 0.0f;
                        float sumW = 0.0f;
                        for (size_t d = 0; d < dpPtrs.size(); ++d) {
                            float rel = energies[d][i] / std::max(0.01f, maxE);
                            float wSharp = rel * rel * rel * rel;
                            // 0.0 = closest (maxD), 1.0 = infinity (minD)
                            float planeDepth = clampf((maxD - diopters[d]) / spanD, 0.0f, 1.0f);
                            sumPlane += planeDepth * wSharp;
                            sumW += wSharp;
                        }
                        float estDepth = sumPlane / std::max(1e-5f, sumW);
                        // Distance away from subject focus plane (so subject = ~0.05, far bg = ~0.95)
                        halfDepth[i] = clampf(std::fabs(estDepth - subjNorm) / std::max(0.35f, 1.0f - subjNorm), 0.0f, 1.0f);
                    } else {
                        // Fixed-focus fallback: use natural floor-to-horizon depth progression
                        halfDepth[i] = clampf(0.88f - (static_cast<float>(y) / static_cast<float>(dh)) * 0.45f, 0.25f, 0.92f);
                    }
                }
            }
        });

        // Smooth & upsample DFD depth to full resolution
        std::vector<float> smoothHalfDepth;
        boxBlurFloat(halfDepth, smoothHalfDepth, dw, dh, std::max(4, dw / 60));

        parallelForRows(h, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                float fy = (static_cast<float>(y) / static_cast<float>(h)) * (dh - 1);
                int y0 = static_cast<int>(fy);
                int y1 = std::min(y0 + 1, dh - 1);
                float wy = fy - y0;
                int row = y * w;
                for (int x = 0; x < w; ++x) {
                    float fx = (static_cast<float>(x) / static_cast<float>(w)) * (dw - 1);
                    int x0 = static_cast<int>(fx);
                    int x1 = std::min(x0 + 1, dw - 1);
                    float wx = fx - x0;

                    float d00 = smoothHalfDepth[y0 * dw + x0];
                    float d10 = smoothHalfDepth[y0 * dw + x1];
                    float d01 = smoothHalfDepth[y1 * dw + x0];
                    float d11 = smoothHalfDepth[y1 * dw + x1];
                    dfdDepth[row + x] = d00 * (1 - wx) * (1 - wy) + d10 * wx * (1 - wy) +
                                        d01 * (1 - wx) * wy + d11 * wx * wy;
                    dfdConfidence[row + x] = halfConf[y0 * dw + x0];
                }
            }
        });
    }

    // -------------------------------------------------------------------------
    // STEP 3: Build High-Precision Hair-Strand Alpha Matte (Person OR DFD Object!)
    // ZERO FAKE OVAL FALLBACK!
    // -------------------------------------------------------------------------
    std::vector<float> coarseMask(totalPx, 0.0f);
    const bool hasPerson = (personDetected == JNI_TRUE && maskWidth > 2 && maskHeight > 2);

    if (hasPerson) {
        jfloat* maskRaw = env->GetFloatArrayElements(maskData, nullptr);
        parallelForRows(h, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                float my = (static_cast<float>(y) / static_cast<float>(h)) * (maskHeight - 1);
                int my0 = static_cast<int>(my);
                int my1 = std::min(my0 + 1, maskHeight - 1);
                float wy = my - my0;
                int row = y * w;
                for (int x = 0; x < w; ++x) {
                    float mx = (static_cast<float>(x) / static_cast<float>(w)) * (maskWidth - 1);
                    int mx0 = static_cast<int>(mx);
                    int mx1 = std::min(mx0 + 1, maskWidth - 1);
                    float wx = mx - mx0;

                    float m00 = maskRaw[my0 * maskWidth + mx0];
                    float m10 = maskRaw[my0 * maskWidth + mx1];
                    float m01 = maskRaw[my1 * maskWidth + mx0];
                    float m11 = maskRaw[my1 * maskWidth + mx1];

                    coarseMask[row + x] =
                        m00 * (1 - wx) * (1 - wy) + m10 * wx * (1 - wy) +
                        m01 * (1 - wx) * wy + m11 * wx * wy;
                }
            }
        });
        env->ReleaseFloatArrayElements(maskData, maskRaw, JNI_ABORT);
    } else {
        // OBJECT / PET PORTRAIT MODE: Isolate physical object at the user's tapped focus point
        // using real Depth-from-Defocus sharpness + color similarity around the tapped subject!
        int tapX = std::max(4, std::min(w - 5, static_cast<int>(tapFocusNormX * w)));
        int tapY = std::max(4, std::min(h - 5, static_cast<int>(tapFocusNormY * h)));
        float seedDepth = dfdDepth[tapY * w + tapX];
        float seedR = guideR[tapY * w + tapX];
        float seedG = guideG[tapY * w + tapX];
        float seedB = guideB[tapY * w + tapX];

        parallelForRows(h, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                int row = y * w;
                for (int x = 0; x < w; ++x) {
                    int i = row + x;
                    float depthDist = std::fabs(dfdDepth[i] - seedDepth);
                    // Pixels focused at the same optical diopter plane as the tapped subject stay crisp!
                    float focusMatch = std::exp(-(depthDist * depthDist) / (2.0f * 0.22f * 0.22f));

                    // Soft color-affinity assist for smooth surfaces on the same object
                    float cDist = std::fabs(guideR[i] - seedR) + std::fabs(guideG[i] - seedG) + std::fabs(guideB[i] - seedB);
                    float colorMatch = std::exp(-(cDist * cDist) / (2.0f * 0.45f * 0.45f));

                    float conf = dfdConfidence[i];
                    coarseMask[i] = clampf(focusMatch * (0.65f + 0.35f * conf) + colorMatch * (1.0f - conf) * 0.25f, 0.0f, 1.0f);
                }
            }
        });
    }

    // Run Full 3-Channel RGB Color Guided Filter for Razor-Sharp Hair-Strand & Edge Matting!
    std::vector<float> refinedAlpha;
    int colorGuideRadius = std::max(8, std::min(22, w / 80));
    colorGuidedFilterAlpha(guideR, guideG, guideB, coarseMask, refinedAlpha, w, h, colorGuideRadius, 0.0009f);

    // -------------------------------------------------------------------------
    // STEP 4: Fuse Continuous Physical Depth Map (Subject = 0.0, Ground = 0.35, Far BG = 0.95)
    // And Pack into outDepthAlphaBitmap (R=HairAlpha, G=ContinuousDepth, B=CoreMask)
    // -------------------------------------------------------------------------
    // Find bottom Y of subject to anchor realistic ground-plane depth falloff (iPhone-style!)
    int subjectBottomY = h - 1;
    if (hasPerson) {
        int foundMaxY = h / 2;
        for (int y = h - 1; y >= 0; y -= 2) {
            bool hit = false;
            int row = y * w;
            for (int x = 0; x < w; x += 4) {
                if (refinedAlpha[row + x] > 0.7f) {
                    foundMaxY = y;
                    hit = true;
                    break;
                }
            }
            if (hit) break;
        }
        subjectBottomY = std::max(h / 3, foundMaxY);
    }

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            // Realistic optical ground-plane depth: background near subject's feet blurs less than distant sky!
            float verticalBgDepth = clampf(
                0.96f - (static_cast<float>(y) / static_cast<float>(std::max(1, subjectBottomY))) * 0.58f,
                0.28f, 0.98f
            );
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int i = row + x;
                float alpha = refinedAlpha[i];
                float core = coarseMask[i];

                float bgDepth;
                if (hasRealFocusSweep) {
                    float conf = dfdConfidence[i];
                    bgDepth = dfdDepth[i] * (0.45f + 0.45f * conf) + verticalBgDepth * (0.55f - 0.45f * conf);
                } else {
                    bgDepth = verticalBgDepth;
                }
                bgDepth = clampf(bgDepth, 0.22f, 1.0f);

                // Continuous physical depth: subject sits cleanly at ~0.04, background spans 0.22..1.0
                float finalDepth = (1.0f - alpha) * bgDepth + alpha * 0.04f;

                uint8_t rByte = toByte(alpha * 255.0f);
                uint8_t gByte = toByte(finalDepth * 255.0f);
                uint8_t bByte = toByte(core * 255.0f);
                depthOutPx[i] = (0xFFu << 24) |
                                (static_cast<uint32_t>(bByte) << 16) |
                                (static_cast<uint32_t>(gByte) << 8) |
                                static_cast<uint32_t>(rByte);
            }
        }
    });

    AndroidBitmap_unlockPixels(env, outCleanSharpBitmap);
    AndroidBitmap_unlockPixels(env, outDepthAlphaBitmap);
    for (size_t i = 0; i < hiRefs.size(); ++i) {
        AndroidBitmap_unlockPixels(env, hiRefs[i]);
        env->DeleteLocalRef(hiRefs[i]);
    }
    for (size_t i = 0; i < dpRefs.size(); ++i) {
        AndroidBitmap_unlockPixels(env, dpRefs[i]);
        env->DeleteLocalRef(dpRefs[i]);
    }

    LOGI("Built Portrait8FrameMaps (%dx%d): hi=%zu, depth=%zu, sweep=%d, person=%d",
         w, h, hiPtrs.size(), dpPtrs.size(), hasRealFocusSweep ? 1 : 0, hasPerson ? 1 : 0);
    return JNI_TRUE;
}

// =============================================================================
// PART 3: PHYSICAL OPTICAL BOKEH RENDERER (CAPTURE + LIVE GALLERY REFOCUS!)
// 48-Tap Vogel Spiral Optical Disc Bokeh + Specular Highlight Bloom +
// Foreground Color Decontamination around Wispy Hair Strands!
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeRenderPortraitBokeh(
        JNIEnv* env,
        jobject /* thiz */,
        jobject cleanSharpBitmap,
        jobject depthAlphaBitmap,
        jobject outputBitmap,
        jfloat fStop,
        jfloat focusDepth,
        jint bokehStyle) {

    AndroidBitmapInfo srcInfo{}, mapInfo{}, outInfo{};
    if (AndroidBitmap_getInfo(env, cleanSharpBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, depthAlphaBitmap, &mapInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    const int w = static_cast<int>(outInfo.width);
    const int h = static_cast<int>(outInfo.height);
    const int mw = static_cast<int>(mapInfo.width);
    const int mh = static_cast<int>(mapInfo.height);
    if (static_cast<int>(srcInfo.width) != w || static_cast<int>(srcInfo.height) != h) {
        return JNI_FALSE;
    }

    void* srcRaw = nullptr;
    void* mapRaw = nullptr;
    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, cleanSharpBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, depthAlphaBitmap, &mapRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, cleanSharpBitmap);
        return JNI_FALSE;
    }
    if (AndroidBitmap_lockPixels(env, outputBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, cleanSharpBitmap);
        AndroidBitmap_unlockPixels(env, depthAlphaBitmap);
        return JNI_FALSE;
    }

    const auto* srcPx = static_cast<const uint32_t*>(srcRaw);
    const auto* mapPx = static_cast<const uint32_t*>(mapRaw);
    auto* outPx = static_cast<uint32_t*>(outRaw);

    // Physical inverse-aperture relationship: f/1.4 has much larger CoC than f/5.6 or f/16!
    float safeF = clampf(fStop, 1.2f, 16.0f);
    float apertureNorm = clampf((1.0f / safeF - 1.0f / 16.0f) / (1.0f / 1.4f - 1.0f / 16.0f), 0.0f, 1.0f);
    float maxRadius = apertureNorm * std::max(10.0f, static_cast<float>(std::max(w, h)) * 0.028f);
    float targetDepth = clampf(focusDepth, 0.0f, 1.0f);
    bool focusOnForeground = (targetDepth < 0.25f);

    // Precompute 44-tap Vogel spiral circular aperture kernel (silky smooth DSLR bokeh discs!)
    constexpr int NUM_TAPS = 44;
    float tapX[NUM_TAPS], tapY[NUM_TAPS], tapR[NUM_TAPS];
    constexpr float GOLDEN_ANGLE = 2.39996323f;
    for (int t = 0; t < NUM_TAPS; ++t) {
        float rad = std::sqrt((static_cast<float>(t) + 0.5f) / static_cast<float>(NUM_TAPS));
        float ang = static_cast<float>(t) * GOLDEN_ANGLE;
        tapX[t] = std::cos(ang) * rad;
        tapY[t] = std::sin(ang) * rad;
        tapR[t] = rad;
    }

    const float mapScaleX = static_cast<float>(mw - 1) / static_cast<float>(std::max(1, w - 1));
    const float mapScaleY = static_cast<float>(mh - 1) / static_cast<float>(std::max(1, h - 1));
    const float invHalfW = 2.0f / static_cast<float>(std::max(1, w));
    const float invHalfH = 2.0f / static_cast<float>(std::max(1, h));

    auto sampleMap = [&](int x, int y, float& outAlpha, float& outDepth) {
        int mx = std::max(0, std::min(mw - 1, static_cast<int>(x * mapScaleX)));
        int my = std::max(0, std::min(mh - 1, static_cast<int>(y * mapScaleY)));
        uint32_t mp = mapPx[my * mw + mx];
        outAlpha = static_cast<float>(mp & 0xFF) * (1.0f / 255.0f);
        outDepth = static_cast<float>((mp >> 8) & 0xFF) * (1.0f / 255.0f);
    };

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float ny = static_cast<float>(y) * invHalfH - 1.0f;
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int idx = row + x;
                uint32_t fgPx = srcPx[idx];
                float fgR = static_cast<float>(fgPx & 0xFF);
                float fgG = static_cast<float>((fgPx >> 8) & 0xFF);
                float fgB = static_cast<float>((fgPx >> 16) & 0xFF);

                float alpha, depth;
                sampleMap(x, y, alpha, depth);

                // Compute optical Circle-of-Confusion (CoC) from distance to chosen focus depth plane
                float coc = clampf((std::fabs(depth - targetDepth) - 0.08f) / 0.72f, 0.0f, 1.0f);

                // If focusing on subject foreground & pixel is solid interior -> 100% razor sharp!
                if (maxRadius < 0.7f || (focusOnForeground && alpha > 0.98f) || (!focusOnForeground && coc < 0.02f)) {
                    outPx[idx] = fgPx;
                    continue;
                }

                // When focusing on foreground, even semi-transparent hair strands need background bokeh behind them!
                float blurFactor = focusOnForeground ? std::max(coc, (1.0f - alpha) * std::max(0.35f, depth)) : coc;
                float localRadius = maxRadius * blurFactor;
                if (localRadius < 0.6f) {
                    outPx[idx] = fgPx;
                    continue;
                }

                // Leica Noctilux (style == 1) optical cat's-eye swirl towards frame corners
                float nx = static_cast<float>(x) * invHalfW - 1.0f;
                float radialDist = std::sqrt(nx * nx + ny * ny);
                float swirlAngle = (bokehStyle == 1) ? std::atan2(ny, nx) : 0.0f;
                float cosS = std::cos(swirlAngle);
                float sinS = std::sin(swirlAngle);
                float catEyeSquash = (bokehStyle == 1) ? clampf(1.0f - radialDist * 0.32f, 0.58f, 1.0f) : 1.0f;

                float bgSumR = 0.0f, bgSumG = 0.0f, bgSumB = 0.0f, bgSumW = 0.0f;

                for (int t = 0; t < NUM_TAPS; ++t) {
                    float tx = tapX[t];
                    float ty = tapY[t];
                    if (bokehStyle == 1) {
                        // Rotate tap into radial/tangential lens frame and squash radially for authentic Leica swirl!
                        float rx = tx * cosS + ty * sinS;
                        float ry = -tx * sinS + ty * cosS;
                        rx *= catEyeSquash;
                        tx = rx * cosS - ry * sinS;
                        ty = rx * sinS + ry * cosS;
                    }

                    int sx = std::max(0, std::min(w - 1, static_cast<int>(std::lround(x + tx * localRadius))));
                    int sy = std::max(0, std::min(h - 1, static_cast<int>(std::lround(y + ty * localRadius))));

                    float sAlpha, sDepth;
                    sampleMap(sx, sy, sAlpha, sDepth);

                    // Depth-ordered occlusion gate:
                    // When subject is in focus, NEVER let sharp foreground subject colors bleed into background blur!
                    float occWeight;
                    if (focusOnForeground) {
                        occWeight = (1.0f - sAlpha) * (1.0f - sAlpha) + 0.015f;
                    } else {
                        // When refocused on background, allow natural foreground out-of-focus bleed
                        occWeight = (sDepth < targetDepth + 0.12f) ? 1.0f : 0.35f;
                    }

                    uint32_t sp = srcPx[sy * w + sx];
                    float sr = static_cast<float>(sp & 0xFF);
                    float sg = static_cast<float>((sp >> 8) & 0xFF);
                    float sb = static_cast<float>((sp >> 16) & 0xFF);

                    // Optical bokeh kernel profile:
                    // Style 0 (Natural Optical): crisp flat circular disc + realistic specular light balls
                    // Style 1 (Leica Noctilux): bright soap-bubble rim + cat's eye swirl
                    // Style 2 (Creamy Studio): Gaussian-weighted ultra-creamy smooth falloff
                    float radialProfile = 1.0f;
                    if (bokehStyle == 1) {
                        radialProfile = 0.72f + 0.45f * tapR[t] * tapR[t];
                    } else if (bokehStyle == 2) {
                        radialProfile = std::exp(-1.55f * tapR[t] * tapR[t]);
                    }

                    float luma = (0.299f * sr + 0.587f * sg + 0.114f * sb) * (1.0f / 255.0f);
                    float specularGain = (bokehStyle == 2) ? 1.4f : 2.8f;
                    float specBoost = 1.0f + (luma > 0.70f ? std::pow((luma - 0.70f) / 0.30f, 2.0f) * specularGain : 0.0f);

                    float wt = occWeight * radialProfile * specBoost;
                    bgSumR += sr * wt;
                    bgSumG += sg * wt;
                    bgSumB += sb * wt;
                    bgSumW += wt;
                }

                float bgR = bgSumR / std::max(0.001f, bgSumW);
                float bgG = bgSumG / std::max(0.001f, bgSumW);
                float bgB = bgSumB / std::max(0.001f, bgSumW);

                float outR, outG, outB;
                if (focusOnForeground && alpha > 0.02f) {
                    // Foreground Color Decontamination on wispy flying hair strands (0.02 < alpha < 0.95):
                    // Removes unblurred background color spill from semi-transparent hair pixels before compositing!
                    float decontam = (alpha < 0.90f) ? (1.0f - alpha) * 0.25f : 0.0f;
                    float cleanFgR = clampf(fgR + (fgR - bgR) * decontam, 0.0f, 255.0f);
                    float cleanFgG = clampf(fgG + (fgG - bgG) * decontam, 0.0f, 255.0f);
                    float cleanFgB = clampf(fgB + (fgB - bgB) * decontam, 0.0f, 255.0f);

                    outR = cleanFgR * alpha + bgR * (1.0f - alpha);
                    outG = cleanFgG * alpha + bgG * (1.0f - alpha);
                    outB = cleanFgB * alpha + bgB * (1.0f - alpha);
                } else {
                    outR = bgR;
                    outG = bgG;
                    outB = bgB;
                }

                outPx[idx] = (0xFFu << 24) |
                             (static_cast<uint32_t>(toByte(outB)) << 16) |
                             (static_cast<uint32_t>(toByte(outG)) << 8) |
                             static_cast<uint32_t>(toByte(outR));
            }
        }
    });

    AndroidBitmap_unlockPixels(env, cleanSharpBitmap);
    AndroidBitmap_unlockPixels(env, depthAlphaBitmap);
    AndroidBitmap_unlockPixels(env, outputBitmap);
    return JNI_TRUE;
}

// Legacy 1-call portrait compatibility wrapper (delegates to the new v4 engine)
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeProcessPortrait8Frame(
        JNIEnv* env,
        jobject thiz,
        jobjectArray hiResFrames,
        jobjectArray depthFrames,
        jfloatArray maskData,
        jint maskWidth,
        jint maskHeight,
        jobject outputBitmap,
        jfloat fStop) {
    // Kept for backward binary compatibility; v4 ViewModel uses nativeBuildPortrait8FrameMaps + nativeRenderPortraitBokeh.
    jfloatArray emptyDiopters = env->NewFloatArray(0);
    jboolean ok = Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeBuildPortrait8FrameMaps(
        env, thiz, hiResFrames, depthFrames, emptyDiopters, 1.0f,
        maskData, maskWidth, maskHeight, (maskWidth > 2) ? JNI_TRUE : JNI_FALSE,
        0.5f, 0.5f, outputBitmap, outputBitmap
    );
    env->DeleteLocalRef(emptyDiopters);
    return ok;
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


// =============================================================================
// PART 5: TRUE NIGHT MODE (12-16 FRAME TEMPORAL NOISE REDUCTION + CHROMA DENOISE)
// =============================================================================
JNIEXPORT jlong JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeCreateNightSession(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jint outWidth,
        jint outHeight) {
    if (outWidth <= 0 || outHeight <= 0) return 0L;
    auto* session = new (std::nothrow) NightStackSession();
    if (!session) return 0L;
    if (!session->init(outWidth, outHeight)) {
        delete session;
        return 0L;
    }
    LOGI("Created NightStackSession: %dx%d", outWidth, outHeight);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeAccumulateNightFrame(
        JNIEnv* env,
        jobject /* thiz */,
        jlong sessionHandle,
        jobject frameBitmap,
        jfloat shiftX,
        jfloat shiftY,
        jfloat exposureRatio,
        jboolean isReference) {

    auto* s = reinterpret_cast<NightStackSession*>(sessionHandle);
    if (!s) return JNI_FALSE;

    AndroidBitmapInfo srcInfo{};
    if (AndroidBitmap_getInfo(env, frameBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    void* srcRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, frameBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;

    const auto* srcPx = static_cast<const uint32_t*>(srcRaw);
    const int srcW = static_cast<int>(srcInfo.width);
    const int srcH = static_cast<int>(srcInfo.height);
    const int outW = s->outW;
    const int outH = s->outH;
    const float scaleX = static_cast<float>(srcW) / static_cast<float>(outW);
    const float scaleY = static_cast<float>(srcH) / static_cast<float>(outH);
    const bool isRef = (isReference == JNI_TRUE);
    const float safeRatio = clampf(exposureRatio, 0.10f, 6.0f);
    const GammaLuts& luts = getGammaLuts();

    if (isRef) {
        parallelForRows(outH, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                float sy = (static_cast<float>(y) + 0.5f) * scaleY - 0.5f;
                size_t row = static_cast<size_t>(y) * outW;
                for (int x = 0; x < outW; ++x) {
                    float sx = (static_cast<float>(x) + 0.5f) * scaleX - 0.5f;
                    float r, g, b;
                    sampleBilinearRgba(srcPx, srcW, srcH, sx, sy, r, g, b);
                    size_t idx = row + x;
                    s->refR[idx] = toByte(r);
                    s->refG[idx] = toByte(g);
                    s->refB[idx] = toByte(b);
                }
            }
        });
        s->hasReference = true;
    }

    const bool isHighlightGuard = (safeRatio < 0.70f);

    parallelForRows(outH, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float sy = (static_cast<float>(y) + 0.5f) * scaleY - 0.5f + shiftY;
            size_t row = static_cast<size_t>(y) * outW;
            for (int x = 0; x < outW; ++x) {
                float sx = (static_cast<float>(x) + 0.5f) * scaleX - 0.5f + shiftX;
                float r, g, b;
                sampleBilinearRgba(srcPx, srcW, srcH, sx, sy, r, g, b);

                size_t idx = row + x;
                uint8_t br = toByte(r);
                uint8_t bg = toByte(g);
                uint8_t bb = toByte(b);

                float linR = luts.srgbToLin[br];
                float linG = luts.srgbToLin[bg];
                float linB = luts.srgbToLin[bb];
                float curMax = std::max(r, std::max(g, b));

                if (isHighlightGuard) {
                    // Short -2EV Highlight-Guard frame: ONLY rescues blown streetlamps/neon signs
                    // so it never adds dark shadow noise!
                    if (s->hasReference) {
                        uint8_t rr = s->refR[idx];
                        uint8_t rg = s->refG[idx];
                        uint8_t rb = s->refB[idx];
                        float refMax = static_cast<float>(std::max(rr, std::max(rg, rb)));
                        if (refMax > 215.0f && curMax < 245.0f) {
                            float blendMask = clampf((refMax - 215.0f) / 38.0f, 0.0f, 1.0f);
                            // Pull true unclipped neon/lamp color back into linear headroom
                            float w = blendMask * 5.5f;
                            s->sumLinR[idx] += linR * w;
                            s->sumLinG[idx] += linG * w;
                            s->sumLinB[idx] += linB * w;
                            s->sumWeight[idx] += w;
                        }
                    }
                    continue;
                }

                // Normal long-exposure night frame: aggressive shadow temporal averaging + motion anti-ghosting
                float wTemporal = 1.0f;
                if (s->hasReference && !isRef) {
                    uint8_t rr = s->refR[idx];
                    uint8_t rg = s->refG[idx];
                    uint8_t rb = s->refB[idx];
                    float refLuma = 0.299f * rr + 0.587f * rg + 0.114f * rb;
                    float diff = (std::fabs(r - rr) + std::fabs(g - rg) + std::fabs(b - rb)) * 0.333333f;

                    // Wider sigma in dark shadows (crushes high-ISO grain), tighter in bright areas (stops ghosting!)
                    float sigma = (refLuma < 45.0f) ? 32.0f : 18.0f;
                    wTemporal = std::exp(-(diff * diff) / (2.0f * sigma * sigma));
                    // Reject blown highlights slightly so highlight-guard frames win cleanly
                    if (curMax > 246.0f) wTemporal *= 0.35f;
                } else if (isRef) {
                    wTemporal = (curMax > 246.0f) ? 0.45f : 1.15f;
                }

                s->sumLinR[idx] += linR * wTemporal;
                s->sumLinG[idx] += linG * wTemporal;
                s->sumLinB[idx] += linB * wTemporal;
                s->sumWeight[idx] += wTemporal;
            }
        }
    });

    s->accumulatedFrames++;
    AndroidBitmap_unlockPixels(env, frameBitmap);
    LOGI("NightStack accumulated #%d (ratio=%.2f, guard=%d)", s->accumulatedFrames, safeRatio, isHighlightGuard ? 1 : 0);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeFinalizeNightSession(
        JNIEnv* env,
        jobject /* thiz */,
        jlong sessionHandle,
        jobject outputBitmap,
        jfloat shadowLift,
        jfloat chromaDenoiseStrength) {

    auto* s = reinterpret_cast<NightStackSession*>(sessionHandle);
    if (!s || s->accumulatedFrames <= 0) return JNI_FALSE;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (static_cast<int>(outInfo.width) != s->outW || static_cast<int>(outInfo.height) != s->outH) return JNI_FALSE;

    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, outputBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    auto* outPx = static_cast<uint32_t*>(outRaw);

    const int w = s->outW;
    const int h = s->outH;
    const int n = w * h;
    const float liftAmt = clampf(shadowLift, 0.0f, 1.0f);
    const float chromaAmt = clampf(chromaDenoiseStrength, 0.0f, 1.0f);

    // Step 1: Resolve linear average -> Adaptive Night Tone Mapping (lifts shadows, protects pitch-black sky & highlights)
    std::vector<float> yCh(n), cbCh(n), crCh(n);

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int i = row + x;
                float invW = 1.0f / std::max(1e-4f, s->sumWeight[i]);
                float lr = clampf(s->sumLinR[i] * invW, 0.0f, 2.0f);
                float lg = clampf(s->sumLinG[i] * invW, 0.0f, 2.0f);
                float lb = clampf(s->sumLinB[i] * invW, 0.0f, 2.0f);

                // Linear-light night shadow lift with smooth highlight shoulder (Reinhard-like roll-off)
                float linLuma = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb;
                // Keep ultra-dark black floor (night sky) clean while lifting dim buildings/streets!
                float skyGate = clampf((linLuma - 0.0025f) / 0.015f, 0.25f, 1.0f);
                float gain = 1.0f + liftAmt * 1.45f * skyGate * std::pow(clampf(1.0f - linLuma, 0.0f, 1.0f), 2.4f);

                // Soft highlight compression prevents harsh white clipping around streetlamps
                auto compress = [&](float c) -> float {
                    float lifted = c * gain;
                    float mapped = lifted / (1.0f + lifted * 0.16f);
                    return std::pow(clampf(mapped, 0.0f, 1.0f), 1.0f / 2.2f) * 255.0f;
                };

                float sr = compress(lr);
                float sg = compress(lg);
                float sb = compress(lb);

                // Convert to YCbCr so we can nuke purple/green night chroma blotches while keeping edges sharp!
                yCh[i]  =  0.299f * sr + 0.587f * sg + 0.114f * sb;
                cbCh[i] = -0.168736f * sr - 0.331264f * sg + 0.5f * sb;
                crCh[i] =  0.5f * sr - 0.418688f * sg - 0.081312f * sb;
            }
        }
    });

    // Step 2: Spatial Chroma Denoising (smooths Cb/Cr color noise aggressively in dark shadows, never blurs Y sharpness!)
    std::vector<float> smoothCb, smoothCr;
    int chromaRadius = std::max(2, std::min(6, w / 420));
    boxBlurFloat(cbCh, smoothCb, w, h, chromaRadius);
    boxBlurFloat(crCh, smoothCr, w, h, chromaRadius);

    // Step 3: Noise-Gated Y Micro-Detail Sharpening + Shadow Chroma Blend -> Final Night Photo
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int ym = std::max(0, y - 1);
            int yp = std::min(h - 1, y + 1);
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int xm = std::max(0, x - 1);
                int xp = std::min(w - 1, x + 1);
                int i = row + x;

                float yc = yCh[i];
                // 3x3 Shadow-Adaptive Edge-Preserving Bilateral Luma Denoise:
                // Smooths high-ISO grain in dark flat regions when zoomed in,
                // while preserving pinpoint stars and sharp architectural edges!
                float yClean = yc;
                if (yc < 78.0f) {
                    float rangeSigma = (yc < 32.0f) ? 14.0f : 9.5f;
                    float invTwoRangeSq = 1.0f / (2.0f * rangeSigma * rangeSigma);
                    float bSum = yc * 2.0f;
                    float bW = 2.0f;
                    const int nyArr[3] = { ym, y, yp };
                    const int nxArr[3] = { xm, x, xp };
                    for (int ky = 0; ky < 3; ++ky) {
                        int nRow = nyArr[ky] * w;
                        for (int kx = 0; kx < 3; ++kx) {
                            if (ky == 1 && kx == 1) continue;
                            float yn = yCh[nRow + nxArr[kx]];
                            float dy = yn - yc;
                            float wt = std::exp(-(dy * dy) * invTwoRangeSq);
                            bSum += yn * wt;
                            bW += wt;
                        }
                    }
                    float shadowBlend = clampf((78.0f - yc) / 56.0f, 0.0f, 1.0f) * chromaAmt;
                    yClean = yc * (1.0f - shadowBlend) + (bSum / bW) * shadowBlend;
                }

                float yBlur = (
                    yCh[ym * w + xm] + 2.0f * yCh[ym * w + x] + yCh[ym * w + xp] +
                    2.0f * yCh[row + xm] + 4.0f * yClean + 2.0f * yCh[row + xp] +
                    yCh[yp * w + xm] + 2.0f * yCh[yp * w + x] + yCh[yp * w + xp]
                ) * (1.0f / 16.0f);
                float detail = yClean - yBlur;
                // Strong noise gate in dark skies, crisp local detail on lit architecture/streets
                float gate = clampf((yClean - 24.0f) / 44.0f, 0.0f, 1.0f);
                if (std::fabs(detail) < 2.6f) detail *= 0.20f;
                float finalY = clampf(yClean + detail * (0.62f * gate), 0.0f, 255.0f);

                // Stronger chroma denoise in shadows, preserve crisp saturated neon signs in highlights
                float darkWeight = clampf(1.0f - (yc / 150.0f), 0.25f, 1.0f) * chromaAmt;
                float finalCb = cbCh[i] * (1.0f - darkWeight) + smoothCb[i] * darkWeight;
                float finalCr = crCh[i] * (1.0f - darkWeight) + smoothCr[i] * darkWeight;

                // Subtle shadow desaturation prevents purple/green cast in near-black skies
                float satKeep = clampf((yc - 6.0f) / 26.0f, 0.35f, 1.08f);
                finalCb *= satKeep;
                finalCr *= satKeep;

                float r = finalY + 1.402f * finalCr;
                float g = finalY - 0.344136f * finalCb - 0.714136f * finalCr;
                float b = finalY + 1.772f * finalCb;

                outPx[i] = (0xFFu << 24) |
                           (static_cast<uint32_t>(toByte(b)) << 16) |
                           (static_cast<uint32_t>(toByte(g)) << 8) |
                           static_cast<uint32_t>(toByte(r));
            }
        }
    });

    AndroidBitmap_unlockPixels(env, outputBitmap);
    LOGI("Finalized NightStackSession (%dx%d) from %d frames", w, h, s->accumulatedFrames);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeDestroyNightSession(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong sessionHandle) {
    auto* s = reinterpret_cast<NightStackSession*>(sessionHandle);
    delete s;
}

// =============================================================================
// PART 5: ULTRA HDR GAINMAP GENERATOR (1/4-RES SMOOTH LINEAR HEADROOM MAP)
// Produces a clean, halo-free luminance gainmap so skies, lamps, neon & specular
// reflections genuinely glow on Android 14+ HDR OLED screens!
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeGenerateUltraHdrGainmap(
        JNIEnv* env,
        jobject /* thiz */,
        jobject sdrBitmap,
        jobject outGainmapBitmap,
        jfloat highlightBoostScale) {

    AndroidBitmapInfo srcInfo{}, gmInfo{};
    if (AndroidBitmap_getInfo(env, sdrBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, outGainmapBitmap, &gmInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    void* srcRaw = nullptr;
    void* gmRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, sdrBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, outGainmapBitmap, &gmRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, sdrBitmap);
        return JNI_FALSE;
    }

    const auto* srcPx = static_cast<const uint32_t*>(srcRaw);
    auto* gmPx = static_cast<uint32_t*>(gmRaw);

    const int sw = static_cast<int>(srcInfo.width);
    const int sh = static_cast<int>(srcInfo.height);
    const int gw = static_cast<int>(gmInfo.width);
    const int gh = static_cast<int>(gmInfo.height);
    const float boost = clampf(highlightBoostScale, 0.3f, 1.5f);
    const GammaLuts& luts = getGammaLuts();

    std::vector<float> rawGain(gw * gh, 0.0f);
    const float sxScale = static_cast<float>(sw) / static_cast<float>(std::max(1, gw));
    const float syScale = static_cast<float>(sh) / static_cast<float>(std::max(1, gh));

    // Step 1: Compute per-block highlight luminance headroom (only lifts bright highlights >= 0.42 linear!)
    parallelForRows(gh, [&](int yStart, int yEnd) {
        for (int gy = yStart; gy < yEnd; ++gy) {
            int sy = std::max(0, std::min(sh - 1, static_cast<int>((gy + 0.5f) * syScale)));
            int gRow = gy * gw;
            for (int gx = 0; gx < gw; ++gx) {
                int sx = std::max(0, std::min(sw - 1, static_cast<int>((gx + 0.5f) * sxScale)));
                uint32_t p = srcPx[sy * sw + sx];
                float lr = luts.srgbToLin[p & 0xFF];
                float lg = luts.srgbToLin[(p >> 8) & 0xFF];
                float lb = luts.srgbToLin[(p >> 16) & 0xFF];

                float linLuma = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb;
                float peakCh = std::max(lr, std::max(lg, lb));
                float energy = 0.65f * linLuma + 0.35f * peakCh;

                // Smooth perceptual ramp: shadows/midtones stay at 0.0 (1.0x SDR),
                // bright skies, sunlight & neon signs smoothly climb to 1.0 (full 4.0x HDR OLED boost!)
                float t = clampf((energy - 0.36f) / 0.64f, 0.0f, 1.0f);
                float smooth = t * t * (3.0f - 2.0f * t);
                rawGain[gRow + gx] = clampf(smooth * boost, 0.0f, 1.0f);
            }
        }
    });

    // Step 2: Soft edge-friendly blur on the 1/4-res gainmap so HDR transitions look natural with zero ringing
    std::vector<float> smoothGain;
    int blurR = std::max(2, std::min(6, gw / 180));
    boxBlurFloat(rawGain, smoothGain, gw, gh, blurR);

    const bool isAlpha8 = (gmInfo.format == ANDROID_BITMAP_FORMAT_A_8);
    if (isAlpha8) {
        auto* gmAlpha = static_cast<uint8_t*>(gmRaw);
        for (int i = 0; i < gw * gh; ++i) {
            gmAlpha[i] = toByte(smoothGain[i] * 255.0f);
        }
    } else {
        for (int i = 0; i < gw * gh; ++i) {
            uint8_t v = toByte(smoothGain[i] * 255.0f);
            gmPx[i] = (0xFFu << 24) | (static_cast<uint32_t>(v) << 16) | (static_cast<uint32_t>(v) << 8) | static_cast<uint32_t>(v);
        }
    }

    AndroidBitmap_unlockPixels(env, sdrBitmap);
    AndroidBitmap_unlockPixels(env, outGainmapBitmap);
    LOGI("Generated Ultra HDR Gainmap: %dx%d (A8=%d)", gw, gh, isAlpha8 ? 1 : 0);
    return JNI_TRUE;
}



// =============================================================================
// PART 8: GALLERY PORTRAIT STUDIO — MANUAL BLUR/SHARP + PERSON DETECTION ENGINE
// Takes ANY gallery photo (srcBitmap) and the user's painted + person-detected
// maskBitmap (Red channel: 255 = Keep Sharp, 0 = Add Blur), applies optional
// feathering and 3-Channel RGB Color-Guided Edge Matting so hair & silhouettes
// stay razor-sharp, and packs the result into outDepthAlphaBitmap (R=Alpha,
// G=Continuous Depth, B=Coarse Mask) for our 44-tap Optical Bokeh Renderer!
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeBuildManualPortraitDepthMap(
        JNIEnv* env,
        jobject /* thiz */,
        jobject srcBitmap,
        jobject maskBitmap,
        jobject outDepthAlphaBitmap,
        jfloat featherStrength,
        jboolean edgeAwareMatting) {

    AndroidBitmapInfo srcInfo{}, maskInfo{}, outInfo{};
    if (AndroidBitmap_getInfo(env, srcBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, maskBitmap, &maskInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, outDepthAlphaBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    const int w = static_cast<int>(outInfo.width);
    const int h = static_cast<int>(outInfo.height);
    const int mw = static_cast<int>(maskInfo.width);
    const int mh = static_cast<int>(maskInfo.height);
    if (static_cast<int>(srcInfo.width) != w || static_cast<int>(srcInfo.height) != h || mw <= 1 || mh <= 1) {
        return JNI_FALSE;
    }

    void* srcRaw = nullptr;
    void* maskRaw = nullptr;
    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, srcBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, maskBitmap, &maskRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, srcBitmap);
        return JNI_FALSE;
    }
    if (AndroidBitmap_lockPixels(env, outDepthAlphaBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, srcBitmap);
        AndroidBitmap_unlockPixels(env, maskBitmap);
        return JNI_FALSE;
    }

    const auto* srcPx = static_cast<const uint32_t*>(srcRaw);
    const auto* maskPx = static_cast<const uint32_t*>(maskRaw);
    auto* outPx = static_cast<uint32_t*>(outRaw);
    const int totalPx = w * h;

    // Step 1: Bilinearly upsample user/AI mask (Red channel 0..255 -> 0.0..1.0)
    std::vector<float> coarseMask(totalPx, 1.0f);
    const float mxScale = static_cast<float>(mw - 1) / static_cast<float>(std::max(1, w - 1));
    const float myScale = static_cast<float>(mh - 1) / static_cast<float>(std::max(1, h - 1));

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float fy = static_cast<float>(y) * myScale;
            int y0 = static_cast<int>(fy);
            int y1 = std::min(y0 + 1, mh - 1);
            float wy = fy - y0;
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                float fx = static_cast<float>(x) * mxScale;
                int x0 = static_cast<int>(fx);
                int x1 = std::min(x0 + 1, mw - 1);
                float wx = fx - x0;

                float m00 = static_cast<float>(maskPx[y0 * mw + x0] & 0xFF) * (1.0f / 255.0f);
                float m10 = static_cast<float>(maskPx[y0 * mw + x1] & 0xFF) * (1.0f / 255.0f);
                float m01 = static_cast<float>(maskPx[y1 * mw + x0] & 0xFF) * (1.0f / 255.0f);
                float m11 = static_cast<float>(maskPx[y1 * mw + x1] & 0xFF) * (1.0f / 255.0f);

                coarseMask[row + x] =
                    m00 * (1.0f - wx) * (1.0f - wy) + m10 * wx * (1.0f - wy) +
                    m01 * (1.0f - wx) * wy + m11 * wx * wy;
            }
        }
    });

    // Step 2: Optional smooth feathering around brush strokes
    std::vector<float> featheredMask;
    int featherRadius = static_cast<int>(std::lround(clampf(featherStrength, 0.0f, 1.0f) * std::max(4.0f, static_cast<float>(std::max(w, h)) * 0.014f)));
    if (featherRadius >= 1) {
        boxBlurFloat(coarseMask, featheredMask, w, h, featherRadius);
    } else {
        featheredMask = coarseMask;
    }

    // Step 3: Optional 3-Channel RGB Color-Guided Edge Matting (snaps mask cleanly to hair & object edges!)
    std::vector<float> finalAlpha;
    if (edgeAwareMatting == JNI_TRUE) {
        std::vector<float> guideR(totalPx), guideG(totalPx), guideB(totalPx);
        parallelForRows(h, [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                int row = y * w;
                for (int x = 0; x < w; ++x) {
                    int i = row + x;
                    uint32_t p = srcPx[i];
                    guideR[i] = static_cast<float>(p & 0xFF) * (1.0f / 255.0f);
                    guideG[i] = static_cast<float>((p >> 8) & 0xFF) * (1.0f / 255.0f);
                    guideB[i] = static_cast<float>((p >> 16) & 0xFF) * (1.0f / 255.0f);
                }
            }
        });
        int guideRRad = std::max(6, std::min(18, std::max(w, h) / 90));
        colorGuidedFilterAlpha(guideR, guideG, guideB, featheredMask, finalAlpha, w, h, guideRRad, 0.0012f);
    } else {
        finalAlpha = featheredMask;
    }

    // Step 4: Pack into outDepthAlphaBitmap (R = Sharp Alpha Matte, G = Optical Depth, B = Core Mask)
    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int i = row + x;
                float a = clampf(finalAlpha[i], 0.0f, 1.0f);
                // Smooth optical depth: sharp regions sit at 0.04, blurred regions transition smoothly to 0.94
                float depth = 0.04f + (1.0f - a) * 0.90f;
                uint8_t rByte = toByte(a * 255.0f);
                uint8_t gByte = toByte(depth * 255.0f);
                uint8_t bByte = toByte(clampf(coarseMask[i], 0.0f, 1.0f) * 255.0f);

                outPx[i] = (0xFFu << 24) |
                           (static_cast<uint32_t>(bByte) << 16) |
                           (static_cast<uint32_t>(gByte) << 8) |
                           static_cast<uint32_t>(rByte);
            }
        }
    });

    AndroidBitmap_unlockPixels(env, srcBitmap);
    AndroidBitmap_unlockPixels(env, maskBitmap);
    AndroidBitmap_unlockPixels(env, outDepthAlphaBitmap);
    LOGI("Built Manual Portrait Studio DepthMap (%dx%d, feather=%d, edgeMatte=%d)",
         w, h, featherRadius, edgeAwareMatting == JNI_TRUE ? 1 : 0);
    return JNI_TRUE;
}


// =============================================================================
// PART 12: MULTI-THREADED C++17 TRILINEAR .CUBE 3D LUT ENGINE
// Applies any standard Adobe 3D .cube LUT (17^3, 33^3, 65^3) at full resolution
// across all CPU cores with exact trilinear interpolation and blend strength!
// =============================================================================
JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeApplyCube3dLut(
        JNIEnv* env,
        jobject /* thiz */,
        jobject srcBitmap,
        jobject dstBitmap,
        jfloatArray lutData,
        jint lutSize,
        jfloat strength) {

    const int n = static_cast<int>(lutSize);
    if (n < 2 || n > 65 || lutData == nullptr) return JNI_FALSE;
    const jsize expectedLen = n * n * n * 3;
    if (env->GetArrayLength(lutData) < expectedLen) return JNI_FALSE;

    AndroidBitmapInfo srcInfo{}, dstInfo{};
    if (AndroidBitmap_getInfo(env, srcBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dstBitmap, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    const int w = static_cast<int>(srcInfo.width);
    const int h = static_cast<int>(srcInfo.height);
    if (static_cast<int>(dstInfo.width) != w || static_cast<int>(dstInfo.height) != h) {
        return JNI_FALSE;
    }

    void* srcRaw = nullptr;
    void* dstRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, srcBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, dstBitmap, &dstRaw) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, srcBitmap);
        return JNI_FALSE;
    }

    jfloat* lut = env->GetFloatArrayElements(lutData, nullptr);
    if (!lut) {
        AndroidBitmap_unlockPixels(env, srcBitmap);
        AndroidBitmap_unlockPixels(env, dstBitmap);
        return JNI_FALSE;
    }

    const auto* src = static_cast<const uint32_t*>(srcRaw);
    auto* dst = static_cast<uint32_t*>(dstRaw);
    const float blend = clampf(strength, 0.0f, 1.0f);
    const float invBlend = 1.0f - blend;
    const float scale = static_cast<float>(n - 1) * (1.0f / 255.0f);
    const int maxI = n - 1;
    const int nSq = n * n;

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            int row = y * w;
            for (int x = 0; x < w; ++x) {
                int idx = row + x;
                uint32_t px = src[idx];
                float rIn = static_cast<float>(px & 0xFF);
                float gIn = static_cast<float>((px >> 8) & 0xFF);
                float bIn = static_cast<float>((px >> 16) & 0xFF);

                float fr = clampf(rIn * scale, 0.0f, static_cast<float>(maxI));
                float fg = clampf(gIn * scale, 0.0f, static_cast<float>(maxI));
                float fb = clampf(bIn * scale, 0.0f, static_cast<float>(maxI));

                int r0 = static_cast<int>(fr);
                int g0 = static_cast<int>(fg);
                int b0 = static_cast<int>(fb);
                int r1 = std::min(r0 + 1, maxI);
                int g1 = std::min(g0 + 1, maxI);
                int b1 = std::min(b0 + 1, maxI);

                float dr = fr - r0;
                float dg = fg - g0;
                float db = fb - b0;
                float odr = 1.0f - dr;
                float odg = 1.0f - dg;
                float odb = 1.0f - db;

                int i000 = (b0 * nSq + g0 * n + r0) * 3;
                int i100 = (b0 * nSq + g0 * n + r1) * 3;
                int i010 = (b0 * nSq + g1 * n + r0) * 3;
                int i110 = (b0 * nSq + g1 * n + r1) * 3;
                int i001 = (b1 * nSq + g0 * n + r0) * 3;
                int i101 = (b1 * nSq + g0 * n + r1) * 3;
                int i011 = (b1 * nSq + g1 * n + r0) * 3;
                int i111 = (b1 * nSq + g1 * n + r1) * 3;

                float outC[3];
                for (int c = 0; c < 3; ++c) {
                    float c00 = lut[i000 + c] * odr + lut[i100 + c] * dr;
                    float c10 = lut[i010 + c] * odr + lut[i110 + c] * dr;
                    float c01 = lut[i001 + c] * odr + lut[i101 + c] * dr;
                    float c11 = lut[i011 + c] * odr + lut[i111 + c] * dr;
                    float c0 = c00 * odg + c10 * dg;
                    float c1 = c01 * odg + c11 * dg;
                    outC[c] = (c0 * odb + c1 * db) * 255.0f;
                }

                float rOut = rIn * invBlend + outC[0] * blend;
                float gOut = gIn * invBlend + outC[1] * blend;
                float bOut = bIn * invBlend + outC[2] * blend;

                dst[idx] = (px & 0xFF000000u) |
                           (static_cast<uint32_t>(toByte(bOut)) << 16) |
                           (static_cast<uint32_t>(toByte(gOut)) << 8) |
                           static_cast<uint32_t>(toByte(rOut));
            }
        }
    });

    env->ReleaseFloatArrayElements(lutData, lut, JNI_ABORT);
    AndroidBitmap_unlockPixels(env, srcBitmap);
    AndroidBitmap_unlockPixels(env, dstBitmap);
    LOGI("Applied C++17 Trilinear .cube 3D LUT (%d^3, strength=%.2f) to %dx%d", n, blend, w, h);
    return JNI_TRUE;
}



// =============================================================================
// PART 15: STREAMING LONG-EXPOSURE ND SIMULATOR & LIGHT-TRAILS JNI EXPORTS
// =============================================================================
JNIEXPORT jlong JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeCreateLongExpSession(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jint outWidth,
        jint outHeight,
        jint mode) {
    if (outWidth <= 0 || outHeight <= 0) return 0L;
    auto* s = new (std::nothrow) LongExpSession();
    if (!s || !s->init(outWidth, outHeight, mode)) {
        delete s;
        return 0L;
    }
    LOGI("Created LongExpSession %dx%d mode=%d", outWidth, outHeight, mode);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeAccumulateLongExpFrame(
        JNIEnv* env,
        jobject /* thiz */,
        jlong sessionHandle,
        jobject frameBitmap,
        jfloat shiftX,
        jfloat shiftY) {
    auto* s = reinterpret_cast<LongExpSession*>(sessionHandle);
    if (!s) return JNI_FALSE;

    AndroidBitmapInfo srcInfo{};
    if (AndroidBitmap_getInfo(env, frameBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    void* srcRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, frameBitmap, &srcRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;

    const auto* srcPx = static_cast<const uint32_t*>(srcRaw);
    const int srcW = static_cast<int>(srcInfo.width);
    const int srcH = static_cast<int>(srcInfo.height);
    const int outW = s->outW;
    const int outH = s->outH;
    const float scaleX = static_cast<float>(srcW) / static_cast<float>(outW);
    const float scaleY = static_cast<float>(srcH) / static_cast<float>(outH);
    const bool isTrails = (s->mode == 1);

    parallelForRows(outH, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            float sy = (static_cast<float>(y) + 0.5f) * scaleY - 0.5f + shiftY;
            size_t row = static_cast<size_t>(y) * outW;
            for (int x = 0; x < outW; ++x) {
                float sx = (static_cast<float>(x) + 0.5f) * scaleX - 0.5f + shiftX;
                float r, g, b;
                sampleBilinearRgba(srcPx, srcW, srcH, sx, sy, r, g, b);
                size_t idx = row + x;

                s->sumR[idx] += r;
                s->sumG[idx] += g;
                s->sumB[idx] += b;

                if (isTrails) {
                    // Peak-luminance Lighten blend preserves vivid red taillights & golden headlights!
                    float luma = 0.299f * r + 0.587f * g + 0.114f * b;
                    float peakCh = std::max(r, std::max(g, b));
                    float energy = 0.65f * luma + 0.35f * peakCh;
                    if (energy > s->peakLuma[idx]) {
                        s->peakLuma[idx] = energy;
                        s->peakR[idx] = r;
                        s->peakG[idx] = g;
                        s->peakB[idx] = b;
                    }
                }
            }
        }
    });

    s->frameCount++;
    AndroidBitmap_unlockPixels(env, frameBitmap);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeFinalizeLongExpSession(
        JNIEnv* env,
        jobject /* thiz */,
        jlong sessionHandle,
        jobject outputBitmap,
        jfloat trailGlowBoost) {
    auto* s = reinterpret_cast<LongExpSession*>(sessionHandle);
    if (!s || s->frameCount <= 0) return JNI_FALSE;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outputBitmap, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (static_cast<int>(outInfo.width) != s->outW || static_cast<int>(outInfo.height) != s->outH) return JNI_FALSE;

    void* outRaw = nullptr;
    if (AndroidBitmap_lockPixels(env, outputBitmap, &outRaw) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    auto* outPx = static_cast<uint32_t*>(outRaw);

    const int w = s->outW;
    const int h = s->outH;
    const float invN = 1.0f / static_cast<float>(s->frameCount);
    const bool isTrails = (s->mode == 1);
    const float boost = clampf(trailGlowBoost, 0.0f, 1.5f);

    parallelForRows(h, [&](int yStart, int yEnd) {
        for (int y = yStart; y < yEnd; ++y) {
            size_t row = static_cast<size_t>(y) * w;
            for (int x = 0; x < w; ++x) {
                size_t idx = row + x;
                float avgR = s->sumR[idx] * invN;
                float avgG = s->sumG[idx] * invN;
                float avgB = s->sumB[idx] * invN;

                float r = avgR;
                float g = avgG;
                float b = avgB;

                if (isTrails) {
                    float avgLuma = 0.299f * avgR + 0.587f * avgG + 0.114f * avgB;
                    float pkEnergy = s->peakLuma[idx];
                    // Only blend peaks that rise clearly above the temporal-averaged background
                    // so dark night skies stay silky & noise-free while light trails glow brightly!
                    float diff = pkEnergy - avgLuma;
                    float trailMask = clampf((diff - 18.0f) / 68.0f, 0.0f, 1.0f);
                    trailMask = trailMask * trailMask * (3.0f - 2.0f * trailMask);
                    float glow = 1.0f + 0.14f * boost * trailMask;
                    r = (avgR * (1.0f - trailMask) + s->peakR[idx] * trailMask) * glow;
                    g = (avgG * (1.0f - trailMask) + s->peakG[idx] * trailMask) * glow;
                    b = (avgB * (1.0f - trailMask) + s->peakB[idx] * trailMask) * glow;
                } else {
                    // Subtle filmic micro-contrast polish for Silky Water ND stack
                    float l = (0.299f * r + 0.587f * g + 0.114f * b) / 255.0f;
                    float sCurve = l * l * (3.0f - 2.0f * l);
                    float targetL = l + (sCurve - l) * 0.16f;
                    float ratio = targetL / std::max(0.004f, l);
                    r *= ratio;
                    g *= ratio;
                    b *= ratio;
                }

                outPx[idx] = (0xFFu << 24) |
                             (static_cast<uint32_t>(toByte(b)) << 16) |
                             (static_cast<uint32_t>(toByte(g)) << 8) |
                             static_cast<uint32_t>(toByte(r));
            }
        }
    });

    AndroidBitmap_unlockPixels(env, outputBitmap);
    LOGI("Finalized LongExpSession %dx%d (%d frames, mode=%d)", w, h, s->frameCount, s->mode);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_luminapro_camera_nativebridge_NativeImageEngine_nativeDestroyLongExpSession(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong sessionHandle) {
    auto* s = reinterpret_cast<LongExpSession*>(sessionHandle);
    delete s;
}

} // extern "C"
