package dev.sona.recorder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.system.Os
import android.system.StructStat
import android.util.AtomicFile
import androidx.core.net.toUri
import kotlinx.coroutines.flow.update
import java.io.File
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

    fun update(ctx: Context, t: Take) {
        commitEdit(ctx, t)
        syncEdit(ctx, t)
    }

    @Synchronized internal fun commitEdit(ctx: Context, t: Take) {
        val path = File(root(ctx), t.id + "/take.json")
        check(path.isFile || File(path.parentFile, "take.json.bak").isFile)
        write(path, t)
        Session.revision.update { it + 1 }
    }

    internal fun syncEdit(ctx: Context, t: Take) {
        if (t.sidecar.isNotBlank()) {
            try {
                val saved = TakeFolder(ctx.contentResolver, t.config.folder).update(t)
                if (saved != t) synchronized(this) {
                    // A provider can return a new URI after another edit or deletion.
                    val path = File(root(ctx), t.id + "/take.json")
                    if (parse(path) == t) {
                        write(path, saved)
                        Session.revision.update { it + 1 }
                    }
                }
            } catch (_: Exception) {
                Session.status.value = "Правки сохранены в prorec. Не удалось обновить настройки в выбранной папке"
            }
        }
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
                write(meta(ctx, t.id), copied)
                if (parse(meta(ctx, t.id)) == copied) {
                    audio.delete()
                    result = copied
                } else error("Не удалось записать путь")
            } catch (_: Exception) {
                note = "Не удалось проверить копию в папке. Оригинал сохранён в prorec"
            }
        }
        Session.revision.update { it + 1 }
        Session.status.value=note.ifBlank{"Сохранено · "+formats[result.config.format]}
    }
    fun recover(ctx: Context) {
        if (Session.live.value != null) return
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
            add = { t -> write(meta(ctx,t.id), t) },
            skipped = skipped
        )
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

    fun export(
        ctx: Context, t: Take, processed: Boolean, resolve: Boolean = false, fps: Double = 25.0,
        tc: String = "01:00:00:00", includeAuto: Boolean = false, fmt: String = t.config.format,
        progress: ExportProgress = { _, _, _ -> }
    ): File {
        val dir = File(ctx.cacheDir, "share/" + UUID.randomUUID())
        check(dir.mkdirs()) { "Нет места для экспорта" }
        val extension = if (!processed) t.ext else if (fmt == "FLAC") "flac" else "wav"
        val base = exportBasename(t.title, t.basename)
        val file = File(dir, base + (if (processed) "_mix" else "") + "." + extension)
        try {
            return withSource(ctx, t, { progress("Открываю исходник", 0, 0) }) { source ->
                if (processed) render(t, source, file, fmt, progress)
                if (resolve) {
                    // For a dry take stream the original directly into the archive, without a second copy.
                    if (!processed) verifyOriginal(source, t, progress)
                    val media = if (processed) file else source
                    val marks = t.marks.filter { includeAuto || it.kind != "auto" }
                    val zip = File(dir, file.nameWithoutExtension + "_Resolve.zip")
                    val parts = ZipOutputStream(zip.outputStream().buffered()).use { z ->
                        z.setLevel(0)
                        val size = media.length()
                        val entry = ZipEntry(file.name)
                        z.putNextEntry(entry)
                        val bytes = media.inputStream().use { input ->
                            input.copyAudio(z) { progress("Собираю архив", it, size) }
                        }
                        check(bytes == size && size > 0) { "Исходник изменился при экспорте" }
                        z.closeEntry()
                        // The ZIP writer has already counted the bytes and computed the CRC for us.
                        check(entry.size == size && entry.crc >= 0)
                        val markers = Markers.export(file, marks, t.config.rate, t.config.channels, t.frames, fps, tc, entry)
                        for (part in markers) {
                            z.putNextEntry(ZipEntry(part.name))
                            part.inputStream().use { it.copyTo(z) }
                            z.closeEntry()
                        }
                        markers
                    }
                    java.util.zip.ZipFile(zip).use { z ->
                        check(z.getEntry(file.name)?.size == media.length())
                        check(parts.all { z.getEntry(it.name)?.size == it.length() })
                    }
                    if (processed) file.delete()
                    parts.forEach { it.delete() }
                    zip
                } else {
                    if (!processed) {
                        val size = source.length()
                        source.inputStream().use { input ->
                            file.outputStream().use { out ->
                                val bytes = input.copyAudio(out) { progress("Копирую оригинал", it, size) }
                                check(size > 0 && bytes == size) { "Неполная копия исходника" }
                            }
                        }
                        verifyOriginal(file, t, progress)
                    }
                    file
                }
            }
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    fun downloadOriginal(ctx: Context, t: Take, progress: ExportProgress = { _, _, _ -> }) {
        val name = exportBasename(t.title, t.basename) + "." + t.ext
        withSource(ctx, t, { progress("Открываю исходник", 0, 0) }) { source ->
            verifyOriginal(source, t, progress)
            download(ctx, source, name, progress)
        }
    }

    fun download(ctx: Context, file: File, name: String = file.name, progress: ExportProgress = { _, _, _ -> }) {
        val cr = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, when (name.substringAfterLast('.')) {
                "zip" -> "application/zip"
                "flac" -> "audio/flac"
                else -> "audio/x-wav"
            })
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/prorec")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            val size = file.length()
            check(size > 0)
            val sent = checkNotNull(cr.openOutputStream(uri)).use { out ->
                file.inputStream().use { input ->
                    digest(input, size, out) { progress("Сохраняю в загрузки", it, size) }
                }
            }
            val stored = checkNotNull(cr.openInputStream(uri)).use { input ->
                digest(input, size) { progress("Проверяю копию", it, size) }
            }
            check(sent.contentEquals(stored)) { "Копия не совпадает с исходником" }
            progress("Публикую файл", size, size)
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(cr.update(uri, values, null, null) > 0)
        } catch (e: Exception) {
            runCatching { cr.delete(uri, null, null) }
            throw e
        }
    }
}
