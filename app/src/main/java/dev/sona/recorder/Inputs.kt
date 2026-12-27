package dev.sona.recorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AudioEffect
import android.media.MediaRecorder.AudioSource
import android.os.Build
import android.os.SystemClock
import android.os.Process
import java.util.function.LongConsumer
import kotlin.concurrent.thread
import java.io.Closeable

fun inputs(context: Context): List<AudioDeviceInfo> =
    context.getSystemService(AudioManager::class.java)!!.getDevices(AudioManager.GET_DEVICES_INPUTS)
        .filter { it.type in micTypes || bluetoothInput(it.type) }

private fun bluetoothInput(type: Int) = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
    (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

private val micTypes = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE
)

fun inputLabel(d: AudioDeviceInfo): String {
    val type = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> return if (d.address == "back") "Встроенный · задний" else "Встроенный"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Гарнитура"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
        else -> if (bluetoothInput(d.type)) "Bluetooth" else "Линейный вход"
    }
    val name = d.productName.toString().trim()
    return if (name.isBlank() || name == Build.MODEL) type else "$type · $name"
}

internal fun AudioDeviceInfo.asPort() = InputPort(id, type, inputLabel(this), address)

private fun sourceName(id: Int) = when (id) {
    AudioSource.UNPROCESSED -> "UNPROCESSED"
    AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
    AudioSource.MIC -> "MIC"
    AudioSource.CAMCORDER -> "CAMCORDER"
    AudioSource.DEFAULT -> "DEFAULT"
    else -> id.toString()
}

private fun AudioFormat.describe(): String {
    val bits = when {
        encoding == AudioFormat.ENCODING_PCM_FLOAT -> "float32"
        encoding == AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
        Build.VERSION.SDK_INT >= 31 && encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM24"
        Build.VERSION.SDK_INT >= 31 && encoding == AudioFormat.ENCODING_PCM_32BIT -> "PCM32"
        else -> "код $encoding"
    }
    return "$sampleRate Гц · $channelCount кан. · $bits"
}

/** AudioRecord can change its route without changing the app-facing rate or channel count. */
internal class Mic(private val context: Context, private val config: Config) : Closeable {
    private val raw = context.getSystemService(AudioManager::class.java)!!
        .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED).toBoolean()
    private val selection = InputSelection(config.deviceId, config.deviceName, config.duplicateDeviceName)
    private var fallback = false
    private var recorder: AudioRecord? = null
    private var shorts: ShortArray? = null
    private var requestedId = 0
    private var attempts = 0
    private var retryAt = 0L
    var actual: AudioDeviceInfo? = null
        private set
    var info = ""
        private set
    var warning = ""
        private set
    var muted = false
        private set

    private fun target(): AudioDeviceInfo? {
        if (config.deviceId == 0) return null
        val available = inputs(context)
        val id = selection.select(available.map { it.asPort() })
        fallback = id == null
        return if (id == null) available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            else available.firstOrNull { it.id == id }
    }

    private fun prefer(r: AudioRecord, device: AudioDeviceInfo?) {
        requestedId = device?.id ?: 0
        attempts++
        retryAt = SystemClock.elapsedRealtime() + 1000
        runCatching { r.setPreferredDevice(device) }
    }

    fun start() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException("Нет доступа к микрофону")
        val mask = if (config.channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val device = target()
        val sources = linkedSetOf(config.source, AudioSource.VOICE_RECOGNITION, AudioSource.MIC)
        if (!raw) sources.remove(AudioSource.UNPROCESSED)
        for (src in sources) for (encoding in intArrayOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
            val min = AudioRecord.getMinBufferSize(config.rate, mask, encoding)
            if (min <= 0) continue
            try {
                val format = AudioFormat.Builder().setChannelMask(mask)
                    .setSampleRate(config.rate).setEncoding(encoding).build()
                val bytes = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                // This is headroom for scheduling/storage stalls. Reads still request only 10 ms.
                val perSecond = config.rate * bytes * config.channels
                val builder = AudioRecord.Builder().setAudioSource(src).setAudioFormat(format)
                // Android 10 can hold both the old and new tracks in a 2 MiB heap.
                val budget = if (Build.VERSION.SDK_INT <= 29 && device != null)
                    maxOf(1024 * 1024, min * 2) else Int.MAX_VALUE
                for (capacity in captureBuffers(perSecond, min)) {
                    if (capacity > budget) continue
                    try {
                        val r = builder.setBufferSizeInBytes(capacity).build()
                        recorder = r
                        attempts = 0
                        requestedId = 0
                        if (device != null) prefer(r, device)
                        // A preferred route can require a second track when startRecording runs.
                        // A successful build alone doesn't prove the shared memory is sufficient.
                        r.startRecording()
                        check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                        check(r.sampleRate == config.rate && r.channelCount == config.channels)
                        shorts = if (bytes == 2) ShortArray(config.rate / 100 * config.channels) else null
                        refresh()
                        return
                    } catch (e: RuntimeException) {
                        close()
                        if (e is SecurityException) throw e
                    }
                }
            } catch (e: RuntimeException) {
                close()
                if (e is SecurityException) throw e
            }
        }
        error("Микрофон недоступен. Проверь вход и формат записи")
    }

    fun refresh() {
        val r = recorder ?: return
        val device = target()
        val active = r.activeRecordingConfiguration
        val routed = r.routedDevice ?: active?.audioDevice
        actual = routed
        if ((device?.id ?: 0) != requestedId) {
            attempts = 0
            prefer(r, device)
        } else if (device != null && device.id != routed?.id) {
            if (attempts < 3 && SystemClock.elapsedRealtime() >= retryAt) prefer(r, device)
        } else attempts = 0
        muted = active?.isClientSilenced == true
        warning = when {
            muted -> "Android отключил звук микрофона"
            routed == null -> "Android не подтвердил вход"
            selection.ambiguous -> "Похожие входы · проверь микрофон · " + inputLabel(routed)
            device != null && device.id != routed.id -> "Выбранный вход недоступен · " + inputLabel(routed)
            fallback -> "Выбранный вход отключён · " + inputLabel(routed)
            else -> ""
        }
        // Inspect only the enabled capture stream. Merely opening an effect can change the input.
        val effects = runCatching {
            active?.effects?.map { effect ->
                when (effect.type) {
                    AudioEffect.EFFECT_TYPE_AGC -> "AGC"
                    AudioEffect.EFFECT_TYPE_AEC -> "AEC"
                    AudioEffect.EFFECT_TYPE_NS -> "NS"
                    else -> effect.name.orEmpty()
                }
            }
        }.getOrNull()
        val path = pathDescription(sourceName(r.audioSource), active?.audioSource?.let(::sourceName), effects)
        val bufferMs = r.bufferSizeInFrames * 1000L / r.sampleRate
        info = "Устройство · " + (active?.format?.describe() ?: "нет данных") +
            "\nПриложение · " + r.format.describe() + "\n$path" +
            "\nБуфер AudioRecord · $bufferMs мс" +
            "\nUNPROCESSED · " + (if (raw) "поддерживается" else "не заявлен")
    }

    @Volatile private var queue: InputBuffer? = null
    private var reader: Thread? = null

    /** Leave calibration on the direct path. Only recording has a disk writer that can stall. */
    fun startBuffered(startFrame: Long, onFrames: LongConsumer) {
        val fifo = InputBuffer(config.rate * 10, config.channels, startFrame)
        val block = FloatArray(config.rate / 100 * config.channels)
        start()
        queue = fifo
        reader = thread(name = "prorec input") {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            try {
                while (queue === fifo) {
                    val n = readDevice(block)
                    if (n < 0) { fifo.fail(n); return@thread }
                    if (n == 0) { Thread.sleep(4); continue }
                    while (queue === fifo && !fifo.write(block, n)) Thread.sleep(4)
                    if (queue === fifo) onFrames.accept(fifo.captured)
                }
            } catch (_: RuntimeException) {
                fifo.fail(AudioRecord.ERROR_DEAD_OBJECT)
            }
        }
    }

    fun read(buffer: FloatArray, until: Long = Long.MAX_VALUE): Int =
        queue?.read(buffer, until) ?: readDevice(buffer)

    private fun readDevice(buffer: FloatArray): Int {
        val r = recorder ?: return AudioRecord.ERROR_DEAD_OBJECT
        val small = shorts ?: return r.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
        val count = r.read(small, 0, small.size, AudioRecord.READ_NON_BLOCKING)
        for (i in 0 until count) buffer[i] = small[i] / 32768f
        return count
    }

    override fun close() {
        val r = recorder ?: return
        queue = null
        runCatching { r.stop() }
        reader?.join()
        reader = null
        recorder = null
        r.release()
    }
}
