package dev.sona.recorder

import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import kotlin.math.*

internal object Tiny {
    init { System.loadLibrary("prorec_asr") }
    external fun open(assets: AssetManager, lang: String, live: Boolean): Long
    external fun events(id: Long, samples: FloatArray?, count: Int): ByteArray?
    external fun push(id: Long, samples: FloatArray?, count: Int)
    external fun next(id: Long): ByteArray?
    external fun close(id: Long)
}

internal data class Line(val start: Long, val speaker: Int, val text: String)
internal data class Word(val start: Long, val end: Long, val body: String, val join: Boolean)
internal data class Turn(val start: Long, val end: Long, val speaker: Int)
private val gate = Mutex()
private const val HZ = 16000
private const val WINDOW = 90 * HZ

// Match the longest clear segment of each local cluster to a recording-wide
// voice profile. A new window may use completely different cluster numbers.
private class Voices(assets: AssetManager, long: Boolean) : AutoCloseable {
    private val engine = OfflineSpeakerDiarization(assets, OfflineSpeakerDiarizationConfig().apply {
        segmentation.pyannote.model = "turns.onnx"
        segmentation.numThreads = 2
        embedding = SpeakerEmbeddingExtractorConfig("voice.onnx", 2, false, "cpu")
        clustering.threshold = 0.5f
        clustering.numClusters = -1
    })
    private val encoder = if (long) SpeakerEmbeddingExtractor(assets,
        SpeakerEmbeddingExtractorConfig("voice.onnx", 1, false, "cpu")) else null
    private val profiles = mutableMapOf<Int, FloatArray>()
    private var next = 1
    val turns = mutableListOf<Turn>()

    fun process(samples: FloatArray, size: Int, offset: Long) {
        if (size < HZ / 2) return
        val data = if (size == samples.size) samples else samples.copyOf(size)
        val local = engine.process(data).sortedBy { it.start }.mapNotNull { seg ->
            val start = (seg.start * HZ).roundToLong().coerceIn(0L,size.toLong())
            val end = (seg.end * HZ).roundToLong().coerceIn(0L,size.toLong())
            if (start < end) Turn(start,end,seg.speaker) else null
        }
        val vectors = mutableMapOf<Int,FloatArray>()
        if (encoder != null) {
            for ((id,group) in local.groupBy { it.speaker }) {
                val clip = group.maxBy { it.end-it.start }
                val n = minOf((clip.end-clip.start).toInt(), 6*HZ)
                if (n < HZ/2) continue
                val at = ((clip.start + clip.end - n)/2).toInt()
                encoder.vector(data.copyOfRange(at,at+n))?.let { vectors[id] = it }
            }
        }
        val ids = mutableMapOf<Int,Int>()
        val scores = vectors.flatMap { (speaker, v) ->
            profiles.map { (id, p) -> Triple(speaker,id,similarity(p,v)) }
        }
        for ((speaker,id,score) in scores.sortedByDescending { it.third }) {
            if (score >= .32f && speaker !in ids && id !in ids.values) ids[speaker] = id
        }
        for (row in local) {
            val id = ids.getOrPut(row.speaker) { next++ }
            if (id !in profiles && profiles.size < 32) vectors[row.speaker]?.let { profiles[id]=it }
            turns += Turn(offset + row.start, offset + row.end, id)
        }
    }

    override fun close() {
        encoder?.release()
        engine.release()
    }
}

internal fun similarity(a: FloatArray,b: FloatArray) = a.indices.fold(0f) { acc,i -> acc + a[i]*b[i] }

internal fun SpeakerEmbeddingExtractor.vector(samples: FloatArray): FloatArray? {
    val stream = createStream()
    try {
        stream.acceptWaveform(samples, HZ)
        stream.inputFinished()
        if (!isReady(stream)) return null
        val v = compute(stream)
        val norm = sqrt(v.fold(0f) { a,x -> a + x*x })
        if (!norm.isFinite() || norm <= 0f) return null
        for (i in v.indices) v[i] /= norm
        return v
    } finally { stream.release() }
}

internal fun lines(words: List<Word>, turns: List<Turn>): List<Line> {
    val result = mutableListOf<Line>()
    var index = 0
    var prev = -1L
    for (w in words) {
        val mid = (w.start + w.end) / 2
        while (index + 1 < turns.size && turns[index].end < mid && turns[index + 1].start <= mid) index++
        val best = (index..min(index + 2, turns.lastIndex)).minByOrNull {
            max(turns[it].start - mid, mid - turns[it].end)
        }
        val id = best?.let { turns[it].speaker } ?: 0
        val last = result.lastOrNull()
        if (last == null || (!w.join && (last.speaker != id || w.start - prev > HZ || last.text.length >= 180))) {
            result += Line(w.start, id, w.body)
        } else {
            result[result.lastIndex] = last.copy(text = last.text + (if (w.join) "" else " ") + w.body)
        }
        prev = w.end
    }
    return result
}

// Consume whole seconds on the source frame grid. A windowed sinc low-pass
// removes frequencies above the speech band before decimation to 16 kHz.
internal class Mono(private val rate: Int, private val channels: Int) {
    private val phases = if (rate == 44100) 160 else 1
    private val radius = rate / 2000
    private val taps = Array(phases) { p ->
        val cutoff = 14400.0 / rate
        val a = FloatArray(radius * 2 + 1) { i ->
            val x = i - radius - p.toDouble() / phases
            val sinc = if (x == 0.0) cutoff else sin(PI * cutoff * x) / (PI * x)
            (sinc * (0.5 + 0.5 * cos(PI * x / radius))).toFloat()
        }
        val total = a.sum()
        for (i in a.indices) a[i] /= total
        a
    }
    private val buffer = FloatArray(rate * channels)
    private val mono = FloatArray(rate + radius * 2)
    fun read(stream: TakeStream, out: FloatArray): Int {
        return convert(buffer, stream.read(buffer), out)
    }
    fun convert(buffer: FloatArray, samples: Int, out: FloatArray): Int {
        val n = samples / channels
        if (n == 0) return 0
        for (i in 0 until n) {
            val value = if (channels == 1) buffer[i] else (buffer[2*i] + buffer[2*i+1]) * 0.5f
            mono[i + radius] = if (value.isFinite()) value else 0f
        }
        mono.fill(mono[n + radius - 1], n + radius, n + 2 * radius)
        val count = (n.toLong() * HZ / rate).toInt()
        for (i in 0 until count) {
            val pos = i.toLong() * rate
            val t = taps[((pos % HZ) * phases / HZ).toInt()]
            val base = (pos / HZ).toInt()
            var sum = 0f
            for (j in t.indices) sum += mono[base+j] * t[j]
            out[i] = sum.coerceIn(-1f, 1f)
        }
        if (n >= radius) mono.copyInto(mono, 0, n, n + radius)
        return count
    }
}

internal suspend fun transcribe(ctx: Context, take: Take, lang: String, split: Boolean,
    progress: (String) -> Unit): List<Line> = withContext(Dispatchers.Default) {
    gate.withLock {
        val job = currentCoroutineContext()
        val words = mutableListOf<Word>()
        val id = Tiny.open(ctx.assets, lang, false)
        check(id != 0L) { "Не удалось открыть языковую модель" }
        fun drain() {
            while (true) {
                job.ensureActive()
                val json = JSONArray((Tiny.next(id) ?: break).decodeToString())
                for (i in 0 until json.length()) {
                    val w = json.getJSONObject(i)
                    val body = w.getString("text").trim()
                    if (body.isNotEmpty()) words += Word((w.getDouble("start") * HZ).roundToLong(),
                        (w.getDouble("end") * HZ).roundToLong(), body, w.optBoolean("join"))
                }
            }
        }
        try {
            withSource(ctx, take, { job.ensureActive() }) { file ->
                TakeStream(file, take, false).use { stream ->
                    val mono = Mono(take.config.rate, take.config.channels)
                    val data = FloatArray(HZ)
                    while (stream.position < take.frames) {
                        job.ensureActive()
                        val n = mono.read(stream, data)
                        if (n <= 0) break
                        Tiny.push(id, data, n)
                        drain()
                        progress("Распознаю речь · " + stream.position * 100 / take.frames + "%")
                    }
                    Tiny.push(id, null, 0)
                    drain()
                    if (!split || words.isEmpty()) return@use lines(words, emptyList())
                    job.ensureActive()
                    progress("Разделяю голоса…")
                    stream.seek(0)
                    val reader = Mono(take.config.rate, take.config.channels)
                    val block = FloatArray(WINDOW)
                    Voices(ctx.assets, take.millis > 90000L).use { voices ->
                        var offset = 0L
                        while (stream.position < take.frames) {
                            var used = 0
                            while (used < block.size && stream.position < take.frames) {
                                job.ensureActive()
                                val n = reader.read(stream, data)
                                if (n <= 0) break
                                data.copyInto(block, used, 0, n)
                                used += n
                            }
                            if (used == 0) break
                            voices.process(block, used, offset)
                            offset += used
                            progress("Разделяю голоса · " + stream.position * 100 / take.frames + "%")
                        }
                        lines(words, voices.turns)
                    }
                }
            }
        } finally { Tiny.close(id) }
    }
}
