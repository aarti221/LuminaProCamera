package com.luminapro.camera.nativebridge

import android.graphics.Bitmap

object NativeImageEngine {
    init {
        System.loadLibrary("luminapro_native")
    }

    // Part 2: Streaming Full-Sensor (50MP/64MP/108MP+) Multi-Exposure HDR + Super-Resolution
    external fun nativeComputeSharpnessAndExposure(
        proxyBitmap: Bitmap,
        outMetrics: FloatArray
    ): Boolean

    external fun nativeEstimateGradientShift(
        refProxy: Bitmap,
        curProxy: Bitmap,
        outShiftXY: FloatArray
    ): Float

    external fun nativeCreateHdrMfsrSession(
        outWidth: Int,
        outHeight: Int
    ): Long

    external fun nativeAccumulateHdrFrame(
        sessionHandle: Long,
        frameBitmap: Bitmap,
        shiftX: Float,
        shiftY: Float,
        exposureRatio: Float,
        isReference: Boolean
    ): Boolean

    external fun nativeFinalizeHdrMfsrSession(
        sessionHandle: Long,
        outputBitmap: Bitmap,
        detailStrength: Float = 1.15f,
        localToneBoost: Float = 0.26f
    ): Boolean

    external fun nativeDestroyHdrMfsrSession(sessionHandle: Long)

    // Part 5: True Multi-Frame Night Mode (12-16 Frame Temporal Noise Reduction + Highlight Guard)
    external fun nativeCreateNightSession(
        outWidth: Int,
        outHeight: Int
    ): Long

    external fun nativeAccumulateNightFrame(
        sessionHandle: Long,
        frameBitmap: Bitmap,
        shiftX: Float,
        shiftY: Float,
        exposureRatio: Float,
        isReference: Boolean
    ): Boolean

    external fun nativeFinalizeNightSession(
        sessionHandle: Long,
        outputBitmap: Bitmap,
        shadowLift: Float = 0.55f,
        chromaDenoiseStrength: Float = 0.72f
    ): Boolean

    external fun nativeDestroyNightSession(sessionHandle: Long)

    // Part 5: Ultra HDR Gainmap Generator (1/4-Res Linear Luminance Headroom Map for Android 14+ OLED HDR!)
    external fun nativeGenerateUltraHdrGainmap(
        sdrBitmap: Bitmap,
        outGainmapBitmap: Bitmap,
        highlightBoostScale: Float = 1.0f
    ): Boolean

    // Part 3: Real Hardware 8-Frame Pro Portrait (4 High-Res + 4 Optical Focus-Sweep Depth)
    external fun nativeBuildPortrait8FrameMaps(
        hiResFrames: Array<Bitmap>,
        depthFrames: Array<Bitmap>,
        depthDiopters: FloatArray,
        subjectDiopter: Float,
        maskData: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        personDetected: Boolean,
        tapFocusNormX: Float,
        tapFocusNormY: Float,
        outCleanSharpBitmap: Bitmap,
        outDepthAlphaBitmap: Bitmap
    ): Boolean

    external fun nativeRenderPortraitBokeh(
        cleanSharpBitmap: Bitmap,
        depthAlphaBitmap: Bitmap,
        outputBitmap: Bitmap,
        fStop: Float,
        focusDepth: Float,
        bokehStyle: Int
    ): Boolean

    // Part 8: Gallery Portrait Studio (Converts painted + person-detected mask into RGB-Guided Hair Alpha + Depth Map)
    external fun nativeBuildManualPortraitDepthMap(
        srcBitmap: Bitmap,
        maskBitmap: Bitmap,
        outDepthAlphaBitmap: Bitmap,
        featherStrength: Float = 0.25f,
        edgeAwareMatting: Boolean = true
    ): Boolean

    // Legacy compatibility wrappers
    external fun nativeSuperResolveBurst(
        inputBitmaps: Array<Bitmap>,
        outputBitmap: Bitmap,
        detailStrength: Float = 1.15f
    ): Boolean

    external fun nativeProcessPortrait8Frame(
        hiResFrames: Array<Bitmap>,
        depthFrames: Array<Bitmap>,
        maskData: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        outputBitmap: Bitmap,
        fStop: Float = 2.0f
    ): Boolean

    external fun nativeApplyColorGrade(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        exposure: Float,
        contrast: Float,
        highlights: Float,
        shadows: Float,
        temperature: Float,
        tint: Float,
        saturation: Float,
        vibrance: Float,
        sharpness: Float,
        vignette: Float,
        lutPreset: Int
    ): Boolean

    // Part 12: Multi-Threaded C++17 Trilinear .cube 3D LUT Engine (Photos & Studio Exports!)
    external fun nativeApplyCube3dLut(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        lutData: FloatArray,
        lutSize: Int,
        strength: Float
    ): Boolean

    // Part 15: Streaming Long-Exposure ND Simulator (Silky Water + Light Trails)
    external fun nativeCreateLongExpSession(
        outWidth: Int,
        outHeight: Int,
        mode: Int
    ): Long

    external fun nativeAccumulateLongExpFrame(
        sessionHandle: Long,
        frameBitmap: Bitmap,
        shiftX: Float,
        shiftY: Float
    ): Boolean

    external fun nativeFinalizeLongExpSession(
        sessionHandle: Long,
        outputBitmap: Bitmap,
        trailGlowBoost: Float = 1.0f
    ): Boolean

    external fun nativeDestroyLongExpSession(sessionHandle: Long)
}
