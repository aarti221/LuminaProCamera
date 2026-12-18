package com.luminapro.camera.storage

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Gainmap
import android.os.Build
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.util.Size
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import com.luminapro.camera.model.ColorGradeParams
import com.luminapro.camera.model.ColorProfile
import android.location.Location
import com.luminapro.camera.model.GalleryMediaItem
import com.luminapro.camera.model.MediaExifDetails
import com.luminapro.camera.model.OutputFormat
import com.luminapro.camera.model.RawDevelopParams
import kotlin.math.pow
import kotlin.math.roundToInt
import com.luminapro.camera.nativebridge.NativeImageEngine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


data class PortraitSidecarData(
    val cleanSharpBitmap: Bitmap,
    val depthAlphaBitmap: Bitmap,
    val initialFStop: Float,
    val initialFocusDepth: Float,
    val initialBokehStyle: Int
)

class MediaExportManager(private val context: Context) {

    // Part 10: Memory-Safe LruCache for silky 120Hz Gallery scrolling (up to 32MB)
    private val thumbnailCache: LruCache<String, Bitmap> = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 10).coerceIn(8 * 1024, 32 * 1024)
        object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun decodeThumbnailCached(uri: Uri, maxDimension: Int = 360): Bitmap? {
        val key = "img_${uri}_$maxDimension"
        thumbnailCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
            thumbnailCache.remove(key)
        }
        val decoded = decodeBitmap(uri, maxDimension = maxDimension) ?: return null
        thumbnailCache.put(key, decoded)
        return decoded
    }

    fun loadVideoThumbnailCached(uri: Uri, targetSize: Int = 360): Bitmap? {
        val key = "vid_${uri}_$targetSize"
        thumbnailCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
            thumbnailCache.remove(key)
        }
        val decoded = loadVideoThumbnail(uri, targetSize = targetSize) ?: return null
        thumbnailCache.put(key, decoded)
        return decoded
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    /**
     * Generates and attaches a genuine Android 14+ ISO 21496-1 / Ultra HDR Gainmap
     * to the SDR Bitmap using our C++ luminance headroom generator.
     * Returns true if a real Gainmap was attached.
     */
    fun attachUltraHdrGainmap(
        sdrBitmap: Bitmap,
        maxHdrRatio: Float = 4.0f,
        highlightBoostScale: Float = 1.0f
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        return try {
            val gmW = (sdrBitmap.width / 4).coerceAtLeast(64)
            val gmH = (sdrBitmap.height / 4).coerceAtLeast(64)
            val gmContents = Bitmap.createBitmap(gmW, gmH, Bitmap.Config.ALPHA_8)
            val ok = NativeImageEngine.nativeGenerateUltraHdrGainmap(sdrBitmap, gmContents, highlightBoostScale)
            if (!ok) {
                gmContents.recycle()
                return false
            }
            val gainmap = Gainmap(gmContents).apply {
                setRatioMin(1.0f, 1.0f, 1.0f)
                setRatioMax(maxHdrRatio, maxHdrRatio, maxHdrRatio)
                setGamma(1.0f, 1.0f, 1.0f)
                setEpsilonSdr(0.015625f, 0.015625f, 0.015625f)
                setEpsilonHdr(0.015625f, 0.015625f, 0.015625f)
                setMinDisplayRatioForHdrTransition(1.0f)
                setDisplayRatioForFullHdr(maxHdrRatio)
            }
            sdrBitmap.gainmap = gainmap
            true
        } catch (_: Exception) {
            false
        }
    }

    fun saveBitmap(
        bitmap: Bitmap,
        format: OutputFormat,
        prefix: String = "LUMINA",
        exifDescription: String? = null,
        embedUltraHdrGainmap: Boolean = false,
        maxHdrBoostRatio: Float = 4.0f,
        gpsLocation: Location? = null
    ): Uri? {
        val hasGainmapAttached = if (embedUltraHdrGainmap && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (bitmap.hasGainmap()) true else attachUltraHdrGainmap(bitmap, maxHdrRatio = maxHdrBoostRatio)
        } else {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()
        }

        // Ultra HDR Gainmaps are natively encoded by Android 14+ Bitmap.compress(JPEG)
        if (hasGainmapAttached) {
            return saveAsJpeg(bitmap, prefix, exifDescription = null, isUltraHdr = true, gpsLocation = null)
        }

        return when (format) {
            OutputFormat.HEIC -> {
                if (embedUltraHdrGainmap && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()) {
                    saveAsJpeg(bitmap, "${prefix}_HEIC_UHDR", exifDescription = null, isUltraHdr = true, gpsLocation = null)
                        ?: saveAsHeic(bitmap, prefix)
                        ?: saveAsJpeg(bitmap, prefix, exifDescription, isUltraHdr = false, gpsLocation = gpsLocation)
                } else {
                    saveAsHeic(bitmap, prefix) ?: saveAsJpeg(bitmap, prefix, exifDescription, isUltraHdr = false, gpsLocation = gpsLocation)
                }
            }
            OutputFormat.JPEG, OutputFormat.RAW_DNG, OutputFormat.RAW_PLUS_JPEG -> saveAsJpeg(bitmap, prefix, exifDescription, isUltraHdr = false, gpsLocation = gpsLocation)
        }
    }

    private fun saveAsJpeg(
        bitmap: Bitmap,
        prefix: String,
        exifDescription: String?,
        isUltraHdr: Boolean,
        gpsLocation: Location? = null
    ): Uri? {
        val tag = if (isUltraHdr && !prefix.contains("UHDR")) "${prefix}_UHDR" else prefix
        val fileName = "${tag}_${timestamp()}.jpg"
        val tempFile = File(context.cacheDir, fileName)
        return try {
            tempFile.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            // IMPORTANT: Skip ExifInterface rewrite on Ultra HDR JPEGs so Android's MPF/XMP Gainmap APP2 segments are NEVER stripped!
            if (!isUltraHdr) {
                try {
                    val exif = ExifInterface(tempFile.absolutePath)
                    exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER ?: "Android")
                    exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL ?: "Lumina Pro")
                    exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Lumina Pro Camera v17")
                    if (exifDescription != null) {
                        exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, exifDescription)
                    }
                    if (gpsLocation != null) {
                        exif.setLatLong(gpsLocation.latitude, gpsLocation.longitude)
                    }
                    exif.saveAttributes()
                } catch (_: Exception) {
                }
            }

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaPro")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                tempFile.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            tempFile.delete()
            uri
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    private fun saveAsHeic(bitmap: Bitmap, prefix: String): Uri? {
        val fileName = "${prefix}_${timestamp()}.heic"
        val tempFile = File(context.cacheDir, fileName)
        return try {
            val writer = HeifWriter.Builder(
                tempFile.absolutePath,
                bitmap.width,
                bitmap.height,
                HeifWriter.INPUT_MODE_BITMAP
            )
                .setQuality(93)
                .setMaxImages(1)
                .build()
            writer.start()
            writer.addBitmap(bitmap)
            writer.stop(10000)
            writer.close()

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/heic")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaPro")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                tempFile.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            tempFile.delete()
            uri
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    fun saveRawDng(
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
        rawImage: Image,
        orientationExif: Int
    ): Uri? {
        val fileName = "LUMINA_RAW_${timestamp()}.dng"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaPro")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                DngCreator(characteristics, captureResult).use { dng ->
                    dng.setOrientation(orientationExif)
                    dng.writeImage(out, rawImage)
                }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            uri
        } catch (_: Exception) {
            context.contentResolver.delete(uri, null, null)
            null
        }
    }

    fun createVideoOutputFile(prefix: String = "LUMINA_CINE"): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "LuminaPro")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${prefix}_${timestamp()}.mp4")
    }

    fun publishVideoToMediaStore(videoFile: File): Uri? {
        if (!videoFile.exists()) return null
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, videoFile.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaPro")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                videoFile.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            videoFile.delete()
            uri
        } catch (_: Exception) {
            context.contentResolver.delete(uri, null, null)
            null
        }
    }

    fun loadGalleryMedia(limit: Int = 100): List<GalleryMediaItem> {
        val items = mutableListOf<GalleryMediaItem>()

        // 1. Query Photos
        val imgProj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val imgSort = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            imgProj,
            null,
            null,
            imgSort
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

            while (cursor.moveToNext() && items.size < limit) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                items.add(
                    GalleryMediaItem(
                        uri = uri,
                        displayName = cursor.getString(nameCol) ?: "Photo",
                        dateAddedSec = cursor.getLong(dateCol),
                        mimeType = cursor.getString(mimeCol) ?: "image/jpeg",
                        width = cursor.getInt(wCol),
                        height = cursor.getInt(hCol),
                        isVideo = false,
                        durationMs = 0L
                    )
                )
            }
        }

        // 2. Query Videos (Cinematic Log, 10-Bit HLG10 & MP4 clips!)
        val vidProj = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION
        )
        val vidSort = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        var vidCount = 0
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            vidProj,
            null,
            null,
            vidSort
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

            while (cursor.moveToNext() && vidCount < limit) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                items.add(
                    GalleryMediaItem(
                        uri = uri,
                        displayName = cursor.getString(nameCol) ?: "Video",
                        dateAddedSec = cursor.getLong(dateCol),
                        mimeType = cursor.getString(mimeCol) ?: "video/mp4",
                        width = cursor.getInt(wCol),
                        height = cursor.getInt(hCol),
                        isVideo = true,
                        durationMs = cursor.getLong(durCol)
                    )
                )
                vidCount++
            }
        }

        return items.sortedByDescending { it.dateAddedSec }.take(limit)
    }

    fun loadVideoThumbnail(uri: Uri, targetSize: Int = 360): Bitmap? {
        return try {
            context.contentResolver.loadThumbnail(uri, Size(targetSize, targetSize), null)
        } catch (_: Exception) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Exception) {
                null
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        }
    }

    private fun videoGradeDir(): File {
        val dir = File(context.filesDir, "video_grade_looks")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun saveVideoGradePreset(displayName: String, params: ColorGradeParams, logTo709: Boolean) {
        val key = sidecarKeyFromName(displayName)
        val line = listOf(
            params.exposure, params.contrast, params.highlights, params.shadows,
            params.temperature, params.tint, params.saturation, params.vibrance,
            params.vignette, params.profile.ordinal, if (logTo709) 1 else 0
        ).joinToString(",")
        try {
            File(videoGradeDir(), "${key}_look.txt").writeText(line)
        } catch (_: Exception) {
        }
    }

    fun loadVideoGradePreset(displayName: String): Pair<ColorGradeParams, Boolean>? {
        val key = sidecarKeyFromName(displayName)
        val file = File(videoGradeDir(), "${key}_look.txt")
        if (!file.exists()) return null
        return try {
            val p = file.readText().trim().split(",")
            if (p.size < 11) return null
            val profile = ColorProfile.entries.getOrElse(p[9].toIntOrNull() ?: 0) { ColorProfile.APPLE_NATURAL }
            val grade = ColorGradeParams(
                exposure = p[0].toFloatOrNull() ?: 0f,
                contrast = p[1].toFloatOrNull() ?: 0f,
                highlights = p[2].toFloatOrNull() ?: 0f,
                shadows = p[3].toFloatOrNull() ?: 0f,
                temperature = p[4].toFloatOrNull() ?: 0f,
                tint = p[5].toFloatOrNull() ?: 0f,
                saturation = p[6].toFloatOrNull() ?: 0f,
                vibrance = p[7].toFloatOrNull() ?: 0f,
                vignette = p[8].toFloatOrNull() ?: 0f,
                profile = profile
            )
            grade to (p[10].toIntOrNull() == 1)
        } catch (_: Exception) {
            null
        }
    }

    fun decodeBitmap(uri: Uri, maxDimension: Int = 2048): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun portraitSidecarDir(): File {
        val dir = File(context.filesDir, "portrait_depth_studio")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun sidecarKeyFromName(displayName: String): String {
        return displayName.substringBeforeLast(".").replace(Regex("[^A-Za-z0-9_\\-]"), "_")
    }

    fun getDisplayNameForUri(uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Saves the unblurred 4-frame merged clean sharp image + lossless RGB Depth/HairAlpha map
     * so the Adaptive Gallery supports real-time post-capture f/1.4-f/16 aperture & tap-to-refocus!
     */
    fun savePortraitSidecar(
        savedPhotoUri: Uri,
        cleanSharpBitmap: Bitmap,
        depthAlphaBitmap: Bitmap,
        initialFStop: Float,
        initialFocusDepth: Float,
        initialBokehStyle: Int
    ) {
        val name = getDisplayNameForUri(savedPhotoUri) ?: return
        val key = sidecarKeyFromName(name)
        val dir = portraitSidecarDir()
        try {
            File(dir, "${key}_clean.jpg").outputStream().use { out ->
                cleanSharpBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            // Lossless PNG preserves exact 8-bit Hair Alpha (R) and Continuous Physical Depth (G)
            File(dir, "${key}_depth.png").outputStream().use { out ->
                depthAlphaBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            File(dir, "${key}_meta.txt").writeText("$initialFStop,$initialFocusDepth,$initialBokehStyle")
        } catch (_: Exception) {
        }
    }

    fun hasPortraitSidecar(displayName: String): Boolean {
        val key = sidecarKeyFromName(displayName)
        val dir = portraitSidecarDir()
        return File(dir, "${key}_clean.jpg").exists() && File(dir, "${key}_depth.png").exists()
    }

    fun loadPortraitSidecar(displayName: String, maxDimension: Int = 1400): PortraitSidecarData? {
        val key = sidecarKeyFromName(displayName)
        val dir = portraitSidecarDir()
        val cleanFile = File(dir, "${key}_clean.jpg")
        val depthFile = File(dir, "${key}_depth.png")
        if (!cleanFile.exists() || !depthFile.exists()) return null

        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(cleanFile.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val clean = BitmapFactory.decodeFile(cleanFile.absolutePath, opts) ?: return null
            val depth = BitmapFactory.decodeFile(depthFile.absolutePath, opts) ?: run {
                clean.recycle()
                return null
            }

            var fStop = 2.0f
            var focusDepth = 0.04f
            var style = 0
            val metaFile = File(dir, "${key}_meta.txt")
            if (metaFile.exists()) {
                val parts = metaFile.readText().trim().split(",")
                if (parts.size >= 3) {
                    fStop = parts[0].toFloatOrNull() ?: 2.0f
                    focusDepth = parts[1].toFloatOrNull() ?: 0.04f
                    style = parts[2].toIntOrNull() ?: 0
                }
            }
            PortraitSidecarData(clean, depth, fStop, focusDepth, style)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Part 15: Deletes a batch of MediaStore URIs (used by Best-Shot Burst Picker).
     * Returns (deletedCount, pendingConsentIntentSenderIfRequired).
     */
    fun deleteMediaUris(uris: List<Uri>): Pair<Int, IntentSender?> {
        if (uris.isEmpty()) return 0 to null
        var deleted = 0
        val needsConsent = mutableListOf<Uri>()
        for (uri in uris) {
            try {
                val rows = context.contentResolver.delete(uri, null, null)
                if (rows > 0) deleted++ else needsConsent.add(uri)
            } catch (_: SecurityException) {
                needsConsent.add(uri)
            } catch (_: Exception) {
            }
        }
        if (needsConsent.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                val pi = MediaStore.createDeleteRequest(context.contentResolver, needsConsent)
                deleted to pi.intentSender
            } catch (_: Exception) {
                deleted to null
            }
        }
        return deleted to null
    }

    /**
     * Part 16: Reads full EXIF & MediaStore metadata (including unredacted GPS via MediaStore.setRequireOriginal)
     * for any photo or video opened in the Gallery Studio Inspector!
     */
    fun readMediaExifDetails(item: GalleryMediaItem): MediaExifDetails {
        var fileSizeBytes = 0L
        try {
            context.contentResolver.query(
                item.uri,
                arrayOf(android.provider.OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) fileSizeBytes = c.getLong(0)
            }
        } catch (_: Exception) {
        }
        val sizeStr = when {
            fileSizeBytes >= 1_048_576L -> String.format(Locale.US, "%.2f MB", fileSizeBytes / 1_048_576.0)
            fileSizeBytes >= 1024L -> String.format(Locale.US, "%.0f KB", fileSizeBytes / 1024.0)
            else -> "--"
        }
        val dateStr = SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.US).format(Date(item.dateAddedSec * 1000L))
        val mp = (item.width.toLong() * item.height.toLong()) / 1_000_000.0
        val resStr = if (item.width > 0 && item.height > 0) "${item.width} × ${item.height}" else "Unknown"
        val mpStr = if (mp > 0.05) String.format(Locale.US, "%.1f MP", mp) else "--"

        if (item.isVideo) {
            var durText: String? = null
            var bitrateText: String? = null
            var lat: Double? = null
            var lon: Double? = null
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, item.uri)
                val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: item.durationMs
                val sec = (durMs / 1000L).coerceAtLeast(0L)
                durText = String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
                val br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                if (br != null && br > 0L) {
                    bitrateText = String.format(Locale.US, "%.1f Mbps", br / 1_000_000.0)
                }
                val locStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
                if (!locStr.isNullOrBlank()) {
                    val m = Regex("([+-][0-9.]+)([+-][0-9.]+)").find(locStr)
                    lat = m?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    lon = m?.groupValues?.getOrNull(2)?.toDoubleOrNull()
                }
            } catch (_: Exception) {
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
            return MediaExifDetails(
                fileName = item.displayName,
                mimeType = item.mimeType,
                resolutionText = resStr,
                megapixelsText = mpStr,
                fileSizeText = sizeStr,
                dateTimeText = dateStr,
                cameraMakeModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                focalLengthText = "--",
                apertureText = "--",
                shutterSpeedText = "--",
                isoText = "--",
                whiteBalanceText = "Auto",
                flashText = "Off",
                softwarePipeline = "Lumina Pro Cinema Engine",
                description = if (item.displayName.contains("GRADED")) "GPU LUT Graded MP4" else "Hardware Video Capture",
                colorProfileNote = if (item.displayName.contains("HLG")) "10-Bit HLG10 HDR" else "Rec.709 / Log",
                latitude = lat,
                longitude = lon,
                durationText = durText,
                videoBitrateText = bitrateText
            )
        }

        var makeModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        var focalTxt = "--"
        var apTxt = "--"
        var shutterTxt = "--"
        var isoTxt = "--"
        var wbTxt = "Auto"
        var flashTxt = "Did not fire"
        var swTxt = "Lumina Pro Camera"
        var descTxt = "Standard Computational Capture"
        var lat: Double? = null
        var lon: Double? = null
        var exifDate = dateStr

        val readUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try { MediaStore.setRequireOriginal(item.uri) } catch (_: Exception) { item.uri }
        } else item.uri

        fun parseExifFromUri(targetUri: Uri): Boolean {
            return try {
                context.contentResolver.openInputStream(targetUri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    val mk = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                    val md = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                    if (md.isNotEmpty()) makeModel = if (mk.isNotEmpty() && !md.startsWith(mk, ignoreCase = true)) "$mk $md" else md

                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.takeIf { it.isNotBlank() }?.let { exifDate = it }
                    val f35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
                    val fRaw = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                    focalTxt = when {
                        f35 > 0 -> "${f35}mm (35mm eq)"
                        fRaw > 0.1 -> String.format(Locale.US, "%.1fmm", fRaw)
                        else -> "--"
                    }
                    val fNum = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
                    if (fNum > 0.1) apTxt = String.format(Locale.US, "f/%.1f", fNum)

                    val expSec = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                    if (expSec > 0.0) {
                        shutterTxt = if (expSec >= 0.5) String.format(Locale.US, "%.1fs", expSec)
                        else "1/${(1.0 / expSec).toInt().coerceAtLeast(1)}s"
                    }
                    val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                        ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)
                    if (!iso.isNullOrBlank()) isoTxt = "ISO $iso"

                    val wb = exif.getAttributeInt(ExifInterface.TAG_WHITE_BALANCE, -1)
                    if (wb == ExifInterface.WHITE_BALANCE_MANUAL.toInt()) wbTxt = "Manual Kelvin"

                    val fl = exif.getAttributeInt(ExifInterface.TAG_FLASH, 0)
                    if ((fl and 1) == 1) flashTxt = "Fired"

                    exif.getAttribute(ExifInterface.TAG_SOFTWARE)?.takeIf { it.isNotBlank() }?.let { swTxt = it }
                    exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)?.takeIf { it.isNotBlank() }?.let { descTxt = it }

                    val latLong = exif.latLong
                    if (latLong != null && latLong.size >= 2) {
                        lat = latLong[0]
                        lon = latLong[1]
                    }
                    true
                } ?: false
            } catch (_: Exception) {
                false
            }
        }

        if (!parseExifFromUri(readUri) && readUri != item.uri) {
            parseExifFromUri(item.uri)
        }

        val colorNote = when {
            item.displayName.contains("UHDR") -> "Ultra HDR (ISO 21496-1 Gainmap)"
            item.mimeType.contains("dng", ignoreCase = true) -> "12-Bit Linear RAW DNG"
            item.mimeType.contains("heic", ignoreCase = true) -> "HEIF / Display P3"
            else -> "sRGB / JPEG"
        }

        return MediaExifDetails(
            fileName = item.displayName,
            mimeType = item.mimeType,
            resolutionText = resStr,
            megapixelsText = mpStr,
            fileSizeText = sizeStr,
            dateTimeText = exifDate,
            cameraMakeModel = makeModel,
            focalLengthText = focalTxt,
            apertureText = apTxt,
            shutterSpeedText = shutterTxt,
            isoText = isoTxt,
            whiteBalanceText = wbTxt,
            flashText = flashTxt,
            softwarePipeline = swTxt,
            description = descTxt,
            colorProfileNote = colorNote,
            latitude = lat,
            longitude = lon
        )
    }

    /**
     * Part 18: Saves a Motion Photo still + companion short motion video clip in DCIM/LuminaPro.
     */
    fun saveMotionPhotoWithClip(
        stillBitmap: Bitmap,
        motionClipFile: File?,
        format: OutputFormat,
        embedUltraHdrGainmap: Boolean = false,
        gpsLocation: Location? = null
    ): Uri? {
        val savedUri = saveBitmap(
            bitmap = stillBitmap,
            format = format,
            prefix = "LUMINA_MOTION",
            exifDescription = "Lumina Pro Motion Photo",
            embedUltraHdrGainmap = embedUltraHdrGainmap,
            maxHdrBoostRatio = 4.0f,
            gpsLocation = gpsLocation
        )
        if (motionClipFile != null && motionClipFile.exists()) {
            val basePrefix = savedUri?.let { getDisplayNameForUri(it)?.substringBeforeLast(".") } ?: "LUMINA_MOTION_${timestamp()}"
            val clipTarget = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "LuminaPro/${basePrefix}_MOTION.mp4")
            clipTarget.parentFile?.mkdirs()
            try {
                motionClipFile.copyTo(clipTarget, overwrite = true)
                publishVideoToMediaStore(clipTarget)
            } catch (_: Exception) {
            } finally {
                motionClipFile.delete()
            }
        }
        return savedUri
    }

    /**
     * Part 18: On-device RAW / DNG / High-Bit Develop processor (Exposure EV, WB Kelvin,
     * Highlight Recovery, Shadow Lift, Denoise & Clarity).
     */
    fun developPhotoWithRawControls(source: Bitmap, dev: RawDevelopParams): Bitmap {
        val w = source.width
        val h = source.height
        val srcPx = IntArray(w * h)
        source.getPixels(srcPx, 0, w, 0, 0, w, h)
        val dstPx = IntArray(w * h)

        val expFactor = 2.0.pow(dev.exposureEv.toDouble()).toFloat()
        // White balance shift relative to 5500K neutral
        val wbNorm = ((dev.wbKelvin - 5500f) / 3000f).coerceIn(-1f, 1f)
        val rGain = (1f + wbNorm * 0.14f).coerceIn(0.75f, 1.35f)
        val bGain = (1f - wbNorm * 0.14f).coerceIn(0.75f, 1.35f)
        val gGain = 1.0f

        val recAmt = dev.highlightRecovery.coerceIn(0f, 1f)
        val liftAmt = dev.shadowLift.coerceIn(0f, 1f)
        val denoiseAmt = dev.denoiseStrength.coerceIn(0f, 1f)
        val clarityAmt = dev.clarityStrength.coerceIn(0f, 1f)

        val lumaArr = FloatArray(w * h)
        for (i in srcPx.indices) {
            val p = srcPx[i]
            val r0 = (((p shr 16) and 0xFF) / 255f) * expFactor * rGain
            val g0 = (((p shr 8) and 0xFF) / 255f) * expFactor * gGain
            val b0 = ((p and 0xFF) / 255f) * expFactor * bGain

            var r = r0
            var g = g0
            var b = b0

            val l = 0.299f * r + 0.587f * g + 0.114f * b
            if (l > 0.72f && recAmt > 0.01f) {
                val excess = (l - 0.72f) / 0.28f
                val comp = 1f - excess * recAmt * 0.42f
                r *= comp; g *= comp; b *= comp
            }
            if (l < 0.35f && liftAmt > 0.01f) {
                val shMask = (1f - l / 0.35f)
                val add = shMask * shMask * liftAmt * 0.24f
                r += add; g += add; b += add
            }

            r = r.coerceIn(0f, 1f)
            g = g.coerceIn(0f, 1f)
            b = b.coerceIn(0f, 1f)
            lumaArr[i] = 0.299f * r + 0.587f * g + 0.114f * b
            dstPx[i] = (0xFF shl 24) or ((r * 255f).roundToInt() shl 16) or ((g * 255f).roundToInt() shl 8) or (b * 255f).roundToInt()
        }

        if ((denoiseAmt > 0.02f || clarityAmt > 0.02f) && w > 4 && h > 4) {
            for (y in 1 until h - 1) {
                val rowOff = y * w
                for (x in 1 until w - 1) {
                    val idx = rowOff + x
                    val pC = dstPx[idx]
                    val rC = ((pC shr 16) and 0xFF) / 255f
                    val gC = ((pC shr 8) and 0xFF) / 255f
                    val bC = (pC and 0xFF) / 255f
                    val lC = lumaArr[idx]

                    val n1 = dstPx[idx - 1]
                    val n2 = dstPx[idx + 1]
                    val n3 = dstPx[idx - w]
                    val n4 = dstPx[idx + w]

                    val avgR = ((((n1 shr 16) and 0xFF) + ((n2 shr 16) and 0xFF) + ((n3 shr 16) and 0xFF) + ((n4 shr 16) and 0xFF)) / 4f) / 255f
                    val avgG = ((((n1 shr 8) and 0xFF) + ((n2 shr 8) and 0xFF) + ((n3 shr 8) and 0xFF) + ((n4 shr 8) and 0xFF)) / 4f) / 255f
                    val avgB = (((n1 and 0xFF) + (n2 and 0xFF) + (n3 and 0xFF) + (n4 and 0xFF)) / 4f) / 255f
                    val avgL = (lumaArr[idx - 1] + lumaArr[idx + 1] + lumaArr[idx - w] + lumaArr[idx + w]) * 0.25f

                    val edgeDiff = kotlin.math.abs(lC - avgL)
                    var rFinal = rC
                    var gFinal = gC
                    var bFinal = bC

                    if (denoiseAmt > 0.02f && edgeDiff < 0.08f) {
                        val wSm = denoiseAmt * (1f - edgeDiff / 0.08f) * 0.55f
                        rFinal = rC * (1f - wSm) + avgR * wSm
                        gFinal = gC * (1f - wSm) + avgG * wSm
                        bFinal = bC * (1f - wSm) + avgB * wSm
                    }
                    if (clarityAmt > 0.02f && edgeDiff > 0.02f) {
                        val boost = (lC - avgL) * clarityAmt * 0.85f
                        rFinal = (rFinal + boost).coerceIn(0f, 1f)
                        gFinal = (gFinal + boost).coerceIn(0f, 1f)
                        bFinal = (bFinal + boost).coerceIn(0f, 1f)
                    }

                    dstPx[idx] = (0xFF shl 24) or
                        ((rFinal * 255f).roundToInt().coerceIn(0, 255) shl 16) or
                        ((gFinal * 255f).roundToInt().coerceIn(0, 255) shl 8) or
                        (bFinal * 255f).roundToInt().coerceIn(0, 255)
                }
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(dstPx, 0, w, 0, 0, w, h)
        return out
    }
}
