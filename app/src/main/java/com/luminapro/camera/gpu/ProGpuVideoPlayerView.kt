package com.luminapro.camera.gpu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.luminapro.camera.model.ColorGradeParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

data class VideoPlaybackState(
    val isPrepared: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val videoWidth: Int = 1920,
    val videoHeight: Int = 1080
)

class ProGpuVideoPlayerView(context: Context) : GLSurfaceView(context) {

    val renderer: ProGpuVideoRenderer
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var currentUri: Uri? = null
    private var isMuted: Boolean = false
    @Volatile
    private var trimStartMs: Int = 0
    @Volatile
    private var trimEndMs: Int = Int.MAX_VALUE

    var onPlaybackStateChanged: ((VideoPlaybackState) -> Unit)? = null

    private val progressPoller = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null) {
                try {
                    if (mp.isPlaying) {
                        val dur = mp.duration.coerceAtLeast(1)
                        val curPos = mp.currentPosition
                        val safeEnd = trimEndMs.coerceAtMost(dur)
                        val safeStart = trimStartMs.coerceIn(0, (safeEnd - 150).coerceAtLeast(0))
                        if (safeEnd < dur - 80 && curPos >= safeEnd) {
                            mp.seekTo(safeStart)
                        }
                        onPlaybackStateChanged?.invoke(
                            VideoPlaybackState(
                                isPrepared = true,
                                isPlaying = true,
                                positionMs = mp.currentPosition,
                                durationMs = dur,
                                videoWidth = mp.videoWidth,
                                videoHeight = mp.videoHeight
                            )
                        )
                        mainHandler.postDelayed(this, 90L)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        renderer = ProGpuVideoRenderer(this)
        renderer.onSurfaceTextureReady = { st ->
            videoSurface?.release()
            videoSurface = Surface(st)
            currentUri?.let { prepareMediaPlayer(it) }
        }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setVideoUri(uri: Uri) {
        if (currentUri == uri && mediaPlayer != null) return
        currentUri = uri
        if (videoSurface != null) {
            prepareMediaPlayer(uri)
        }
    }

    fun updateGrade(params: ColorGradeParams, applyLogToRec709: Boolean, showOriginal: Boolean) {
        renderer.updateGrade(params, applyLogToRec709, showOriginal)
        requestRender()
    }

    fun updateCustomLut(lutData: CubeLutData?) {
        renderer.setCustomLut(lutData)
        requestRender()
    }

    fun setAnamorphicFactor(factor: Float) {
        renderer.setAnamorphicFactor(factor)
        requestRender()
    }

    fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        try {
            if (mp.isPlaying) {
                mp.pause()
                mainHandler.removeCallbacks(progressPoller)
                emitState(isPlaying = false)
            } else {
                val dur = mp.duration.coerceAtLeast(1)
                val safeEnd = trimEndMs.coerceAtMost(dur)
                val safeStart = trimStartMs.coerceIn(0, (safeEnd - 150).coerceAtLeast(0))
                if (mp.currentPosition < safeStart || mp.currentPosition >= safeEnd - 80) {
                    mp.seekTo(safeStart)
                }
                mp.start()
                emitState(isPlaying = true)
                mainHandler.removeCallbacks(progressPoller)
                mainHandler.post(progressPoller)
            }
        } catch (_: Exception) {
        }
    }

    fun setTrimRangeMs(startMs: Int, endMs: Int) {
        trimStartMs = startMs.coerceAtLeast(0)
        trimEndMs = endMs.coerceAtLeast(trimStartMs + 250)
    }

    fun pausePlayback() {
        val mp = mediaPlayer ?: return
        try {
            if (mp.isPlaying) {
                mp.pause()
                mainHandler.removeCallbacks(progressPoller)
                emitState(isPlaying = false)
            }
        } catch (_: Exception) {
        }
    }

    fun seekToMs(ms: Int) {
        val mp = mediaPlayer ?: return
        try {
            mp.seekTo(ms.coerceIn(0, mp.duration.coerceAtLeast(1)))
            requestRender()
            emitState(isPlaying = mp.isPlaying)
        } catch (_: Exception) {
        }
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        val vol = if (muted) 0f else 1f
        try {
            mediaPlayer?.setVolume(vol, vol)
        } catch (_: Exception) {
        }
    }

    fun captureGradedFrame(onBitmapReady: (Bitmap?) -> Unit) {
        renderer.requestGradedFrameGrab { bmp ->
            mainHandler.post { onBitmapReady(bmp) }
        }
        requestRender()
    }

    private fun prepareMediaPlayer(uri: Uri) {
        releasePlayerOnly()
        val surf = videoSurface ?: return
        try {
            val mp = MediaPlayer().apply {
                setDataSource(context, uri)
                setSurface(surf)
                isLooping = true
                val vol = if (isMuted) 0f else 1f
                setVolume(vol, vol)
                setOnVideoSizeChangedListener { _, w, h ->
                    if (w > 0 && h > 0) {
                        renderer.updateVideoDimensions(w, h)
                        requestRender()
                    }
                }
                setOnPreparedListener { player ->
                    if (player.videoWidth > 0 && player.videoHeight > 0) {
                        renderer.updateVideoDimensions(player.videoWidth, player.videoHeight)
                    }
                    player.start()
                    emitState(isPlaying = true)
                    mainHandler.removeCallbacks(progressPoller)
                    mainHandler.post(progressPoller)
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (e: Exception) {
            Log.e("ProGpuVideoPlayer", "Failed to prepare MediaPlayer: ${e.message}")
        }
    }

    private fun emitState(isPlaying: Boolean) {
        val mp = mediaPlayer ?: return
        try {
            onPlaybackStateChanged?.invoke(
                VideoPlaybackState(
                    isPrepared = true,
                    isPlaying = isPlaying,
                    positionMs = mp.currentPosition,
                    durationMs = mp.duration.coerceAtLeast(1),
                    videoWidth = mp.videoWidth,
                    videoHeight = mp.videoHeight
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun releasePlayerOnly() {
        mainHandler.removeCallbacks(progressPoller)
        try {
            mediaPlayer?.stop()
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    fun releaseAll() {
        releasePlayerOnly()
        try {
            videoSurface?.release()
        } catch (_: Exception) {
        }
        videoSurface = null
        queueEvent { renderer.releaseResources() }
    }
}

class ProGpuVideoRenderer(
    private val glView: GLSurfaceView
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "ProGpuVideoRenderer"

        private const val VERTEX_ES3 = """#version 300 es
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

        // Full Real-Time GPU Video Color Grading Fragment Shader:
        // Log-to-Rec.709 Conversion + Exposure + Contrast + Highlights/Shadows +
        // White Balance (Temp/Tint) + Leica/Apple LUTs + Saturation/Vibrance + Vignette!
        private const val FRAGMENT_ES3 = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

uniform samplerExternalOES uVideoTex;
uniform int uShowOriginal;
uniform int uLogTo709;
uniform int uLutPreset;
uniform float uExposure;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uTemperature;
uniform float uTint;
uniform float uSaturation;
uniform float uVibrance;
uniform float uVignette;
uniform highp sampler3D uCustomLutTex;
uniform int uHasCustomLut;
uniform float uCustomLutSize;
uniform float uCustomLutStrength;

in vec2 vTexCoord;
in vec2 vScreenUv;
out vec4 fragColor;

float calcLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

void main() {
    vec3 c = texture(uVideoTex, vTexCoord).rgb;

    if (uShowOriginal == 1) {
        fragColor = vec4(c, 1.0);
        return;
    }

    // 1. Optional Log-to-Rec.709 Base Conversion for Cinematic Log Videos
    if (uLogTo709 == 1) {
        vec3 x = clamp((c - 0.06) / 0.89, 0.0, 1.0);
        vec3 s = x * x * (3.0 - 2.0 * x);
        c = mix(x, s, 0.72);
        float l0 = calcLuma(c);
        c = clamp(mix(vec3(l0), c, 1.22), 0.0, 1.0);
    }

    // 2. Exposure
    c *= exp2(uExposure);

    // 3. White Balance (Temperature & Tint)
    c.r += uTemperature * 0.14 + uTint * 0.06;
    c.g -= uTint * 0.08;
    c.b -= uTemperature * 0.14 + uTint * 0.04;

    // 4. Highlights & Shadows
    float luma = calcLuma(c);
    float shadowMask = pow(clamp(1.0 - luma, 0.0, 1.0), 2.0);
    float highMask = pow(clamp(luma, 0.0, 1.0), 2.0);
    c += (uShadows * 0.28 * shadowMask + uHighlights * 0.28 * highMask);

    // 5. Contrast
    c = (c - 0.5) * (1.0 + uContrast) + 0.5;

    // 6. Leica & Apple Color Profile LUTs (exact match to C++ photo engine!)
    if (uLutPreset == 1) {
        c *= vec3(1.04, 1.02, 1.05);
    } else if (uLutPreset == 2) {
        c = vec3(
            pow(clamp(c.r, 0.0, 1.0), 1.06) * 1.03,
            pow(clamp(c.g, 0.0, 1.0), 1.08),
            pow(clamp(c.b, 0.0, 1.0), 1.10) * 0.97
        );
    } else if (uLutPreset == 3) {
        c = (c - 0.5) * 1.18 + 0.5;
    } else if (uLutPreset == 4) {
        float l = clamp(calcLuma(c), 0.0, 1.0);
        c.r += l * 0.07 - (1.0 - l) * 0.05;
        c.g += (1.0 - l) * 0.02;
        c.b += (1.0 - l) * 0.09 - l * 0.04;
    } else if (uLutPreset == 5) {
        float bw = dot(c, vec3(0.25, 0.62, 0.13));
        bw = (bw - 0.5) * 1.28 + 0.5;
        c = vec3(bw);
    }

    // 6B. Part 12: Custom .cube 3D LUT (Hardware Trilinear GL_TEXTURE_3D!)
    if (uHasCustomLut == 1 && uCustomLutSize > 1.5) {
        vec3 lutUv = (clamp(c, 0.0, 1.0) * (uCustomLutSize - 1.0) + 0.5) / uCustomLutSize;
        c = mix(c, texture(uCustomLutTex, lutUv).rgb, clamp(uCustomLutStrength, 0.0, 1.0));
    }

    // 7. Saturation & Vibrance
    float l2 = calcLuma(c);
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float satMult = (1.0 + uSaturation) + uVibrance * (1.0 - (maxC - minC));
    c = mix(vec3(l2), c, satMult);

    // 8. Vignette (+ subtle Leica Authentic natural lens vignette)
    float totalVig = uVignette + (uLutPreset == 2 ? 0.20 : 0.0);
    if (totalVig > 0.001) {
        vec2 uv = vScreenUv * 2.0 - 1.0;
        float vig = clamp(1.0 - dot(uv, uv) * totalVig * 0.42, 0.25, 1.0);
        c *= vig;
    }

    fragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

        private const val VERTEX_ES2 = """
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

        private const val FRAGMENT_ES2 = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uVideoTex;
uniform int uShowOriginal;
uniform int uLogTo709;
uniform int uLutPreset;
uniform float uExposure;
uniform float uContrast;
uniform float uSaturation;
varying vec2 vTexCoord;
varying vec2 vScreenUv;
void main() {
    vec3 c = texture2D(uVideoTex, vTexCoord).rgb;
    if (uShowOriginal == 0) {
        if (uLogTo709 == 1) {
            vec3 x = clamp((c - 0.06) / 0.89, 0.0, 1.0);
            c = mix(x, x * x * (3.0 - 2.0 * x), 0.72);
        }
        c *= pow(2.0, uExposure);
        c = (c - 0.5) * (1.0 + uContrast) + 0.5;
        if (uLutPreset == 5) {
            float bw = (dot(c, vec3(0.25, 0.62, 0.13)) - 0.5) * 1.28 + 0.5;
            c = vec3(bw);
        }
        float l = dot(c, vec3(0.299, 0.587, 0.114));
        c = mix(vec3(l), c, 1.0 + uSaturation);
    }
    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    var onSurfaceTextureReady: ((SurfaceTexture) -> Unit)? = null

    @Volatile
    private var grade = ColorGradeParams()
    @Volatile
    private var logTo709 = false
    @Volatile
    private var showOriginal = false
    @Volatile
    private var pendingGrabCallback: ((Bitmap?) -> Unit)? = null

    private var viewW = 1080
    private var viewH = 1080
    private var videoW = 1920
    private var videoH = 1080
    @Volatile
    private var anamorphicFactor = 1.0f

    private var program = 0
    private var oesTexId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var frameAvailable = false

    private var aPositionLoc = 0
    private var aTexCoordLoc = 1
    private var uMvpMatrixLoc = -1
    private var uStMatrixLoc = -1
    private var uVideoTexLoc = -1
    private var uShowOriginalLoc = -1
    private var uLogTo709Loc = -1
    private var uLutPresetLoc = -1
    private var uExposureLoc = -1
    private var uContrastLoc = -1
    private var uHighlightsLoc = -1
    private var uShadowsLoc = -1
    private var uTemperatureLoc = -1
    private var uTintLoc = -1
    private var uSaturationLoc = -1
    private var uVibranceLoc = -1
    private var uVignetteLoc = -1
    private var uCustomLutTexLoc = -1
    private var uHasCustomLutLoc = -1
    private var uCustomLutSizeLoc = -1
    private var uCustomLutStrengthLoc = -1

    private var customLutTexId = 0
    private var uploadedLutId: String? = null
    private var uploadedLutSize: Int = 0
    @Volatile
    private var pendingCustomLut: CubeLutData? = null
    @Volatile
    private var customLutDirty: Boolean = false

    private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val mvpMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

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

    fun updateGrade(params: ColorGradeParams, applyLog709: Boolean, original: Boolean) {
        grade = params
        logTo709 = applyLog709
        showOriginal = original
    }

    fun setCustomLut(lut: CubeLutData?) {
        pendingCustomLut = lut
        customLutDirty = true
    }

    fun updateVideoDimensions(w: Int, h: Int) {
        videoW = w.coerceAtLeast(1)
        videoH = h.coerceAtLeast(1)
        recomputeFitMvp()
    }

    fun setAnamorphicFactor(factor: Float) {
        anamorphicFactor = factor.coerceIn(1.0f, 2.0f)
        recomputeFitMvp()
    }

    fun requestGradedFrameGrab(callback: (Bitmap?) -> Unit) {
        pendingGrabCallback = callback
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        program = buildProgram(VERTEX_ES3, FRAGMENT_ES3)
        if (program == 0) {
            program = buildProgram(VERTEX_ES2, FRAGMENT_ES2)
        }
        if (program != 0) {
            aPositionLoc = GLES30.glGetAttribLocation(program, "aPosition")
            aTexCoordLoc = GLES30.glGetAttribLocation(program, "aTexCoord")
            uMvpMatrixLoc = GLES30.glGetUniformLocation(program, "uMvpMatrix")
            uStMatrixLoc = GLES30.glGetUniformLocation(program, "uStMatrix")
            uVideoTexLoc = GLES30.glGetUniformLocation(program, "uVideoTex")
            uShowOriginalLoc = GLES30.glGetUniformLocation(program, "uShowOriginal")
            uLogTo709Loc = GLES30.glGetUniformLocation(program, "uLogTo709")
            uLutPresetLoc = GLES30.glGetUniformLocation(program, "uLutPreset")
            uExposureLoc = GLES30.glGetUniformLocation(program, "uExposure")
            uContrastLoc = GLES30.glGetUniformLocation(program, "uContrast")
            uHighlightsLoc = GLES30.glGetUniformLocation(program, "uHighlights")
            uShadowsLoc = GLES30.glGetUniformLocation(program, "uShadows")
            uTemperatureLoc = GLES30.glGetUniformLocation(program, "uTemperature")
            uTintLoc = GLES30.glGetUniformLocation(program, "uTint")
            uSaturationLoc = GLES30.glGetUniformLocation(program, "uSaturation")
            uVibranceLoc = GLES30.glGetUniformLocation(program, "uVibrance")
            uVignetteLoc = GLES30.glGetUniformLocation(program, "uVignette")
            uCustomLutTexLoc = GLES30.glGetUniformLocation(program, "uCustomLutTex")
            uHasCustomLutLoc = GLES30.glGetUniformLocation(program, "uHasCustomLut")
            uCustomLutSizeLoc = GLES30.glGetUniformLocation(program, "uCustomLutSize")
            uCustomLutStrengthLoc = GLES30.glGetUniformLocation(program, "uCustomLutStrength")
        }

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        oesTexId = tex[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(oesTexId)
        st.setOnFrameAvailableListener {
            synchronized(this) { frameAvailable = true }
            glView.requestRender()
        }
        surfaceTexture = st
        mainHandler.post { onSurfaceTextureReady?.invoke(st) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewW, viewH)
        recomputeFitMvp()
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        val latch = synchronized(this) {
            val avail = frameAvailable
            frameAvailable = false
            avail
        }
        if (latch) {
            try {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
            } catch (_: Exception) {
                return
            }
        }
        if (program == 0) return
        if (customLutDirty) {
            customLutDirty = false
            syncCustomLutTexture3d(pendingCustomLut)
        }

        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        drawGradedQuad(mvpMatrix)

        // If user tapped "Grab Graded Still Frame", read back the rendered GPU frame upright!
        val grabCb = pendingGrabCallback
        if (grabCb != null) {
            pendingGrabCallback = null
            grabCb(readFramebufferBitmap())
        }
    }

    private fun drawGradedQuad(matrix: FloatArray) {
        val g = grade
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        if (uVideoTexLoc >= 0) GLES30.glUniform1i(uVideoTexLoc, 0)
        if (uMvpMatrixLoc >= 0) GLES30.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, matrix, 0)
        if (uStMatrixLoc >= 0) GLES30.glUniformMatrix4fv(uStMatrixLoc, 1, false, stMatrix, 0)
        if (uShowOriginalLoc >= 0) GLES30.glUniform1i(uShowOriginalLoc, if (showOriginal) 1 else 0)
        if (uLogTo709Loc >= 0) GLES30.glUniform1i(uLogTo709Loc, if (logTo709) 1 else 0)
        if (uLutPresetLoc >= 0) GLES30.glUniform1i(uLutPresetLoc, g.profile.lutIndex)
        if (uExposureLoc >= 0) GLES30.glUniform1f(uExposureLoc, g.exposure)
        if (uContrastLoc >= 0) GLES30.glUniform1f(uContrastLoc, g.contrast)
        if (uHighlightsLoc >= 0) GLES30.glUniform1f(uHighlightsLoc, g.highlights)
        if (uShadowsLoc >= 0) GLES30.glUniform1f(uShadowsLoc, g.shadows)
        if (uTemperatureLoc >= 0) GLES30.glUniform1f(uTemperatureLoc, g.temperature)
        if (uTintLoc >= 0) GLES30.glUniform1f(uTintLoc, g.tint)
        if (uSaturationLoc >= 0) GLES30.glUniform1f(uSaturationLoc, g.saturation)
        if (uVibranceLoc >= 0) GLES30.glUniform1f(uVibranceLoc, g.vibrance)
        if (uVignetteLoc >= 0) GLES30.glUniform1f(uVignetteLoc, g.vignette)
        val hasLut = (customLutTexId != 0 && uploadedLutSize >= 2)
        if (uHasCustomLutLoc >= 0) GLES30.glUniform1i(uHasCustomLutLoc, if (hasLut) 1 else 0)
        if (uCustomLutSizeLoc >= 0) GLES30.glUniform1f(uCustomLutSizeLoc, uploadedLutSize.toFloat())
        if (uCustomLutStrengthLoc >= 0) GLES30.glUniform1f(uCustomLutStrengthLoc, g.customLutStrength)
        if (hasLut && uCustomLutTexLoc >= 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, customLutTexId)
            GLES30.glUniform1i(uCustomLutTexLoc, 1)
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

    private fun readFramebufferBitmap(): Bitmap? {
        return try {
            val buf = ByteBuffer.allocateDirect(viewW * viewH * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, viewW, viewH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val raw = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(buf)
            // Flip vertically (OpenGL origin is bottom-left)
            val flip = android.graphics.Matrix().apply { postScale(1f, -1f) }
            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, flip, true)
            if (upright !== raw) raw.recycle()
            upright
        } catch (_: Exception) {
            null
        }
    }

    private fun recomputeFitMvp() {
        val viewAspect = viewW.toFloat() / viewH.toFloat().coerceAtLeast(1f)
        val vidAspect = (videoW.toFloat() / videoH.toFloat().coerceAtLeast(1f)) * anamorphicFactor
        var sx = 1f
        var sy = 1f
        if (vidAspect > viewAspect) {
            sy = viewAspect / vidAspect
        } else {
            sx = vidAspect / viewAspect
        }
        Matrix.setIdentityM(mvpMatrix, 0)
        Matrix.scaleM(mvpMatrix, 0, sx, sy, 1f)
    }

    private fun buildProgram(vSrc: String, fSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vSrc)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fSrc)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val st = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, st, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (st[0] == 0) {
            Log.e(TAG, "Link error: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val st = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, st, 0)
        if (st[0] == 0) {
            Log.e(TAG, "Compile error ($type): ${GLES30.glGetShaderInfoLog(shader)}")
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

    fun releaseResources() {
        try {
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
            surfaceTexture = null
        } catch (_: Exception) {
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
