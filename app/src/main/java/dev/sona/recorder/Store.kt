package dev.sona.recorder

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.StructStat
import android.util.AtomicFile
import androidx.core.net.toUri
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

typealias ExportProgress = (stage: String, done: Long, total: Long) -> Unit

object Store {
    // Keep only the versions the UI is already holding. Disk verification and crash
    // recovery always go directly through parse(), independently of this list cache.
    private class Row(val stat: StructStat, take: Take) : WeakReference<Take>(take) {
        fun matches(current: StructStat) = stat.st_dev == current.st_dev && stat.st_ino == current.st_ino &&
            stat.st_size == current.st_size && stat.st_mtim == current.st_mtim && stat.st_ctim == current.st_ctim
    }
    private val rows = mutableMapOf<File, Row>()
    private fun root(ctx:Context)=File(ctx.filesDir,"takes").apply{ mkdirs() }
    private fun folder(ctx:Context,id:String)=File(root(ctx),id).apply{ mkdirs() }
    private fun meta(ctx:Context,id:String)=File(folder(ctx,id),"take.json")
    private fun capture(ctx: Context, id: String) = CaptureFiles(folder(ctx,id))
    fun raw(ctx: Context, id: String) = capture(ctx, id).raw
    fun openCapture(ctx: Context, t: Take) = capture(ctx, t.id).open(t)
    fun newTake(c:Config):Take {
        val now=Date()
        return Take(SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(now) + "_" + kotlin.random.Random.nextInt(100000,1000000),
            SimpleDateFormat("d MMMM · HH:mm:ss", Locale.forLanguageTag("ru")).format(now), c)
    }
    @Synchronized private fun write(path:File,t:Take) {
        rows.remove(path)
        check(!path.exists() || path.isFile) { "Не удалось открыть файл описания дубля" }
        val file=AtomicFile(path)
        val bytes = t.json().toString().toByteArray()
        val out=file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        }catch(e:Exception) {
            file.failWrite(out)
            throw e
        }
        // AtomicFile can log a failed rename without throwing. Never drop a recovery journal
        // until the committed file can be read back in full.
        check(file.readFully().contentEquals(bytes)) { "Не удалось проверить сохранённые данные" }
    }
    fun checkpoint(ctx:Context,t:Take)=write(capture(ctx,t.id).journal,t)
    @Synchronized private fun parse(file:File)=runCatching {
        Take.parse(JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8)))
    }.getOrNull()

    @Synchronized private fun readRow(dir: File): Take? {
        val file = File(dir, "take.json")
        val backup = File(dir, "take.json.bak").exists()
        val stamp = if (backup) null else runCatching { Os.stat(file.path) }.getOrNull()
        if (stamp != null) rows[file]?.takeIf { it.matches(stamp) }?.get()?.let { return it }
        val take = parse(file)?.takeIf { it.id == dir.name } ?: return null
        if (stamp != null) rows[file] = Row(stamp, take) else rows.remove(file)
        return take
    }

    fun list(ctx: Context): List<Take> {
        synchronized(this) { rows.entries.removeAll { it.value.get() == null } }
        return root(ctx).listFiles().orEmpty().filter { it.isDirectory }
            .mapNotNull(::readRow).sortedByDescending { it.created }
    }
    private fun local(ctx:Context,t:Take)=capture(ctx,t.id).audio(t)
    fun original(ctx:Context,t:Take):Uri = if(local(ctx,t).isFile) Uri.fromFile(local(ctx,t)) else t.media.toUri()
    @Synchronized internal fun remove(ctx: Context, id: String) {
        val library = root(ctx)
        val dir = File(library, id)
        check(dir.canonicalFile == File(library.canonicalFile, id) && dir.parentFile == library && File(dir, "take.json").isFile)
        rows.remove(File(dir, "take.json"))
        check(dir.deleteRecursively())
    }

    private val externalWrite = Any()
    private fun syncBase(dir: File) = File(dir, "last-synced.json")
    private fun syncAttempt(dir: File) = File(dir, "sending.json")

    @Synchronized internal fun hasLocalEdits(ctx: Context, id: String): Boolean {
        val path = syncBase(File(root(ctx), id))
        return path.isFile || File(path.parentFile, path.name + ".bak").isFile
    }

    fun update(ctx: Context, t: Take) {
        commitEdit(ctx, t)
        syncEdit(ctx, t.id)
    }

    @Synchronized internal fun commitEdit(ctx: Context, t: Take) {
        val dir = File(root(ctx), t.id)
        val current = checkNotNull(readRow(dir))
        require(current.sameSource(t))
        if (current.media.isNotEmpty() && !hasLocalEdits(ctx, t.id)) write(syncBase(dir), current)
        write(File(dir, "take.json"), t.withLocation(current))
        Session.revision.update { it + 1 }
    }

    // Only the provider path is serialized. A second edit can commit locally during a slow write.
    internal fun syncEdit(ctx: Context, id: String): Boolean = synchronized(externalWrite) {
        val dir = File(root(ctx), id)
        if (!hasLocalEdits(ctx, id)) return true
        val current = readRow(dir) ?: return false
        try {
            val base = checkNotNull(parse(syncBase(dir)))
            val attempt = parse(syncAttempt(dir))
            val saved = TakeFolder(ctx.contentResolver, current.config.folder).update(current, base, attempt) { old ->
                synchronized(this) {
                    check(readRow(dir)?.media == current.media)
                    if (old != null) write(syncBase(dir), old)
                    write(syncAttempt(dir), current)
                }
            }
            synchronized(this) {
                val latest = readRow(dir) ?: return false
                if (latest.media != current.media || !latest.sameSource(saved)) return false
                val linked = latest.withLocation(saved)
                if (latest != linked) write(File(dir, "take.json"), linked)
                if (linked == saved) AtomicFile(syncBase(dir)).delete() else write(syncBase(dir), saved)
                AtomicFile(syncAttempt(dir)).delete()
                Session.revision.update { it + 1 }
            }
            true
        } catch (_: FolderConflict) {
            Session.status.value = "В папке другая версия правок. Обе сохранены"
            false
        } catch (_: Exception) {
            Session.status.value = "Правки сохранены в prorec. Не удалось обновить настройки в выбранной папке"
            false
        }
    }

    internal fun trim(ctx: Context,t: Take,parts: List<Span>): Take {
        require(parts.isNotEmpty() && parts.last().b <= t.frames && parts.zipWithNext().all { it.first.b <= it.second.a })
        val c = t.config.copy(folder="")
        val copy = t.trimmed(parts,newTake(c))
        val staging = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"trim-").toFile()
        try {
            val audio = CaptureFiles(staging).audio(copy)
            val signal = CaptureSignal(c.rate,c.channels)
            withSource(ctx,t) { source ->
                TakeStream(source,t,false).use { input ->
                    var part = 0
                    val temp = FloatArray(8192)
                    AudioFiles.encodePcm(source,audio,c.format,c.rate,c.channels,copy.frames) { buffer,count ->
                        var n = 0
                        while (n < count) {
                            val span = parts[part]
                            if (input.position < span.a) check(input.seek(span.a))
                            val size = minOf((span.b-input.position)*c.channels,(count-n).toLong()).toInt()
                            check(size > 0 && input.read(temp,size)==size)
                            temp.copyInto(buffer,n,0,size)
                            n += size
                            if (input.position == span.b) part++
                        }
                        signal.input(buffer,n)
                        n
                    }
                }
            }
            val result = copy.copy(peaks=signal.overview(),audioBytes=audio.length())
            val script = Transcript.read(speechFile(ctx,t))?.trimmed(parts,c.rate)
            if (script != null && script.lines.isNotEmpty()) script.save(AtomicFile(File(staging,"speech.json")))
            write(File(staging,"take.json"),result)
            val dest = File(root(ctx),copy.id)
            check(!dest.exists() && staging.renameTo(dest))
            Session.revision.update { it+1 }
            return result
        } finally { if (staging.exists()) staging.deleteRecursively() }
    }

    fun finish(ctx: Context, t: Take) {
        val files = capture(ctx, t.id)
        val c = t.config
        Session.status.value = "Сохраняю запись…"
        var result = files.finish(t) { checkpoint(ctx, it) } ?: run {
            Session.status.value = "Нет данных с микрофона"
            return
        }
        val audio = files.audio(result)
        var note = if (c.format != result.config.format) "Ошибка FLAC. Сохранён WAV float" else ""
        write(meta(ctx, t.id), result)
        files.cleanupAfterCommit()
        if (c.folder.isNotEmpty()) {
            try {
                Session.status.value = "Копирую в выбранную папку…"
                val copied = TakeFolder(ctx.contentResolver, c.folder).save(result, audio)
                val latest = synchronized(this) {
                    val current = checkNotNull(readRow(audio.parentFile!!))
                    check(current.sameSource(copied))
                    val linked = current.withLocation(copied)
                    if (linked != copied) write(syncBase(audio.parentFile!!), copied)
                    write(meta(ctx, t.id), linked)
                    check(parse(meta(ctx, t.id)) == linked) { "Не удалось записать путь" }
                    audio.delete()
                    linked
                }
                result = latest
                if (latest != copied && !syncEdit(ctx, t.id)) note = Session.status.value
            } catch (_: Exception) {
                note = "Не удалось проверить копию в папке. Оригинал сохранён в prorec"
            }
        }
        Session.revision.update { it + 1 }
        Session.status.value=note.ifBlank{"Сохранено · "+formats[result.config.format]}
    }
    fun recover(ctx: Context) {
        if (Session.live.value != null) return
        recoverDownloads(ctx)
        var failed = false
        for (dir in root(ctx).listFiles().orEmpty()) {
            if (!dir.isDirectory) continue
            try {
                CaptureFiles(dir).recover(::parse) { finish(ctx, it) }
            } catch (_: Exception) {
                failed = true
            }
        }
        if (failed) Session.status.value = "Не все дубли удалось восстановить. Черновики сохранены в prorec"
    }
    fun importFolder(ctx: Context, path: String, skipped: (Int) -> Unit = {}): Int {
        val count = TakeFolder(ctx.contentResolver, path).scan(
            existing = { id -> parse(File(root(ctx), "$id/take.json")) },
            add = { t ->
                synchronized(this) {
                    val current = readRow(File(root(ctx), t.id))
                    check(current == null || current.sameSource(t))
                    write(meta(ctx, t.id), current?.withLocation(t) ?: t)
                }
            },
            skipped = skipped
        )
        // Reconnecting the original URI is also a retry, even if no new rows appeared.
        for (dir in root(ctx).listFiles().orEmpty()) {
            if (hasLocalEdits(ctx, dir.name) && readRow(dir)?.config?.folder == path) syncEdit(ctx, dir.name)
        }
        Session.revision.update { it + 1 }
        return count
    }
    private fun render(t: Take, source: File, file: File, format: String, progress: ExportProgress) {
        val c = t.config
        TakeStream(source, t, mix = true).use { stream ->
            AudioFiles.encodePcm(source, file, format, c.rate, c.channels, t.frames,
                verifyProgress = { progress("Проверяю файл", it, t.frames) }) { buffer, count ->
                progress("Обрабатываю звук", stream.position, t.frames)
                val n = stream.read(buffer, count)
                if (stream.position == t.frames) progress("Проверяю файл", 0, 0)
                n
            }
        }
    }

    private fun verifyOriginal(file: File, t: Take, progress: ExportProgress) {
        val c = t.config
        progress("Проверяю исходник", 0, 0)
        check(AudioFiles.verify(file, c.format, c.rate, c.channels, t.frames) {
            progress("Проверяю исходник", it, t.frames)
        }) {
            "Формат или длина файла не совпадают с записью"
        }
    }

    /** Compose one media entry without staging a second copy next to the finished ZIP. */
    private fun archive(
        out: OutputStream, file: File, t: Take, fps: Double, tc: String, includeAuto: Boolean, srt: String?,
        writeAudio: (OutputStream) -> Unit
    ) {
        ZipOutputStream(out).use { zip ->
            zip.setLevel(0)
            val media = ZipEntry(file.name)
            zip.putNextEntry(media)
            writeAudio(zip)
            zip.closeEntry()
            check(media.size > 0 && media.crc >= 0)
            if (srt != null) {
                zip.putNextEntry(ZipEntry(file.nameWithoutExtension+".srt"))
                zip.write(srt.encodeToByteArray())
                zip.closeEntry()
            }
            val marks = t.marks.filter { includeAuto || it.kind != "auto" }
            val parts = Markers.export(file, marks, t.config.rate, t.config.channels, t.frames, fps, tc, media)
            for (part in parts) {
                val entry = ZipEntry(part.name)
                zip.putNextEntry(entry)
                part.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                check(entry.size == part.length() && entry.crc >= 0)
                part.delete()
            }
        }
    }

    private fun writeMixWave(t: Take, source: File, out: OutputStream, format: String, progress: ExportProgress) {
        val size = source.length()
        val c = t.config
        TakeStream(source, t, mix = true).use { stream ->
            AudioFiles.streamWave(out, format, c.rate, c.channels, t.frames) { buffer, count ->
                progress("Обрабатываю звук", stream.position, t.frames)
                stream.read(buffer, count)
            }
        }
        check(source.length() == size) { "Размер исходника изменился при экспорте" }
        progress("Обрабатываю звук", t.frames, t.frames)
    }

    private fun copyMedia(file: File, out: OutputStream, stage: String, progress: ExportProgress) {
        val size = file.length()
        val copied = file.inputStream().use { input ->
            input.copyAudio(out) { progress(stage, it, size) }
        }
        check(copied == size && size > 0 && file.length() == size) { "Исходник изменился при экспорте" }
    }

    fun export(
        ctx: Context, t: Take, processed: Boolean, resolve: Boolean = false, fps: Double = 25.0,
        tc: String = "01:00:00:00", includeAuto: Boolean = false, fmt: String = t.config.format, subtitles: Boolean = false,
        progress: ExportProgress = { _, _, _ -> }
    ): File = checkNotNull(deliver(ctx, t, processed, resolve, fps, tc, includeAuto, fmt, true, subtitles, progress))

    fun downloadExport(
        ctx: Context, t: Take, processed: Boolean, resolve: Boolean = false, fps: Double = 25.0,
        tc: String = "01:00:00:00", includeAuto: Boolean = false, fmt: String = t.config.format, subtitles: Boolean = false,
        progress: ExportProgress = { _, _, _ -> }
    ) {
        deliver(ctx, t, processed, resolve, fps, tc, includeAuto, fmt, false, subtitles, progress)
    }

    private fun deliver(
        ctx: Context, t: Take, processed: Boolean, resolve: Boolean, fps: Double, tc: String,
        includeAuto: Boolean, fmt: String, share: Boolean, includeText: Boolean, progress: ExportProgress
    ): File? {
        val dir = File(ctx.cacheDir, (if (share) "share/" else "source/export-") + UUID.randomUUID())
        val ext = if (!processed) t.ext else audioExtension(fmt)
        val base = exportBasename(t.title, t.basename) + if (processed) "_mix" else ""
        val file = File(dir, "$base.$ext")
        val target = if (resolve) File(dir, "${base}_Resolve.zip") else file
        val srt = if (resolve && includeText) subtitles(requireNotNull(Transcript.read(speechFile(ctx,t))).cues(t.millis)).also {
            check(it.isNotBlank())
        } else null
        val stageEncoded = processed && (fmt == "FLAC" || fmt == Lecture.FORMAT)
        var keep = false
        try {
            if (share || resolve || stageEncoded) check(dir.mkdirs()) { "Нет места для экспорта" }
            return withSource(ctx, t, { progress("Открываю исходник", 0, 0) }) { source ->
                // Validate encoded files before publishing them.
                if (stageEncoded) render(t, source, file, fmt, progress)
                val mediaBytes = when {
                    !processed -> source.length()
                    stageEncoded -> file.length()
                    else -> t.estimatedAudioBytes(true, fmt)
                }
                if (!share || resolve || !stageEncoded) checkExportSpace(ctx, share, mediaBytes)
                if (!processed) verifyOriginal(source, t, progress)
                fun audio(out: OutputStream) {
                    when {
                        processed && !stageEncoded -> writeMixWave(t, source, out, fmt, progress)
                        else -> copyMedia(if (stageEncoded) file else source, out, when {
                            resolve -> "Собираю архив"
                            share -> "Копирую оригинал"
                            else -> "Сохраняю в загрузки"
                        }, progress)
                    }
                }
                fun write(out: OutputStream) {
                    if (resolve) archive(out, file, t, fps, tc, includeAuto, srt, ::audio) else audio(out)
                }
                if (!share) {
                    publishDownload(ctx, target.name, progress, if (resolve) null else mediaBytes, ::write)
                    return@withSource null
                }
                if (!stageEncoded || resolve) target.outputStream().buffered(128 * 1024).use(::write)
                when {
                    resolve -> {
                        java.util.zip.ZipFile(target).use { zip ->
                            check(zip.size() == (if (srt==null) 3 else 4) && zip.getEntry(file.name).size > 0)
                            check(zip.getEntry("$base.xml").size > 0 && zip.getEntry("$base.edl").size > 0)
                        }
                        if (stageEncoded) file.delete()
                    }
                    !processed -> verifyOriginal(file, t, progress)
                    !stageEncoded -> check(AudioFiles.verify(file, fmt, t.config.rate, t.config.channels, t.frames))
                }
                progress("Завершаю экспорт", 0, 0)
                keep = true
                target
            }
        } finally {
            if (!keep && dir.exists()) dir.deleteRecursively()
        }
    }

    fun downloadOriginal(ctx: Context, t: Take, progress: ExportProgress = { _, _, _ -> }) =
        downloadExport(ctx, t, processed = false, progress = progress)

    fun download(ctx: Context, file: File, name: String = file.name, progress: ExportProgress = { _, _, _ -> }) =
        publishDownload(ctx, name, progress) { out ->
            copyMedia(file, out, "Сохраняю в загрузки", progress)
        }
}
