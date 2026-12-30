package dev.sona.recorder

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sin
import org.junit.Test

class LectureTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val config = Config(format = Lecture.FORMAT)
    private fun tone(frame: Int) = (0.4 * sin(frame * Math.PI / 48)).toFloat()

    @Test fun recordSeekTrimAndExport() {
        val n = 62 * 48000 + 1739
        val t = Store.newTake(config).copy(frames = n.toLong())
        try {
            Store.openCapture(ctx, t).use { stream ->
                val out = stream as Lecture.Output
                val chunk = FloatArray(2016) { tone(it) }
                for (i in 0 until n step chunk.size) out.append(chunk, minOf(n-i, chunk.size))
                check(!Store.raw(ctx, t.id).exists())
            }
            Store.finish(ctx, t)
            val file = File(Store.original(ctx, t).path!!)
            check(file.length() == Lecture.bytes(t.frames))
            check(AudioFiles.verify(file, t.config.format, 48000, 1, t.frames))
            AudioFiles.openPcm(file, t.config.format, 48000, 1, t.frames).use { reader ->
                val buf = FloatArray(5000)
                for (start in listOf(0, 89376, n-4000, 14141)) {
                    reader.seek(start.toLong())
                    val size = reader.read(buf)
                    check(size == minOf(buf.size,n-start))
                    check((0 until size).map { kotlin.math.abs(buf[it]-tone(it+start)) }.average() < 0.05)
                }
            }
            for (fmt in listOf("WAV16", Lecture.FORMAT)) {
                val exported = Store.export(ctx,t,true,fmt=fmt)
                check(AudioFiles.verify(exported, fmt, 48000, 1, t.frames))
                exported.delete()
            }
            val cut = Store.trim(ctx,t,listOf(Span(111,50111),Span(100000,150000)))
            try {
                check(cut.frames == 100000L)
                check(AudioFiles.verify(File(Store.original(ctx, cut).path!!), Lecture.FORMAT,48000,1,cut.frames))
            } finally { Store.remove(ctx,cut.id) }
        } finally { Store.remove(ctx,t.id) }
    }

    @Test fun recoverPartialPageAndRejectCorruption() {
        val dir = File(ctx.cacheDir,"test-lecture")
        check(dir.mkdirs())
        try {
            val files = CaptureFiles(dir)
            val t = Store.newTake(config).copy(frames = 19000)
            files.open(t).use { (it as Lecture.Output).append(FloatArray(19000),19000) }
            val f = dir.listFiles()!!.single()
            RandomAccessFile(f,"rw").use { it.setLength(f.length()-3) }
            check(!AudioFiles.verify(f,Lecture.FORMAT,48000,1,t.frames))
            val saved = files.finish(t) {}!!
            check(saved.frames == 10L*1920-312)
            val audio = files.audio(saved)
            check(Lecture.inspect(audio) == saved.frames)
            RandomAccessFile(audio,"rw").use { it.seek(503); val b = it.read(); it.seek(503); it.write(b xor 1) }
            check(runCatching { Lecture.inspect(audio,recover=true) }.isFailure)
        } finally { dir.deleteRecursively() }
    }
}
