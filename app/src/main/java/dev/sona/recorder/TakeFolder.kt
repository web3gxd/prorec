package dev.sona.recorder

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract as Docs
import androidx.core.net.toUri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Editing must not undo a folder move completed since this row was shown. */
internal fun Take.withLocation(other: Take) = copy(
    config = config.copy(folder = other.config.folder),
    media = other.media, sidecar = other.sidecar, audioBytes = other.audioBytes
)

internal fun Take.sameSource(other: Take) =
    id == other.id && created == other.created && frames == other.frames &&
        config.rate == other.config.rate && config.channels == other.config.channels &&
        config.format == other.config.format && basename == other.basename &&
        (audioBytes == 0L || other.audioBytes == 0L || audioBytes == other.audioBytes)

internal class FolderConflict : Exception()

/** SAF providers can rename a document, return a pipe, or finish a short write without throwing. */
internal class TakeFolder(private val cr: ContentResolver, path: String) {
    private val tree = path.toUri()
    private val rootId = Docs.getTreeDocumentId(tree)
    private val parent = Docs.buildDocumentUriUsingTree(tree, rootId)

    private fun create(name: String, mime: String): Uri {
        val uri = checkNotNull(Docs.createDocument(cr, parent, mime, name))
        val actual = cr.query(uri, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        check(actual == name) { "Провайдер изменил имя файла" }
        return uri
    }

    private fun contents(uri: Uri): ByteArray =
        checkNotNull(cr.openInputStream(uri)).use { stream ->
            val out = ByteArrayOutputStream()
            val block = ByteArray(8192)
            while (true) {
                val n = stream.read(block)
                if (n < 0) break
                require(n > 0 && out.size() + n <= 8_000_000)
                out.write(block, 0, n)
            }
            out.toByteArray()
        }

    private fun read(uri: Uri) = Take.parse(JSONObject(contents(uri).toString(Charsets.UTF_8)))

    private fun Take.portable() = copy(media = "", sidecar = "", config = config.copy(folder = "", deviceId = 0, duplicateDeviceName = false))

    // A provider can interrupt either file after truncation. Never turn a failed read, a
    // foreign document, or a future schema into permission to overwrite that document.
    private fun inspectForUpdate(uri: Uri, expected: Take, attempt: Take? = null): Take? {
        val bytes = contents(uri)
        if (bytes.isEmpty()) return null
        val json = try {
            JSONObject(bytes.toString(Charsets.UTF_8))
        } catch (e: org.json.JSONException) {
            for (version in listOfNotNull(expected, attempt)) {
                val known = version.portable().json().toString().toByteArray()
                if (bytes.size < known.size && bytes.indices.all { bytes[it] == known[it] }) return null
            }
            throw e
        }
        return Take.parse(json).also { require(it.sameSource(expected)) }
    }

    private fun write(uri: Uri, t: Take) {
        val portable = t.portable()
        val bytes = portable.json().toString().toByteArray()
        check(bytes.size <= 8_000_000)
        checkNotNull(cr.openOutputStream(uri, "wt")).use { it.write(bytes) }
        check(read(uri) == portable) { "Настройки сохранены не полностью" }
    }

    private val Take.backupName get() = sideName.removeSuffix(".json") + ".previous.json"

    fun update(t: Take, base: Take, attempt: Take?, beforeWrite: (Take?) -> Unit): Take {
        require(base.sameSource(t) && (attempt == null || attempt.sameSource(t)))
        fun validate(version: Take) {
            if (version != base.portable() && version != attempt?.portable()) throw FolderConflict()
        }
        val files = documents()
        val audio = checkNotNull(files[t.basename + "." + t.ext])
        require(audio.toString() == t.media)
        if (t.sideName !in files) {
            // A sidecar may be missing after a manual move. Never create an orphan beside other audio.
            check(available(audio, t))
            beforeWrite(null)
            val newSide = create(t.sideName, "application/json")
            check(newSide != audio && newSide !in files.values)
            try {
                write(newSide, t)
            } catch (e: Exception) {
                runCatching { Docs.deleteDocument(cr, newSide) }
                throw e
            }
            return t.copy(sidecar = newSide.toString())
        }
        val side = checkNotNull(files[t.sideName])
        check(side != audio)
        val updated = t.copy(sidecar = side.toString())
        val old = inspectForUpdate(side, t, attempt)
        if (old == t.portable()) return updated
        if (old != null) validate(old)
        // The last valid version stays readable if the provider fails after truncating the primary.
        val backup = if (t.backupName in files) {
            val uri = checkNotNull(files[t.backupName])
            val previous = inspectForUpdate(uri, old ?: t)
            if (old == null) validate(checkNotNull(previous))
            uri
        } else {
            require(old != null)
            create(t.backupName, "application/json")
        }
        check(backup != side && backup != audio)
        if (old != null) write(backup, old)
        beforeWrite(old)
        write(side, t)
        runCatching { Docs.deleteDocument(cr, backup) }
        return updated
    }

    fun save(t: Take, file: File): Take {
        val uri = create(file.name, when (t.ext) { "wav" -> "audio/x-wav"; "opus" -> "audio/ogg"; else -> "audio/flac" })
        val size = file.length()
        val source = checkNotNull(cr.openOutputStream(uri, "w")).use { output ->
            file.inputStream().use { digest(it, size, output) }
        }
        Session.status.value = "Проверяю копию в выбранной папке…"
        val target = checkNotNull(cr.openInputStream(uri)).use { digest(it, size) }
        check(source.contentEquals(target)) { "Копия не совпадает с исходником" }
        val side = create(t.sideName, "application/json")
        check(side != uri)
        val saved = t.copy(media = uri.toString(), sidecar = side.toString(), audioBytes = size)
        write(side, saved)
        return saved
    }

    private fun available(uri: Uri, t: Take) = try {
        t.frames > 0L && cr.openFileDescriptor(uri, "r")?.use { fd ->
            val size = fd.statSize.takeIf { it >= 0 } ?: runCatching {
                cr.query(uri, arrayOf(Docs.Document.COLUMN_SIZE), null, null, null)?.use {
                    if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
                }
            }.getOrNull() ?: -1L
            ParcelFileDescriptor.AutoCloseInputStream(fd).buffered().use {
                AudioFiles.matchesStoredAudio(it, t, size)
            }
        } == true
    } catch (_: Exception) { false }

    private fun documents(): Map<String, Uri?> {
        val children = Docs.buildChildDocumentsUriUsingTree(tree, rootId)
        val columns = arrayOf(Docs.Document.COLUMN_DISPLAY_NAME, Docs.Document.COLUMN_DOCUMENT_ID)
        val files = mutableMapOf<String, Uri?>()
        checkNotNull(cr.query(children, columns, null, null, null)).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                if (!name.startsWith("SONA_") && !name.startsWith("prorec_")) continue
                files[name] = if (name in files) null else Docs.buildDocumentUriUsingTree(tree, cursor.getString(1))
            }
        }
        return files
    }

    /** Re-link only missing originals. Re-selecting a folder must never overwrite edits. */
    fun scan(existing: (String) -> Take?, add: (Take) -> Unit, skipped: (Int) -> Unit): Int {
        val files = documents()
        val namePattern = Regex("""((?:SONA|prorec)_[0-9_]{10,30})\.(?:wav|flac|(?:sona|prorec)(?:\.previous)?\.json)""")
        val unmatched = files.keys.mapNotNull { namePattern.matchEntire(it)?.groupValues?.get(1) }.toMutableSet()
        var count = 0
        val seen = mutableSetOf<String>()
        val sidecars = files.keys.filter { it.endsWith(".json") }.sortedBy { it.endsWith(".previous.json") }
        for (name in sidecars) {
            val side = files[name] ?: continue
            val t = try { read(side) } catch (_: Exception) { continue }
            if (t.id in seen || (name != t.sideName && name != t.backupName)) continue
            val media = files[t.basename + "." + t.ext] ?: continue
            val old = existing(t.id)
            if (old != null && !old.sameSource(t)) continue
            if (!available(media, t)) continue
            unmatched.remove(t.basename)
            seen += t.id
            if (old != null && (old.media.isBlank() || old.media == media.toString() ||
                    available(old.media.toUri(), old))) continue
            val current = old?.copy(audioBytes = maxOf(old.audioBytes, t.audioBytes)) ?: t.portable()
            add(current.copy(config = current.config.copy(folder = tree.toString()),
                media = media.toString(), sidecar = side.toString()))
            count++
        }
        skipped(unmatched.size)
        return count
    }
}
