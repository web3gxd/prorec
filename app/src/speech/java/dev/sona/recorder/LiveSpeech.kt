package dev.sona.recorder

import android.content.Context
import android.util.AtomicFile
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import java.io.File
import kotlin.math.*

internal data class CaptionState(val id: String, val rows: List<Line> = emptyList(),
    val draft: Boolean = false, val note: String = "")

internal val captions = MutableStateFlow(CaptionState(""))

private class VoiceTracker(ctx: Context) : AutoCloseable {
    private val net = SpeakerEmbeddingExtractor(ctx.assets, SpeakerEmbeddingExtractorConfig("voice.onnx", 1, false, "cpu"))
    private val profiles = mutableListOf<FloatArray>()
    private val window = FloatArray(32000)
    private var size = 0
    private var total = 0L
    private var candidate: FloatArray? = null
    private var since = 0L
    val turns = mutableListOf<Turn>()

    fun append(pcm: FloatArray, n: Int) {
        pcm.copyInto(window, size, 0, n)
        size += n
        total += n
        if (size < window.size) return
        val power = window.fold(0.0) { sum, x -> sum + x*x } / size
        if (power > 0.0000008) {
            net.vector(window)?.let { v ->
                val scores = profiles.map { similarity(v,it) }
                val best = scores.indices.maxByOrNull { scores[it] }
                var start = (total - 24000L).coerceAtLeast(0)
                val id = when {
                    best == null -> { profiles.add(v); 1 }
                    scores[best] >= 0.32f || profiles.size >= 8 -> {
                        candidate = null
                        best + 1
                    }
                    candidate?.let { similarity(v,it) >= 0.32f } == true && start-since <= 16000 -> {
                        // A mixed window at a handover must not create a phantom speaker.
                        profiles.add(v)
                        candidate = null
                        start = since
                        profiles.size
                    }
                    else -> {
                        candidate = v
                        since = start
                        turns.lastOrNull()?.speaker ?: 1
                    }
                }
                val last = turns.lastOrNull()
                if (last != null && id == last.speaker) turns[turns.lastIndex] = last.copy(end = total)
                else {
                    if (last != null) turns[turns.lastIndex] = last.copy(end = min(last.end,start))
                    turns += Turn(start,total,id)
                }
            }
        }
        window.copyInto(window, 0, 16000, 32000)
        size = 16000
    }
    override fun close() = net.release()
}

// The capture service only offers a copy of already-written PCM. No inference or waiting on its audio thread.
internal class LiveSpeech(private val ctx: Context, private val take: Take, private val lang: String,
    private val speakers: Boolean, private val show: (CaptionState) -> Unit) {
    private val queue = Channel<FloatArray>(360)
    private val stopped = CompletableDeferred<Transcript?>()
    @Volatile private var behind = false
    init {
        Session.tasks.launch(Dispatchers.Default) {
            var result: Transcript? = null
            try {
                result = decode()
            } catch (_: Exception) {
                failed()
            } catch (_: LinkageError) {
                failed()
            } finally {
                queue.cancel()
                stopped.complete(if (behind) null else result)
            }
        }
    }

    private fun failed() = show(CaptionState(take.id, note = "Текст доступен после записи"))
    fun submit(samples: FloatArray, n: Int) {
        if (!behind && queue.trySend(samples.copyOf(n)).isFailure) {
            behind = true
            queue.close()
        }
    }
    fun stop() { queue.close() }
    suspend fun result() = stopped.await()
    fun saveWhenReady() {
        Session.tasks.launch {
            val transcript = result()
            if (captions.value.id == take.id) captions.value = CaptionState("")
            if (transcript == null) return@launch
            val folder = File(ctx.filesDir, "takes/" + take.id)
            val file = File(folder, "speech.json")
            synchronized(Store) {
                if (File(folder,"take.json").isFile && !file.exists()) {
                    runCatching { transcript.save(AtomicFile(file)) }.onSuccess { Session.revision.update { it+1 } }
                }
            }
        }
    }
    private suspend fun decode(): Transcript? {
        val id = Tiny.open(ctx.assets,lang,true)
        check(id != 0L)
        var tracker: VoiceTracker? = null
        try {
            if (speakers) tracker = VoiceTracker(ctx)
            val c = take.config
            val mono = Mono(c.rate,c.channels)
            val buffer = FloatArray(c.rate / 10 * c.channels)
            val data = FloatArray(1600)
            val committed = ArrayList<Word>()
            var draft = emptyList<Word>()
            fun words(array: JSONArray) = (0 until array.length()).mapNotNull { i ->
                val w = array.getJSONObject(i)
                val text = w.getString("text").trim()
                if (text.isEmpty()) null else Word((w.optDouble("start",0.0)*16000).roundToLong(),
                    (w.optDouble("end",0.0)*16000).roundToLong(),text,w.optBoolean("join"))
            }
            fun advance(n: Int) {
                if (n > 0) tracker?.append(data,n)
                val events = JSONArray(checkNotNull(Tiny.events(id, if (n==0) null else data,n)).decodeToString())
                for (i in 0 until events.length()) {
                    val event = events.getJSONObject(i)
                    when(event.getString("type")) {
                        "commit" -> { committed.addAll(words(event.getJSONArray("words"))); draft = emptyList() }
                        "partial" -> draft = words(event.getJSONArray("open")) + words(event.getJSONArray("tail"))
                    }
                }
                if (events.length() > 0 || n == 0) {
                    val rows = lines(committed.takeLast(52) + draft.takeLast(52), tracker?.turns.orEmpty().takeLast(70))
                    show(CaptionState(take.id, rows.takeLast(4), draft.isNotEmpty()))
                }
            }
            var used = 0
            for (chunk in queue) {
                if (behind) { failed(); return null }
                var pos = 0
                while (pos < chunk.size) {
                    val count = minOf(chunk.size-pos,buffer.size-used)
                    chunk.copyInto(buffer,used,pos,pos+count)
                    used += count
                    pos += count
                    if (used == buffer.size) {
                        advance(mono.convert(buffer,used,data))
                        used = 0
                    }
                }
            }
            if (used > 0) {
                val n = mono.convert(buffer,used,data)
                if (n > 0) advance(n)
            }
            advance(0)
            val rows = lines(committed, tracker?.turns.orEmpty())
            return if (rows.isEmpty()) null else Transcript(lang,speakers,rows,true)
        } finally {
            Tiny.close(id)
            tracker?.close()
        }
    }
}

internal fun startSpeech(ctx: Context, take: Take): LiveSpeech? {
    val prefs = ctx.getSharedPreferences("sona",0)
    if (!prefs.getBoolean("liveText",true)) return null
    val language = languages.getOrElse(prefs.getInt("liveLang",0)) { "ru" }
    captions.value = CaptionState(take.id)
    return LiveSpeech(ctx.applicationContext,take,language,prefs.getBoolean("liveSpeakers",true)) {
        if (captions.value.id == it.id) captions.value = it
    }
}
