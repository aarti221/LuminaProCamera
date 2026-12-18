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

    // Part 3: Real Hardware 8-Frame Pro Portrait (4 High-Res + 4 Optical Focus-Sweep Depth)
    // Outputs BOTH the crisp 4-frame merged clean subject AND the packed RGB Depth+HairAlpha map
    // (R = RGB-Guided Hair Alpha Matte, G = Physical Continuous Depth 0..1, B = Core Subject Mask)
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

    // Part 3: Physical Variable-Aperture Optical Bokeh Renderer (used both at capture AND live in Gallery Refocus!)
    external fun nativeRenderPortraitBokeh(
        cleanSharpBitmap: Bitmap,
        depthAlphaBitmap: Bitmap,
        outputBitmap: Bitmap,
        fStop: Float,
        focusDepth: Float,       // 0.0 = subject foreground, 1.0 = far background (tap anywhere in Gallery!)
        bokehStyle: Int          // 0 = Natural Optical, 1 = Leica Noctilux Swirl, 2 = Creamy Studio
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
}
