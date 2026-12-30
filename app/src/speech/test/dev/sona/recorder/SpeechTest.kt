package dev.sona.recorder

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SpeechTest {
    private val lab = InstrumentationRegistry.getInstrumentation()
    private val ctx = lab.targetContext
    private fun report(s: String) = lab.sendStatus(2, Bundle().apply { putString("stream", "\nPROREC_ASR $s\n") })

    private fun checkAudio(name: String, audio: ByteArray, lang: String, format: String) {
        val take = Take(UUID.randomUUID().toString(), "Test", Config(format=format), audio.size/2L)
        val dir = File(ctx.filesDir, "takes/" + take.id)
        check(dir.mkdirs())
        try {
            val file = CaptureFiles(dir).audio(take)
            val pcm = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
            AudioFiles.encodePcm(File(dir,"stub"),file,format,48000,1,take.frames) { dst, capacity ->
                val n = minOf(capacity, pcm.remaining()/2)
                for (i in 0 until n) dst[i] = pcm.short / 32768f
                n
            }
            val start = SystemClock.elapsedRealtime()
            var speech = 0L
            val result = runBlocking {
                transcribe(ctx,take,lang,true) { if (it.startsWith("Распознаю")) speech = SystemClock.elapsedRealtime() - start }
            }
            val stored = android.util.AtomicFile(File(dir, "speech.json"))
            val data = Transcript(lang, true, result)
            data.save(stored)
            check(data == Transcript.read(stored))
            val count = result.map { it.speaker }.distinct().count { it > 0 }
            report("$name ms=${take.millis} asr=$speech total=${SystemClock.elapsedRealtime()-start} speakers=$count")
            for (line in result.take(10)) report("${line.start/16} #${line.speaker} ${line.text.take(175)}")
            check(result.isNotEmpty() && result.all { it.start in 0..take.millis*16 })
            if (lang=="ru") {
                val voices = result.filter { it.text.contains("радуг",true) }.map { it.speaker }
                check(voices == List(if (name=="long") 10 else 4) { 1 + it % 2 }) { "Unexpected turns $voices" }
            }
            check(count==2) { "Expected two speakers, detected $count" }
        } finally { dir.deleteRecursively() }
    }

    private fun fixture(name: String): ByteArray {
        org.junit.Assume.assumeTrue(name + ".raw" in lab.context.assets.list("").orEmpty())
        return lab.context.assets.open(name + ".raw").use { it.readBytes() }
    }
    @Test fun lecture() {
        val pair = fixture("denis") + fixture("irina")
        checkAudio("lecture", pair + pair, "ru", Lecture.FORMAT)
    }
    @Test fun english() = checkAudio("dialog",fixture("en"),"en","WAV16")
    @Test fun englishLong() = checkAudio("dialog2",fixture("en2"),"en","WAV32")
    @Test fun russian() {
        val pair = fixture("denis") + fixture("irina")
        checkAudio("russian",pair + pair,"ru","FLAC")
    }
    @Test fun longRecording() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("long") == "yes")
        val pair = fixture("denis") + fixture("irina")
        checkAudio("long",pair + pair + pair + pair + pair,"ru","WAV32")
    }

    @Test fun liveWords() = runBlocking {
        val audio = fixture("denis") + fixture("irina") + fixture("denis")
        val pcm = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
        val take = Take("live-test","Live", Config())
        val start = SystemClock.elapsedRealtime()
        var updates = 0
        var last = ""
        val decoder = LiveSpeech(ctx,take,"ru",true) { state ->
            val row = state.rows.lastOrNull()
            if (row!=null && last!=row.text) {
                last=row.text
                updates++
                if (updates==1 || updates%10==0) report("LIVE ${SystemClock.elapsedRealtime()-start} #${row.speaker} ${last.takeLast(44)}")
            }
            if (state.note.isNotEmpty()) report("LIVE " + state.note)
        }
        try {
            val data = FloatArray(480)
            while (pcm.hasRemaining()) {
                val n = minOf(data.size, pcm.remaining()/2)
                for (i in 0 until n) data[i] = pcm.short / 32768f
                decoder.submit(data,n)
                val wait = start + pcm.position()/96 - SystemClock.elapsedRealtime()
                if (wait>0) kotlinx.coroutines.delay(wait)
            }
        } finally { decoder.stop() }
        val result = checkNotNull(decoder.result())
        for (row in result.lines) report("FINAL ${row.start/16} #${row.speaker} ${row.text.take(50)}")
        report("LIVE updates=$updates")
        check(updates>10)
        check(result.lines.filter { it.text.contains("радуг",true) }.map { it.speaker }==listOf(1,2,1))
    }
    @Test fun previewRecording() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("screen")=="yes")
        val activity = lab.startActivitySync(android.content.Intent(ctx,MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val t = Take("preview","Studio",Config(),48000L*42,marks=listOf(Mark(90000L,"Начало","good")))
            val sample = Live(t,peak=.48f,out=.68f,wave=List(154) { i ->
                (Math.sin(i*0.21)*Math.sin(i*0.17)*Math.cos(i*0.8)).let { (it*it*it*it).toFloat() }
            })
            Session.live.value=sample
            captions.value=CaptionState(t.id,listOf(Line(300000,1,"Какой момент оставим для монтажа?"),
                Line(560000,2,"Давай начнём с того, как мы впервые услышали этот звук.")),true)
            Thread.sleep(2400)
            if (InstrumentationRegistry.getArguments().getString("motion") == "yes") {
                val frames = mutableListOf<android.graphics.Bitmap>()
                val start = SystemClock.uptimeMillis()
                while (true) {
                    val ms = SystemClock.uptimeMillis() - start
                    if (ms > 2300) break
                    val phrase = when {
                        ms < 300 -> "Давай начнём с того, как мы впервые услышали этот звук."
                        ms < 420 -> "Давай начнем с того, как мы впервые услышали это"
                        ms < 560 -> "Давай начнём с того, как мы впервые услышали этот"
                        ms < 1050 -> "Давай начнём с того, как мы впервые услышали этот звон."
                        ms < 1250 -> "Давай начнём с того, как мы впервые услышали этот звон. И"
                        else -> "Давай начнём с того, как мы впервые услышали этот звон. И потом переслушаем."
                    }
                    val state = captions.value
                    captions.value = state.copy(rows=state.rows.take(1)+Line(if(ms<300) 560000 else 560320,2,phrase),draft=ms<1800)
                    val advance = (ms + 39) / 40
                    Session.live.value=sample.copy(take=t.copy(frames=t.frames+ms*48),wave=List(140) { i ->
                        if (i<55) .0004f else sample.wave[(i+advance.toInt())%154]
                    })
                    lab.runOnMainSync {
                        val v = activity.window.decorView
                        val b = android.graphics.Bitmap.createBitmap(v.width/2,v.height/2,android.graphics.Bitmap.Config.ARGB_8888)
                        v.draw(android.graphics.Canvas(b).apply { scale(.5f,.5f) })
                        frames.add(b)
                    }
                    Thread.sleep((start+frames.size*33L-SystemClock.uptimeMillis()).coerceAtLeast(1))
                }
                java.util.zip.ZipOutputStream(File(ctx.cacheDir,"motion.zip").outputStream()).use { z ->
                    frames.forEachIndexed { i,b ->
                        z.putNextEntry(java.util.zip.ZipEntry("frame$i.png"))
                        b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,z)
                        z.closeEntry()
                        b.recycle()
                    }
                }
            }
            lab.runOnMainSync {
                val v = activity.window.decorView
                val bitmap = android.graphics.Bitmap.createBitmap(v.width,v.height,android.graphics.Bitmap.Config.ARGB_8888)
                v.draw(android.graphics.Canvas(bitmap))
                File(ctx.cacheDir,"preview.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            }
        } finally {
            Session.live.value=null
            lab.runOnMainSync { activity.finish() }
        }
    }

    @Test fun room() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("room") == "yes")
        val activity = lab.startActivitySync(android.content.Intent(ctx,MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        val root = File(ctx.filesDir,"takes")
        val old = Session.config.value
        var own: String? = null
        fun command(action: String) {
            val intent = android.content.Intent(ctx,Capture::class.java).setAction(action)
            if (action=="start") ctx.startForegroundService(intent) else ctx.startService(intent)
        }
        fun awaitState(ms: Long, ok: () -> Boolean) {
            val end = SystemClock.elapsedRealtime()+ms
            while (!ok()) { check(SystemClock.elapsedRealtime()<end); Thread.sleep(60) }
        }
        try {
            awaitState(7000) { !Session.busy.value && activity.hasWindowFocus() }
            check(Session.live.value==null && root.list().orEmpty().isEmpty())
            Session.config.value = Config(format="WAV32")
            command("start")
            try {
                awaitState(5000) { Session.live.value!=null }
                own = Session.live.value!!.take.id
                awaitState(3000) { Session.latestFrame >= 12000 }
                report("ROOM_READY")
                Thread.sleep(34100)
            } finally {
                if (Session.live.value!=null || Session.starting.value) command("stop")
            }
            awaitState(15000) { Session.live.value==null && !Session.busy.value && Store.list(ctx).any { it.id==own } }
            val take = Store.list(ctx).single { it.id==own }
            val start = SystemClock.elapsedRealtime()
            val rows = runBlocking { transcribe(ctx,take,"ru",true) {} }
            val count = rows.map { it.speaker }.distinct().count { it>0 }
            report("ROOM duration=${take.millis} elapsed=${SystemClock.elapsedRealtime()-start} speakers=$count")
            for (row in rows) report("${row.start/16} #${row.speaker} words=${row.text.split(' ').size} match=${row.text.contains("радуг",true)}")
            check(count==2 && rows.any { it.text.contains("радуг",true) })
        } finally {
            Session.config.value = old
            own?.let { id -> if (Store.list(ctx).any { it.id==id }) Store.remove(ctx,id) }
            lab.runOnMainSync { activity.finish() }
        }
    }
}
