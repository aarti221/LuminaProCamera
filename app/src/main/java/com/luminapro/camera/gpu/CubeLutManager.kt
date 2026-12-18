package com.luminapro.camera.gpu

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.luminapro.camera.model.CustomLutItem
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Decoded 3D LUT volume in standard Adobe .cube layout (R fastest, G middle, B slowest).
 * Provides:
 *  - rgbBytes: packed RGB8 bytes ready for OpenGL ES 3.0 GL_TEXTURE_3D (hardware trilinear!)
 *  - rgbFloats: float32 RGB array ready for C++17 NDK trilinear photo grading!
 *  - build2dAtlasStripRgba(): unwrapped (N*N)xN 2D RGBA strip for Media3 ES2 video export!
 */
class CubeLutData(
    val id: String,
    val name: String,
    val size: Int,
    val rgbBytes: ByteArray,
    val rgbFloats: FloatArray
) {
    /**
     * Converts the 3D LUT volume into a 2D RGBA strip texture (width = atlasN * atlasN, height = atlasN)
     * capped at atlasN <= 33 (1089x33 px) so every mobile OpenGL ES 2.0 / Media3 encoder supports it!
     */
    fun build2dAtlasStripRgba(): Pair<Int, ByteArray> {
        val targetN = if (size > 33) 33 else size
        val width = targetN * targetN
        val height = targetN
        val rgba = ByteArray(width * height * 4)

        for (bIdx in 0 until targetN) {
            val bNorm = bIdx.toFloat() / (targetN - 1).coerceAtLeast(1).toFloat()
            for (gIdx in 0 until targetN) {
                val gNorm = gIdx.toFloat() / (targetN - 1).coerceAtLeast(1).toFloat()
                for (rIdx in 0 until targetN) {
                    val rNorm = rIdx.toFloat() / (targetN - 1).coerceAtLeast(1).toFloat()
                    val rOut: Float
                    val gOut: Float
                    val bOut: Float
                    if (targetN == size) {
                        val srcIdx = ((bIdx * size + gIdx) * size + rIdx) * 3
                        rOut = rgbFloats[srcIdx]
                        gOut = rgbFloats[srcIdx + 1]
                        bOut = rgbFloats[srcIdx + 2]
                    } else {
                        val sampled = sampleTrilinear(rNorm, gNorm, bNorm)
                        rOut = sampled[0]
                        gOut = sampled[1]
                        bOut = sampled[2]
                    }
                    val x = bIdx * targetN + rIdx
                    val y = gIdx
                    val dst = (y * width + x) * 4
                    rgba[dst] = (rOut.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    rgba[dst + 1] = (gOut.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    rgba[dst + 2] = (bOut.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    rgba[dst + 3] = 0xFF.toByte()
                }
            }
        }
        return targetN to rgba
    }

    private fun sampleTrilinear(r: Float, g: Float, b: Float): FloatArray {
        val maxI = size - 1
        val fr = r.coerceIn(0f, 1f) * maxI
        val fg = g.coerceIn(0f, 1f) * maxI
        val fb = b.coerceIn(0f, 1f) * maxI
        val r0 = floor(fr).toInt().coerceIn(0, maxI)
        val g0 = floor(fg).toInt().coerceIn(0, maxI)
        val b0 = floor(fb).toInt().coerceIn(0, maxI)
        val r1 = (r0 + 1).coerceAtMost(maxI)
        val g1 = (g0 + 1).coerceAtMost(maxI)
        val b1 = (b0 + 1).coerceAtMost(maxI)
        val dr = fr - r0
        val dg = fg - g0
        val db = fb - b0

        val out = FloatArray(3)
        for (c in 0 until 3) {
            fun at(ri: Int, gi: Int, bi: Int): Float = rgbFloats[((bi * size + gi) * size + ri) * 3 + c]
            val c00 = at(r0, g0, b0) * (1f - dr) + at(r1, g0, b0) * dr
            val c10 = at(r0, g1, b0) * (1f - dr) + at(r1, g1, b0) * dr
            val c01 = at(r0, g0, b1) * (1f - dr) + at(r1, g0, b1) * dr
            val c11 = at(r0, g1, b1) * (1f - dr) + at(r1, g1, b1) * dr
            val c0 = c00 * (1f - dg) + c10 * dg
            val c1 = c01 * (1f - dg) + c11 * dg
            out[c] = c0 * (1f - db) + c1 * db
        }
        return out
    }
}

class CubeLutManager(private val context: Context) {

    // Accessed from IO (import/select), Default (gallery render/export) and Main threads.
    private val lutCache = java.util.concurrent.ConcurrentHashMap<String, CubeLutData>()

    private fun lutDir(): File {
        val dir = File(context.filesDir, "custom_cube_luts")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listSavedLuts(): List<CustomLutItem> {
        val dir = lutDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".cube", ignoreCase = true) }
            ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.mapNotNull { file ->
            val quickSize = peekCubeSize(file)
            if (quickSize in 2..65) {
                val cleanName = file.nameWithoutExtension
                    .replace(Regex("^[0-9]+_"), "")
                    .replace("_", " ")
                    .trim()
                    .ifEmpty { "Custom LUT" }
                CustomLutItem(
                    id = file.name,
                    name = cleanName.take(22),
                    filePath = file.absolutePath,
                    size = quickSize
                )
            } else null
        }
    }

    fun importCubeFromUri(uri: Uri): Result<CustomLutItem> {
        return try {
            val rawDisplayName = queryDisplayName(uri) ?: "Cinema_LUT.cube"
            val baseTitle = rawDisplayName.substringBeforeLast(".")
                .replace(Regex("[^A-Za-z0-9_\\- ]"), "")
                .trim()
                .ifEmpty { "Cinema_LUT" }

            val parsed = context.contentResolver.openInputStream(uri)?.use { stream ->
                parseCubeStream(stream, id = "preview", fallbackName = baseTitle)
            } ?: return Result.failure(IllegalArgumentException("Could not open selected file"))

            val safeFileName = "${System.currentTimeMillis()}_${baseTitle.replace(" ", "_")}.cube"
            val destFile = File(lutDir(), safeFileName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            }

            val item = CustomLutItem(
                id = destFile.name,
                name = parsed.name.take(22),
                filePath = destFile.absolutePath,
                size = parsed.size
            )
            lutCache[item.id] = CubeLutData(
                id = item.id,
                name = item.name,
                size = parsed.size,
                rgbBytes = parsed.rgbBytes,
                rgbFloats = parsed.rgbFloats
            )
            Result.success(item)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun loadLutData(item: CustomLutItem?): CubeLutData? {
        if (item == null) return null
        lutCache[item.id]?.let { return it }
        val file = File(item.filePath)
        if (!file.exists()) return null
        return try {
            file.inputStream().use { stream ->
                val data = parseCubeStream(stream, id = item.id, fallbackName = item.name)
                lutCache[item.id] = data
                data
            }
        } catch (_: Exception) {
            null
        }
    }

    fun loadLutById(lutId: String?): CubeLutData? {
        if (lutId.isNullOrBlank()) return null
        lutCache[lutId]?.let { return it }
        val item = listSavedLuts().firstOrNull { it.id == lutId } ?: return null
        return loadLutData(item)
    }

    fun deleteLut(item: CustomLutItem) {
        lutCache.remove(item.id)
        try {
            File(item.filePath).delete()
        } catch (_: Exception) {
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun peekCubeSize(file: File): Int {
        return try {
            BufferedReader(InputStreamReader(file.inputStream())).use { br ->
                var lineCount = 0
                while (lineCount < 512) {
                    val line = br.readLine() ?: break
                    lineCount++
                    val trimmed = line.trim()
                    if (trimmed.startsWith("LUT_3D_SIZE", ignoreCase = true)) {
                        val parts = trimmed.split(Regex("\\s+"))
                        if (parts.size >= 2) return parts[1].toIntOrNull() ?: 0
                    }
                }
            }
            0
        } catch (_: Exception) {
            0
        }
    }

    companion object {
        /**
         * Parses any standard Adobe .cube 3D LUT file (17x17x17, 33x33x33, 65x65x65).
         */
        fun parseCubeStream(stream: InputStream, id: String, fallbackName: String): CubeLutData {
            var title = fallbackName
            var lutSize = 0
            var domainMinR = 0f
            var domainMinG = 0f
            var domainMinB = 0f
            var domainMaxR = 1f
            var domainMaxG = 1f
            var domainMaxB = 1f

            var floats: FloatArray? = null
            var writeIdx = 0

            BufferedReader(InputStreamReader(stream)).use { reader ->
                var rawLine: String? = reader.readLine()
                while (rawLine != null) {
                    val line = rawLine.substringBefore('#').trim()
                    if (line.isNotEmpty()) {
                        when {
                            line.startsWith("TITLE", ignoreCase = true) -> {
                                val extracted = line.substringAfter("TITLE", "").trim().trim('"').trim()
                                if (extracted.isNotEmpty()) title = extracted
                            }
                            line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                                val parts = line.split(Regex("\\s+"))
                                val n = parts.getOrNull(1)?.toIntOrNull() ?: 0
                                if (n !in 2..65) {
                                    throw IllegalArgumentException("Unsupported LUT_3D_SIZE: $n (expected 17 or 33)")
                                }
                                lutSize = n
                                floats = FloatArray(n * n * n * 3)
                            }
                            line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                                throw IllegalArgumentException("1D .cube LUTs are not supported; please import a 3D .cube LUT")
                            }
                            line.startsWith("DOMAIN_MIN", ignoreCase = true) -> {
                                val parts = line.split(Regex("\\s+"))
                                if (parts.size >= 4) {
                                    domainMinR = parts[1].toFloatOrNull() ?: 0f
                                    domainMinG = parts[2].toFloatOrNull() ?: 0f
                                    domainMinB = parts[3].toFloatOrNull() ?: 0f
                                }
                            }
                            line.startsWith("DOMAIN_MAX", ignoreCase = true) -> {
                                val parts = line.split(Regex("\\s+"))
                                if (parts.size >= 4) {
                                    domainMaxR = parts[1].toFloatOrNull() ?: 1f
                                    domainMaxG = parts[2].toFloatOrNull() ?: 1f
                                    domainMaxB = parts[3].toFloatOrNull() ?: 1f
                                }
                            }
                            else -> {
                                val buf = floats
                                if (buf != null && writeIdx + 2 < buf.size) {
                                    val parts = line.split(Regex("\\s+"))
                                    if (parts.size >= 3) {
                                        val r = parts[0].toFloatOrNull()
                                        val g = parts[1].toFloatOrNull()
                                        val b = parts[2].toFloatOrNull()
                                        if (r != null && g != null && b != null) {
                                            val nr = ((r - domainMinR) / (domainMaxR - domainMinR).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                                            val ng = ((g - domainMinG) / (domainMaxG - domainMinG).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                                            val nb = ((b - domainMinB) / (domainMaxB - domainMinB).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                                            buf[writeIdx++] = nr
                                            buf[writeIdx++] = ng
                                            buf[writeIdx++] = nb
                                        }
                                    }
                                }
                            }
                        }
                    }
                    rawLine = reader.readLine()
                }
            }

            val finalFloats = floats ?: throw IllegalArgumentException("Invalid .cube file: missing LUT_3D_SIZE")
            val expectedCount = lutSize * lutSize * lutSize * 3
            if (writeIdx < expectedCount) {
                throw IllegalArgumentException("Incomplete .cube LUT: found ${writeIdx / 3} of ${expectedCount / 3} entries")
            }

            val bytes = ByteArray(expectedCount)
            for (i in 0 until expectedCount) {
                bytes[i] = (finalFloats[i].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            }

            return CubeLutData(
                id = id,
                name = title,
                size = lutSize,
                rgbBytes = bytes,
                rgbFloats = finalFloats
            )
        }
    }
}
