package dev.sona.recorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder.AudioSource
import android.os.Build
import android.os.SystemClock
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
    private val initial = inputs(context)
    private var selected = initial.find {
        it.id == config.deviceId && (config.deviceName.isBlank() || inputLabel(it) == config.deviceName)
    }
    private val selectedName = selected?.let(::inputLabel) ?: config.deviceName
    // A second receiver with the same model name is not a reconnection of the selected one.
    private val otherIds = initial.filter { selected != null && it.id != config.deviceId && inputLabel(it) == selectedName }
        .mapTo(mutableSetOf()) { it.id }
    private var ambiguous = false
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
        val previous = selected
        val matches = available.filter {
            inputLabel(it) == selectedName && (previous == null || it.type == previous.type)
        }
        val candidates = matches.filterNot { it.id in otherIds }
        // USB port IDs (and sometimes addresses) change on reattachment.
        val device = candidates.find { it.id == (previous?.id ?: config.deviceId) }
            ?: candidates.singleOrNull { it.address.isNotEmpty() && it.address == previous?.address }
            ?: candidates.singleOrNull()
        ambiguous = device == null && matches.isNotEmpty()
        if (device != null) {
            selected = device
            matches.forEach { if (it.id != device.id) otherIds.add(it.id) }
            return device
        }
        return available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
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
                var accepted: AudioRecord? = null
                for (capacity in captureBuffers(perSecond, min)) {
                    try {
                        accepted = builder.setBufferSizeInBytes(capacity).build()
                        break
                    } catch (_: UnsupportedOperationException) {
                        // Some audio servers have a smaller shared-memory budget per track.
                    } catch (_: IllegalArgumentException) {
                        // Drivers may reject a particular buffer size before opening the input.
                    }
                }
                val r = accepted ?: continue
                recorder = r
                attempts = 0
                requestedId = 0
                if (device != null) prefer(r, device)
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
            ambiguous -> "Похожие входы · проверь микрофон · " + inputLabel(routed)
            device != null && device.id != routed.id -> "Выбранный вход недоступен · " + inputLabel(routed)
            config.deviceId != 0 && selectedName != inputLabel(routed) -> "Выбранный вход отключён · " + inputLabel(routed)
            else -> ""
        }
        val src = sourceName(active?.audioSource ?: r.audioSource)
        info = "Устройство · " + (active?.format?.describe() ?: "нет данных") +
            "\nПриложение · " + r.format.describe() + "\nИсточник · $src" +
            "\nUNPROCESSED · " + (if (raw) "поддерживается" else "не заявлен")
    }

    fun read(buffer: FloatArray): Int {
        val r = recorder ?: return AudioRecord.ERROR_DEAD_OBJECT
        val small = shorts ?: return r.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
        val count = r.read(small, 0, small.size, AudioRecord.READ_NON_BLOCKING)
        for (i in 0 until count) buffer[i] = small[i] / 32768f
        return count
    }

    override fun close() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        r.release()
    }
}
