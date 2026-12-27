package dev.sona.recorder

/** Milliseconds are for display. Renaming a cue must never move a sub-ms sample. */
internal fun markerFields(frame: Long, rate: Int): List<String> {
    val ms = frame * 1000 / rate
    fun digits(n: Long, width: Int = 2) = n.toString().padStart(width, '0')
    return listOf(digits(ms / 3600000), digits(ms / 60000 % 60),
        digits(ms / 1000 % 60), digits(ms % 1000, 3))
}

internal fun markerPosition(fields: List<String>, reference: Long, rate: Int, end: Long): Long? {
    if (fields.size != 4) return null
    val (hours, minutes, seconds, millis) = fields.map { it.toLongOrNull() ?: return null }
    val last = end * 1000 / rate
    if (hours !in 0..last / 3600000 || minutes !in 0..59 || seconds !in 0..59 || millis !in 0..999) return null
    val ms = ((hours * 60 + minutes) * 60 + seconds) * 1000 + millis
    if (ms > last) return null
    if (ms == reference * 1000 / rate) return reference
    // First frame displayed as this millisecond, including at 44.1 kHz.
    return ms / 1000 * rate + (ms % 1000 * rate + 999) / 1000
}

internal fun nudgeMarker(frame: Long, direction: Int, rate: Int, end: Long) =
    (frame + direction * (rate / 10L)).coerceIn(0L, end)
