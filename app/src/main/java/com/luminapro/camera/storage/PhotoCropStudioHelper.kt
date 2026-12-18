package com.luminapro.camera.storage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.luminapro.camera.model.CropAspectOption
import com.luminapro.camera.model.PhotoCropSettings
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object PhotoCropStudioHelper {

    fun computeCenteredAspectCropRect(
        srcWidth: Int,
        srcHeight: Int,
        aspectOption: CropAspectOption
    ): FloatArray {
        val w = srcWidth.coerceAtLeast(1).toFloat()
        val h = srcHeight.coerceAtLeast(1).toFloat()
        val targetRatio = when (aspectOption) {
            CropAspectOption.FREE -> null
            CropAspectOption.ORIGINAL -> w / h
            else -> aspectOption.ratio
        } ?: return floatArrayOf(0f, 0f, 1f, 1f)

        val curRatio = w / h
        var leftNorm = 0f
        var topNorm = 0f
        var rightNorm = 1f
        var bottomNorm = 1f

        if (curRatio > targetRatio) {
            val cropW = h * targetRatio
            val margin = ((w - cropW) * 0.5f / w).coerceIn(0f, 0.45f)
            leftNorm = margin
            rightNorm = 1f - margin
        } else if (curRatio < targetRatio) {
            val cropH = w / targetRatio
            val margin = ((h - cropH) * 0.5f / h).coerceIn(0f, 0.45f)
            topNorm = margin
            bottomNorm = 1f - margin
        }
        return floatArrayOf(leftNorm, topNorm, rightNorm, bottomNorm)
    }

    fun applyCropAndTransform(source: Bitmap, settings: PhotoCropSettings): Bitmap {
        if (!settings.isModified) return source

        var working = source
        val turns = ((settings.quarterTurnsCw % 4) + 4) % 4
        if (turns != 0 || settings.horizontalFlip) {
            val m = Matrix()
            if (turns != 0) m.postRotate((turns * 90).toFloat())
            if (settings.horizontalFlip) m.postScale(-1f, 1f)
            val transformed = Bitmap.createBitmap(working, 0, 0, working.width, working.height, m, true)
            if (transformed !== working && working !== source) working.recycle()
            working = transformed
        }

        if (abs(settings.straightenDeg) > 0.05f) {
            val w = working.width
            val h = working.height
            val rad = Math.toRadians(settings.straightenDeg.toDouble())
            val cosA = abs(cos(rad)).toFloat().coerceAtLeast(0.5f)
            val sinA = abs(sin(rad)).toFloat()
            // Inner inscribed rectangle free of rotated corner voids
            val innerW = max(64f, min(w.toFloat(), (w * cosA - h * sinA)))
            val innerH = max(64f, min(h.toFloat(), (h * cosA - w * sinA)))

            val rotCanvasBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(rotCanvasBmp)
            val rotMatrix = Matrix().apply {
                postRotate(settings.straightenDeg, w * 0.5f, h * 0.5f)
            }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(working, rotMatrix, paint)

            val cx = (w * 0.5f).roundToInt()
            val cy = (h * 0.5f).roundToInt()
            val cw = innerW.roundToInt().coerceIn(32, w)
            val ch = innerH.roundToInt().coerceIn(32, h)
            val sx = (cx - cw / 2).coerceIn(0, (w - cw).coerceAtLeast(0))
            val sy = (cy - ch / 2).coerceIn(0, (h - ch).coerceAtLeast(0))

            val straightened = Bitmap.createBitmap(rotCanvasBmp, sx, sy, cw, ch)
            rotCanvasBmp.recycle()
            if (working !== source && !working.isRecycled) working.recycle()
            working = straightened
        }

        val l = settings.cropLeft.coerceIn(0f, 0.9f)
        val t = settings.cropTop.coerceIn(0f, 0.9f)
        val r = settings.cropRight.coerceIn(l + 0.08f, 1f)
        val b = settings.cropBottom.coerceIn(t + 0.08f, 1f)

        val pxLeft = (l * working.width).roundToInt().coerceIn(0, (working.width - 2).coerceAtLeast(0))
        val pxTop = (t * working.height).roundToInt().coerceIn(0, (working.height - 2).coerceAtLeast(0))
        // Clamp crop size to the pixels actually remaining (a 16px floor can exceed
        // the bitmap on tiny sources / extreme crop positions -> createBitmap throws).
        val pxW = ((r - l) * working.width).roundToInt().coerceIn(1, (working.width - pxLeft).coerceAtLeast(1))
        val pxH = ((b - t) * working.height).roundToInt().coerceIn(1, (working.height - pxTop).coerceAtLeast(1))

        if (pxLeft == 0 && pxTop == 0 && pxW >= working.width - 2 && pxH >= working.height - 2) {
            return working
        }

        val cropped = Bitmap.createBitmap(working, pxLeft, pxTop, pxW, pxH)
        if (cropped !== working && working !== source && !working.isRecycled) {
            working.recycle()
        }
        return cropped
    }
}
