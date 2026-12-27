package dev.sona.recorder

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FolderIntegrityTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private fun path(dir: File) =
        DocumentsContract.buildTreeDocumentUri(base.packageName + ".safdebug", dir.name).toString()

    private fun sandbox(run: (File, Context, Context) -> Unit) {
        val root = File(base.cacheDir, "sona-saf-" + UUID.randomUUID())
        check(root.mkdir())
        fun ctx(name: String) = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, name)
            override fun getCacheDir() = File(root, "cache")
        }
        val status = Session.status.value
        try {
            run(root, ctx("writer"), ctx("fresh"))
        } finally {
            Session.status.value = status
            assertTrue(root.deleteRecursively())
        }
    }

    private fun write(root: File, ctx: Context, format: String = "WAV32"): Take {
        val t = Store.newTake(Config(folder=path(root), format = format)).copy(frames=1234L,
            marks = listOf(Mark(72, "Сцена 2", "sync")))
        Store.checkpoint(ctx,t)
        Store.openCapture(ctx,t).use { it.write(ByteArray(1234*4)) }
        Store.finish(ctx,t)
        return Store.list(ctx).single { it.id==t.id }
    }

    @Test fun noSourceDeletionOnRenameOrSameLengthCorruption() = sandbox { root, ctx, _ ->
        for (error in listOf("rename-wave","corrupt-wave")) {
            val flag = File(root, error).apply { createNewFile() }
            val saved = write(root,ctx)
            assertEquals("", saved.media)
            val file = File(Store.original(ctx,saved).path!!)
            assertTrue(AudioFiles.verify(file,"WAV32",48000,1,1234))
            assertTrue(flag.delete())
        }
    }

    @Test fun editingDuringFirstFolderCopyKeepsTheLatestMarksAndExternalLinks() = sandbox { root, ctx, fresh ->
        val writing = CountDownLatch(1)
        val ready = CountDownLatch(1)
        TestDocumentsProvider.beforeWrite = { file ->
            if (file.name.endsWith(".prorec.json") && writing.count > 0) {
                writing.countDown()
                check(ready.await(10, TimeUnit.SECONDS))
            }
        }
        runBlocking {
            val transfer = async(Dispatchers.IO) { write(root, ctx) }
            val local = try {
                assertTrue(writing.await(7, TimeUnit.SECONDS))
                val snapshot = Store.list(ctx).single()
                assertEquals("", snapshot.media)
                val updated = snapshot.copy(title = "После поворота",
                    marks = snapshot.marks + Mark(565, "Точка", "note"))
                Store.update(ctx, updated)
                assertEquals(updated, Store.list(ctx).single())
                updated
            } finally {
                ready.countDown()
                TestDocumentsProvider.beforeWrite = null
            }
            val committed = transfer.await()
            assertEquals(local.title, committed.title)
            assertEquals(local.marks, committed.marks)
            assertTrue(committed.media.startsWith("content:"))
            assertTrue(committed.sidecar.startsWith("content:"))
            val outside = File(root, local.sideName)
            assertEquals(local.marks, Take.parse(JSONObject(outside.readText())).marks)
            // An editor can still have the row that predates the URI switch.
            Store.update(ctx, local.copy(title = "Последнее изменение"))
            assertEquals(committed.media, Store.list(ctx).single().media)
            assertEquals(1, Store.importFolder(fresh, path(root)))
            assertEquals("Последнее изменение", Store.list(fresh).single().title)
            assertEquals(local.marks, Store.list(fresh).single().marks)
        }
    }

    @Test fun reconnectingTheSameUriRetriesEditsThatOnlyReachedThePhone() = sandbox { root, ctx, fresh ->
        val saved = write(root, ctx)
        val wav = File(root, saved.basename + ".wav")
        val offline = File(root, "away.wav")
        assertTrue(wav.renameTo(offline))
        val mark = Mark(1000, "Приёмник отключён", "note")
        Store.update(ctx, saved.copy(marks = saved.marks + mark))
        assertTrue(Store.hasLocalEdits(ctx, saved.id))
        assertTrue(offline.renameTo(wav))
        assertEquals(0, Store.importFolder(ctx, path(root)))
        assertFalse(Store.hasLocalEdits(ctx, saved.id))
        assertTrue(Store.syncEdit(ctx, saved.id))
        assertEquals(1, Store.importFolder(fresh, path(root)))
        assertEquals(saved.marks + mark, Store.list(fresh).single().marks)
    }

    @Test fun anInterruptedPrimaryCanBeReplacedByADifferentNewerEdit() = sandbox { root, ctx, fresh ->
        val saved = write(root, ctx)
        val edited = saved.copy(title = "Первая длинная правка")
        val side = File(root, saved.sideName)
        val portable = Take.parse(JSONObject(side.readText())).copy(title = edited.title)
        val data = portable.json().toString().toByteArray()
        TestDocumentsProvider.beforeWrite = { target ->
            if (target.name == saved.sideName) {
                target.writeBytes(data.copyOf(data.size / 2))
                throw java.io.FileNotFoundException("Simulated partial write")
            }
        }
        try {
            Store.update(ctx, edited)
        } finally { TestDocumentsProvider.beforeWrite = null }
        assertEquals(data.size / 2L, side.length())
        val latest = edited.copy(title = "Переименовано", offset = 1.5f)
        Store.update(ctx, latest)
        assertEquals(1, Store.importFolder(fresh, path(root)))
        val external = Store.list(fresh).single()
        assertEquals(latest.title, external.title)
        assertEquals(latest.offset, external.offset, 0f)
        assertTrue(root.list().orEmpty().none { it.endsWith(".previous.json") })
    }

    @Test fun changesFromAnotherEditorAreNeverSilentlyReplacedOnRetry() = sandbox { root, ctx, _ ->
        val saved = write(root, ctx)
        val side = File(root, saved.sideName)
        val wav = File(root, saved.basename + ".wav")
        val offline = File(root, "temporarily-offline.wav")
        assertTrue(wav.renameTo(offline))
        Store.update(ctx, saved.copy(title = "Локальное"))
        val other = Take.parse(JSONObject(side.readText())).copy(title = "Внешнее")
        side.writeText(other.json().toString())
        assertTrue(offline.renameTo(wav))
        Store.importFolder(ctx, path(root))
        Store.update(ctx, saved.copy(title = "Ещё одна правка"))
        assertEquals("Внешнее", Take.parse(JSONObject(side.readText())).title)
        assertEquals("Ещё одна правка", Store.list(ctx).single().title)
        assertTrue(Store.hasLocalEdits(ctx, saved.id))
        assertFalse(Store.syncEdit(ctx, saved.id))
        assertTrue(Store.hasLocalEdits(ctx, saved.id))
    }

    @Test fun editsStayLocalAndResponsiveWhileFolderIsBusy() = sandbox { root, ctx, _ ->
        val saved = write(root, ctx)
        val first = saved.copy(title = "Интервью")
        val latest = first.copy(marks = first.marks + Mark(450, "Второй вопрос", "good"))
        val started = CountDownLatch(1)
        val posted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val jobs = mutableListOf<Job>()
        TestDocumentsProvider.beforeWrite = { target ->
            if (target.name == saved.sideName && started.count > 0) {
                started.countDown()
                check(release.await(6, TimeUnit.SECONDS))
            }
        }
        try {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    jobs += TakeEdits.save(ctx, first)
                    jobs += TakeEdits.save(ctx, latest)
                } finally {
                    posted.countDown()
                }
            }
            assertTrue("The provider did not start", started.await(5, TimeUnit.SECONDS))
            assertTrue("Provider blocked the main thread", posted.await(1, TimeUnit.SECONDS))
            assertEquals("Stale row shown after reopening", latest, TakeEdits.visible(saved))
            runBlocking {
                withTimeout(2500) {
                    while (Store.list(ctx).single() != latest) delay(15)
                }
            }
            assertFalse("The provider is still waiting", jobs.first().isCompleted)
        } finally {
            release.countDown()
            TestDocumentsProvider.beforeWrite = null
            check(posted.await(5, TimeUnit.SECONDS))
            runBlocking { withTimeout(15000) { jobs.joinAll() } }
        }
        val external = Take.parse(JSONObject(File(root, saved.sideName).readText()))
        assertEquals(latest.marks, external.marks)
        assertEquals(latest.title, external.title)
        assertEquals(latest, Store.list(ctx).single())
        TakeEdits.acknowledge(listOf(latest))
        assertEquals(saved, TakeEdits.visible(saved))
    }

    @Test fun delayedFolderResultCannotResurrectAnUnlinkedRecording() = sandbox { root, ctx, _ ->
        val saved = write(root, ctx)
        val latest = saved.copy(title = "Заключение", sidecar = saved.sidecar + "?old")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        TestDocumentsProvider.beforeWrite = { target ->
            if (target.name == saved.sideName) {
                started.countDown()
                check(release.await(6, TimeUnit.SECONDS))
            }
        }
        val save = TakeEdits.save(ctx, latest)
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            runBlocking { withTimeout(2500) { TakeEdits.remove(ctx, latest).join() } }
            assertTrue(Store.list(ctx).isEmpty())
        } finally {
            release.countDown()
            TestDocumentsProvider.beforeWrite = null
            runBlocking { withTimeout(15000) { save.join() } }
        }
        assertTrue(Store.list(ctx).isEmpty())
        assertTrue(File(root, saved.basename + ".wav").isFile)
        assertTrue(File(root, saved.sideName).isFile)
        assertTrue(runCatching { Store.update(ctx, latest) }.isFailure)
        assertFalse(File(ctx.filesDir, "takes/" + saved.id).exists())
        assertFalse(TakeEdits.pending.value.containsKey(saved.id))
    }

    @Test fun failedMetadataCommitRetainsRecoveryJournalAndAudio() = sandbox { _, ctx, _ ->
        val take = Store.newTake(Config()).copy(frames = 32000)
        Store.checkpoint(ctx, take)
        Store.openCapture(ctx, take).use { it.write(ByteArray(32000 * 4)) }
        val dir = checkNotNull(Store.raw(ctx, take.id).parentFile)
        val conflict = File(dir, "take.json")
        check(conflict.mkdir())
        val blocker = File(conflict, "other").apply { writeText("keep") }
        assertTrue("Uncommitted take was reported as saved", runCatching { Store.finish(ctx, take) }.isFailure)
        assertEquals("keep", blocker.readText())
        assertTrue(File(dir, "pending.json").isFile)
        assertTrue(File(dir, take.basename + ".wav").isFile)
        assertTrue(blocker.delete())
        assertTrue(conflict.delete())
        Store.recover(ctx)
        assertEquals(take.frames, Store.list(ctx).single().frames)
        assertFalse(File(dir, "pending.json").exists())
    }

    @Test fun directAndPipedSourcesHaveTheSameFramesAndNoCacheLeak() = sandbox { root, ctx, _ ->
        val saved = write(root, ctx)
        val cache = File(ctx.cacheDir, "source")
        val original = File(root, saved.basename + ".wav")
        for (pipe in listOf(false, true)) {
            if (pipe) assertTrue(File(root, "pipe-wave").createNewFile())
            withSource(ctx, saved) { file ->
                assertEquals(pipe, file.parentFile == cache)
                assertTrue(AudioFiles.verify(file, "WAV32", 48000, 1, saved.frames))
                TakeStream(file, saved, mix = true).use { stream ->
                    stream.seek(1110)
                    assertEquals(124, stream.read(FloatArray(256)))
                }
            }
            val dry = Store.export(ctx, saved, false)
            assertArrayEquals(original.readBytes(), dry.readBytes())
            val rendered = Store.export(ctx, saved, true, fmt = "WAV24")
            assertTrue(AudioFiles.verify(rendered, "WAV24", 48000, 1, saved.frames))
            assertTrue(runCatching { withSource(ctx, saved) { error("cancel") } }.isFailure)
            assertTrue(cache.list().isNullOrEmpty())
        }
    }

    @Test fun interruptedExportCleansThePartialFileAndKeepsTheOriginal() = sandbox { root, ctx, _ ->
        val saved = write(root, ctx)
        val original = File(root, saved.basename + ".wav")
        val before = original.readBytes()
        val share = File(ctx.cacheDir, "share")
        for (mix in listOf(false, true)) for (archive in listOf(false, true)) {
            val failure = runCatching {
                Store.export(ctx, saved, mix, resolve = archive) { stage, done, _ ->
                    if (stage == "Обрабатываю звук" || done > 0) throw java.util.concurrent.CancellationException()
                }
            }.exceptionOrNull()
            assertTrue(failure is java.util.concurrent.CancellationException)
            assertTrue(share.list().isNullOrEmpty())
            assertArrayEquals(before, original.readBytes())
        }
    }

    @Test fun missingFolderCanBeRelinkedWithoutLosingEdits() = sandbox { root, ctx, fresh ->
        val take = write(root,ctx)
        assertTrue(take.media.startsWith("content:"))
        val moved = File(base.cacheDir,"sona-saf-" + UUID.randomUUID())
        check(moved.mkdir())
        try {
            for (file in listOf(take.basename+".wav", take.sideName)) {
                check(File(root,file).renameTo(File(moved,file)))
            }
            val newTitle = "Правки в автономном режиме"
            Store.update(ctx,take.copy(title=newTitle))
            assertEquals(1, Store.importFolder(ctx,path(moved)))
            assertEquals(0, Store.importFolder(ctx,path(moved)))
            val restored = Store.list(ctx).single()
            assertEquals(newTitle, restored.title)
            assertEquals(path(moved), restored.config.folder)
            assertNotEquals(take.media, restored.media)
            assertEquals(1, Store.importFolder(fresh, path(moved)))
            assertEquals(newTitle, Store.list(fresh).single().title)
            assertTrue(ctx.contentResolver.openInputStream(Uri.parse(restored.media))!!.use{it.read()>=0})
        } finally { assertTrue(moved.deleteRecursively()) }
    }

    @Test fun brokenExternalUpdateLeavesLastGoodCopyAndCanRetry() = sandbox { root, ctx, fresh ->
        val t = write(root,ctx)
        val flag = File(root,"fail-after-truncate").apply { createNewFile() }
        val edited = t.copy(title="Новый дубль", offset=4.5f)
        Store.update(ctx, edited)
        assertEquals(edited,Store.list(ctx).single())
        assertEquals(0L,File(root,t.sideName).length())
        assertEquals(1,Store.importFolder(fresh,path(root)))
        assertEquals(t.title,Store.list(fresh).single().title)
        assertTrue(flag.delete())
        Store.update(ctx,edited)
        val recovered = Take.parse(JSONObject(File(root,t.sideName).readText()))
        assertEquals(edited.title,recovered.title)
        assertEquals(4.5f, recovered.offset, 0f)
        assertTrue(root.list().orEmpty().none { it.endsWith(".previous.json") })
    }

    @Test fun deletedSettingsCanBeRebuiltOnlyBesideTheMatchingAudio() = sandbox { root, ctx, fresh ->
        val t = write(root, ctx)
        val side = File(root, t.sideName)
        val original = File(root, t.basename + ".wav")
        val moved = File(root, "away.wav")
        assertTrue(side.delete())
        assertTrue(original.renameTo(moved))
        val edited = t.copy(title = "После возврата входа", offset = -2f)
        Store.update(ctx, edited)
        assertFalse(side.exists())
        assertEquals(edited, Store.list(ctx).single())
        assertTrue(moved.renameTo(original))
        Store.update(ctx, edited)
        assertEquals(1, Store.importFolder(fresh, path(root)))
        assertEquals(edited.title, Store.list(fresh).single().title)
        assertFalse(root.list().orEmpty().any { it.endsWith(".previous.json") })
    }

    @Test fun interruptedBackupDoesNotBlockLaterEdits() = sandbox { root, ctx, fresh ->
        val t = write(root, ctx)
        val side = File(root, t.sideName)
        val backup = File(root, t.sideName.removeSuffix(".json") + ".previous.json")
        val edited = t.copy(title = "После сбоя")
        for (size in listOf(0, 7, 85)) {
            backup.writeBytes(side.readBytes().copyOf(size))
            val name = edited.title + " · $size"
            Store.update(ctx, edited.copy(title = name))
            assertEquals(name, Take.parse(JSONObject(side.readText())).title)
            assertFalse(backup.exists())
        }
        assertEquals(1, Store.importFolder(fresh, path(root)))
        assertEquals("После сбоя · 85", Store.list(fresh).single().title)
    }

    @Test fun backupDoesNotAllowOverwritingAnUnknownVersion() = sandbox { root, ctx, _ ->
        val t = write(root, ctx)
        val side = File(root, t.sideName)
        val backup = File(root, t.sideName.removeSuffix(".json") + ".previous.json")
        val known = side.readText()
        val future = JSONObject(known).put("version", 44).toString()
        backup.writeText(known)
        side.writeText(future)
        Store.update(ctx, t.copy(title = "Правка"))
        assertEquals(future, side.readText())
        assertEquals(known, backup.readText())
        side.writeText(known)
        backup.writeText(future)
        Store.update(ctx, t.copy(title = "Другая правка"))
        assertEquals(known, side.readText())
        assertEquals(future, backup.readText())
    }

    @Test fun unknownMetadataIsNotReplacedByALocalEdit() = sandbox { root, ctx, _ ->
        val t = write(root, ctx)
        val side = File(root, t.sideName)
        val other = """{"version":42,"other":"keep"}"""
        side.writeText(other)
        Store.update(ctx, t.copy(title = "Правка"))
        assertEquals(other, side.readText())
        assertEquals("Правка", Store.list(ctx).single().title)
    }

    @Test fun folderReportCountsIncompletePairsOnceAndExcludesExistingRecordings() = sandbox { root, ctx, fresh ->
        val valid = write(root, ctx)
        val truncated = write(root, ctx)
        val missing = write(root, ctx)
        val orphan = write(root, ctx)
        File(root, truncated.basename + ".wav").writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(File(root, missing.sideName).delete())
        assertTrue(File(root, orphan.basename + ".wav").delete())
        val previous = File(root, valid.sideName.removeSuffix(".json") + ".previous.json")
        val side = File(root, valid.sideName)
        side.copyTo(previous)
        side.writeText("")
        var skipped = -1
        assertEquals(1, Store.importFolder(fresh, path(root)) { skipped = it })
        assertEquals(3, skipped)
        assertEquals(valid.id, Store.list(fresh).single().id)
        skipped = -1
        assertEquals(0, Store.importFolder(fresh, path(root)) { skipped = it })
        assertEquals(3, skipped)
    }

    @Test fun truncatedAudioWithIntactHeaderIsNotImported() {
        for (format in listOf("WAV32", "WAV24", "FLAC")) sandbox { root, ctx, fresh ->
            val t = write(root, ctx, format)
            assertEquals(format, t.config.format)
            val audio = File(root, t.basename + "." + t.ext)
            val original = audio.readBytes()
            val side = File(root, t.sideName)
            Store.update(ctx, t.copy(offset = 2f))
            audio.writeBytes(original.copyOf(original.size - 1))
            assertEquals(format, 0, Store.importFolder(fresh, path(root)))
            assertTrue(runCatching { withSource(ctx, t) { it.length() } }.isFailure)
            if (t.ext == "wav") {
                val old = JSONObject(side.readText()).apply { remove("audioBytes") }
                side.writeText(old.toString())
            }
            assertTrue(File(root, "pipe-wave").createNewFile())
            assertEquals(0, Store.importFolder(fresh, path(root)))
            assertTrue(File(root, "no-size").createNewFile())
            assertEquals(0, Store.importFolder(fresh, path(root)))
            assertTrue(runCatching { withSource(ctx, t) { it.length() } }.isFailure)
            audio.writeBytes(original)
            assertEquals(1, Store.importFolder(fresh, path(root)))
            assertEquals(2f, Store.list(fresh).single().offset, 0f)
        }
    }

    @Test fun mismatchedHeaderAndBadTimelineAreNotImported() = sandbox { root, ctx, fresh ->
        val t = write(root,ctx)
        val side = File(root,t.sideName)
        val original = side.readText()
        for (invalid in listOf<(JSONObject)->Unit>(
            { it.getJSONObject("config").put("rate",44100) },
            { it.getJSONObject("config").put("channels",2) },
            { it.put("frames",-1234) },
            { it.getJSONArray("marks").getJSONArray(0).put(0,999999) },
            { it.put("offset",9999999) }
        )) {
            val json = JSONObject(original)
            invalid(json)
            side.writeText(json.toString())
            assertEquals(0,Store.importFolder(fresh,path(root)))
            assertTrue(Store.list(fresh).isEmpty())
        }
        side.writeText(original)
        assertEquals(1,Store.importFolder(fresh,path(root)))
    }
}
