package com.luminapro.camera.storage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import com.luminapro.camera.model.FilmBorderStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class FilmBorderMetadata(
    val focalLength35mm: Int = 24,
    val apertureLabel: String = "f/1.8",
    val shutterLabel: String = "1/125s",
    val isoLabel: String = "ISO 100",
    val profileLabel: String = "LEICA VIBRANT",
    val deviceTitle: String = "LUMINA PRO"
)

/**
 * Part 13: Renders a crisp Leica / Xiaomi-inspired gallery EXIF film frame around any captured
 * or edited photo, with proportional typography scaling cleanly from 1080p previews up to 50MP+ prints.
 */
object FilmBorderRenderer {

    fun applyBorder(
        source: Bitmap,
        style: FilmBorderStyle,
        meta: FilmBorderMetadata
    ): Bitmap {
        if (style == FilmBorderStyle.OFF) return source

        val srcW = source.width
        val srcH = source.height
        val shortEdge = min(srcW, srcH).toFloat().coerceAtLeast(320f)

        val sidePad = (shortEdge * 0.032f).roundToInt().coerceAtLeast(16)
        val topPad = sidePad
        val bottomFooterH = (shortEdge * 0.145f).roundToInt().coerceAtLeast(76)

        val outW = srcW + sidePad * 2
        val outH = srcH + topPad + bottomFooterH

        val isDark = (style == FilmBorderStyle.CINE_DARK)
        val bgColor = if (isDark) Color.rgb(12, 13, 17) else Color.rgb(250, 249, 246)
        val primaryTextCol = if (isDark) Color.rgb(245, 245, 248) else Color.rgb(18, 20, 24)
        val secondaryTextCol = if (isDark) Color.rgb(154, 160, 172) else Color.rgb(108, 114, 124)
        val dividerCol = if (isDark) Color.argb(65, 255, 255, 255) else Color.argb(45, 20, 22, 26)
        val leicaRed = Color.rgb(227, 30, 36)

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(bgColor)

        // Draw original photo crisp and unscaled inside the museum mat
        canvas.drawBitmap(source, sidePad.toFloat(), topPad.toFloat(), null)

        // Subtle inner keyline border around the photo print
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dividerCol
            this.style = Paint.Style.STROKE
            strokeWidth = max(1.5f, shortEdge * 0.0014f)
        }
        canvas.drawRect(
            sidePad.toFloat(),
            topPad.toFloat(),
            (sidePad + srcW).toFloat(),
            (topPad + srcH).toFloat(),
            framePaint
        )

        val footerTop = (topPad + srcH).toFloat()
        val footerCenterY = footerTop + bottomFooterH * 0.50f
        val leftX = sidePad.toFloat() + shortEdge * 0.012f
        val rightX = (outW - sidePad).toFloat() - shortEdge * 0.012f

        val titleSize = (bottomFooterH * 0.255f).coerceAtLeast(16f)
        val subSize = (bottomFooterH * 0.165f).coerceAtLeast(11f)
        val exifSize = (bottomFooterH * 0.215f).coerceAtLeast(13f)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryTextCol
            textSize = titleSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryTextCol
            textSize = subSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            letterSpacing = 0.08f
        }
        val exifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryTextCol
            textSize = exifSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryTextCol
            textSize = subSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textAlign = Paint.Align.RIGHT
        }

        // Left Signature Block: Leica Red Dot + LUMINA PRO + Active Profile
        val dotRadius = (bottomFooterH * 0.145f).coerceAtLeast(8f)
        val dotCenterX = leftX + dotRadius
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = leicaRed }
        canvas.drawCircle(dotCenterX, footerCenterY, dotRadius, dotPaint)

        // Small crisp "L" inside red optical badge
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dotRadius * 1.15f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
            textAlign = Paint.Align.CENTER
        }
        val badgeOffset = (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
        canvas.drawText("L", dotCenterX, footerCenterY - badgeOffset, badgeTextPaint)

        val textStartX = dotCenterX + dotRadius + shortEdge * 0.018f
        val modelTag = Build.MODEL?.uppercase(Locale.US)?.take(18)?.ifBlank { "OPTICS" } ?: "OPTICS"
        canvas.drawText(meta.deviceTitle, textStartX, footerCenterY - bottomFooterH * 0.04f, titlePaint)
        canvas.drawText(
            "${meta.profileLabel.uppercase(Locale.US)} · $modelTag",
            textStartX,
            footerCenterY + bottomFooterH * 0.21f,
            subPaint
        )

        // Right EXIF Telemetry Block: 24mm  f/1.8  1/250s  ISO 100 + Date Stamp
        val exifLine = "${meta.focalLength35mm}mm  ${meta.apertureLabel}  ${meta.shutterLabel}  ${meta.isoLabel}"
        val dateStr = SimpleDateFormat("yyyy.MM.dd  HH:mm", Locale.US).format(Date())
        canvas.drawText(exifLine, rightX, footerCenterY - bottomFooterH * 0.04f, exifPaint)
        canvas.drawText(dateStr, rightX, footerCenterY + bottomFooterH * 0.21f, datePaint)

        // Vertical Hairline Divider left of EXIF block
        val exifW = max(exifPaint.measureText(exifLine), datePaint.measureText(dateStr))
        val dividerX = rightX - exifW - shortEdge * 0.024f
        if (dividerX > textStartX + shortEdge * 0.24f) {
            val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = dividerCol
                strokeWidth = max(1.8f, shortEdge * 0.002f)
            }
            canvas.drawLine(
                dividerX,
                footerCenterY - bottomFooterH * 0.24f,
                dividerX,
                footerCenterY + bottomFooterH * 0.24f,
                divPaint
            )
        }

        return out
    }
}
