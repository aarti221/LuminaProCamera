package com.luminapro.camera.gpu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import com.luminapro.camera.model.GpuPreviewConfig
import com.luminapro.camera.model.HistogramData
import com.luminapro.camera.model.DslrAfGrid
import com.luminapro.camera.model.CinemaScopeMode
import com.luminapro.camera.model.DualCamLayout
import com.luminapro.camera.model.PeakingColor
import com.luminapro.camera.model.VectorscopeData
import com.luminapro.camera.model.WaveformData
import com.luminapro.camera.ui.AdaptiveRefreshRateManager
import kotlin.math.abs
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class ProGpuViewfinderView(context: Context) : GLSurfaceView(context) {

    val renderer: ProGpuCameraRenderer

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        renderer = ProGpuCameraRenderer(this)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun updatePreviewConfig(config: GpuPreviewConfig) {
        renderer.updateConfig(config)
        requestRender()
    }

    fun updateStreamGeometry(previewSize: Size, sensorOrientation: Int) {
        renderer.updateStreamGeometry(previewSize, sensorOrientation)
        requestRender()
    }

    fun setAnalysisEnabled(enabled: Boolean) {
        renderer.setAnalysisEnabled(enabled)
    }

    fun updateCustomLut(lutData: CubeLutData?) {
        renderer.setCustomLut(lutData)
        requestRender()
    }

    fun setCameraStreamFpsHint(fps: Float) {
        AdaptiveRefreshRateManager.setCameraSurfaceFrameRateHint(holder?.surface, fps)
    }

    fun capturePipFrameForComposite(onBitmapReady: (Bitmap?) -> Unit) {
        renderer.requestPipBitmapGrab(onBitmapReady)
        requestRender()
    }

    fun releaseRenderer() {
        queueEvent { renderer.releaseResources() }
    }
}

class ProGpuCameraRenderer(
    private val glView: GLSurfaceView
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "ProGpuViewfinder"
        private const val FBO_W = 160
        private const val FBO_H = 120

        // OpenGL ES 3.0 Vertex Shader
        private const val VERTEX_SHADER_ES3 = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
uniform mat4 uStMatrix;
out vec2 vTexCoord;
out vec2 vScreenUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uStMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    vScreenUv = aTexCoord;
}
"""

        // OpenGL ES 3.0 Fragment Shader: Live Leica/Apple LUTs + Log-to-Rec.709 Assist +
        // 3x3 Sobel GPU Focus Peaking + Animated Broadcast Highlight Zebras
        private const val FRAGMENT_SHADER_ES3 = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

uniform samplerExternalOES uCameraTex;
uniform int uLutPreset;
uniform int uLogAssist;
uniform int uFocusPeaking;
uniform vec3 uPeakingColor;
uniform float uPeakingSensitivity;
uniform int uZebras;
uniform float uZebraThreshold;
uniform float uTimeSec;
uniform vec2 uTexelSize;
uniform float uNightBoost;
uniform highp sampler3D uCustomLutTex;
uniform int uHasCustomLut;
uniform float uCustomLutSize;
uniform float uCustomLutStrength;
uniform int uFalseColor;
uniform samplerExternalOES uPipTex;
uniform mat4 uPipStMatrix;
uniform int uDualCamLayout;

in vec2 vTexCoord;
in vec2 vScreenUv;
out vec4 fragColor;

float calcLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

vec3 applyLogToRec709MonitoringLut(vec3 c) {
    // Inverse flat Log tone curve -> punchy Rec.709 broadcast monitoring look
    vec3 x = clamp((c - 0.06) / 0.89, 0.0, 1.0);
    vec3 sCurve = x * x * (3.0 - 2.0 * x);
    vec3 graded = mix(x, sCurve, 0.72);
    float l = calcLuma(graded);
    graded = mix(vec3(l), graded, 1.24);
    return clamp(graded, 0.0, 1.0);
}

vec3 applyLeicaAppleLut(vec3 rgb, int preset, vec2 screenUv) {
    vec3 c = rgb;
    if (preset == 1) {
        // Leica Vibrant
        c *= vec3(1.04, 1.02, 1.05);
        float l = calcLuma(c);
        c = mix(vec3(l), c, 1.12);
    } else if (preset == 2) {
        // Leica Authentic (filmic shadow roll-off + rich reds + gentle natural optical vignette)
        c = vec3(
            pow(clamp(c.r, 0.0, 1.0), 1.06) * 1.03,
            pow(clamp(c.g, 0.0, 1.0), 1.08),
            pow(clamp(c.b, 0.0, 1.0), 1.10) * 0.97
        );
        vec2 d = screenUv * 2.0 - 1.0;
        float vig = clamp(1.0 - dot(d, d) * 0.14, 0.55, 1.0);
        c *= vig;
    } else if (preset == 3) {
        // Apple Rich Contrast
        c = (c - 0.5) * 1.18 + 0.5;
    } else if (preset == 4) {
        // Cinematic Teal & Orange
        float l = clamp(calcLuma(c), 0.0, 1.0);
        c.r += l * 0.07 - (1.0 - l) * 0.05;
        c.g += (1.0 - l) * 0.02;
        c.b += (1.0 - l) * 0.09 - l * 0.04;
    } else if (preset == 5) {
        // Leica Monochrom High-Contrast B&W
        float bw = dot(c, vec3(0.25, 0.62, 0.13));
        bw = (bw - 0.5) * 1.28 + 0.5;
        c = vec3(bw);
    }
    return clamp(c, 0.0, 1.0);
}

void main() {
    vec3 rawRgb = texture(uCameraTex, vTexCoord).rgb;
    vec3 color = rawRgb;

    // 0. GPU Low-Light Viewfinder Boost (for Night Mode framing on devices without hardware ISP LLB)
    if (uNightBoost > 0.01) {
        float l = calcLuma(color);
        float lift = 1.0 + uNightBoost * 1.95 * pow(clamp(1.0 - l, 0.0, 1.0), 2.1);
        color = clamp(color * lift, 0.0, 1.0);
    }

    // 1. Optional Log-to-Rec.709 Monitoring Assist (display-only while recording flat Log)
    if (uLogAssist == 1) {
        color = applyLogToRec709MonitoringLut(color);
    }

    // 2. Real-Time Leica / Apple Color Profile LUT
    if (uLutPreset > 0) {
        color = applyLeicaAppleLut(color, uLutPreset, vScreenUv);
    }

    // 2B. Part 12: Real Hardware-Trilinear Custom .cube 3D LUT (GL_TEXTURE_3D!)
    if (uHasCustomLut == 1 && uCustomLutSize > 1.5) {
        vec3 lutUv = (clamp(color, 0.0, 1.0) * (uCustomLutSize - 1.0) + 0.5) / uCustomLutSize;
        vec3 lutColor = texture(uCustomLutTex, lutUv).rgb;
        color = mix(color, lutColor, clamp(uCustomLutStrength, 0.0, 1.0));
    }

    // 2C. Part 12: Blackmagic Cinema Broadcast IRE False Color Exposure Map
    if (uFalseColor == 1) {
        float ire = calcLuma(rawRgb);
        if (ire <= 0.04) {
            color = vec3(0.45, 0.06, 0.86); // Crushed Blacks (Purple)
        } else if (ire <= 0.15) {
            color = vec3(0.08, 0.30, 0.96); // Deep Shadows (Blue)
        } else if (ire >= 0.38 && ire <= 0.45) {
            color = vec3(0.18, 0.86, 0.30); // 18% Middle Gray (Green)
        } else if (ire >= 0.52 && ire <= 0.60) {
            color = vec3(1.00, 0.44, 0.72); // Ideal Skin Tone (Pink)
        } else if (ire >= 0.84 && ire < 0.95) {
            color = vec3(1.00, 0.88, 0.08); // Hot Highlights (Yellow)
        } else if (ire >= 0.95) {
            color = vec3(1.00, 0.08, 0.08); // Clipped Whites (Red)
        } else {
            color = vec3(ire);
        }
    }

    // 3. Real-Time 3x3 Sobel GPU Focus Peaking (highlights razor-sharp edges in focus!)
    if (uFocusPeaking == 1) {
        vec2 dx = vec2(uTexelSize.x, 0.0);
        vec2 dy = vec2(0.0, uTexelSize.y);

        float tl = calcLuma(texture(uCameraTex, vTexCoord - dx - dy).rgb);
        float t  = calcLuma(texture(uCameraTex, vTexCoord - dy).rgb);
        float tr = calcLuma(texture(uCameraTex, vTexCoord + dx - dy).rgb);
        float l  = calcLuma(texture(uCameraTex, vTexCoord - dx).rgb);
        float r  = calcLuma(texture(uCameraTex, vTexCoord + dx).rgb);
        float bl = calcLuma(texture(uCameraTex, vTexCoord - dx + dy).rgb);
        float b  = calcLuma(texture(uCameraTex, vTexCoord + dy).rgb);
        float br = calcLuma(texture(uCameraTex, vTexCoord + dx + dy).rgb);

        float gx = -tl + tr - 2.0 * l + 2.0 * r - bl + br;
        float gy = -tl - 2.0 * t - tr + bl + 2.0 * b + br;
        float edge = sqrt(gx * gx + gy * gy);

        float peakMask = smoothstep(uPeakingSensitivity, uPeakingSensitivity + 0.14, edge);
        color = mix(color, uPeakingColor, peakMask * 0.85);
    }

    // 4. Broadcast Highlight Clipping Zebras (diagonal animated stripes above 94% IRE)
    if (uZebras == 1) {
        float peakCh = max(rawRgb.r, max(rawRgb.g, rawRgb.b));
        float rawLuma = calcLuma(rawRgb);
        if (peakCh >= uZebraThreshold || rawLuma >= uZebraThreshold) {
            float diag = gl_FragCoord.x + gl_FragCoord.y - uTimeSec * 42.0;
            float stripe = step(0.5, fract(diag / 14.0));
            vec3 zebraCol = mix(vec3(0.08, 0.08, 0.10), vec3(1.0, 0.28, 0.22), stripe);
            color = mix(color, zebraCol, 0.72);
        }
    }

    // 5. Part 16: Real Hardware Dual-Camera Picture-in-Picture / Split-Screen 50/50 Overlay
    if (uDualCamLayout == 3) {
        // Split-Screen 50/50 (Top = Main Camera, Bottom = Secondary Concurrent Camera)
        if (vScreenUv.y < 0.5) {
            vec2 splitUv = vec2(vScreenUv.x, vScreenUv.y * 2.0);
            vec2 pipTc = (uPipStMatrix * vec4(splitUv, 0.0, 1.0)).xy;
            color = texture(uPipTex, pipTc).rgb;
        }
        if (abs(vScreenUv.y - 0.5) < 0.0025) {
            color = vec3(1.0, 0.84, 0.04); // Crisp gold split divider
        }
    } else if (uDualCamLayout == 1 || uDualCamLayout == 2) {
        // Rounded-Corner Floating PiP Window (1 = Top-Right, 2 = Bottom-Right)
        vec2 pipSize = vec2(0.30, 0.25);
        vec2 pipMin = (uDualCamLayout == 1) ? vec2(0.65, 0.60) : vec2(0.65, 0.28);
        vec2 pipMax = pipMin + pipSize;
        if (vScreenUv.x >= pipMin.x && vScreenUv.x <= pipMax.x &&
            vScreenUv.y >= pipMin.y && vScreenUv.y <= pipMax.y) {
            vec2 localUv = (vScreenUv - pipMin) / pipSize;
            vec2 centered = abs(localUv - 0.5) - vec2(0.41, 0.41);
            float cornerDist = length(max(centered, 0.0));
            if (cornerDist <= 0.09) {
                vec2 pipTc = (uPipStMatrix * vec4(localUv, 0.0, 1.0)).xy;
                vec3 pipCol = texture(uPipTex, pipTc).rgb;
                if (cornerDist > 0.075) {
                    color = vec3(1.0, 0.84, 0.04); // Gold PiP optical bezel
                } else {
                    color = pipCol;
                }
            }
        }
    }

    fragColor = vec4(color, 1.0);
}
"""

        // ESSL 1.00 Compatibility Fallback (for GPUs lacking GL_OES_EGL_image_external_essl3)
        private const val VERTEX_SHADER_ES2 = """
attribute vec2 aPosition;
attribute vec2 aTexCoord;
uniform mat4 uMvpMatrix;
uniform mat4 uStMatrix;
varying vec2 vTexCoord;
varying vec2 vScreenUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uStMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    vScreenUv = aTexCoord;
}
"""

        private const val FRAGMENT_SHADER_ES2 = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uCameraTex;
uniform int uLutPreset;
uniform int uLogAssist;
uniform int uFocusPeaking;
uniform vec3 uPeakingColor;
uniform float uPeakingSensitivity;
uniform int uZebras;
uniform float uZebraThreshold;
uniform float uTimeSec;
uniform vec2 uTexelSize;
uniform float uNightBoost;
varying vec2 vTexCoord;
varying vec2 vScreenUv;
float calcLuma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
void main() {
    vec3 rawRgb = texture2D(uCameraTex, vTexCoord).rgb;
    vec3 color = rawRgb;
    if (uNightBoost > 0.01) {
        float l = calcLuma(color);
        color = clamp(color * (1.0 + uNightBoost * 1.8 * (1.0 - l)), 0.0, 1.0);
    }
    if (uLogAssist == 1) {
        vec3 x = clamp((color - 0.06) / 0.89, 0.0, 1.0);
        color = mix(x, x * x * (3.0 - 2.0 * x), 0.72);
    }
    if (uLutPreset == 5) {
        float bw = (dot(color, vec3(0.25, 0.62, 0.13)) - 0.5) * 1.28 + 0.5;
        color = vec3(clamp(bw, 0.0, 1.0));
    } else if (uLutPreset == 3) {
        color = clamp((color - 0.5) * 1.18 + 0.5, 0.0, 1.0);
    } else if (uLutPreset == 1) {
        color = clamp(color * vec3(1.04, 1.02, 1.05), 0.0, 1.0);
    }
    if (uFocusPeaking == 1) {
        vec2 dx = vec2(uTexelSize.x, 0.0);
        vec2 dy = vec2(0.0, uTexelSize.y);
        float gx = -calcLuma(texture2D(uCameraTex, vTexCoord - dx).rgb) + calcLuma(texture2D(uCameraTex, vTexCoord + dx).rgb);
        float gy = -calcLuma(texture2D(uCameraTex, vTexCoord - dy).rgb) + calcLuma(texture2D(uCameraTex, vTexCoord + dy).rgb);
        float edge = sqrt(gx * gx + gy * gy) * 2.5;
        color = mix(color, uPeakingColor, smoothstep(uPeakingSensitivity, uPeakingSensitivity + 0.14, edge) * 0.85);
    }
    if (uZebras == 1 && max(rawRgb.r, max(rawRgb.g, rawRgb.b)) >= uZebraThreshold) {
        float stripe = step(0.5, fract((gl_FragCoord.x + gl_FragCoord.y - uTimeSec * 42.0) / 14.0));
        color = mix(color, mix(vec3(0.1), vec3(1.0, 0.28, 0.22), stripe), 0.7);
    }
    gl_FragColor = vec4(color, 1.0);
}
"""
        // Minimal external-texture renderer used only as an automatic recovery path.
        // Some OEM GLES drivers accept the advanced shader but return a black external
        // texture when one of the optional processing uniforms is active.
        private const val SAFE_FRAGMENT_SHADER_ES3 = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uCameraTex;
in vec2 vTexCoord;
out vec4 fragColor;
void main() { fragColor = vec4(texture(uCameraTex, vTexCoord).rgb, 1.0); }
"""

        private const val SAFE_FRAGMENT_SHADER_ES2 = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uCameraTex;
varying vec2 vTexCoord;
void main() { gl_FragColor = vec4(texture2D(uCameraTex, vTexCoord).rgb, 1.0); }
"""
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    var onSurfaceTextureReady: ((SurfaceTexture) -> Unit)? = null
    var onPipSurfaceTextureReady: ((SurfaceTexture) -> Unit)? = null
    var onHistogramReady: ((HistogramData) -> Unit)? = null
    var onWaveformReady: ((WaveformData) -> Unit)? = null
    var onVectorscopeReady: ((VectorscopeData) -> Unit)? = null
    var onAfZoneScoresReady: ((FloatArray) -> Unit)? = null
    var onAnalysisFrameReady: ((Bitmap) -> Unit)? = null

    @Volatile
    private var config = GpuPreviewConfig()
    @Volatile
    private var previewSize = Size(1920, 1080)
    @Volatile
    private var sensorOrientation = 90
    @Volatile
    private var analysisEnabled = true

    private var viewWidth = 1080
    private var viewHeight = 1920

    private var program = 0
    private var safeProgram = 0
    private var safeCameraTexLoc = -1
    private var useSafeProgram = false
    private var blackAdvancedFrames = 0
    private var oesTexId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var frameAvailable = false

    private var pipOesTexId = 0
    private var pipSurfaceTexture: SurfaceTexture? = null
    private var pipFrameAvailable = false
    @Volatile
    private var pendingPipGrabCallback: ((Bitmap?) -> Unit)? = null

    // Tiny 160x120 offscreen FBO for zero-stall Live RGB Histogram + AI Vision readback
    private var fboId = 0
    private var fboTexId = 0
    private val readbackBytes: ByteBuffer = ByteBuffer.allocateDirect(FBO_W * FBO_H * 4).order(ByteOrder.nativeOrder())
    private var analysisReuseBitmap: Bitmap? = null
    private var lastReadbackMs = 0L
    private var startTimeMs = System.currentTimeMillis()

    private var aPositionLoc = 0
    private var aTexCoordLoc = 1
    private var uMvpMatrixLoc = -1
    private var uStMatrixLoc = -1
    private var uCameraTexLoc = -1
    private var uLutPresetLoc = -1
    private var uLogAssistLoc = -1
    private var uFocusPeakingLoc = -1
    private var uPeakingColorLoc = -1
    private var uPeakingSensLoc = -1
    private var uZebrasLoc = -1
    private var uZebraThreshLoc = -1
    private var uTimeSecLoc = -1
    private var uTexelSizeLoc = -1
    private var uNightBoostLoc = -1
    private var uCustomLutTexLoc = -1
    private var uHasCustomLutLoc = -1
    private var uCustomLutSizeLoc = -1
    private var uCustomLutStrengthLoc = -1
    private var uFalseColorLoc = -1
    private var uPipTexLoc = -1
    private var uPipStMatrixLoc = -1
    private var uDualCamLayoutLoc = -1

    private var customLutTexId = 0
    private var uploadedLutId: String? = null
    private var uploadedLutSize: Int = 0
    @Volatile
    private var pendingCustomLut: CubeLutData? = null
    @Volatile
    private var customLutDirty: Boolean = false

    private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val pipStMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val mvpMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val fboMvpMatrix = FloatArray(16).apply {
        Matrix.setIdentityM(this, 0)
        // Flip Y when rendering into readback FBO so row 0 of glReadPixels is top-of-frame for Android Bitmap!
        Matrix.scaleM(this, 0, 1f, -1f, 1f)
    }

    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                     1f, -1f, 1f, 0f,
                    -1f,  1f, 0f, 1f,
                     1f,  1f, 1f, 1f
                )
            )
            position(0)
        }

    fun updateConfig(newConfig: GpuPreviewConfig) {
        val factorChanged = kotlin.math.abs(config.anamorphicFactor - newConfig.anamorphicFactor) > 0.01f
        config = newConfig
        if (factorChanged) recomputeCenterCropMvp()
    }

    fun setCustomLut(lut: CubeLutData?) {
        pendingCustomLut = lut
        customLutDirty = true
    }

    fun updateStreamGeometry(size: Size, orientation: Int) {
        previewSize = size
        sensorOrientation = orientation
        recomputeCenterCropMvp()
    }

    fun setAnalysisEnabled(enabled: Boolean) {
        analysisEnabled = enabled
    }

    fun requestPipBitmapGrab(callback: (Bitmap?) -> Unit) {
        pendingPipGrabCallback = callback
    }

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        GLES30.glClearColor(0.027f, 0.031f, 0.043f, 1f)
        startTimeMs = System.currentTimeMillis()

        program = buildProgram(VERTEX_SHADER_ES3, FRAGMENT_SHADER_ES3)
        if (program == 0) {
            Log.w(TAG, "ES3 external shader failed, falling back to ESSL 1.00")
            program = buildProgram(VERTEX_SHADER_ES2, FRAGMENT_SHADER_ES2)
        }

        safeProgram = buildProgram(VERTEX_SHADER_ES3, SAFE_FRAGMENT_SHADER_ES3)
        if (safeProgram == 0) safeProgram = buildProgram(VERTEX_SHADER_ES2, SAFE_FRAGMENT_SHADER_ES2)
        if (safeProgram != 0) safeCameraTexLoc = GLES30.glGetUniformLocation(safeProgram, "uCameraTex")

        if (program != 0) {
            aPositionLoc = GLES30.glGetAttribLocation(program, "aPosition")
            aTexCoordLoc = GLES30.glGetAttribLocation(program, "aTexCoord")
            uMvpMatrixLoc = GLES30.glGetUniformLocation(program, "uMvpMatrix")
            uStMatrixLoc = GLES30.glGetUniformLocation(program, "uStMatrix")
            uCameraTexLoc = GLES30.glGetUniformLocation(program, "uCameraTex")
            uLutPresetLoc = GLES30.glGetUniformLocation(program, "uLutPreset")
            uLogAssistLoc = GLES30.glGetUniformLocation(program, "uLogAssist")
            uFocusPeakingLoc = GLES30.glGetUniformLocation(program, "uFocusPeaking")
            uPeakingColorLoc = GLES30.glGetUniformLocation(program, "uPeakingColor")
            uPeakingSensLoc = GLES30.glGetUniformLocation(program, "uPeakingSensitivity")
            uZebrasLoc = GLES30.glGetUniformLocation(program, "uZebras")
            uZebraThreshLoc = GLES30.glGetUniformLocation(program, "uZebraThreshold")
            uTimeSecLoc = GLES30.glGetUniformLocation(program, "uTimeSec")
            uTexelSizeLoc = GLES30.glGetUniformLocation(program, "uTexelSize")
            uNightBoostLoc = GLES30.glGetUniformLocation(program, "uNightBoost")
            uCustomLutTexLoc = GLES30.glGetUniformLocation(program, "uCustomLutTex")
            uHasCustomLutLoc = GLES30.glGetUniformLocation(program, "uHasCustomLut")
            uCustomLutSizeLoc = GLES30.glGetUniformLocation(program, "uCustomLutSize")
            uCustomLutStrengthLoc = GLES30.glGetUniformLocation(program, "uCustomLutStrength")
            uFalseColorLoc = GLES30.glGetUniformLocation(program, "uFalseColor")
            uPipTexLoc = GLES30.glGetUniformLocation(program, "uPipTex")
            uPipStMatrixLoc = GLES30.glGetUniformLocation(program, "uPipStMatrix")
            uDualCamLayoutLoc = GLES30.glGetUniformLocation(program, "uDualCamLayout")
        }

        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        oesTexId = texIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        setupReadbackFbo()

        val pipTexIds = IntArray(1)
        GLES30.glGenTextures(1, pipTexIds, 0)
        pipOesTexId = pipTexIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, pipOesTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val pipSt = SurfaceTexture(pipOesTexId)
        pipSt.setOnFrameAvailableListener {
            synchronized(this) { pipFrameAvailable = true }
            glView.requestRender()
        }
        pipSurfaceTexture = pipSt
        mainHandler.post { onPipSurfaceTextureReady?.invoke(pipSt) }

        val st = SurfaceTexture(oesTexId)
        st.setOnFrameAvailableListener {
            synchronized(this) { frameAvailable = true }
            glView.requestRender()
        }
        surfaceTexture = st
        mainHandler.post { onSurfaceTextureReady?.invoke(st) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        recomputeCenterCropMvp()
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        // Always latch the newest camera buffer. Relying only on onFrameAvailable can
        // leave the SurfaceTexture frozen on some OEM camera/GL implementations
        // (the camera can still capture JPEGs while the preview stays black).
        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            synchronized(this) { frameAvailable = false }
        } catch (_: RuntimeException) {
            // No new buffer yet; keep rendering the last valid texture.
        }
        val shouldLatchPip = synchronized(this) {
            val pAvail = pipFrameAvailable
            pipFrameAvailable = false
            pAvail
        }
        if (shouldLatchPip) {
            try {
                pipSurfaceTexture?.updateTexImage()
                pipSurfaceTexture?.getTransformMatrix(pipStMatrix)
            } catch (_: Exception) {
            }
        }

        if (program == 0) return
        if (customLutDirty) {
            customLutDirty = false
            syncCustomLutTexture3d(pendingCustomLut)
        }
        val cfg = config
        val elapsedSec = ((System.currentTimeMillis() - startTimeMs) % 600_000L) / 1000f

        // 1. Render Full-Screen Live GPU Viewfinder (LUTs + Log Assist + Focus Peaking + Zebras)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        if (useSafeProgram && safeProgram != 0) {
            drawSafeQuad(mvpMatrix)
        } else {
            drawQuad(
            matrix = mvpMatrix,
            lutPreset = cfg.lutPreset,
            logAssist = if (cfg.logToRec709Assist) 1 else 0,
            peaking = if (cfg.focusPeakingEnabled) 1 else 0,
            peakingColor = cfg.peakingColor,
            peakingSens = cfg.peakingSensitivity,
            zebras = if (cfg.zebrasEnabled) 1 else 0,
            zebraThresh = cfg.zebraThreshold,
            timeSec = elapsedSec,
            texelW = 1f / viewWidth.toFloat(),
            texelH = 1f / viewHeight.toFloat(),
            nightBoost = cfg.nightPreviewBoost,
            falseColor = if (cfg.falseColorEnabled) 1 else 0,
            customLutStrength = cfg.customLutStrength,
            dualCamLayoutCode = cfg.dualCamLayout.shaderCode
            )
        }

        val pipGrabCb = pendingPipGrabCallback
        if (pipGrabCb != null) {
            pendingPipGrabCallback = null
            val grabbed = grabPipScreenSnapshot()
            mainHandler.post { pipGrabCb(grabbed) }
        }

        // 2. Throttled (~5 Hz) Zero-Stall 160x120 Offscreen FBO Readback -> Live RGB Histogram + AI Frame
        val now = System.currentTimeMillis()
        if (fboId != 0 && (cfg.histogramEnabled || cfg.dslrAfScanEnabled || analysisEnabled) && (now - lastReadbackMs >= 180L)) {
            lastReadbackMs = now
            performCompactFboReadback(cfg)
        }
    }

    private fun performCompactFboReadback(cfg: GpuPreviewConfig) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glViewport(0, 0, FBO_W, FBO_H)

        // Render clean image (no zebras or focus peaking overlays) so Histogram & ML Kit stay pure!
        drawQuad(
            matrix = fboMvpMatrix,
            lutPreset = if (cfg.liveLutEnabled) cfg.lutPreset else 0,
            logAssist = if (cfg.logToRec709Assist) 1 else 0,
            peaking = 0,
            peakingColor = cfg.peakingColor,
            peakingSens = cfg.peakingSensitivity,
            zebras = 0,
            zebraThresh = cfg.zebraThreshold,
            timeSec = 0f,
            texelW = 1f / FBO_W.toFloat(),
            texelH = 1f / FBO_H.toFloat(),
            nightBoost = cfg.nightPreviewBoost,
            falseColor = 0,
            customLutStrength = cfg.customLutStrength
        )

        readbackBytes.rewind()
        GLES30.glReadPixels(0, 0, FBO_W, FBO_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readbackBytes)

        // If the advanced shader is producing a genuinely black frame while the
        // external camera texture is alive, verify with a minimal shader and switch
        // automatically. This keeps the camera usable on problematic OEM GLES drivers.
        var advancedMean = 0L
        var p = 0
        while (p < FBO_W * FBO_H) {
            val i = p shl 2
            advancedMean += ((77 * (readbackBytes.get(i).toInt() and 255) +
                    150 * (readbackBytes.get(i + 1).toInt() and 255) +
                    29 * (readbackBytes.get(i + 2).toInt() and 255)) shr 8)
            p++
        }
        advancedMean /= (FBO_W * FBO_H).toLong()
        if (!useSafeProgram && safeProgram != 0 && advancedMean < 2L) {
            drawSafeQuad(fboMvpMatrix)
            val safeBytes = ByteBuffer.allocateDirect(FBO_W * FBO_H * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, FBO_W, FBO_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, safeBytes)
            safeBytes.rewind()
            var safeMean = 0L
            p = 0
            while (p < FBO_W * FBO_H) {
                val i = p shl 2
                safeMean += ((77 * (safeBytes.get(i).toInt() and 255) +
                        150 * (safeBytes.get(i + 1).toInt() and 255) +
                        29 * (safeBytes.get(i + 2).toInt() and 255)) shr 8)
                p++
            }
            safeMean /= (FBO_W * FBO_H).toLong()
            if (safeMean > advancedMean + 2L) {
                useSafeProgram = true
                blackAdvancedFrames = 0
                Log.w(TAG, "Advanced preview shader is black; switching to safe camera-texture renderer")
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        if (cfg.histogramEnabled) {
            val hist = computeHistogramFromRgba(readbackBytes, FBO_W * FBO_H)
            onHistogramReady?.invoke(hist)
        }
        if (cfg.scopeMode == CinemaScopeMode.LUMA_WAVEFORM && onWaveformReady != null) {
            onWaveformReady?.invoke(computeWaveformFromRgba(readbackBytes))
        }
        if (cfg.scopeMode == CinemaScopeMode.CHROMA_VECTORSCOPE && onVectorscopeReady != null) {
            onVectorscopeReady?.invoke(computeVectorscopeFromRgba(readbackBytes))
        }

        if (cfg.dslrAfScanEnabled && onAfZoneScoresReady != null) {
            val afScores = computeDslr9PointFocusScores(readbackBytes)
            onAfZoneScoresReady?.invoke(afScores)
        }

        if (analysisEnabled && onAnalysisFrameReady != null) {
            readbackBytes.rewind()
            val target = analysisReuseBitmap?.takeIf { !it.isRecycled && it.width == FBO_W && it.height == FBO_H }
                ?: Bitmap.createBitmap(FBO_W, FBO_H, Bitmap.Config.ARGB_8888).also { analysisReuseBitmap = it }
            target.copyPixelsFromBuffer(readbackBytes)
            val copyForAnalyzer = target.copy(Bitmap.Config.ARGB_8888, false)
            onAnalysisFrameReady?.invoke(copyForAnalyzer)
        }
    }

    private fun computeHistogramFromRgba(buf: ByteBuffer, totalPx: Int): HistogramData {
        val rBins = IntArray(64)
        val gBins = IntArray(64)
        val bBins = IntArray(64)
        val lBins = IntArray(64)
        var clippedHigh = 0
        var crushedLow = 0

        var samples = 0
        var idx = 0
        val totalBytes = totalPx * 4
        while (idx + 3 < totalBytes) {
            val r = buf.get(idx).toInt() and 0xFF
            val g = buf.get(idx + 1).toInt() and 0xFF
            val b = buf.get(idx + 2).toInt() and 0xFF
            val l = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)

            rBins[r shr 2]++
            gBins[g shr 2]++
            bBins[b shr 2]++
            lBins[l shr 2]++

            if (r >= 245 || g >= 245 || b >= 245) clippedHigh++
            if (l <= 10) crushedLow++

            samples++
            idx += 8
        }

        var maxPeak = 1
        for (i in 2..61) {
            if (rBins[i] > maxPeak) maxPeak = rBins[i]
            if (gBins[i] > maxPeak) maxPeak = gBins[i]
            if (bBins[i] > maxPeak) maxPeak = bBins[i]
            if (lBins[i] > maxPeak) maxPeak = lBins[i]
        }
        val invPeak = 1f / maxPeak.toFloat()

        val rNorm = FloatArray(64) { (rBins[it] * invPeak).coerceIn(0f, 1f) }
        val gNorm = FloatArray(64) { (gBins[it] * invPeak).coerceIn(0f, 1f) }
        val bNorm = FloatArray(64) { (bBins[it] * invPeak).coerceIn(0f, 1f) }
        val lNorm = FloatArray(64) { (lBins[it] * invPeak).coerceIn(0f, 1f) }

        val denom = samples.coerceAtLeast(1).toFloat()
        return HistogramData(
            red = rNorm,
            green = gNorm,
            blue = bNorm,
            luma = lNorm,
            highlightClipPercent = (clippedHigh * 100f) / denom,
            shadowCrushPercent = (crushedLow * 100f) / denom
        )
    }


    /**
     * Part 14: Computes a real-time 48x24 spatial Luma Waveform directly from the 160x120 GPU FBO.
     * Each column corresponds to horizontal position across the frame; rows represent 0..100% IRE.
     */
    private fun computeWaveformFromRgba(buf: ByteBuffer): WaveformData {
        val cols = 48
        val rows = 24
        val counts = IntArray(cols * rows)
        var maxCount = 1

        var y = 0
        while (y < FBO_H) {
            val rowOff = y * FBO_W
            var x = 0
            while (x < FBO_W) {
                val idx = (rowOff + x) shl 2
                val r = buf.get(idx).toInt() and 0xFF
                val g = buf.get(idx + 1).toInt() and 0xFF
                val b = buf.get(idx + 2).toInt() and 0xFF
                val luma = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)

                val col = (x * cols / FBO_W).coerceIn(0, cols - 1)
                val row = (luma * rows / 256).coerceIn(0, rows - 1)
                val cell = row * cols + col
                val next = counts[cell] + 1
                counts[cell] = next
                if (next > maxCount) maxCount = next
                x += 2
            }
            y += 2
        }

        val normDenom = (maxCount.toFloat() * 0.48f).coerceAtLeast(1f)
        val grid = FloatArray(cols * rows) { i ->
            (counts[i].toFloat() / normDenom).coerceIn(0f, 1f)
        }
        return WaveformData(columns = cols, rows = rows, grid = grid)
    }

    /**
     * Part 14: Computes a real-time 32x32 Cb/Cr Chroma Vectorscope from the 160x120 GPU FBO.
     */
    private fun computeVectorscopeFromRgba(buf: ByteBuffer): VectorscopeData {
        val bins = 32
        val counts = IntArray(bins * bins)
        var maxCount = 1

        var y = 0
        while (y < FBO_H) {
            val rowOff = y * FBO_W
            var x = 0
            while (x < FBO_W) {
                val idx = (rowOff + x) shl 2
                val r = (buf.get(idx).toInt() and 0xFF) / 255f
                val g = (buf.get(idx + 1).toInt() and 0xFF) / 255f
                val b = (buf.get(idx + 2).toInt() and 0xFF) / 255f

                // Rec.709 Cb & Cr in [-0.5, +0.5]
                val cb = (-0.1146f * r - 0.3854f * g + 0.5000f * b)
                val cr = ( 0.5000f * r - 0.4542f * g - 0.0458f * b)

                val bx = ((cb + 0.5f) * bins).toInt().coerceIn(0, bins - 1)
                val by = ((0.5f - cr) * bins).toInt().coerceIn(0, bins - 1)
                val cell = by * bins + bx
                val next = counts[cell] + 1
                counts[cell] = next
                if (next > maxCount) maxCount = next
                x += 2
            }
            y += 2
        }

        val normDenom = (maxCount.toFloat() * 0.32f).coerceAtLeast(1f)
        val grid = FloatArray(bins * bins) { i ->
            (counts[i].toFloat() / normDenom).coerceIn(0f, 1f)
        }
        return VectorscopeData(bins = bins, grid = grid)
    }

    private fun sampleFboLuma(buf: ByteBuffer, x: Int, y: Int): Int {
        val cx = x.coerceIn(0, FBO_W - 1)
        val cy = y.coerceIn(0, FBO_H - 1)
        val idx = (cy * FBO_W + cx) shl 2
        val r = buf.get(idx).toInt() and 0xFF
        val g = buf.get(idx + 1).toInt() and 0xFF
        val b = buf.get(idx + 2).toInt() and 0xFF
        return (77 * r + 150 * g + 29 * b) shr 8
    }

    /**
     * Evaluates local high-frequency edge contrast & texture energy at all 9 DSLR AF points
     * directly on the 160x120 GPU FBO readback buffer (sub-millisecond, zero Bitmap allocation!).
     */
    private fun computeDslr9PointFocusScores(buf: ByteBuffer): FloatArray {
        val scores = FloatArray(9)
        val halfPatchW = 9
        val halfPatchH = 7

        for (pIdx in 0 until 9) {
            val pt = DslrAfGrid.POINTS[pIdx]
            val cx = (pt.normX * FBO_W).toInt().coerceIn(halfPatchW + 1, FBO_W - halfPatchW - 2)
            val cy = (pt.normY * FBO_H).toInt().coerceIn(halfPatchH + 1, FBO_H - halfPatchH - 2)

            var edgeEnergy = 0L
            var samples = 0
            var y = cy - halfPatchH
            while (y <= cy + halfPatchH) {
                var x = cx - halfPatchW
                while (x <= cx + halfPatchW) {
                    val lLeft = sampleFboLuma(buf, x - 1, y)
                    val lRight = sampleFboLuma(buf, x + 1, y)
                    val lUp = sampleFboLuma(buf, x, y - 1)
                    val lDown = sampleFboLuma(buf, x, y + 1)
                    val gx = abs(lRight - lLeft)
                    val gy = abs(lDown - lUp)
                    edgeEnergy += (gx + gy).toLong()
                    samples++
                    x += 2
                }
                y += 2
            }
            scores[pIdx] = if (samples > 0) (edgeEnergy.toFloat() / samples.toFloat()) else 0f
        }
        return scores
    }

    private fun drawSafeQuad(matrix: FloatArray) {
        if (safeProgram == 0 || safeCameraTexLoc < 0) return
        GLES30.glUseProgram(safeProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES30.glUniform1i(safeCameraTexLoc, 0)
        val mvp = GLES30.glGetUniformLocation(safeProgram, "uMvpMatrix")
        val st = GLES30.glGetUniformLocation(safeProgram, "uStMatrix")
        if (mvp >= 0) GLES30.glUniformMatrix4fv(mvp, 1, false, matrix, 0)
        if (st >= 0) GLES30.glUniformMatrix4fv(st, 1, false, stMatrix, 0)
        quadVertices.position(0)
        val pos = GLES30.glGetAttribLocation(safeProgram, "aPosition")
        val tex = GLES30.glGetAttribLocation(safeProgram, "aTexCoord")
        GLES30.glEnableVertexAttribArray(pos)
        GLES30.glVertexAttribPointer(pos, 2, GLES30.GL_FLOAT, false, 16, quadVertices)
        quadVertices.position(2)
        GLES30.glEnableVertexAttribArray(tex)
        GLES30.glVertexAttribPointer(tex, 2, GLES30.GL_FLOAT, false, 16, quadVertices)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(pos)
        GLES30.glDisableVertexAttribArray(tex)
    }

    private fun drawQuad(
        matrix: FloatArray,
        lutPreset: Int,
        logAssist: Int,
        peaking: Int,
        peakingColor: PeakingColor,
        peakingSens: Float,
        zebras: Int,
        zebraThresh: Float,
        timeSec: Float,
        texelW: Float,
        texelH: Float,
        nightBoost: Float = 0f,
        falseColor: Int = 0,
        customLutStrength: Float = 1.0f,
        dualCamLayoutCode: Int = 0
    ) {
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        if (uCameraTexLoc >= 0) GLES30.glUniform1i(uCameraTexLoc, 0)

        if (uMvpMatrixLoc >= 0) GLES30.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, matrix, 0)
        if (uStMatrixLoc >= 0) GLES30.glUniformMatrix4fv(uStMatrixLoc, 1, false, stMatrix, 0)
        if (uLutPresetLoc >= 0) GLES30.glUniform1i(uLutPresetLoc, lutPreset)
        if (uLogAssistLoc >= 0) GLES30.glUniform1i(uLogAssistLoc, logAssist)
        if (uFocusPeakingLoc >= 0) GLES30.glUniform1i(uFocusPeakingLoc, peaking)
        if (uPeakingColorLoc >= 0) GLES30.glUniform3f(uPeakingColorLoc, peakingColor.r, peakingColor.g, peakingColor.b)
        if (uPeakingSensLoc >= 0) GLES30.glUniform1f(uPeakingSensLoc, peakingSens)
        if (uZebrasLoc >= 0) GLES30.glUniform1i(uZebrasLoc, zebras)
        if (uZebraThreshLoc >= 0) GLES30.glUniform1f(uZebraThreshLoc, zebraThresh)
        if (uTimeSecLoc >= 0) GLES30.glUniform1f(uTimeSecLoc, timeSec)
        if (uTexelSizeLoc >= 0) GLES30.glUniform2f(uTexelSizeLoc, texelW, texelH)
        if (uNightBoostLoc >= 0) GLES30.glUniform1f(uNightBoostLoc, nightBoost)
        if (uFalseColorLoc >= 0) GLES30.glUniform1i(uFalseColorLoc, falseColor)
        val hasLut = (customLutTexId != 0 && uploadedLutSize >= 2)
        if (uHasCustomLutLoc >= 0) GLES30.glUniform1i(uHasCustomLutLoc, if (hasLut) 1 else 0)
        if (uCustomLutSizeLoc >= 0) GLES30.glUniform1f(uCustomLutSizeLoc, uploadedLutSize.toFloat())
        if (uCustomLutStrengthLoc >= 0) GLES30.glUniform1f(uCustomLutStrengthLoc, customLutStrength)
        if (hasLut && uCustomLutTexLoc >= 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, customLutTexId)
            GLES30.glUniform1i(uCustomLutTexLoc, 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
        if (uDualCamLayoutLoc >= 0) GLES30.glUniform1i(uDualCamLayoutLoc, dualCamLayoutCode)
        if (dualCamLayoutCode > 0 && pipOesTexId != 0 && uPipTexLoc >= 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, pipOesTexId)
            GLES30.glUniform1i(uPipTexLoc, 2)
            if (uPipStMatrixLoc >= 0) GLES30.glUniformMatrix4fv(uPipStMatrixLoc, 1, false, pipStMatrix, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }

        quadVertices.position(0)
        GLES30.glEnableVertexAttribArray(aPositionLoc)
        GLES30.glVertexAttribPointer(aPositionLoc, 2, GLES30.GL_FLOAT, false, 16, quadVertices)

        quadVertices.position(2)
        GLES30.glEnableVertexAttribArray(aTexCoordLoc)
        GLES30.glVertexAttribPointer(aTexCoordLoc, 2, GLES30.GL_FLOAT, false, 16, quadVertices)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(aPositionLoc)
        GLES30.glDisableVertexAttribArray(aTexCoordLoc)
    }

    private fun setupReadbackFbo() {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        fboId = fbos[0]
        fboTexId = texs[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTexId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            FBO_W, FBO_H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, fboTexId, 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun recomputeCenterCropMvp() {
        val vw = viewWidth.toFloat().coerceAtLeast(1f)
        val vh = viewHeight.toFloat().coerceAtLeast(1f)
        val isRotated = (sensorOrientation == 90 || sensorOrientation == 270)
        val bw = if (isRotated) previewSize.height.toFloat() else previewSize.width.toFloat()
        val bh = if (isRotated) previewSize.width.toFloat() else previewSize.height.toFloat()

        val viewAspect = vw / vh
        val squeeze = config.anamorphicFactor.coerceIn(1.0f, 2.0f)

        Matrix.setIdentityM(mvpMatrix, 0)
        if (squeeze > 1.05f) {
            // Anamorphic Desqueeze Letterbox: fit full widescreen CinemaScope horizontally so user sees 100% of frame!
            val desqueezedAspect = (bw / bh.coerceAtLeast(1f)) * squeeze
            var sx = 1f
            var sy = 1f
            if (desqueezedAspect > viewAspect) {
                sy = viewAspect / desqueezedAspect
            } else {
                sx = desqueezedAspect / viewAspect
            }
            Matrix.scaleM(mvpMatrix, 0, sx, sy, 1f)
        } else {
            val bufferAspect = bw / bh.coerceAtLeast(1f)
            var sx = 1f
            var sy = 1f
            if (bufferAspect > viewAspect) {
                sx = bufferAspect / viewAspect
            } else {
                sy = viewAspect / bufferAspect
            }
            Matrix.scaleM(mvpMatrix, 0, sx, sy, 1f)
        }
    }

    private fun buildProgram(vertexSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed ($type): ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }


    private fun syncCustomLutTexture3d(lut: CubeLutData?) {
        if (lut == null) {
            uploadedLutId = null
            uploadedLutSize = 0
            return
        }
        if (lut.id == uploadedLutId && customLutTexId != 0) return

        if (customLutTexId == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            customLutTexId = ids[0]
        }

        val buf = ByteBuffer.allocateDirect(lut.rgbBytes.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(lut.rgbBytes)
                position(0)
            }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, customLutTexId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB8,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_UNSIGNED_BYTE,
            buf
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        uploadedLutId = lut.id
        uploadedLutSize = lut.size
    }

    private fun grabPipScreenSnapshot(): Bitmap? {
        return try {
            val w = viewWidth.coerceAtLeast(1)
            val h = viewHeight.coerceAtLeast(1)
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(buf)
            val flip = android.graphics.Matrix().apply { postScale(1f, -1f) }
            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, flip, true)
            if (upright !== raw) raw.recycle()
            upright
        } catch (_: Exception) {
            null
        }
    }

    fun releaseResources() {
        try {
            pipSurfaceTexture?.setOnFrameAvailableListener(null)
            pipSurfaceTexture?.release()
            pipSurfaceTexture = null
        } catch (_: Exception) {
        }
        if (pipOesTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(pipOesTexId), 0)
            pipOesTexId = 0
        }
        try {
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
            surfaceTexture = null
        } catch (_: Exception) {
        }
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            fboId = 0
        }
        if (fboTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(fboTexId), 0)
            fboTexId = 0
        }
        if (customLutTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(customLutTexId), 0)
            customLutTexId = 0
            uploadedLutId = null
            uploadedLutSize = 0
        }
        if (oesTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTexId), 0)
            oesTexId = 0
        }
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
    }
}
