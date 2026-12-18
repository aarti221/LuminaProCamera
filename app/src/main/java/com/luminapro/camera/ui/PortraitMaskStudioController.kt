package com.luminapro.camera.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Manages the interactive selective Blur / Keep-Sharp mask for the Part 8 Gallery Portrait Studio.
 * Convention inside maskBitmap (ARGB_8888):
 *   - Red channel = 255 (Color.RED)   -> KEEP SHARP (Foreground / Unblurred)
 *   - Red channel = 0   (Color.BLACK) -> ADD BLUR   (Background / Optical Bokeh)
 */
class PortraitMaskStudioController(
    photoWidth: Int,
    photoHeight: Int,
    maxMaskDim: Int = 512
) {
    val maskWidth: Int
    val maskHeight: Int

    private var currentMask: Bitmap
    private val undoStack = ArrayDeque<Bitmap>()
    private val redoStack = ArrayDeque<Bitmap>()
    private val maxHistory = 16

    init {
        val scale = min(1f, maxMaskDim.toFloat() / max(photoWidth, photoHeight).coerceAtLeast(1).toFloat())
        maskWidth = (photoWidth * scale).roundToInt().coerceAtLeast(64)
        maskHeight = (photoHeight * scale).roundToInt().coerceAtLeast(64)
        currentMask = Bitmap.createBitmap(maskWidth, maskHeight, Bitmap.Config.ARGB_8888)
        // Default: everything sharp until user runs Detect Person or paints Blur/Sharp areas
        currentMask.eraseColor(Color.RED)
    }

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun getMaskBitmap(): Bitmap = currentMask

    fun saveUndoSnapshot() {
        val copy = currentMask.copy(Bitmap.Config.ARGB_8888, false)
        undoStack.addLast(copy)
        while (undoStack.size > maxHistory) {
            undoStack.removeFirst().recycle()
        }
        clearRedo()
    }

    fun undo(): Boolean {
        if (undoStack.isEmpty()) return false
        redoStack.addLast(currentMask.copy(Bitmap.Config.ARGB_8888, false))
        val prev = undoStack.removeLast()
        currentMask.recycle()
        currentMask = prev.copy(Bitmap.Config.ARGB_8888, true)
        prev.recycle()
        return true
    }

    fun redo(): Boolean {
        if (redoStack.isEmpty()) return false
        undoStack.addLast(currentMask.copy(Bitmap.Config.ARGB_8888, false))
        val next = redoStack.removeLast()
        currentMask.recycle()
        currentMask = next.copy(Bitmap.Config.ARGB_8888, true)
        next.recycle()
        return true
    }

    fun fillAllSharp() {
        saveUndoSnapshot()
        currentMask.eraseColor(Color.RED)
    }

    fun fillAllBlur() {
        saveUndoSnapshot()
        currentMask.eraseColor(Color.BLACK)
    }

    fun invertMask() {
        saveUndoSnapshot()
        val px = IntArray(maskWidth * maskHeight)
        currentMask.getPixels(px, 0, maskWidth, 0, 0, maskWidth, maskHeight)
        for (i in px.indices) {
            val r = (px[i] shr 16) and 0xFF
            val inv = 255 - r
            px[i] = (0xFF shl 24) or (inv shl 16)
        }
        currentMask.setPixels(px, 0, maskWidth, 0, 0, maskWidth, maskHeight)
    }

    /**
     * Applies ML Kit's dedicated person segmentation probability array directly into the brush mask.
     * keepPersonSharp = true -> detected person(s) stay sharp, background gets blurred!
     */
    fun applyPersonConfidenceMask(
        confidence: FloatArray,
        srcW: Int,
        srcH: Int,
        keepPersonSharp: Boolean = true
    ) {
        if (srcW <= 1 || srcH <= 1 || confidence.size < srcW * srcH) return
        saveUndoSnapshot()

        val tempBmp = Bitmap.createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(srcW * srcH)
        for (i in pixels.indices) {
            val c = confidence[i].coerceIn(0f, 1f)
            val sharpProb = if (keepPersonSharp) c else (1f - c)
            val r = (sharpProb * 255f).roundToInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16)
        }
        tempBmp.setPixels(pixels, 0, srcW, 0, 0, srcW, srcH)

        val canvas = Canvas(currentMask)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(tempBmp, null, Rect(0, 0, maskWidth, maskHeight), paint)
        tempBmp.recycle()
    }

    /**
     * Initializes brush mask from an existing Part 3 8F Portrait depthAlphaBitmap (Red = Hair Alpha).
     */
    fun loadFromPortraitSidecarAlpha(depthAlphaBitmap: Bitmap) {
        val scaled = Bitmap.createScaledBitmap(depthAlphaBitmap, maskWidth, maskHeight, true)
        val px = IntArray(maskWidth * maskHeight)
        scaled.getPixels(px, 0, maskWidth, 0, 0, maskWidth, maskHeight)
        for (i in px.indices) {
            // In Android ARGB_8888 int pixels: R is bits 16..23
            val r = (px[i] shr 16) and 0xFF
            px[i] = (0xFF shl 24) or (r shl 16)
        }
        currentMask.setPixels(px, 0, maskWidth, 0, 0, maskWidth, maskHeight)
        if (scaled !== depthAlphaBitmap) scaled.recycle()
    }

    /**
     * Paints a smooth continuous stroke between two normalized image points (0..1, 0..1).
     */
    fun paintStroke(
        fromNorm: Offset,
        toNorm: Offset,
        keepSharp: Boolean,
        brushSizeNormalized: Float,
        softness: Float
    ) {
        val canvas = Canvas(currentMask)
        val radiusPx = (brushSizeNormalized.coerceIn(0.015f, 0.22f) * max(maskWidth, maskHeight)).coerceAtLeast(4f)
        val x0 = fromNorm.x.coerceIn(0f, 1f) * maskWidth
        val y0 = fromNorm.y.coerceIn(0f, 1f) * maskHeight
        val x1 = toNorm.x.coerceIn(0f, 1f) * maskWidth
        val y1 = toNorm.y.coerceIn(0f, 1f) * maskHeight

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (keepSharp) Color.RED else Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = radiusPx * 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            val blurRad = (radiusPx * softness.coerceIn(0f, 0.85f) * 0.55f)
            if (blurRad >= 1.5f) {
                maskFilter = BlurMaskFilter(blurRad, BlurMaskFilter.Blur.NORMAL)
            }
        }

        if ((x0 - x1) * (x0 - x1) + (y0 - y1) * (y0 - y1) < 1f) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(x1, y1, radiusPx, paint)
        } else {
            canvas.drawLine(x0, y0, x1, y1, paint)
        }
    }

    /**
     * Generates a semi-transparent visual overlay bitmap for the user:
     *   - Soft Mint Green = Keep Sharp area
     *   - Soft Coral Red  = Blur area
     */
    fun buildOverlayBitmap(): Bitmap {
        val overlay = Bitmap.createBitmap(maskWidth, maskHeight, Bitmap.Config.ARGB_8888)
        val srcPx = IntArray(maskWidth * maskHeight)
        val dstPx = IntArray(maskWidth * maskHeight)
        currentMask.getPixels(srcPx, 0, maskWidth, 0, 0, maskWidth, maskHeight)
        for (i in srcPx.indices) {
            val sharpVal = (srcPx[i] shr 16) and 0xFF
            if (sharpVal >= 128) {
                // Mint green tint for Keep Sharp regions
                val alpha = (((sharpVal - 128) / 127f) * 86f).roundToInt().coerceIn(0, 96)
                dstPx[i] = (alpha shl 24) or (0x32 shl 16) or (0xD7 shl 8) or 0x4B
            } else {
                // Red/coral tint for Add Blur regions
                val alpha = (((127 - sharpVal) / 127f) * 110f).roundToInt().coerceIn(0, 120)
                dstPx[i] = (alpha shl 24) or (0xE3 shl 16) or (0x1E shl 8) or 0x24
            }
        }
        overlay.setPixels(dstPx, 0, maskWidth, 0, 0, maskWidth, maskHeight)
        return overlay
    }

    fun hasAnyBlurSelected(): Boolean {
        val px = IntArray(maskWidth * maskHeight)
        currentMask.getPixels(px, 0, maskWidth, 0, 0, maskWidth, maskHeight)
        var blurCount = 0
        val step = max(1, px.size / 2500)
        var i = 0
        while (i < px.size) {
            if (((px[i] shr 16) and 0xFF) < 200) blurCount++
            i += step
        }
        return blurCount > 4
    }

    private fun clearRedo() {
        while (redoStack.isNotEmpty()) {
            redoStack.removeFirst().recycle()
        }
    }

    fun release() {
        while (undoStack.isNotEmpty()) undoStack.removeFirst().recycle()
        clearRedo()
        if (!currentMask.isRecycled) currentMask.recycle()
    }
}

/**
 * Exact screen-touch -> normalized photo coordinates mapper for ContentScale.Fit images
 * with arbitrary aspect ratios and pinch zoom/pan transforms.
 */
fun mapPreviewTouchToNormalizedImage(
    touchOffset: Offset,
    containerW: Float,
    containerH: Float,
    imageW: Int,
    imageH: Int,
    zoomScale: Float,
    panX: Float,
    panY: Float
): Offset? {
    if (containerW <= 1f || containerH <= 1f || imageW <= 0 || imageH <= 0) return null

    // Undo graphicsLayer(scaleX, scaleY, translationX, translationY) centered around container center
    val cx = containerW * 0.5f
    val cy = containerH * 0.5f
    val unpannedX = (touchOffset.x - cx - panX) / zoomScale.coerceAtLeast(0.1f) + cx
    val unpannedY = (touchOffset.y - cy - panY) / zoomScale.coerceAtLeast(0.1f) + cy

    // Compute exact ContentScale.Fit rectangle inside container
    val imgAspect = imageW.toFloat() / imageH.toFloat()
    val boxAspect = containerW / containerH
    val fittedW: Float
    val fittedH: Float
    if (imgAspect > boxAspect) {
        fittedW = containerW
        fittedH = containerW / imgAspect
    } else {
        fittedH = containerH
        fittedW = containerH * imgAspect
    }
    val left = (containerW - fittedW) * 0.5f
    val top = (containerH - fittedH) * 0.5f

    val nx = (unpannedX - left) / fittedW
    val ny = (unpannedY - top) / fittedH
    if (nx < -0.05f || nx > 1.05f || ny < -0.05f || ny > 1.05f) return null
    return Offset(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
}
