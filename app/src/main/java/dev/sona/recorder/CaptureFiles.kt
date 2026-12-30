package dev.sona.recorder

import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The service still flushes audio every three seconds. Only the recoverable overview can wait. */
internal class CaptureJournal {
    private var metadata: Take? = null
    private var nextOverview = 0L

    fun needsSnapshot(take: Take, now: Long, force: Boolean = false): Boolean {
        val current = take.copy(frames = 0L, peaks = emptyList())
        if (!force && now < nextOverview && current == metadata) return false
        metadata = current
        nextOverview = now + 30_000L
        return true
    }
}

/** Only the capture service, or recovery before the first capture, owns this directory. */
internal class CaptureFiles(private val dir: File) {
    val raw = File(dir, "capture.f32")
    val journal = File(dir, "pending.json")
    private val lecture = File(dir, "capture.opus.incomplete")
    private val wave = File(dir, "capture.wav.incomplete")
    private val meta = File(dir, "take.json")
    fun audio(t: Take) = File(dir, t.basename + "." + t.ext)

    fun open(t: Take): FileOutputStream {
        if (t.config.format == Lecture.FORMAT) {
            require(t.config.rate == Lecture.RATE && t.config.channels == 1)
            check(!meta.exists() && !audio(t).exists() && lecture.createNewFile())
            return Lecture.Output(lecture)
        }
        val direct = t.config.format == "WAV32"
        val file = if (direct) wave else raw
        check(!meta.exists() && !audio(t).exists() && file.createNewFile()) { "Файл дубля уже существует" }
        val stream = FileOutputStream(file)
        try {
            if (direct) stream.write(AudioFiles.waveCaptureHeader(t.config.rate, t.config.channels, 0L))
            return stream
        } catch (e: Exception) {
            stream.close()
            throw e
        }
    }

    private fun valid(t: Take): Boolean {
        val file = audio(t)
        return t.frames > 0 && file.isFile &&
            AudioFiles.verify(file, t.config.format, t.config.rate, t.config.channels, t.frames)
    }

    private fun recoverPeaks(source: File, offset: Int, take: Take, count: Long): List<Float> {
        val channels = take.config.channels
        val signal = CaptureSignal(take.config.rate, channels)
        if (!signal.seedOverview(take.frames, take.peaks, count)) return take.peaks
        if (signal.frames < count) RandomAccessFile(source, "r").use { file ->
            file.seek(offset + signal.frames * channels * 4)
            val bytes = ByteArray(64 * 1024)
            val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val samples = FloatArray(floats.capacity())
            while (signal.frames < count) {
                val n = minOf((count - signal.frames) * channels, samples.size.toLong()).toInt()
                file.readFully(bytes, 0, n * 4)
                floats.position(0)
                floats.get(samples, 0, n)
                signal.input(samples, n)
            }
        }
        return signal.overview()
    }

    /** A crash can land after the encoder's atomic move but before take.json was committed. */
    fun finish(t: Take, checkpoint: (Take) -> Unit): Take? {
        val c = t.config
        val direct = wave.exists()
        check(!direct || c.format == "WAV32")
        val opus = c.format == Lecture.FORMAT
        val source = if (opus) lecture else if (direct) wave else raw
        val offset = if (direct) AudioFiles.waveCaptureHeader(c.rate, c.channels, 0L).size else 0
        val frameSize = c.channels * 4L
        if (!source.exists()) {
            if (valid(t)) return t
            require(t.frames == 0L) { "Не найден исходник незавершённой записи" }
            AtomicFile(journal).delete()
            return null
        }
        val count = if (opus) Lecture.inspect(source, recover = true) else (source.length() - offset).coerceAtLeast(0L) / frameSize
        if (count == 0L) {
            require(t.frames == 0L)
            if (source.delete()) AtomicFile(journal).delete()
            return null
        }
        val length = offset + count * frameSize
        val peaks = if (count == t.frames) t.peaks else if (opus) {
            val signal = CaptureSignal(c.rate, 1)
            val samples = FloatArray(8192)
            Lecture.Reader(source, count).use { reader ->
                while (signal.frames < count) {
                    val n = minOf(count - signal.frames, samples.size.toLong()).toInt()
                    reader.read(samples, n)
                    signal.input(samples, n)
                }
            }
            signal.overview()
        } else recoverPeaks(source, offset, t, count)
        val take = if (count >= t.frames) t.copy(frames = count, peaks = peaks) else t.copy(
            frames = count, peaks = peaks, marks = t.marks.filter { it.frame <= count },
            gains = t.gains.filter { it.frame <= count }, autos = t.autos.filter { it.frame <= count }
        )
        if (opus) {
            val result = take.copy(audioBytes = source.length())
            checkpoint(result)
            check(!audio(result).exists())
            Files.move(source.toPath(), audio(result).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return result
        }
        checkpoint(take)
        if (!direct && valid(take)) return take
        if (direct || source.length() != length) {
            RandomAccessFile(source, "rw").use { file ->
                if (file.length() != length) file.setLength(length)
                if (direct) file.write(AudioFiles.waveCaptureHeader(c.rate, c.channels, count))
                file.fd.sync()
            }
        }
        if (direct) {
            check(AudioFiles.verify(source, c.format, c.rate, c.channels, count)) { "Не удалось проверить WAV" }
            check(!audio(take).exists())
            Files.move(source.toPath(), audio(take).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return take
        }
        try {
            AudioFiles.encode(source, audio(take), c.format, c.rate, c.channels)
        } catch (e: Exception) {
            if (c.format != "FLAC") throw e
            val fallback = take.copy(config = c.copy(format = "WAV32"))
            checkpoint(fallback)
            AudioFiles.encode(source, audio(fallback), "WAV32", c.rate, c.channels)
            return fallback
        }
        return take
    }

    fun cleanupAfterCommit() {
        if (raw.exists() && !raw.delete()) return
        AtomicFile(journal).delete()
    }

    fun recover(read: (File) -> Take?, resume: (Take) -> Unit) {
        if (!journal.exists() && !File(dir, "pending.json.bak").exists() && !raw.exists() &&
            !lecture.exists() && !wave.exists() && dir.list().orEmpty().none { it.endsWith(".part") }) return
        val committed = read(meta)?.takeIf { it.id == dir.name }
        val pending = read(journal)?.takeIf { it.id == dir.name }
        if (committed == null && pending == null) {
            check(!lecture.isFile && !wave.isFile && !raw.isFile) { "Не удалось прочитать журнал незавершённого дубля" }
            return
        }
        // Only encoder temporaries, never the sole live capture or arbitrary user files.
        if (raw.isFile || committed != null) {
            dir.listFiles()?.filter { it.isFile && it.name.matches(Regex("(sona|prorec)-[0-9]+[.]part")) }
                ?.forEach { it.delete() }
        }
        if (committed != null) {
            if (raw.isFile || pending != null) {
                check(valid(committed)) { "Готовый файл повреждён. Черновик сохранён" }
                cleanupAfterCommit()
            }
        } else if (pending != null) {
            val suffix = " · восстановлено"
            resume(pending.copy(title = pending.title.removeSuffix(suffix) + suffix))
        }
    }
}
