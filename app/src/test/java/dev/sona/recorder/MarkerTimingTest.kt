package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MarkerTimingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun mergedVideoFrameAlsoCarriesExactSourcePointsForOtherFrameRates() {
        val marks = listOf(Mark(1632, "Авто", "auto"), Mark(2400, "Старт & стоп", "good"))
        val file = folder.newFile("Проверка.wav")
        val (xml, edl) = Markers.export(file, marks, 48000, 1, 480000L, 25.0, "00:00:00:00")
        fun encoded(name: String) = java.util.Base64.getEncoder().encodeToString(name.toByteArray())
        val data = xml.readText()
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        assertEquals(1, doc.getElementsByTagName("marker").length)
        assertEquals("prorec · 2400/48000 s · 480000 frames", doc.getElementsByTagName("comment").item(0).textContent)
        assertTrue(data.contains("<!--prorec group 1632:ffbf80:${encoded("Авто")} 2400:00ff00:${encoded("Старт & стоп")}-->"))
        assertTrue(edl.readText().contains("|C:ResolveColorGreen |M:Авто / Старт & стоп"))
    }

    @Test fun halfFrameAtHourThirteenIsStableAtNtscRates() {
        for ((fps, base) in listOf(23.976 to 24, 29.97 to 30, 59.94 to 60)) {
            val whole = base * 13L * 3600
            val start = 48048L * 13 * 3600
            // 24000/1001 has exactly 2002 audio samples per frame at 48 kHz.
            val centre = if (base == 24) 1001L else (24024L + base - 1) / base
            val marks = listOf(Mark(start + centre - 1, "До", "note"), Mark(start + centre, "После", "sync"))
            val audio = folder.newFile("take-$base.wav")
            val (xml, _) = Markers.export(audio, marks, 48000, 1, start + 48000, fps, "00:00:00:00")
            val text = xml.readText()
            assertTrue(text.contains("<name>До</name><in>$whole</in>"))
            assertTrue(text.contains("<name>После</name><in>${whole + 1}</in>"))
        }
    }

    @Test fun lastFrameAndOverlappingAutoMarksKeepHumanIntent() {
        val audio = folder.newFile("last.wav")
        val marks = listOf(Mark(0, "Шум", "auto"), Mark(51, "Готово", "good"),
            Mark(47000, "Перегруз", "auto"), Mark(48000, "Стык", "sync"))
        val (xml, edl) = Markers.export(audio, marks, 48000, 1, 48000, 25.0, "23:59:59:00")
        assertTrue(xml.readText().contains("prorec · 51/48000 s"))
        assertTrue(xml.readText().contains("<in>24</in><out>-1</out>"))
        assertTrue(edl.readText().contains("|C:ResolveColorGreen |M:Шум / Готово"))
        assertTrue(edl.readText().contains("23:59:59:24 00:00:00:00"))
        assertTrue(edl.readText().contains("|C:ResolveColorBlue"))
        assertThrows(IllegalArgumentException::class.java) {
            Markers.export(audio, listOf(Mark(48001, "Вне", "note")), 48000, 1, 48000, 25.0, "00:00:00:00")
        }
    }

    @Test fun secondDropRateAndTenMinuteBoundaryUseValidCodes() {
        val audio = folder.newFile("test.wav")
        val marks = listOf(Mark(0, "Авто", "auto"))
        fun edl(tc: String) = Markers.export(audio, marks, 48000, 2, 96000, 59.94, tc).last().readText()
        assertTrue(edl("00:00:59;59").contains("00:00:59;59 00:01:00;04"))
        assertTrue(edl("00:09:59;59").contains("00:09:59;59 00:10:00;00"))
        assertTrue(edl("00:10:00;00").contains("ResolveColorSand"))
        assertThrows(IllegalArgumentException::class.java) { edl("00:01:00;03") }
    }

    @Test fun portableExportNamesAvoidReservedDeviceNamesAndPaths() {
        for (name in listOf("CON", "NUL", "aUx", "com1", "LPT9", "PRN.speech")) {
            assertEquals("_$name", exportBasename(" $name... ", "safe"))
        }
        assertEquals("safe", exportBasename("  .... ", "safe"))
        assertEquals("_Дубль _2", exportBasename("../Дубль #2", "safe"))
        assertEquals("Лес. Сцена 2", exportBasename("Лес. Сцена 2", "safe"))
    }
}
