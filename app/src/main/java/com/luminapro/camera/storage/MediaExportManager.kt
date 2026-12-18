package com.luminapro.camera.storage

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import com.luminapro.camera.model.GalleryMediaItem
import com.luminapro.camera.model.OutputFormat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MediaExportManager(private val context: Context) {

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    fun saveBitmap(
        bitmap: Bitmap,
        format: OutputFormat,
        prefix: String = "LUMINA",
        exifDescription: String? = null
    ): Uri? {
        return when (format) {
            OutputFormat.HEIC -> saveAsHeic(bitmap, prefix) ?: saveAsJpeg(bitmap, prefix, exifDescription)
            OutputFormat.JPEG, OutputFormat.RAW_DNG -> saveAsJpeg(bitmap, prefix, exifDescription)
        }
    }

    private fun saveAsJpeg(bitmap: Bitmap, prefix: String, exifDescription: String?): Uri? {
        val fileName = "${prefix}_${timestamp()}.jpg"
        val tempFile = File(context.cacheDir, fileName)
        return try {
            tempFile.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            if (exifDescription != null) {
                try {
                    val exif = ExifInterface(tempFile.absolutePath)
                    exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Lumina Pro Camera v3 (HDR-MFSR)")
                    exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, exifDescription)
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

    fun createVideoOutputFile(): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "LuminaPro")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "LUMINA_CINE_${timestamp()}.mp4")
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

    fun loadGalleryMedia(limit: Int = 80): List<GalleryMediaItem> {
        val items = mutableListOf<GalleryMediaItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            sortOrder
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
                        isVideo = false
                    )
                )
            }
        }
        return items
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
}
