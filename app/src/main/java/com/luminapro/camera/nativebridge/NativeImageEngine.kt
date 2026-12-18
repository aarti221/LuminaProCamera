package com.luminapro.camera.nativebridge

import android.graphics.Bitmap

object NativeImageEngine {
    init {
        System.loadLibrary("luminapro_native")
    }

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
