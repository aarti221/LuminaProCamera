package com.luminapro.camera.nativebridge

import android.graphics.Bitmap

object NativeImageEngine {
    init {
        System.loadLibrary("luminapro_native")
    }

    // Part 2: Real Streaming Full-Sensor (50MP/64MP/108MP+) Multi-Exposure HDR + Super-Resolution
    external fun nativeComputeSharpnessAndExposure(
        proxyBitmap: Bitmap,
        outMetrics: FloatArray // [0]=sharpness, [1]=meanLuma, [2]=highlightClipRatio, [3]=shadowCrushRatio
    ): Boolean

    external fun nativeEstimateGradientShift(
        refProxy: Bitmap,
        curProxy: Bitmap,
        outShiftXY: FloatArray // [0]=dx, [1]=dy in proxy pixel space
    ): Float // alignment confidence 0..1

    external fun nativeCreateHdrMfsrSession(
        outWidth: Int,
        outHeight: Int
    ): Long

    external fun nativeAccumulateHdrFrame(
        sessionHandle: Long,
        frameBitmap: Bitmap,
        shiftX: Float,
        shiftY: Float,
        exposureRatio: Float, // actual linear exposure multiplier relative to anchor frame (e.g., 0.25 for -2EV, 4.0 for +2EV)
        isReference: Boolean
    ): Boolean

    external fun nativeFinalizeHdrMfsrSession(
        sessionHandle: Long,
        outputBitmap: Bitmap,
        detailStrength: Float = 1.15f,
        localToneBoost: Float = 0.26f
    ): Boolean

    external fun nativeDestroyHdrMfsrSession(sessionHandle: Long)

    // Legacy burst entry point (kept for compatibility)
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
