package com.luminapro.camera.gpu

import android.content.Context
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.luminapro.camera.model.ColorGradeParams
import com.luminapro.camera.model.ColorProfile
import kotlin.math.abs

/**
 * Part 11: Hardware-Accelerated Media3 GlEffect that matches our live OpenGL ES 3.0
 * Video LUT Studio and C++17 Photo Grading Engine 1:1 during MP4 export.
 */
@UnstableApi
class LuminaVideoGradeEffect(
    private val params: ColorGradeParams,
    private val applyLogToRec709: Boolean,
    private val customLut: CubeLutData? = null,
    private val anamorphicFactor: Float = 1.0f
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return LuminaVideoGradeShaderProgram(useHdr, params, applyLogToRec709, customLut, anamorphicFactor)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return anamorphicFactor <= 1.02f &&
            customLut == null &&
            !applyLogToRec709 &&
            params.profile == ColorProfile.APPLE_NATURAL &&
            abs(params.exposure) < 0.005f &&
            abs(params.contrast) < 0.005f &&
            abs(params.highlights) < 0.005f &&
            abs(params.shadows) < 0.005f &&
            abs(params.temperature) < 0.005f &&
            abs(params.tint) < 0.005f &&
            abs(params.saturation) < 0.005f &&
            abs(params.vibrance) < 0.005f &&
            abs(params.vignette) < 0.005f
    }
}

@UnstableApi
private class LuminaVideoGradeShaderProgram(
    useHdr: Boolean,
    params: ColorGradeParams,
    applyLogToRec709: Boolean,
    customLut: CubeLutData?,
    private val anamorphicFactor: Float
) : BaseGlShaderProgram(
    /* useHighPrecisionColorComponents= */ useHdr,
    /* texturePoolCapacity= */ 1
) {

    companion object {
        private const val VERTEX_SHADER_ES2 = """
attribute vec4 aFramePosition;
uniform mat4 uTransformationMatrix;
uniform mat4 uTexTransformationMatrix;
varying vec2 vTexSamplingCoord;
void main() {
    gl_Position = uTransformationMatrix * aFramePosition;
    vec4 texturePosition = vec4(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5, 0.0, 1.0);
    vTexSamplingCoord = (uTexTransformationMatrix * texturePosition).xy;
}
"""

        private const val FRAGMENT_SHADER_ES2 = """
precision highp float;
uniform sampler2D uTexSampler;
uniform float uUseHdr;
uniform float uLogTo709;
uniform float uLutPreset;
uniform float uExposure;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uTemperature;
uniform float uTint;
uniform float uSaturation;
uniform float uVibrance;
uniform float uVignette;
uniform sampler2D uCubeStripTex;
uniform float uHasCubeStrip;
uniform float uCubeStripSize;
uniform float uCubeStrength;
varying vec2 vTexSamplingCoord;

vec3 sample2dCubeStrip(vec3 rgb, float n) {
    vec3 clamped = clamp(rgb, 0.0, 1.0);
    float bScaled = clamped.b * (n - 1.0);
    float b0 = floor(bScaled);
    float b1 = min(b0 + 1.0, n - 1.0);
    float fb = bScaled - b0;

    float invW = 1.0 / (n * n);
    float invH = 1.0 / n;
    float u0 = (b0 * n + clamped.r * (n - 1.0) + 0.5) * invW;
    float u1 = (b1 * n + clamped.r * (n - 1.0) + 0.5) * invW;
    float v  = (clamped.g * (n - 1.0) + 0.5) * invH;

    vec3 s0 = texture2D(uCubeStripTex, vec2(u0, v)).rgb;
    vec3 s1 = texture2D(uCubeStripTex, vec2(u1, v)).rgb;
    return mix(s0, s1, fb);
}

float calcLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

void main() {
    vec4 src = texture2D(uTexSampler, vTexSamplingCoord);
    vec3 c = src.rgb;
    float maxCeiling = (uUseHdr > 0.5) ? 4.0 : 1.0;

    // 1. Optional Log-to-Rec.709 Base Conversion for Cinematic Log Videos
    if (uLogTo709 > 0.5) {
        vec3 x = clamp((c - 0.06) / 0.89, 0.0, maxCeiling);
        vec3 base = clamp(x, 0.0, 1.0);
        vec3 s = base * base * (3.0 - 2.0 * base);
        vec3 hdrHeadroom = max(x - 1.0, vec3(0.0));
        c = mix(base, s, 0.72) + hdrHeadroom;
        float l0 = calcLuma(c);
        c = clamp(mix(vec3(l0), c, 1.22), 0.0, maxCeiling);
    }

    // 2. Exposure
    c *= pow(2.0, uExposure);

    // 3. White Balance (Temperature & Tint)
    c.r += uTemperature * 0.14 + uTint * 0.06;
    c.g -= uTint * 0.08;
    c.b -= uTemperature * 0.14 + uTint * 0.04;

    // 4. Highlights & Shadows
    float luma = clamp(calcLuma(c), 0.0, 1.0);
    float shadowMask = pow(clamp(1.0 - luma, 0.0, 1.0), 2.0);
    float highMask = pow(luma, 2.0);
    c += (uShadows * 0.28 * shadowMask + uHighlights * 0.28 * highMask);

    // 5. Contrast
    c = (c - 0.5) * (1.0 + uContrast) + 0.5;

    // 6. Leica & Apple Color Profile LUTs (exact match to Live Player & C++ Photo Engine)
    if (uLutPreset > 0.5 && uLutPreset < 1.5) {
        // 1: Leica Vibrant
        c *= vec3(1.04, 1.02, 1.05);
    } else if (uLutPreset > 1.5 && uLutPreset < 2.5) {
        // 2: Leica Authentic
        vec3 baseC = clamp(c, 0.0, 1.0);
        vec3 extra = max(c - 1.0, vec3(0.0));
        c = vec3(
            pow(baseC.r, 1.06) * 1.03,
            pow(baseC.g, 1.08),
            pow(baseC.b, 1.10) * 0.97
        ) + extra;
    } else if (uLutPreset > 2.5 && uLutPreset < 3.5) {
        // 3: Apple Rich Contrast
        c = (c - 0.5) * 1.18 + 0.5;
    } else if (uLutPreset > 3.5 && uLutPreset < 4.5) {
        // 4: Cinematic Teal & Orange
        float l = clamp(calcLuma(c), 0.0, 1.0);
        c.r += l * 0.07 - (1.0 - l) * 0.05;
        c.g += (1.0 - l) * 0.02;
        c.b += (1.0 - l) * 0.09 - l * 0.04;
    } else if (uLutPreset > 4.5) {
        // 5: Leica Monochrom
        float bw = dot(c, vec3(0.25, 0.62, 0.13));
        bw = (bw - 0.5) * 1.28 + 0.5;
        c = vec3(bw);
    }

    // 6B. Part 12: Baked Custom .cube 3D LUT via Trilinear 2D Atlas Strip!
    if (uHasCubeStrip > 0.5 && uCubeStripSize > 1.5) {
        vec3 baseL = clamp(c, 0.0, 1.0);
        vec3 hdrExtra = max(c - 1.0, vec3(0.0));
        vec3 mapped = sample2dCubeStrip(baseL, uCubeStripSize);
        c = mix(baseL, mapped, clamp(uCubeStrength, 0.0, 1.0)) + hdrExtra;
    }

    // 7. Saturation & Vibrance
    float l2 = calcLuma(c);
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float satMult = (1.0 + uSaturation) + uVibrance * clamp(1.0 - (maxC - minC), 0.0, 1.0);
    c = mix(vec3(l2), c, satMult);

    // 8. Vignette (+ subtle Leica Authentic natural lens vignette)
    float totalVig = uVignette + ((uLutPreset > 1.5 && uLutPreset < 2.5) ? 0.20 : 0.0);
    if (totalVig > 0.001) {
        vec2 uv = vTexSamplingCoord * 2.0 - 1.0;
        float vig = clamp(1.0 - dot(uv, uv) * totalVig * 0.42, 0.25, 1.0);
        c *= vig;
    }

    gl_FragColor = vec4(clamp(c, 0.0, maxCeiling), src.a);
}
"""
    }

    private val glProgram: GlProgram
    private var cubeStripTexId: Int = 0
    private var cubeStripSize: Int = 0

    init {
        try {
            glProgram = GlProgram(VERTEX_SHADER_ES2, FRAGMENT_SHADER_ES2)
            glProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
            val identityMatrix = GlUtil.create4x4IdentityMatrix()
            glProgram.setFloatsUniform("uTransformationMatrix", identityMatrix)
            glProgram.setFloatsUniform("uTexTransformationMatrix", identityMatrix)

            glProgram.setFloatUniform("uUseHdr", if (useHdr) 1f else 0f)
            glProgram.setFloatUniform("uLogTo709", if (applyLogToRec709) 1f else 0f)
            glProgram.setFloatUniform("uLutPreset", params.profile.lutIndex.toFloat())
            glProgram.setFloatUniform("uExposure", params.exposure)
            glProgram.setFloatUniform("uContrast", params.contrast)
            glProgram.setFloatUniform("uHighlights", params.highlights)
            glProgram.setFloatUniform("uShadows", params.shadows)
            glProgram.setFloatUniform("uTemperature", params.temperature)
            glProgram.setFloatUniform("uTint", params.tint)
            glProgram.setFloatUniform("uSaturation", params.saturation)
            glProgram.setFloatUniform("uVibrance", params.vibrance)
            glProgram.setFloatUniform("uVignette", params.vignette)
            if (customLut != null) {
                val (n, rgba) = customLut.build2dAtlasStripRgba()
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                cubeStripTexId = ids[0]
                cubeStripSize = n
                val buf = ByteBuffer.allocateDirect(rgba.size).order(ByteOrder.nativeOrder()).apply {
                    put(rgba)
                    position(0)
                }
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cubeStripTexId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n * n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                glProgram.setFloatUniform("uHasCubeStrip", 1f)
                glProgram.setFloatUniform("uCubeStripSize", n.toFloat())
                glProgram.setFloatUniform("uCubeStrength", params.customLutStrength)
            } else {
                glProgram.setFloatUniform("uHasCubeStrip", 0f)
                glProgram.setFloatUniform("uCubeStripSize", 0f)
                glProgram.setFloatUniform("uCubeStrength", 0f)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (anamorphicFactor > 1.02f) {
            // Shrink vertical height by 1/squeezeFactor so horizontal width stays within 4K encoder limits (<= 3840px)
            // producing a true native 2.36:1 (1.33x) or 2.75:1 (1.55x) CinemaScope MP4!
            val outW = (inputWidth / 2) * 2
            val outH = (((inputHeight.toFloat() / anamorphicFactor).toInt()) / 2) * 2
            return Size(outW.coerceAtLeast(64), outH.coerceAtLeast(64))
        }
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            if (cubeStripTexId != 0) {
                glProgram.setSamplerTexIdUniform("uCubeStripTex", cubeStripTexId, 1)
            }
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        if (cubeStripTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(cubeStripTexId), 0)
            cubeStripTexId = 0
        }
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}
