package com.luminapro.camera.gpu

import android.content.Context
import android.opengl.GLES20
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
    private val applyLogToRec709: Boolean
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return LuminaVideoGradeShaderProgram(useHdr, params, applyLogToRec709)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return !applyLogToRec709 &&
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
    applyLogToRec709: Boolean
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
varying vec2 vTexSamplingCoord;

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
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}
