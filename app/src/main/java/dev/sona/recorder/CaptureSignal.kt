package dev.sona.recorder

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Audio time advances only when complete interleaved frames have been written. */
internal class CaptureSignal(private val rate: Int, private val channels: Int) {
    init { require(rate >= 25 && channels in 1..2) }

    var frames = 0L
        private set
    var peak = 0f
        private set
    var out = 0f
        private set
    private val wave = ArrayDeque<Float>(140)
    private var columns = 0L
    private var columnEnd = 0L
    private val overview = ArrayList<Float>(2048)
    private var span = rate / 10L
    private var bin = 0f

    fun input(samples: FloatArray, count: Int): Float {
        require(count in 0..samples.size && count % channels == 0)
        var i = 0
        var block = 0f
        while (i < count) {
            if (frames == columnEnd) {
                if (wave.size == 140) wave.removeFirst()
                wave.addLast(0f)
                columnEnd = (++columns * rate + 24) / 25
            }
            val binEnd = (overview.size + 1L) * span
            val length = minOf(minOf(columnEnd, binEnd) - frames, (count - i).toLong() / channels)
            val end = i + length.toInt() * channels
            val level = amplitude(samples, i, end)
            i = end
            frames += length
            block = maxOf(block, level)
            val visible = level.coerceAtMost(1f)
            if (visible > wave.last()) wave[wave.lastIndex] = visible
            bin = maxOf(bin, visible)
            if (frames == binEnd) {
                overview.add(bin)
                bin = 0f
                if (overview.size == 2048) {
                    for (n in 0 until 1024) overview[n] = maxOf(overview[2 * n], overview[2 * n + 1])
                    overview.subList(1024, 2048).clear()
                    span *= 2
                }
            }
        }
        peak = maxOf(peak, block)
        return block
    }

    /** Compare input and output of the same block, even when the displayed peak is older. */
    fun output(samples: FloatArray, count: Int, input: Float): Boolean {
        val block = amplitude(samples, 0, count)
        out = maxOf(out, block)
        return block > 1f && input < .999f
    }

    private fun amplitude(samples: FloatArray, start: Int, end: Int): Float {
        var value = 0f
        for (i in start until end) {
            val sample = abs(samples[i])
            if (sample.isFinite() && sample > value) value = sample
        }
        return value
    }

    fun clearMeters() { peak = 0f; out = 0f }
    fun wave(): List<Float> = wave.toList()
    fun overview(): List<Float> = if (frames > overview.size * span) overview + bin else overview.toList()
}

/** Keep reads short. A large AudioRecord buffer buys time when the client cannot run. */
internal fun captureBuffers(bytesPerSecond: Int, minimum: Int) =
    listOf(bytesPerSecond * 4, bytesPerSecond * 2, bytesPerSecond / 2)
        .map { maxOf(minimum * 2, it) }.distinct().toIntArray()

/** Compare successive drained buffers, so a backlog and long-term clock drift are not gaps. */
internal class CaptureClock(private val rate: Int) {
    private var anchorMs = -1L
    private var anchorFrame = 0L
    private var nextMs = 0L
    private var lastFrame = -1L
    private var suspect = false
    var gapFrame = 0L
        private set

    fun reset(frame: Long) {
        anchorMs = -1L
        nextMs = 0L
        lastFrame = frame
        suspect = false
    }

    fun drained(nowMs: Long, frames: Long): Long {
        if (nowMs < nextMs || frames == lastFrame) return 0
        nextMs = nowMs + 250
        lastFrame = frames
        val lag = if (anchorMs < 0) 0L else nowMs - anchorMs - (frames - anchorFrame) * 1000 / rate
        if (lag > 250 && !suspect) {
            suspect = true
            // Wait for a second measurement but keep the earliest observation for the editor.
            gapFrame = frames
            return 0
        }
        anchorMs = nowMs
        anchorFrame = frames
        suspect = false
        return if (lag > 250) lag else 0L
    }
}

/** Single main-thread producer. The worker claims a slot by clearing it atomically. */
internal class CaptureCommands<T : Any>(private val action: (T) -> String?) {
    private val queue = LinkedBlockingQueue<AtomicReference<T?>>()
    private var lastGain: AtomicReference<T?>? = null
    private var closed = false

    fun offer(command: T) {
        if (closed) return
        val type = action(command)
        val tail = lastGain
        if (type == "gain" && tail != null) {
            val previous = tail.get()
            if (previous != null && tail.compareAndSet(previous, command)) return
        }
        val slot = AtomicReference<T?>(command)
        lastGain = if (type == "gain") slot else null
        closed = type == "stop"
        queue.offer(slot)
    }

    fun poll() = queue.poll()?.getAndSet(null)
    fun take() = checkNotNull(queue.take().getAndSet(null))
}
