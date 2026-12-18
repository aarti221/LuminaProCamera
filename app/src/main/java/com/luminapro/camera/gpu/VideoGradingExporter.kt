package com.luminapro.camera.gpu

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.luminapro.camera.model.ColorGradeParams
import java.io.File

enum class VideoExportCodec(val label: String, val mimeType: String) {
    HEVC("HEVC", MimeTypes.VIDEO_H265),
    H264("H.264", MimeTypes.VIDEO_H264)
}

data class VideoExportRequest(
    val sourceUri: Uri,
    val outputFile: File,
    val params: ColorGradeParams,
    val applyLogToRec709: Boolean,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val totalDurationMs: Long,
    val codec: VideoExportCodec = VideoExportCodec.HEVC,
    val muteAudio: Boolean = false,
    val customLut: CubeLutData? = null,
    val anamorphicFactor: Float = 1.0f
)

/**
 * Part 11: Hardware-Accelerated Graded & Trimmed Video Exporter powered by Jetpack Media3 Transformer.
 * Must be driven on Main Looper (handled automatically via mainHandler).
 */
@OptIn(UnstableApi::class)
class VideoGradingExporter(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeTransformer: Transformer? = null
    private var activeOutputFile: File? = null
    private var isCancelled: Boolean = false

    private val progressHolder = ProgressHolder()
    private var progressCallback: ((Float) -> Unit)? = null

    private val progressPoller = object : Runnable {
        override fun run() {
            val tr = activeTransformer ?: return
            val state = tr.getProgress(progressHolder)
            if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                val frac = (progressHolder.progress / 100f).coerceIn(0f, 0.99f)
                progressCallback?.invoke(frac)
            }
            if (state != Transformer.PROGRESS_STATE_NOT_STARTED && !isCancelled) {
                mainHandler.postDelayed(this, 100L)
            }
        }
    }

    fun startExport(
        request: VideoExportRequest,
        onProgress: (Float) -> Unit,
        onCompleted: (File, VideoExportCodec) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            cancelInternal()
            isCancelled = false
            progressCallback = onProgress
            launchTransformer(
                request = request,
                codecToUse = request.codec,
                allowFallbackToH264 = (request.codec == VideoExportCodec.HEVC),
                onProgress = onProgress,
                onCompleted = onCompleted,
                onError = onError
            )
        }
    }

    private fun launchTransformer(
        request: VideoExportRequest,
        codecToUse: VideoExportCodec,
        allowFallbackToH264: Boolean,
        onProgress: (Float) -> Unit,
        onCompleted: (File, VideoExportCodec) -> Unit,
        onError: (String) -> Unit
    ) {
        try {
            if (request.outputFile.exists()) request.outputFile.delete()
            request.outputFile.parentFile?.mkdirs()
            activeOutputFile = request.outputFile

            val mediaItemBuilder = MediaItem.Builder().setUri(request.sourceUri)
            val safeStart = request.trimStartMs.coerceAtLeast(0L)
            val safeEnd = request.trimEndMs.coerceAtLeast(safeStart + 250L)
            val hasTrim = safeStart > 50L || (request.totalDurationMs > 0L && safeEnd < request.totalDurationMs - 150L)

            if (hasTrim) {
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(safeStart)
                if (request.totalDurationMs <= 0L || safeEnd < request.totalDurationMs - 100L) {
                    clipBuilder.setEndPositionMs(safeEnd)
                }
                mediaItemBuilder.setClippingConfiguration(clipBuilder.build())
            }

            val gradeEffect = LuminaVideoGradeEffect(request.params, request.applyLogToRec709, request.customLut, request.anamorphicFactor)
            val videoEffects: List<Effect> = listOf(gradeEffect)

            val editedMediaItem = EditedMediaItem.Builder(mediaItemBuilder.build())
                .setRemoveAudio(request.muteAudio)
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            val transformer = Transformer.Builder(context)
                .setVideoMimeType(codecToUse.mimeType)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        mainHandler.removeCallbacks(progressPoller)
                        activeTransformer = null
                        if (isCancelled) {
                            request.outputFile.delete()
                            return
                        }
                        onProgress(1.0f)
                        onCompleted(request.outputFile, codecToUse)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        mainHandler.removeCallbacks(progressPoller)
                        activeTransformer = null
                        request.outputFile.delete()
                        if (isCancelled) return

                        if (allowFallbackToH264) {
                            onProgress(0f)
                            launchTransformer(
                                request = request,
                                codecToUse = VideoExportCodec.H264,
                                allowFallbackToH264 = false,
                                onProgress = onProgress,
                                onCompleted = onCompleted,
                                onError = onError
                            )
                        } else {
                            onError(exportException.localizedMessage ?: "Hardware video export failed")
                        }
                    }
                })
                .build()

            activeTransformer = transformer
            onProgress(0.02f)
            transformer.start(editedMediaItem, request.outputFile.absolutePath)
            mainHandler.postDelayed(progressPoller, 120L)
        } catch (e: Exception) {
            mainHandler.removeCallbacks(progressPoller)
            activeTransformer = null
            request.outputFile.delete()
            onError(e.localizedMessage ?: "Could not start video export")
        }
    }

    fun cancel() {
        mainHandler.post { cancelInternal() }
    }

    private fun cancelInternal() {
        isCancelled = true
        mainHandler.removeCallbacks(progressPoller)
        try {
            activeTransformer?.cancel()
        } catch (_: Exception) {
        }
        activeTransformer = null
        activeOutputFile?.let { f ->
            if (f.exists()) f.delete()
        }
        activeOutputFile = null
    }
}
