package dev.sona.recorder

internal val Config.captureBytesPerSecond: Int
    get() = if (format == Lecture.FORMAT) Lecture.BYTES_PER_SECOND else rate * channels * if (format == "WAV32") 4 else 8

/** Bytes available on the live recorder's internal volume. Float WAV closes in place. */
internal class CaptureSpace(config: Config, available: Long, frames: Long = 0L) {
    private val reserve = if (config.format == "WAV32" || config.format == Lecture.FORMAT) 0L else frames * config.channels * 4
    private val free = available - reserve
    private val remaining = free - 16L * 1024 * 1024
    val canContinue = remaining > 0L
    val seconds = remaining.coerceAtLeast(0L) / config.captureBytesPerSecond

    // Keep notifications steady and warn in time even at 96 kHz stereo.
    val warning: String?
        get() = when {
            seconds >= 120 && free >= 128L * 1024 * 1024 -> null
            seconds < 15 -> "Мало места · меньше 15 с"
            seconds < 30 -> "Мало места · меньше 30 с"
            seconds < 60 -> "Мало места · меньше минуты"
            else -> "Мало места · меньше ${seconds / 60 + 1} мин"
        }
}
