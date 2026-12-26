package dev.sona.recorder

import java.io.File
import java.net.URI
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object Markers {
    fun export(
        audio: File, marks: List<Mark>, rate: Int, channels: Int, frames: Long,
        fps: Double, startTimecode: String
    ): List<File> {
        require(rate > 0 && channels > 0 && frames > 0)
        val base = fps.roundToInt()
        val ntsc = base in listOf(24, 30, 60) && abs(fps - base * 1000.0 / 1001) < 0.001
        require(base in 1..120 && (ntsc || fps == base.toDouble())) { "Неверная частота кадров" }
        val scale = (if (ntsc) base * 1000.0 / 1001 else fps) / rate
        val duration = ceil(frames * scale).toLong()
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
            (it.frame * scale).roundToLong().coerceIn(0, duration - 1)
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
            edl.bufferedWriter().use { timeline ->
                timeline.write("TITLE: ${clean(audio.name)}\r\nFCM: ${if (drop > 0) "" else "NON-"}DROP FRAME\r\n\r\n")
                var index = 1
                // Frame-based exports merge coincident marks without losing their labels.
                for ((frame, group) in points) {
                    val label = group.joinToString(" / ") { clean(it.label).ifBlank { "Метка $index" } }
                    val (color, rgb) = when (group.first().kind) {
                        "good" -> "Green" to 0x00ff00
                        "redo" -> "Red" to 0xff0000
                        "sync" -> "Blue" to 0x0000ff
                        "custom" -> "Purple" to 0x9900ff
                        "auto" -> "Orange" to 0xff8000
                        else -> "Yellow" to 0xffff00
                    }
                    out.write("<marker><name>${escape(label)}</name><in>$frame</in><out>-1</out>")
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
