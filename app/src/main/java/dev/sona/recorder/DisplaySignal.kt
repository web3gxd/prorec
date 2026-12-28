package dev.sona.recorder

import kotlin.math.sqrt

// Display only. Suppress the visual noise floor below -60 dBFS.
internal fun waveHeight(peak: Float): Float =
    ((sqrt(peak.coerceIn(0f,1f)) - .031623f) / .968377f).coerceIn(0f,1f)

/** Project actual time intervals. The last overview bin may contain just one sample. */
internal class PeakColumns(private val points: List<Float>, frames: Long, rate: Int, private val columns: Int) {
    private val width = overviewSpan(rate, frames)
    private val regular = (frames + width - 1L) / width == points.size.toLong()
    private val duration = if (regular) frames else points.size.toLong()
    private val divisor = columns * if (regular) width else 1L

    fun peak(column: Int): Float {
        if (points.isEmpty()) return 0f
        val first = (column * duration / divisor).toInt()
        val last = (((column + 1) * duration - 1) / divisor).toInt()
        var max = 0f
        for (i in first..last) max = maxOf(max, points[i])
        return max
    }
}

/** Rolling sample-peak hold. A peak remains visible for a full window from its own arrival. */
internal class PeakHold(private val windowMs: Long = 800) {
    private data class Point(val ms: Long, val value: Float)
    private val peaks = ArrayDeque<Point>()

    fun update(ms: Long, db: Float): Float {
        if (ms < (peaks.lastOrNull()?.ms ?: ms)) peaks.clear()
        while (peaks.isNotEmpty() && ms - peaks.first().ms >= windowMs) peaks.removeFirst()
        val level = if (db.isFinite()) db else -100f
        while (peaks.isNotEmpty() && level >= peaks.last().value) peaks.removeLast()
        peaks.addLast(Point(ms, level))
        return peaks.first().value
    }
}

/** Columns are fixed to audio time, including a partially filled column at the right. */
internal fun liveMarkFraction(frame: Long, end: Long, rate: Int, columns: Int): Float {
    require(columns > 0 && rate > 0)
    val right = if (end > 0) 1L + (end * 25L - 1L) / rate else 0L
    return ((frame * 25.0 / rate - right) / columns + 1.0).toFloat()
}

internal fun segmentIndex(db: Float): Int =
    if (!db.isFinite() || db < -60f) -1 else ((db + 60f) / 1.5f).toInt().coerceAtMost(39)
