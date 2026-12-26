package dev.sona.recorder

import android.content.ContextWrapper
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class LibraryRefreshTest {
    @Test fun updateOneRecordingInLargeLibrary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "prorec-library-").toFile()
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = root
        }
        try {
            val count = 192
            val library = File(root, "takes")
            val template = Store.newTake(Config()).copy(
                frames = 48_000L * 160, peaks = List(1600) { (it % 256) / 256f },
                marks = listOf(Mark(96000, "Начало", "note"))
            )
            val json = template.json()
            repeat(count) { i ->
                val id = "20261226_0012_" + (100000 + i)
                val dir = File(library, id)
                assertTrue(dir.mkdirs())
                json.put("id", id).put("title", "Запись $i").put("created", i.toLong())
                File(dir, "take.json").writeText(json.toString())
            }
            val start = SystemClock.elapsedRealtime()
            val cold = Store.list(ctx)
            val coldMs = SystemClock.elapsedRealtime() - start
            assertEquals(count, cold.size)
            val first = cold.first()
            val updated = first.copy(title = "Монтаж 191", offset = 2.5f)
            val file = File(library, first.id + "/take.json")
            val previousTime = file.lastModified()
            Store.update(ctx, updated)
            assertTrue(file.setLastModified(previousTime))
            val from = SystemClock.elapsedRealtime()
            val actual = Store.list(ctx)
            val warmMs = SystemClock.elapsedRealtime() - from
            assertEquals(updated, actual.first())
            assertEquals(cold.drop(1), actual.drop(1))
            val reused = actual.indices.count { actual[it] === cold[it] }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "\nPROREC_LIBRARY size=$count coldMs=$coldMs warmMs=$warmMs reused=$reused\n")
            })
            assertEquals(count - 1, reused)
            // A replacement may have the same size and timestamp but different content.
            val rewrite = updated.copy(title = "Ремикс 191")
            val replacement = File(file.parentFile, "replacement.json").apply {
                writeText(rewrite.json().toString())
                assertEquals(file.length(), length())
                assertTrue(setLastModified(file.lastModified()))
            }
            assertTrue(replacement.renameTo(file))
            assertEquals(rewrite, Store.list(ctx).first())
            val backup = File(file.parentFile, "take.json.bak").apply { writeText(updated.json().toString()) }
            assertEquals(updated, Store.list(ctx).first())
            assertFalse(backup.exists())
            assertTrue(file.delete())
            assertEquals(count - 1, Store.list(ctx).size)
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }
}
