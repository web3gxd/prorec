package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class CalibrationTest {
    @Test fun followsActiveFinalLimiterAndRoundsToHalfADecibel() {
        val standard = Recipe(ceiling = -1f)
        val quietCeiling = standard.copy(ceiling = -12f)
        val peak = amplitude(-23.74).toFloat()
        val normal = checkNotNull(standard.gainAdvice(peak, peak))
        assertEquals(14.5f, normal.gain, 0f)
        assertEquals(-9.24f, normal.expected, .01f)
        assertFalse(normal.clamped)
        assertEquals(8.5f, quietCeiling.gainAdvice(peak, peak)!!.gain, 0f)
        val disabled = quietCeiling.copy(disabled = setOf(Effect.LIMIT))
        assertEquals(normal, disabled.gainAdvice(peak, peak))
    }

    @Test fun reportsReachableLevelWhenTheRequestedGainIsOutOfRange() {
        val quiet = checkNotNull(Recipe().gainAdvice(.008f, .01f))
        assertEquals(24f, quiet.gain, 0f)
        assertEquals(-16f, quiet.expected, .001f)
        assertTrue(quiet.clamped)
        val loud = checkNotNull(Recipe().gainAdvice(.5f, 10f))
        assertEquals(-24f, loud.gain, 0f)
        assertEquals(-4f, loud.expected, .001f)
        assertTrue(loud.clamped)
    }

    @Test fun noGainForBypassClippedQuietOrInvalidInput() {
        assertNull(Recipe(bypass = true).gainAdvice(.5f, .5f))
        for (invalid in listOf(1f, .999f, .0001f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(Recipe().gainAdvice(invalid, .01f))
        }
        for (invalid in listOf(-.4f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(Recipe().gainAdvice(.5f, invalid))
        }
    }

    @Test fun notificationPermissionIsOnlyForAnActualRecording() {
        assertFalse(askNotifications("test", 37, granted = false, asked = false))
        assertFalse(askNotifications("start", 32, granted = false, asked = false))
        assertFalse(askNotifications("start", 33, granted = true, asked = false))
        assertFalse(askNotifications("start", 33, granted = false, asked = true))
        assertTrue(askNotifications("start", 33, granted = false, asked = false))
    }
}
