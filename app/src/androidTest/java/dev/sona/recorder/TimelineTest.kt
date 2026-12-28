package dev.sona.recorder

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Test
import org.junit.Assert.*

class TimelineTest {
    @Test fun playbackFixture() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("fixture")=="yes" && android.os.Build.MODEL.contains("sdk"))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val t = Store.newTake(Config()).copy(title="Разговор о звуке",frames=48000L*15,
            peaks=List(150) { .5f*(1+kotlin.math.sin(it*1.6f)) })
        val raw = Store.raw(ctx,t.id)
        val audio = File(raw.parentFile,t.basename+".wav")
        raw.writeBytes(ByteArray(4))
        AudioFiles.encodePcm(raw,audio,"WAV32",48000,1,t.frames) { data,n -> data.fill(0f);n }
        val script = listOf("Как мы впервые услышали этот звук?", "В студии, когда открыли окно.", "Давай оставим эту часть для монтажа.")
        val lines = script.mapIndexed { i,text ->
            val start = i*80000L
            val words = text.split(" ").mapIndexed { j,word -> Word(start+j*12000,start+j*12000+11600,word,false) }
            Line(start,i%2+1,text,words)
        }
        Transcript("ru",true,lines).save(speechFile(ctx,t))
        File(raw.parentFile,"take.json").writeText(t.json().toString())
        raw.delete()
    }
    @Test fun audioWordsAndMarkersStayAligned() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(),"timeline-").toFile()
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root,"files")
            override fun getCacheDir() = File(root,"cache").apply { mkdirs() }
        }
        try {
            val t = Store.newTake(Config()).copy(title="Интервью · Студия",frames=144000,
                marks=listOf(Mark(48000,"Убрать","auto"),Mark(96000,"Встреча","good")),
                gains=listOf(Gain(80000,4f)))
            val raw = Store.raw(ctx,t.id)
            val audio = File(raw.parentFile,t.basename+".wav")
            var frame = 0
            raw.writeBytes(ByteArray(4))
            AudioFiles.encodePcm(raw,audio,"WAV32",48000,1,t.frames) { data,n ->
                repeat(n) { data[it]=(frame++/144000f)*.5f }
                n
            }
            val words = listOf(Word(0,12000,"Первое",false),Word(16000,22000,"вырезаем",false),
                Word(32000,38000,"доброе",false),Word(39000,46000,"утро!",false))
            val tr = Transcript("ru",true,listOf(Line(0,1,words.phrase(),words)))
            tr.save(speechFile(ctx,t))
            assertEquals(tr,Transcript.read(speechFile(ctx,t)))
            assertEquals(0L,wordFrame(t,100L))
            assertEquals(72000L,wordFrame(t,32000L))
            val parts=listOf(Span(0,t.frames)).edit(48000,96000,false).edit(0,132000,true)
            val cut = Store.trim(ctx,t,parts)
            assertEquals(84000L,cut.frames)
            assertEquals(48000L,cut.marks.single().frame)
            assertEquals(Gain(48000,4f),cut.gains.last())
            assertEquals(144000,frame)
            withSource(ctx,cut) { file ->
                TakeStream(file,cut,false).use { stream ->
                    assertTrue(stream.seek(47999))
                    val data=FloatArray(2)
                    assertEquals(2,stream.read(data))
                    assertEquals(47999f/288000,data[0],.000001f)
                    assertEquals(96000f/288000,data[1],.000001f)
                }
            }
            val revised = Transcript.read(speechFile(ctx,cut))!!
            assertEquals("доброе",revised.lines.last().text)
            assertEquals(16000L,revised.lines.last().start)
            assertEquals(tr,Transcript.read(speechFile(ctx,t)))
            for (enabled in listOf(true,false)) {
                ZipFile(Store.export(ctx,cut,false,true,subtitles=enabled)).use { zip ->
                    val entry = zip.entries().asSequence().firstOrNull { it.name.endsWith(".srt") }
                    assertEquals(enabled,entry!=null)
                    if (entry!=null) {
                        val text = zip.getInputStream(entry).bufferedReader().readText()
                        assertTrue(text.contains("00:00:01,000 -->"))
                        assertFalse(text.contains("вырезаем"))
                    }
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun encodeBothMovieModes() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val keep = InstrumentationRegistry.getArguments().getString("movie")=="yes"
        for (captions in listOf(true,false)) {
            val rate = if (captions) 48000 else 96000
            val channels = if (captions) 1 else 2
            val t = Store.newTake(Config(rate=rate,channels=channels)).copy(title="Разговор о звуке",frames=rate*3L,
                peaks=List(30) { .5f*(1+kotlin.math.sin(it*1.6f)) })
            val raw = Store.raw(ctx,t.id)
            val audio = File(raw.parentFile,t.basename+".wav")
            try {
                raw.writeBytes(ByteArray(12))
                AudioFiles.encodePcm(raw,audio,"WAV32",rate,channels,t.frames) { data,n ->
                    data.fill(0f);n
                }
                Transcript("ru",true,listOf(Line(0,1,"Как мы впервые услышали этот звук?"),
                    Line(24000,2,"В студии, когда открыли окно."))).save(speechFile(ctx,t))
                val mp4 = exportMovie(ctx,t,!captions,captions,true) { _,_,_ -> }!!
                try {
                    assertTrue(mp4.length()>1000)
                    val extractor=android.media.MediaExtractor()
                    try {
                        extractor.setDataSource(mp4.path)
                        val tracks=(0..1).map { extractor.getTrackFormat(it) }
                        assertTrue(tracks.all { kotlin.math.abs(it.getLong("durationUs")-3000000L)<150000 })
                        assertEquals(48000,tracks.single { it.getString("mime")!!.startsWith("audio/") }.getInteger("sample-rate"))
                    } finally { extractor.release() }
                    if (keep) mp4.copyTo(File(ctx.cacheDir,"test-$captions.mp4"),overwrite=true)
                } finally { mp4.delete() }
            } finally { raw.parentFile!!.deleteRecursively() }
        }
    }
}
