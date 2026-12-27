package dev.sona.recorder

import java.io.Closeable
import java.io.File

/**
 * One streaming path for export and the library. Source offsets are always audio frames.
 * A full export runs continuously from frame zero. Interactive jumps warm up the IIR and
 * dynamics from the preceding audio without making a temporary render of the whole take.
 */
internal class TakeStream(source: File, private val take: Take, mix: Boolean) : Closeable {
    private val config = take.config
    private val channels = config.channels
    private val changes = if (mix && take.originalGain) take.gains.sortedBy { it.frame } else emptyList()
    private val processed = mix && !config.recipe.bypass
    private var dsp = if (processed) Processor(config.rate, channels, config.recipe) else null
    private var next = 0
    private var db = if (take.originalGain) config.gain else 0f
    private val scratch = FloatArray(8192)
    private val reader = AudioFiles.openPcm(source, config.format, config.rate, channels, take.frames)
    var position = 0L
        private set

    /** A superseded jump leaves a coherent stream at its last fully processed frame. */
    fun seek(frame: Long, current: () -> Boolean = { true }, checkRunning: () -> Unit = {}): Boolean {
        require(frame in 0..take.frames)
        if (frame == position) return true
        val warmup = if (processed && frame != take.frames) config.rate * 15L else 0L
        // Keep 10 ms RMS windows on the recording grid, including at a half-window seek.
        val rawStart = (frame - warmup).coerceAtLeast(0)
        val start = if (warmup == 0L) frame else rawStart - rawStart % (config.rate / 100)
        if (position !in start..frame) {
            reader.seek(start)
            position = start
            if (processed) dsp = Processor(config.rate, channels, config.recipe)
            next = 0
            db = if (take.originalGain) config.gain else 0f
        }
        if (position == frame) return true
        val buffer = FloatArray(scratch.size)
        while (position < frame) {
            checkRunning()
            if (!current()) return false
            val n = minOf(frame - position, (buffer.size / channels).toLong()).toInt() * channels
            check(read(buffer, n) == n) { "Не удалось найти позицию в записи" }
        }
        return true
    }

    /** The count is in interleaved samples. Split only where gain automation changes. */
    fun read(samples: FloatArray, limit: Int = samples.size): Int {
        val n = reader.read(samples, limit)
        val processor = dsp
        if (processor == null) {
            position += n / channels
            return n
        }
        var offset = 0
        while (offset < n) {
            while (next < changes.size && changes[next].frame <= position) db = changes[next++].db
            val until = changes.getOrNull(next)?.frame ?: take.frames
            val frames = minOf(until - position, (minOf(n - offset, scratch.size) / channels).toLong()).toInt()
            check(frames > 0) { "Некорректная кривая усиления" }
            val count = frames * channels
            val target = if (offset == 0) samples else scratch
            if (offset != 0) samples.copyInto(target, 0, offset, offset + count)
            processor.process(target, count, db + take.offset, config.protect)
            if (offset != 0) target.copyInto(samples, offset, 0, count)
            offset += count
            position += frames
        }
        return n
    }

    override fun close() = reader.close()
}
