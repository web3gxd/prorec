package dev.sona.recorder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val onlyPreview = Mutex()

/** Created only in response to an explicit press of Play on a take. No automatic resume. */
internal suspend fun Preview.play(ctx: Context, t: Take, mix: Boolean, onFrame: (Long) -> Unit) {
    val job = currentCoroutineContext().job
    val main = Handler(Looper.getMainLooper())
    val audio = checkNotNull(ctx.getSystemService(AudioManager::class.java))
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) job.cancel() }, main)
        .build()
    val unplug = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) job.cancel()
        }
    }
    onlyPreview.withLock {
        ContextCompat.registerReceiver(ctx, unplug, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            withContext(Dispatchers.IO) {
                withSource(ctx, t, { job.ensureActive() }) { file ->
                    TakeStream(file, t, mix).use { input ->
                        job.ensureActive()
                        check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                            "Аудиовыход занят"
                        }
                        try {
                            val sink = AndroidSink(t.config, attributes)
                            try {
                                stream(input, t.config.channels, sink, { job.ensureActive() }) { frame, current ->
                                    main.post { if (job.isActive && current()) onFrame(frame) }
                                }
                            } finally {
                                sink.release()
                            }
                        } finally {
                            audio.abandonAudioFocusRequest(focus)
                        }
                    }
                }
            }
        } finally {
            ctx.unregisterReceiver(unplug)
        }
    }
}

private class AndroidSink(c: Config, attributes: AudioAttributes) : PreviewSink {
    private val track: AudioTrack

    init {
        val mask = if (c.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minimum = AudioTrack.getMinBufferSize(c.rate, mask, AudioFormat.ENCODING_PCM_FLOAT)
        require(minimum > 0) { "Формат не поддерживается аудиовыходом" }
        val format = AudioFormat.Builder().setChannelMask(mask).setSampleRate(c.rate)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build()
        track = AudioTrack.Builder().setAudioFormat(format)
            .setAudioAttributes(attributes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minimum, c.rate / 10 * c.channels * 4)).build()
    }

    override fun flush() {
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
        track.flush()
    }

    override fun play() = track.play()
    override fun endOfInput(sent: Long) {
        // A very short tail after a seek can be shorter than the device start threshold.
        // Pad only the output queue. The cursor and the master always stop at the real end.
        val deficit = track.bufferSizeInFrames - sent
        if (deficit > 0) {
            val padding = FloatArray(deficit.toInt() * track.channelCount)
            track.write(padding, 0, padding.size, AudioTrack.WRITE_NON_BLOCKING)
        }
    }
    override fun head() = track.playbackHeadPosition
    override fun write(data: FloatArray, offset: Int, count: Int) =
        track.write(data, offset, count, AudioTrack.WRITE_NON_BLOCKING)

    fun release() {
        try { flush() } finally { track.release() }
    }
}
