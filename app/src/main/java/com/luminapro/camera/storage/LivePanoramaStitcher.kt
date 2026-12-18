package com.luminapro.camera.storage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Part 17: Live Panorama Frame Strip & Multi-Frame Horizontal Stitcher.
 * Estimates horizontal pan shift between consecutive frames using luma column profiles
 * and composites strips seamlessly with cross-dissolve feathering.
 */
class LivePanoramaStitcher(
    private val maxFrames: Int = 10
) {
    private val stripFrames = mutableListOf<Bitmap>()
    private val stripDxPx = mutableListOf<Int>() // horizontal shift relative to previous frame (in frame px)
    private var accumulatedShiftNorm: Float = 0f
    private var sweepDir: Int = 0 // -1 left, +1 right, 0 unknown

    val frameCount: Int get() = stripFrames.size
    val isFull: Boolean get() = stripFrames.size >= maxFrames
    val accumulatedYawDeg: Float get() = accumulatedShiftNorm * 48f
    val direction: Int get() = sweepDir

    fun reset() {
        stripFrames.forEach { if (!it.isRecycled) it.recycle() }
        stripFrames.clear()
        stripDxPx.clear()
        accumulatedShiftNorm = 0f
        sweepDir = 0
    }

    fun addFrame(frame: Bitmap): Boolean {
        if (stripFrames.size >= maxFrames) return false
        if (stripFrames.isEmpty()) {
            stripFrames.add(frame)
            stripDxPx.add(0)
            return true
        }
        val prev = stripFrames.last()
        val shiftPx = estimateHorizontalShiftPx(prev, frame)
        val normShift = shiftPx.toFloat() / max(1, frame.width).toFloat()

        // Ignore tiny jitter (< 2.5% width) so stationary hold doesn't stack duplicate frames
        if (abs(normShift) < 0.025f && stripFrames.size > 1) {
            frame.recycle()
            return false
        }

        if (sweepDir == 0 && abs(normShift) >= 0.035f) {
            sweepDir = if (normShift > 0f) 1 else -1
        }
        accumulatedShiftNorm += abs(normShift)
        stripFrames.add(frame)
        stripDxPx.add(shiftPx)
        return true
    }

    fun stitchPanoramaBitmap(maxOutputWidth: Int = 4600): Bitmap? {
        if (stripFrames.isEmpty()) return null
        if (stripFrames.size == 1) {
            val single = stripFrames.first()
            return single.copy(Bitmap.Config.ARGB_8888, false)
        }

        // Normalize all strips to uniform height for clean horizontal alignment
        val targetH = stripFrames.minOf { it.height }.coerceIn(480, 1440)
        val scaled = stripFrames.map { bmp ->
            val w = ((bmp.width.toFloat() * targetH.toFloat()) / bmp.height.coerceAtLeast(1).toFloat())
                .roundToInt().coerceAtLeast(64)
            if (bmp.width == w && bmp.height == targetH) {
                bmp.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(bmp, w, targetH, true)
            }
        }

        // Compute X offset for each strip in composite canvas coordinates
        val xOffsets = IntArray(scaled.size)
        for (i in 1 until scaled.size) {
            val prevOrigW = stripFrames[i - 1].width.coerceAtLeast(1).toFloat()
            val prevScaledW = scaled[i - 1].width.toFloat()
            val stepPx = (stripDxPx[i] * (prevScaledW / prevOrigW)).roundToInt()
            // Clamp step between 12% and 75% of strip width so strips always overlap & stay compact
            val minStep = max(24, (scaled[i - 1].width * 0.14f).roundToInt())
            val maxStep = max(minStep + 8, (scaled[i - 1].width * 0.72f).roundToInt())
            val clampedStep = if (abs(stepPx) < minStep) {
                val dir = if (sweepDir != 0) sweepDir else 1
                dir * (scaled[i - 1].width * 0.28f).roundToInt().coerceIn(minStep, maxStep)
            } else {
                val dir = if (stepPx >= 0) 1 else -1
                dir * abs(stepPx).coerceIn(minStep, maxStep)
            }
            xOffsets[i] = xOffsets[i - 1] + clampedStep
        }

        val minX = xOffsets.minOrNull() ?: 0
        var maxX = 0
        for (i in scaled.indices) {
            xOffsets[i] -= minX
            maxX = max(maxX, xOffsets[i] + scaled[i].width)
        }

        val panoW = maxX.coerceIn(scaled.first().width, maxOutputWidth)
        val shrink = if (maxX > panoW) panoW.toFloat() / maxX.toFloat() else 1f
        val finalW = (maxX * shrink).roundToInt().coerceAtLeast(64)
        val finalH = (targetH * shrink).roundToInt().coerceAtLeast(64)

        val out = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        for (i in scaled.indices) {
            val sBmp = scaled[i]
            val dstLeft = (xOffsets[i] * shrink).roundToInt()
            val dstW = (sBmp.width * shrink).roundToInt().coerceAtLeast(1)
            val dstRect = Rect(dstLeft, 0, dstLeft + dstW, finalH)
            if (i == 0) {
                canvas.drawBitmap(sBmp, null, dstRect, paint)
            } else {
                // Feather alpha across overlap seam so joins stay smooth
                val prevRight = ((xOffsets[i - 1] + scaled[i - 1].width) * shrink).roundToInt()
                val overlapW = (prevRight - dstLeft).coerceAtLeast(0)
                if (overlapW in 8..(dstW / 2)) {
                    val alphaStep = (255f / overlapW.toFloat()).roundToInt().coerceIn(1, 255)
                    for (col in 0 until overlapW) {
                        val a = ((col + 1) * alphaStep).coerceIn(16, 255)
                        paint.alpha = a
                        val srcX0 = ((col.toFloat() / dstW.toFloat()) * sBmp.width).roundToInt().coerceIn(0, sBmp.width - 1)
                        val srcX1 = (((col + 1).toFloat() / dstW.toFloat()) * sBmp.width).roundToInt().coerceIn(srcX0 + 1, sBmp.width)
                        canvas.drawBitmap(
                            sBmp,
                            Rect(srcX0, 0, srcX1, sBmp.height),
                            Rect(dstLeft + col, 0, dstLeft + col + 1, finalH),
                            paint
                        )
                    }
                    paint.alpha = 255
                    val remSrcX0 = ((overlapW.toFloat() / dstW.toFloat()) * sBmp.width).roundToInt().coerceIn(0, sBmp.width)
                    if (remSrcX0 < sBmp.width) {
                        canvas.drawBitmap(
                            sBmp,
                            Rect(remSrcX0, 0, sBmp.width, sBmp.height),
                            Rect(dstLeft + overlapW, 0, dstLeft + dstW, finalH),
                            paint
                        )
                    }
                } else {
                    canvas.drawBitmap(sBmp, null, dstRect, paint)
                }
            }
            if (sBmp !== stripFrames[i] && !sBmp.isRecycled) sBmp.recycle()
        }
        return out
    }

    private fun estimateHorizontalShiftPx(prev: Bitmap, cur: Bitmap): Int {
        val sampleW = 128
        val sampleH = 72
        val pSmall = Bitmap.createScaledBitmap(prev, sampleW, sampleH, false)
        val cSmall = Bitmap.createScaledBitmap(cur, sampleW, sampleH, false)
        try {
            val pPx = IntArray(sampleW * sampleH)
            val cPx = IntArray(sampleW * sampleH)
            pSmall.getPixels(pPx, 0, sampleW, 0, 0, sampleW, sampleH)
            cSmall.getPixels(cPx, 0, sampleW, 0, 0, sampleW, sampleH)

            val pCol = FloatArray(sampleW)
            val cCol = FloatArray(sampleW)
            for (x in 0 until sampleW) {
                var sumP = 0f
                var sumC = 0f
                for (y in 8 until sampleH - 8) {
                    val idx = y * sampleW + x
                    val pp = pPx[idx]
                    val cp = cPx[idx]
                    sumP += 0.299f * ((pp shr 16) and 0xFF) + 0.587f * ((pp shr 8) and 0xFF) + 0.114f * (pp and 0xFF)
                    sumC += 0.299f * ((cp shr 16) and 0xFF) + 0.587f * ((cp shr 8) and 0xFF) + 0.114f * (cp and 0xFF)
                }
                val denom = (sampleH - 16).coerceAtLeast(1).toFloat()
                pCol[x] = sumP / denom
                cCol[x] = sumC / denom
            }

            var bestShift = 0
            var bestSad = Float.MAX_VALUE
            val maxShiftSmall = sampleW / 2
            for (shift in -maxShiftSmall..maxShiftSmall) {
                var sad = 0f
                var count = 0
                for (x in 0 until sampleW) {
                    val pxIdx = x + shift
                    if (pxIdx in 0 until sampleW) {
                        sad += abs(pCol[pxIdx] - cCol[x])
                        count++
                    }
                }
                if (count >= 24) {
                    val avgSad = sad / count.toFloat()
                    if (avgSad < bestSad) {
                        bestSad = avgSad
                        bestShift = shift
                    }
                }
            }
            return (bestShift.toFloat() / sampleW.toFloat() * cur.width.toFloat()).roundToInt()
        } finally {
            pSmall.recycle()
            cSmall.recycle()
        }
    }
}
