package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class InputSelectionTest {
    @Test fun anUnknownInputPathMustNotBeAdvertisedAsUnprocessed() {
        assertEquals("Источник · MIC (запрошен)\nЭффекты Android · нет данных",
            pathDescription("MIC", null, null))
        assertEquals("Источник · VOICE_RECOGNITION\nЭффекты Android · не заявлены",
            pathDescription("VOICE_RECOGNITION", "VOICE_RECOGNITION", emptyList()))
        assertEquals("Источник · MIC (запрошен CAMCORDER)\nЭффекты Android · AGC, NS, Voice Focus",
            pathDescription("CAMCORDER", "MIC", listOf("AGC", "NS", "AGC", " Voice\nFocus ")))
        assertEquals("Источник · MIC\nЭффекты Android · неизвестный эффект",
            pathDescription("MIC", "MIC", listOf("  ")))
    }

    private val builtIn = InputPort(1, 15, "Встроенный", "")
    private val usb = InputPort(28, 11, "USB · Приёмник", "card=1")
    private val twin = usb.copy(id = 29, address = "card=2")

    @Test fun automaticNeverPinsAnInput() {
        val pick = InputSelection(0, "")
        assertNull(pick.select(listOf(builtIn, usb)))
        assertNull(pick.select(listOf(usb)))
        assertFalse(pick.ambiguous)
    }

    @Test fun disconnectAndReplugAllowNewPortIdAndNewAddress() {
        val pick = InputSelection(usb.id, usb.label)
        assertEquals(usb.id, pick.select(listOf(usb, builtIn)))
        assertNull(pick.select(listOf(builtIn)))
        assertFalse(pick.ambiguous)
        val returned = usb.copy(id = 47, address = "card=6")
        assertEquals(47, pick.select(listOf(builtIn, returned)))
        assertEquals(47, pick.select(listOf(usb, builtIn, returned)))
    }

    @Test fun knownTwinCannotReplaceTheUnpluggedReceiver() {
        val pick = InputSelection(usb.id, usb.label)
        assertEquals(usb.id, pick.select(listOf(twin, builtIn, usb)))
        assertNull(pick.select(listOf(twin, builtIn)))
        assertTrue(pick.ambiguous)
        assertEquals(67, pick.select(listOf(twin, builtIn, usb.copy(id = 67))))
        assertFalse(pick.ambiguous)
    }

    @Test fun sameNameNeedsAnUnambiguousMatchAndKnownPortType() {
        val pick = InputSelection(42, usb.label)
        assertNull(pick.select(listOf(twin, usb, builtIn)))
        assertTrue(pick.ambiguous)
        assertEquals(usb.id, pick.select(listOf(builtIn, usb)))
        assertNull(pick.select(listOf(builtIn, usb.copy(type = 22))))
        assertNull(pick.select(listOf(usb.copy(label = "USB · Другой"))))
    }

    @Test fun aKnownAddressBreaksTheTieAfterBothUsbIdsChange() {
        val pick = InputSelection(usb.id, usb.label)
        assertEquals(usb.id, pick.select(listOf(usb, twin)))
        assertNull(pick.select(emptyList()))
        assertEquals(41, pick.select(listOf(twin.copy(id = 40), usb.copy(id = 41))))
    }

    @Test fun olderSettingsWithoutLabelRequireAnExactIdAtFirst() {
        val pick = InputSelection(usb.id, "")
        assertNull(pick.select(listOf(builtIn, twin)))
        assertEquals(usb.id, pick.select(listOf(builtIn, usb)))
        assertEquals(usb.label, pick.label)
        assertNull(pick.select(listOf(builtIn, usb.copy(label = "USB · Другой"))))
    }

    @Test fun reportedCapabilitiesKeepUsefulRatesAndDontPromiseAnAdcFormat() {
        assertEquals("Моно / стерео · 44,1 / 48 / 96 кГц", inputCapabilities(
            intArrayOf(2, 1, 2), intArrayOf(8000, 96000, 48000, 44100, 48000, 192000)))
        assertEquals("Стерео", inputCapabilities(intArrayOf(2), intArrayOf()))
        assertEquals("48 кГц", inputCapabilities(intArrayOf(4), intArrayOf(48000)))
        assertEquals("", inputCapabilities(intArrayOf(), intArrayOf()))
    }
}
