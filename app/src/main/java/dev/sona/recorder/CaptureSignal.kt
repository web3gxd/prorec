package dev.sona.recorder

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

internal const val INPUT_PEAK = .999f

data class ChannelPeaks(val left: Float, val right: Float)
data class StereoPeaks(val input: ChannelPeaks, val output: ChannelPeaks)

/** Find the offending audio frame, not the beginning of the 10 ms read. */
internal fun firstPeakFrame(samples: FloatArray, count: Int, channels: Int, input: Boolean): Int {
    for (i in 0 until count) {
        val v = abs(samples[i])
        if (if (input) v >= INPUT_PEAK else v > 1f) return i / channels
    }
    return -1
}

/** Confirm a continuous three-second interval once and place its cue at the first quiet frame. */
internal class QuietDetector(rate: Int, private val channels: Int) {
    private val hold = rate * 3L
    private var start = 0L
    var active = false
        private set

    fun reset(frame: Long) {
        start = frame
        active = false
    }

    fun read(samples: FloatArray, count: Int, frame: Long, muted: Boolean): Long? {
        if (muted) {
            reset(frame + count / channels)
            return null
        }
        var cue: Long? = null
        var i = 0
        var next = frame
        while (i < count) {
            next++
            if (abs(samples[i]) > .00056f || channels == 2 && abs(samples[i + 1]) > .00056f) {
                reset(next)
            } else if (!active && next - start >= hold) {
                cue = start
                active = true
            }
            i += channels
        }
        return cue
    }
}

/** Preserve every finite float, including headroom above 0 dBFS. Return the first bad index. */
internal fun replaceInvalidSamples(samples: FloatArray, count: Int): Int {
    var first = -1
    for (i in 0 until count) {
        if (samples[i].isFinite()) continue
        if (first < 0) first = i
        samples[i] = 0f
    }
    return first
}

/** Capture starts at 100 ms per peak. Adjacent pairs fold whenever 2048 bins fill. */
internal fun overviewSpan(rate: Int, frames: Long): Long {
    var width = rate / 10L
    require(width > 0 && frames >= 0)
    while (frames / width >= 2048L) width *= 2L
    return width
}

/** Audio time advances only when complete interleaved frames have been written. */
internal class CaptureSignal(private val rate: Int, private val channels: Int) {
    init { require(rate >= 25 && channels in 1..2) }

    var frames = 0L
        private set
    var peak = 0f
        private set
    var out = 0f
        private set
    private val inputPeaks = FloatArray(2)
    private val outputPeaks = FloatArray(2)
    private val wave = ArrayDeque<Float>(140)
    private var columns = 0L
    private var columnEnd = 0L
    private val overview = ArrayList<Float>(2048)
    private var span = overviewSpan(rate, 0L)
    private var bin = 0f

    /** Reuse whole checkpoint bins and reread the last partial bin from the actual PCM. */
    fun seedOverview(saved: Long, peaks: List<Float>, available: Long): Boolean {
        check(frames == 0L && overview.isEmpty())
        if (peaks.isEmpty()) return true
        val width = overviewSpan(rate, saved)
        if (peaks.size.toLong() != (saved + width - 1) / width) return false
        if (available < saved && overviewSpan(rate, available) != width) return true
        span = width
        val full = (minOf(available, saved) / span).toInt()
        overview.addAll(peaks.subList(0, full))
        frames = full * span
        columns = frames * 25L / rate
        columnEnd = frames
        return true
    }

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
            val level = amplitude(samples, i, end, inputPeaks)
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
        val block = amplitude(samples, 0, count, outputPeaks)
        out = maxOf(out, block)
        return block > 1f && input < INPUT_PEAK
    }

    private fun amplitude(samples: FloatArray, start: Int, end: Int, peaks: FloatArray): Float {
        var left = 0f
        var right = 0f
        for (i in start until end) {
            val sample = abs(samples[i])
            if (!sample.isFinite()) continue
            if (channels == 1 || (i and 1) == 0) left = maxOf(left, sample)
            else right = maxOf(right, sample)
        }
        if (channels == 2) {
            peaks[0] = maxOf(peaks[0], left)
            peaks[1] = maxOf(peaks[1], right)
        }
        return maxOf(left, right)
    }

    fun stereo(): StereoPeaks? = if (channels == 2) StereoPeaks(
        ChannelPeaks(inputPeaks[0], inputPeaks[1]),
        ChannelPeaks(outputPeaks[0], outputPeaks[1])
    ) else null

    fun clearMeters() {
        peak = 0f
        out = 0f
        inputPeaks.fill(0f)
        outputPeaks.fill(0f)
    }
    fun wave(): List<Float> = wave.toList()
    fun overview(): List<Float> = if (frames > overview.size * span) overview + bin else overview.toList()
}

/** Keep reads short. A large AudioRecord buffer buys time when the client cannot run. */
internal fun captureBuffers(bytesPerSecond: Int, minimum: Int): IntArray {
    // Audio servers impose different shared-memory limits. Try longer margins for
    // common rates first, and always leave the shorter driver-compatible options.
    val sizes = listOf(12, 10, 8, 5, 4, 2, 1).map { it * bytesPerSecond } + (bytesPerSecond / 2)
    return sizes.filter { it <= 4 * 1024 * 1024 }
        .map { maxOf(minimum * 2, it) }.distinct().toIntArray()
}

/** Compare successive drained buffers, so a backlog and long-term clock drift are not gaps. */
internal class CaptureClock(private val rate: Int) {
    private var anchorMs = -1L
    private var anchorFrame = 0L
    private var nextMs = 0L
    private var lastFrame = -1L
    private var suspect = false
    var gapFrame = 0L
        private set

    data class Gap(val frame: Long, val millis: Long)
    private class Review(val frame: Long, val atMs: Long, val atFrame: Long, val estimated: Long) {
        // A multi-second backlog can take longer to drain. Bound the wait by the input buffer.
        val waitMs = (estimated + 500L).coerceIn(2000L, 10_000L)
        var remaining = estimated

        fun deficit(ms: Long, frames: Long, rate: Int) = estimated + ms - atMs - (frames - atFrame) * 1000 / rate
    }
    private var review: Review? = null

    /** Two empty reads can still precede a late batch from AudioRecord. Check the actual deficit. */
    fun observe(nowMs: Long, frames: Long): Gap? {
        val current = review
        if (current == null) {
            val estimated = drained(nowMs, frames)
            if (estimated > 0) review = Review(gapFrame, nowMs, frames, estimated)
            return null
        }
        if (frames <= current.atFrame) return null
        val elapsed = nowMs - current.atMs
        current.remaining = current.deficit(nowMs, frames, rate)
        if (current.remaining > TOLERANCE && elapsed < current.waitMs) return null
        val report = finish()
        // The next comparison belongs to this drain, even when the previous delay was harmless.
        anchorMs = nowMs
        anchorFrame = frames
        lastFrame = frames
        nextMs = nowMs + 250
        return report
    }

    /** At pause, stop or rerouting, preserve uncertainty if no further samples can settle it. */
    fun finish(nowMs: Long = 0L, frames: Long = 0L): Gap? {
        val current = review ?: return null
        if (frames > current.atFrame) {
            // A button can drain extra frames. Time spent flushing them should never enlarge the gap.
            current.remaining = minOf(current.remaining, current.deficit(nowMs, frames, rate))
        }
        review = null
        return if (current.remaining > TOLERANCE) Gap(current.frame, current.remaining) else null
    }

    private companion object {
        const val TOLERANCE = 250L
    }

    fun reset(frame: Long) {
        review = null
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
        if (lag > TOLERANCE && !suspect) {
            suspect = true
            // Wait for a second measurement but keep the earliest observation for the editor.
            gapFrame = frames
            return 0
        }
        anchorMs = nowMs
        anchorFrame = frames
        suspect = false
        return if (lag > TOLERANCE) lag else 0L
    }
}

/** Retry from detection even when a stalled reader only noticed the disconnect much later. */
internal class InputLoss {
    private var detected = -1L
    private var lastData = 0L
    val active: Boolean get() = detected >= 0

    fun begin(now: Long, last: Long): Boolean {
        if (active) return false
        detected = now
        lastData = last
        return true
    }

    fun expired(now: Long) = active && now - detected >= 8000

    fun end(now: Long): Long {
        val lost = if (active) now - lastData else 0
        detected = -1
        return lost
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
