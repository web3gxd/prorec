package dev.sona.recorder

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
