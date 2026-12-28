package dev.sona.recorder

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import java.io.File
import java.util.Locale

internal fun speechFile(ctx: Context,t: Take) = AtomicFile(File(ctx.filesDir,"takes/" + t.id + "/speech.json"))

internal data class Line(val start: Long, val speaker: Int, val text: String, val words: List<Word> = emptyList())
internal data class Word(val start: Long, val end: Long, val body: String, val join: Boolean)
internal data class Transcript(val code: String, val split: Boolean, val lines: List<Line>, val preview: Boolean = false) {
    fun save(file: AtomicFile) {
        val data = JSONArray().put(code).put(split).put(preview)
        for (line in lines) {
            val words = JSONArray()
            for (w in line.words) words.put(JSONArray().put(w.start).put(w.end).put(w.body).put(w.join))
            data.put(JSONArray().put(line.start).put(line.speaker).put(line.text).put(words))
        }
        val out = file.startWrite()
        try {
            out.write(data.toString().encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    companion object {
        fun read(file: AtomicFile): Transcript? = runCatching {
            val data = JSONArray(file.readFully().decodeToString())
            Transcript(data.getString(0), data.getBoolean(1), (3 until data.length()).map {
                val row = data.getJSONArray(it)
                val words = row.optJSONArray(3) ?: JSONArray()
                Line(row.getLong(0), row.getInt(1), row.getString(2), List(words.length()) { i ->
                    val w = words.getJSONArray(i)
                    Word(w.getLong(0),w.getLong(1),w.getString(2),w.getBoolean(3))
                })
            }, data.getBoolean(2))
        }.getOrNull()
    }
}

internal fun List<Word>.phrase(): String = buildString {
    for (w in this@phrase) {
        if (isNotEmpty() && !w.join) append(' ')
        append(w.body)
    }
}

internal fun wordFrame(t: Take, sample: Long) =
    ((sample - 8000).coerceAtLeast(0L) * t.config.rate / 16000).coerceAtMost(t.frames)

internal data class Cue(val start: Long, val end: Long, val speaker: Int, val text: String)

internal fun Transcript.cues(durationMs: Long): List<Cue> {
    val result = mutableListOf<Cue>()
    for ((i,line) in lines.withIndex()) {
        val stop = minOf(durationMs, lines.getOrNull(i+1)?.start?.div(16) ?: durationMs)
        if (line.words.isEmpty()) {
            val start = line.start/16
            if (start < stop) result += Cue(start,stop,line.speaker,line.text)
            continue
        }
        var a = 0
        while (a < line.words.size) {
            val start = line.words[a].start/16
            var b = a+1
            var chars = line.words[a].body.length
            while (b < line.words.size) {
                val w = line.words[b]
                chars += w.body.length+1
                if (!w.join && (chars > 62 || w.end/16-start > 4300 || w.start-line.words[b-1].end > 9600)) break
                b++
            }
            val end = minOf(stop, line.words.getOrNull(b)?.start?.div(16) ?: stop,
                maxOf(start+600, line.words[b-1].end/16+160))
            if (end > start) result += Cue(start,end,line.speaker,line.words.subList(a,b).phrase())
            a = b
        }
    }
    return result
}

internal fun subtitles(cues: List<Cue>): String = buildString {
    fun stamp(ms: Long) = String.format(Locale.US,"%02d:%02d:%02d,%03d",ms/3600000,ms/60000%60,ms/1000%60,ms%1000)
    cues.forEachIndexed { index,c ->
        appendLine(index+1)
        appendLine(stamp(c.start)+" --> "+stamp(c.end))
        if (c.speaker > 0) append("Спикер "+c.speaker+" · ")
        appendLine(c.text.replace('\n',' ').replace('\r',' ')).appendLine()
    }
}
