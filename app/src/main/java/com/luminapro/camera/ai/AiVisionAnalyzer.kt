package com.luminapro.camera.ai

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.luminapro.camera.model.CompositionMetrics
import com.luminapro.camera.model.TrackedPerson
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.min

data class PortraitMaskResult(
    val confidence: FloatArray,
    val width: Int,
    val height: Int,
    val personDetected: Boolean,
    val personCoverage: Float
)

data class GalleryPersonDetectionResult(
    val confidence: FloatArray,
    val width: Int,
    val height: Int,
    val personDetected: Boolean,
    val personCount: Int,
    val personBoxes: List<RectF>,
    val personCoverage: Float
)

class AiVisionAnalyzer {

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .enableTracking()
            .setMinFaceSize(0.08f)
            .build()
    )

    private val accurateFaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setMinFaceSize(0.05f)
            .build()
    )

    private val selfieSegmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .enableRawSizeMask()
            .build()
    )

    suspend fun detectTrackedPeople(
        bitmap: Bitmap,
        lockedPersonId: Int?,
        isMirrored: Boolean
    ): List<TrackedPerson> {
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val faces = faceDetector.process(image).await()
            val w = bitmap.width.toFloat().coerceAtLeast(1f)
            val h = bitmap.height.toFloat().coerceAtLeast(1f)

            faces.mapIndexed { idx, face ->
                val box = face.boundingBox
                val id = face.trackingId ?: (idx + 1)
                var left = (box.left - box.width() * 0.25f) / w
                var right = (box.right + box.width() * 0.25f) / w
                val top = (box.top - box.height() * 0.2f) / h
                val bottom = (box.bottom + box.height() * 1.15f) / h

                if (isMirrored) {
                    val newLeft = 1f - right
                    val newRight = 1f - left
                    left = newLeft
                    right = newRight
                }

                TrackedPerson(
                    trackingId = id,
                    normalizedBox = RectF(
                        left.coerceIn(0f, 1f),
                        top.coerceIn(0f, 1f),
                        right.coerceIn(0f, 1f),
                        bottom.coerceIn(0f, 1f)
                    ),
                    isLocked = (lockedPersonId != null && lockedPersonId == id)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun evaluateComposition(
        people: List<TrackedPerson>,
        horizonRollDeg: Float,
        frameBitmap: Bitmap
    ): CompositionMetrics {
        val absRoll = abs(horizonRollDeg)
        val levelScore = ((1f - (absRoll / 15f).coerceIn(0f, 1f)) * 35f)

        val subjectScore: Float
        val hint: String
        if (people.isNotEmpty()) {
            val main = people.first().normalizedBox
            val cx = main.centerX()
            val cy = main.centerY()
            val dLeftThird = abs(cx - 0.333f)
            val dRightThird = abs(cx - 0.666f)
            val dCenter = abs(cx - 0.5f)
            val bestX = min(dCenter, min(dLeftThird, dRightThird))
            val bestY = abs(cy - 0.38f)

            subjectScore = (1f - ((bestX + bestY) * 1.7f).coerceIn(0f, 1f)) * 45f
            hint = when {
                absRoll > 4.5f -> "Level horizon (${String.format("%.1f", horizonRollDeg)}°)"
                bestX > 0.14f -> if (cx < 0.33f) "Pan slightly left" else "Pan slightly right"
                bestY > 0.18f -> if (cy < 0.33f) "Tilt slightly up" else "Tilt slightly down"
                else -> "Optimal Rule-of-Thirds"
            }
        } else {
            val balance = estimateSceneBalance(frameBitmap)
            subjectScore = balance * 45f
            hint = if (absRoll > 4.0f) {
                "Level horizon (${String.format("%.1f", horizonRollDeg)}°)"
            } else if (balance > 0.78f) {
                "Balanced scene — ready"
            } else {
                "Align horizon & subject"
            }
        }

        val exposureScore = estimateExposureBalance(frameBitmap) * 20f
        val total = (levelScore + subjectScore + exposureScore).toInt().coerceIn(0, 100)

        return CompositionMetrics(
            score = total,
            horizonRollDeg = horizonRollDeg,
            hint = hint,
            isOptimal = total >= 86 && absRoll <= 3.0f
        )
    }

    /**
     * Generates a real neural person segmentation probability map via ML Kit.
     * NEVER fakes an oval mask if no person is present — instead sets personDetected = false
     * so the C++ Depth-from-Defocus engine isolates real physical objects/pets at the tapped focus plane!
     */
    suspend fun generatePortraitMask(bitmap: Bitmap): PortraitMaskResult {
        return try {
            val input = InputImage.fromBitmap(bitmap, 0)
            val mask = selfieSegmenter.process(input).await()
            val mw = mask.width
            val mh = mask.height
            val buffer = mask.buffer
            buffer.rewind()
            val floats = FloatArray(mw * mh)
            var personPx = 0
            for (i in floats.indices) {
                val c = buffer.float.coerceIn(0f, 1f)
                floats[i] = c
                if (c > 0.55f) personPx++
            }
            val coverage = personPx.toFloat() / floats.size.coerceAtLeast(1).toFloat()
            val detected = coverage in 0.02f..0.94f
            PortraitMaskResult(
                confidence = floats,
                width = mw,
                height = mh,
                personDetected = detected,
                personCoverage = coverage
            )
        } catch (_: Exception) {
            PortraitMaskResult(
                confidence = FloatArray(1) { 0f },
                width = 1,
                height = 1,
                personDetected = false,
                personCoverage = 0f
            )
        }
    }

    private fun estimateSceneBalance(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return 0.7f
        var leftSum = 0.0
        var rightSum = 0.0
        val step = (w / 24).coerceAtLeast(1)
        for (y in 0 until h step step) {
            for (x in 0 until w / 2 step step) {
                val p = bmp.getPixel(x, y)
                leftSum += ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
            }
            for (x in w / 2 until w step step) {
                val p = bmp.getPixel(x, y)
                rightSum += ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
            }
        }
        val diff = abs(leftSum - rightSum) / (leftSum + rightSum + 1.0)
        return (1.0 - diff * 2.2).toFloat().coerceIn(0.3f, 1.0f)
    }

    private fun estimateExposureBalance(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        var sum = 0.0
        var count = 0
        val step = (w / 16).coerceAtLeast(1)
        for (y in 0 until h step step) {
            for (x in 0 until w step step) {
                val p = bmp.getPixel(x, y)
                val luma = 0.299 * ((p shr 16) and 0xFF) +
                        0.587 * ((p shr 8) and 0xFF) +
                        0.114 * (p and 0xFF)
                sum += luma
                count++
            }
        }
        if (count == 0) return 0.8f
        val avg = (sum / count) / 255.0
        return (1.0 - abs(avg - 0.50) * 2.1).toFloat().coerceIn(0.2f, 1.0f)
    }


    /**
     * Dedicated On-Device Person Detection for the Gallery Portrait Studio.
     * Combines high-accuracy ML Kit Face/Person Detection (for counting & locating people)
     * with full-body ML Kit Selfie/Person Segmentation (for hair-strand-ready pixel masks).
     */
    suspend fun detectPeopleForGalleryPortrait(bitmap: Bitmap): GalleryPersonDetectionResult {
        return try {
            val input = InputImage.fromBitmap(bitmap, 0)
            val maskResult = generatePortraitMask(bitmap)
            val faces = try {
                accurateFaceDetector.process(input).await()
            } catch (_: Exception) {
                emptyList()
            }

            val w = bitmap.width.toFloat().coerceAtLeast(1f)
            val h = bitmap.height.toFloat().coerceAtLeast(1f)
            val boxes = faces.map { face ->
                val b = face.boundingBox
                RectF(
                    ((b.left - b.width() * 0.45f) / w).coerceIn(0f, 1f),
                    ((b.top - b.height() * 0.35f) / h).coerceIn(0f, 1f),
                    ((b.right + b.width() * 0.45f) / w).coerceIn(0f, 1f),
                    ((b.bottom + b.height() * 2.2f) / h).coerceIn(0f, 1f)
                )
            }

            val detected = maskResult.personDetected || (faces.isNotEmpty() && maskResult.personCoverage > 0.006f)
            val estimatedCount = when {
                faces.isNotEmpty() -> faces.size
                detected -> 1
                else -> 0
            }

            GalleryPersonDetectionResult(
                confidence = maskResult.confidence,
                width = maskResult.width,
                height = maskResult.height,
                personDetected = detected,
                personCount = estimatedCount,
                personBoxes = boxes,
                personCoverage = maskResult.personCoverage
            )
        } catch (_: Exception) {
            GalleryPersonDetectionResult(
                confidence = FloatArray(1) { 0f },
                width = 1,
                height = 1,
                personDetected = false,
                personCount = 0,
                personBoxes = emptyList(),
                personCoverage = 0f
            )
        }
    }

    fun close() {
        faceDetector.close()
        accurateFaceDetector.close()
        selfieSegmenter.close()
    }
}
