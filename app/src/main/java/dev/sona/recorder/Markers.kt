package dev.sona.recorder

import java.io.File
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipEntry
import kotlin.math.abs
import kotlin.math.roundToInt

private val reservedFile = Regex("(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])", RegexOption.IGNORE_CASE)

internal fun exportBasename(title: String, fallback: String): String {
    val safe = title.replace(Regex("[^А-Яа-яЁёA-Za-z0-9 _.-]"), "_")
        .take(60).trim { it == ' ' || it == '.' }.ifBlank { fallback }
    return if (reservedFile.matches(safe.substringBefore('.').trimEnd())) "_$safe" else safe
}

object Markers {
    private fun color(kind: String) = when (kind) {
        "good" -> "Green" to 0x00ff00
        "redo" -> "Red" to 0xff0000
        "sync" -> "Blue" to 0x0000ff
        "custom" -> "Purple" to 0x9900ff
        "auto" -> "Sand" to 0xffbf80
        else -> "Yellow" to 0xffff00
    }

    fun export(
        audio: File, marks: List<Mark>, rate: Int, channels: Int, frames: Long,
        fps: Double, startTimecode: String, archiveAudio: ZipEntry? = null
    ): List<File> {
        require(rate in 8000..384000 && channels in 1..2 && frames > 0 && fps.isFinite())
        require(marks.all { it.frame in 0..frames }) { "Метка за границей аудиофайла" }
        val base = fps.roundToInt()
        val ntsc = base in listOf(24, 30, 60) && abs(fps - base * 1000.0 / 1001) < 0.001
        require(base in 1..120 && (ntsc || fps == base.toDouble())) { "Неверная частота кадров" }
        // Divide before multiplying. Exact half-frame ties go to the following frame.
        val numerator = base * if (ntsc) 1000L else 1L
        val denominator = rate * if (ntsc) 1001L else 1L
        fun video(samples: Long, roundUp: Boolean = false): Long {
            val adjustment = if (roundUp) denominator - 1 else denominator / 2
            return samples / denominator * numerator + (samples % denominator * numerator + adjustment) / denominator
        }
        val duration = video(frames, roundUp = true)
        val drop = if (';' in startTimecode) {
            require(ntsc && base != 24) { "Drop-frame доступен для 29.97 и 59.94" }
            base / 15
        } else 0
        val start = parseTimecode(startTimecode, base, drop)
        val xml = File(audio.parentFile, audio.nameWithoutExtension + ".xml")
        val edl = File(audio.parentFile, audio.nameWithoutExtension + ".edl")
        val name = escape(audio.name)
        val path = escape(URI("file", "localhost", "/" + audio.name, null).toASCIIString())
        val speed = "<rate><timebase>$base</timebase><ntsc>${if (ntsc) "TRUE" else "FALSE"}</ntsc></rate>"
        val points = marks.sortedBy { it.frame }.groupBy {
            video(it.frame).coerceIn(0, duration - 1)
        }
        xml.bufferedWriter().use { out ->
            out.write("""<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE xmeml>
<xmeml version="5"><project><name>$name</name><children>
<clip id="masterclip-1"><masterclipid>masterclip-1</masterclipid><ismasterclip>TRUE</ismasterclip>
<name>$name</name><duration>$duration</duration>$speed<in>0</in><out>$duration</out>
<media><audio><track><clipitem id="clipitem-1">
<name>$name</name><duration>$duration</duration>$speed<start>0</start><end>$duration</end><in>0</in><out>$duration</out>
<file id="file-1"><name>$name</name><pathurl>$path</pathurl>$speed<duration>$duration</duration>
<media><audio><samplecharacteristics><samplerate>$rate</samplerate></samplecharacteristics>
<channelcount>$channels</channelcount></audio></media></file>
<sourcetrack><mediatype>audio</mediatype><trackindex>1</trackindex></sourcetrack>
</clipitem></track></audio></media>
""")
            // Metadata in comments leaves the standard XMEML clip and marker fields untouched.
            if (archiveAudio != null) {
                require(archiveAudio.name == audio.name && archiveAudio.size > 0L && archiveAudio.crc >= 0L)
                out.write("<!--prorec audio ${archiveAudio.size} ${archiveAudio.crc.toString(16).padStart(8, '0')}-->\n")
            }
            edl.bufferedWriter().use { timeline ->
                timeline.write("TITLE: ${clean(audio.name)}\r\nFCM: ${if (drop > 0) "" else "NON-"}DROP FRAME\r\n\r\n")
                var index = 1
                // Frame-based exports merge coincident marks without losing their labels.
                for ((frame, group) in points) {
                    val primary = group.firstOrNull { it.kind != "auto" } ?: group.first()
                    val label = group.joinToString(" / ") { clean(it.label).ifBlank { "Метка $index" } }
                    val (color, rgb) = color(primary.kind)
                    out.write("<marker><name>${escape(label)}</name><in>$frame</in><out>-1</out>")
                    out.write("<comment>prorec · ${primary.frame}/$rate s · $frames frames</comment>")
                    if (group.size > 1) {
                        // Base64 keeps arbitrary UTF-8 labels (including "--") legal in an XML comment.
                        val exact = group.joinToString(" ") { mark ->
                            val text = clean(mark.label).ifBlank { "Метка $index" }
                            val encoded = Base64.getEncoder().encodeToString(text.toByteArray())
                            val tint = Markers.color(mark.kind).second.toString(16).padStart(6, '0')
                            "${mark.frame}:$tint:$encoded"
                        }
                        out.write("<!--prorec group $exact-->")
                    }
                    out.write("<color><alpha>255</alpha><red>${rgb shr 16}</red><green>${(rgb shr 8) and 255}</green><blue>${rgb and 255}</blue></color></marker>\n")
                    val a = timecode(start + frame, base, drop)
                    val b = timecode(start + frame + 1, base, drop)
                    timeline.write("${index.toString().padStart(3, '0')}  001      V     C        $a $b $a $b\r\n")
                    timeline.write(" |C:ResolveColor$color |M:${label.replace('|', '¦')} |D:1\r\n\r\n")
                    index++
                }
            }
            out.write("</clip></children></project></xmeml>\n")
        }
        return listOf(xml, edl)
    }

    private fun clean(value: String) = value.replace(Regex("[\\p{Cntrl}\\uFFFE\\uFFFF]"), " ").trim()
    private fun escape(value: String) = clean(value).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun parseTimecode(tc: String, base: Int, drop: Int): Long {
        require(Regex("[0-9]{2}:[0-9]{2}:[0-9]{2}[:;][0-9]{2,3}").matches(tc)) { "Неверный таймкод" }
        val (h, m, s, f) = tc.split(':', ';').map(String::toInt)
        require(h < 24 && m < 60 && s < 60 && f < base && (m % 10 == 0 || s != 0 || f >= drop)) {
            "Неверный таймкод для выбранной частоты кадров"
        }
        val minutes = h * 60L + m
        return ((minutes * 60 + s) * base + f) - drop * (minutes - minutes / 10)
    }

    private fun timecode(frame: Long, base: Int, drop: Int): String {
        val minute = base * 60 - drop
        val ten = minute * 10 + drop
        val skipped = drop * (frame / ten * 9 + (frame % ten - drop).coerceAtLeast(0) / minute)
        val n = frame + skipped
        val sec = n / base
        return String.format(Locale.US, "%02d:%02d:%02d%c%02d", sec / 3600 % 24, sec / 60 % 60,
            sec % 60, if (drop > 0) ';' else ':', n % base)
    }
}
