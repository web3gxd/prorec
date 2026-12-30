package dev.sona.recorder

import android.content.Context
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale

/** Exact for a rendered WAV. An old dry take may have a different RIFF reservation. */
internal fun Take.estimatedAudioBytes(mix: Boolean, format: String): Long? {
    if (!mix && audioBytes > 0) return audioBytes
    val output = if (mix) format else config.format
    if (output == "FLAC" || frames <= 0) return null
    if (output == Lecture.FORMAT) return Lecture.bytes(frames)
    return AudioFiles.waveSize(config.rate, config.channels, output, frames)
}

internal fun displayBytes(bytes: Long): String {
    val (unit, label) = when {
        bytes >= 1_000_000_000L -> 1_000_000_000.0 to "ГБ"
        bytes >= 1_000_000L -> 1_000_000.0 to "МБ"
        bytes >= 1_000L -> 1_000.0 to "КБ"
        else -> 1.0 to "Б"
    }
    val number = NumberFormat.getNumberInstance(Locale.forLanguageTag("ru"))
    number.maximumFractionDigits = 1
    return number.format(bytes / unit) + " " + label
}

internal class ExportSpaceNeeded(bytes: Long, free: Long) : IOException(
    "Не хватает места. Для аудио нужно ${displayBytes(bytes)}, доступно ${displayBytes(free)}."
)

// MediaStore.Downloads targets shared primary storage. If a volume does not report free space,
// let the provider decide. ZIP metadata and filesystem overhead still require a little more room.
internal fun checkExportSpace(ctx: Context, share: Boolean, bytes: Long?) {
    if (bytes == null || bytes <= 0L) return
    val target = if (share) ctx.cacheDir else ctx.getExternalFilesDir(null) ?: return
    val free = runCatching { target.usableSpace }.getOrNull() ?: return
    if (free < bytes && (free > 0L || free == 0L && target.isDirectory)) throw ExportSpaceNeeded(bytes, free)
}
