package com.luminapro.camera.engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import com.luminapro.camera.model.AudioMeterState
import com.luminapro.camera.model.AudioCaptureConfig
import com.luminapro.camera.model.AudioMicOption
import kotlin.math.pow
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Part 12: Live Stereo Audio dB VU Meter & Hardware Microphone Selector.
 * - Discovers Built-in, USB-C, Wired Headset, and Bluetooth mics via AudioManager.
 * - Monitors real Stereo L/R RMS dB levels via AudioRecord during CINEMATIC preview.
 * - Cleanly releases AudioRecord when MediaRecorder begins recording (zero mic contention!),
 *   and seamlessly switches to polling MediaRecorder.maxAmplitude so VU bars stay live during REC!
 */
class AudioMeterAndMicManager(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile
    private var isMonitoring: Boolean = false
    private var monitorThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var preferredDeviceId: Int = -1

    private var peakLeft: Float = 0f
    private var peakRight: Float = 0f
    @Volatile
    private var activeConfig: AudioCaptureConfig = AudioCaptureConfig()
    private var noiseSuppressor: NoiseSuppressor? = null
    private var autoGainControl: AutomaticGainControl? = null

    fun updateAudioConfig(config: AudioCaptureConfig) {
        activeConfig = config
        try {
            noiseSuppressor?.enabled = config.noiseSuppressorEnabled
        } catch (_: Exception) {
        }
        try {
            autoGainControl?.enabled = config.autoGainControlEnabled
        } catch (_: Exception) {
        }
    }

    fun discoverMicrophones(): List<AudioMicOption> {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val result = mutableListOf<AudioMicOption>()
        val seenTags = mutableSetOf<String>()

        for (dev in inputs) {
            val (label, tag, external) = when (dev.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> Triple("Built-in Mic", "INT", false)
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> {
                    val prod = dev.productName?.toString()?.take(14)?.ifBlank { "USB-C Mic" } ?: "USB-C Mic"
                    Triple(prod, "USB-C", true)
                }
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> Triple("Wired Mic", "WIRED", true)
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> Triple("Bluetooth Mic", "BT", true)
                else -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                        Triple("BLE Mic", "BLE", true)
                    } else continue
                }
            }
            val uniqueKey = "${tag}_${dev.id}"
            if (seenTags.add(uniqueKey)) {
                result.add(
                    AudioMicOption(
                        deviceId = dev.id,
                        label = label,
                        shortTag = tag,
                        isExternal = external
                    )
                )
            }
        }

        if (result.isEmpty()) {
            result.add(AudioMicOption(deviceId = -1, label = "Built-in Mic", shortTag = "INT", isExternal = false))
        }
        return result.sortedBy { if (it.isExternal) 0 else 1 }
    }

    fun findAudioDeviceInfo(deviceId: Int): AudioDeviceInfo? {
        if (deviceId < 0) return null
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == deviceId }
    }

    fun setPreferredMic(deviceId: Int) {
        preferredDeviceId = deviceId
        val dev = findAudioDeviceInfo(deviceId)
        try {
            if (dev != null) {
                audioRecord?.preferredDevice = dev
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun startPreviewMetering(onLevels: (AudioMeterState) -> Unit) {
        if (isMonitoring) return
        isMonitoring = true
        peakLeft = 0f
        peakRight = 0f

        monitorThread = Thread({
            val sampleRate = 44100
            var channelConfig = AudioFormat.CHANNEL_IN_STEREO
            var isStereo = true
            var minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) {
                channelConfig = AudioFormat.CHANNEL_IN_MONO
                isStereo = false
                minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
            }
            if (minBuf <= 0) {
                isMonitoring = false
                return@Thread
            }

            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.CAMCORDER,
                    sampleRate,
                    channelConfig,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, 4096)
                )
            } catch (_: Exception) {
                null
            }

            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                try { rec?.release() } catch (_: Exception) {}
                isMonitoring = false
                return@Thread
            }

            audioRecord = rec
            findAudioDeviceInfo(preferredDeviceId)?.let { dev ->
                try { rec.preferredDevice = dev } catch (_: Exception) {}
            }

            // Attach Hardware AudioFX (Noise Suppressor & AGC) directly to AudioRecord session
            try {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(rec.audioSessionId)?.apply {
                        enabled = activeConfig.noiseSuppressorEnabled
                    }
                }
            } catch (_: Exception) {
            }
            try {
                if (AutomaticGainControl.isAvailable()) {
                    autoGainControl = AutomaticGainControl.create(rec.audioSessionId)?.apply {
                        enabled = activeConfig.autoGainControlEnabled
                    }
                }
            } catch (_: Exception) {
            }

            val buffer = ShortArray(2048)
            var prevInL = 0.0
            var prevOutL = 0.0
            var prevInR = 0.0
            var prevOutR = 0.0
            try {
                rec.startRecording()
                while (isMonitoring) {
                    val read = rec.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        var sumSqL = 0.0
                        var sumSqR = 0.0
                        var peakSample = 0
                        var frames = 0

                        val cfg = activeConfig
                        val gainLinear = 10.0.pow(cfg.gainDb.toDouble() / 20.0)
                        val useWindHp = cfg.windHighPassEnabled
                        val hpAlpha = 0.965 // ~120Hz 1st-order high-pass wind rumble cutoff

                        if (isStereo) {
                            var i = 0
                            while (i + 1 < read) {
                                var l = buffer[i].toDouble()
                                var r = buffer[i + 1].toDouble()
                                if (useWindHp) {
                                    val fl = hpAlpha * (prevOutL + l - prevInL)
                                    prevInL = l; prevOutL = fl; l = fl
                                    val fr = hpAlpha * (prevOutR + r - prevInR)
                                    prevInR = r; prevOutR = fr; r = fr
                                }
                                l = (l * gainLinear).coerceIn(-32768.0, 32767.0)
                                r = (r * gainLinear).coerceIn(-32768.0, 32767.0)
                                sumSqL += l * l
                                sumSqR += r * r
                                val a = max(abs(l.toInt()), abs(r.toInt()))
                                if (a > peakSample) peakSample = a
                                frames++
                                i += 2
                            }
                        } else {
                            for (i in 0 until read) {
                                var v = buffer[i].toDouble()
                                if (useWindHp) {
                                    val fv = hpAlpha * (prevOutL + v - prevInL)
                                    prevInL = v; prevOutL = fv; v = fv
                                }
                                v = (v * gainLinear).coerceIn(-32768.0, 32767.0)
                                sumSqL += v * v
                                val a = abs(v.toInt())
                                if (a > peakSample) peakSample = a
                            }
                            sumSqR = sumSqL
                            frames = read
                        }

                        if (frames > 0) {
                            val rmsL = sqrt(sumSqL / frames) / 32768.0
                            val rmsR = sqrt(sumSqR / frames) / 32768.0
                            val dbL = (20.0 * log10(max(rmsL, 0.001))).toFloat().coerceIn(-60f, 0f)
                            val dbR = (20.0 * log10(max(rmsR, 0.001))).toFloat().coerceIn(-60f, 0f)
                            val normL = ((dbL + 60f) / 60f).coerceIn(0f, 1f)
                            val normR = ((dbR + 60f) / 60f).coerceIn(0f, 1f)

                            peakLeft = max(normL, (peakLeft - 0.025f).coerceAtLeast(0f))
                            peakRight = max(normR, (peakRight - 0.025f).coerceAtLeast(0f))

                            onLevels(
                                AudioMeterState(
                                    leftDb = dbL,
                                    rightDb = dbR,
                                    leftNorm = normL,
                                    rightNorm = normR,
                                    peakLeftNorm = peakLeft,
                                    peakRightNorm = peakRight,
                                    isClipping = (peakSample >= 31800)
                                )
                            )
                        }
                    }
                    try { Thread.sleep(45L) } catch (_: InterruptedException) { break }
                }
            } catch (_: Exception) {
            } finally {
                try { noiseSuppressor?.release() } catch (_: Exception) {}
                noiseSuppressor = null
                try { autoGainControl?.release() } catch (_: Exception) {}
                autoGainControl = null
                try { rec.stop() } catch (_: Exception) {}
                try { rec.release() } catch (_: Exception) {}
                if (audioRecord === rec) audioRecord = null
            }
        }, "LuminaAudioVU").apply { start() }
    }

    fun stopPreviewMetering() {
        isMonitoring = false
        // Force the blocking AudioRecord.read() to return so the mic is actually
        // released before a following MediaRecorder claims it (recording start).
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        monitorThread?.interrupt()
        try {
            monitorThread?.join(600L)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        monitorThread = null
    }

    /**
     * Converts MediaRecorder.maxAmplitude (0..32767) into smooth stereo AudioMeterState during active REC.
     */
    fun computeStateFromRecorderAmplitude(maxAmp: Int): AudioMeterState {
        // Apply the same digital mic gain as the preview meter so levels don't
        // jump when recording starts (MediaRecorder itself has no gain API).
        val gainLinear = 10.0.pow(activeConfig.gainDb.toDouble() / 20.0)
        val normAmp = ((maxAmp.toDouble() / 32768.0) * gainLinear).coerceIn(0.001, 1.0)
        val db = (20.0 * log10(normAmp)).toFloat().coerceIn(-60f, 0f)
        val norm = ((db + 60f) / 60f).coerceIn(0f, 1f)
        peakLeft = max(norm, (peakLeft - 0.025f).coerceAtLeast(0f))
        peakRight = max(norm, (peakRight - 0.025f).coerceAtLeast(0f))
        return AudioMeterState(
            leftDb = db,
            rightDb = db,
            leftNorm = norm,
            rightNorm = norm,
            peakLeftNorm = peakLeft,
            peakRightNorm = peakRight,
            isClipping = (maxAmp >= 31500)
        )
    }
}
