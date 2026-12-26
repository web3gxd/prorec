package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class ResponseCurveTest {
    @Test fun logarithmicFrequencyCursorIsInvertibleAndClampedToAvailableBandwidth() {
        for (rate in listOf(8000, 32000, 44100, 48000, 96000)) {
            val curve = ResponseCurve(Recipe(cutoff = 80f), Effect.HIGH, rate)
            assertEquals(20.0, curve.input(-1.0), 0.0001)
            assertEquals(min(20000.0, rate * .48), curve.input(1.1), .00001)
            assertEquals(80.0, curve.initial, .00001)
            assertEquals(-3.0103, curve.output(curve.initial), .0001)
            for (i in 0..100) {
                val x = i / 100.0
                assertEquals(x, curve.position(curve.input(x)), 1e-8)
            }
        }
    }

    @Test fun eqUsesTheSumOfBandsInDecibelsEvenAtTheSameFrequency() {
        val eq = Recipe(bands = listOf(Band(650f, 4f, 2f), Band(650f, 3f), Band(650f, -12f)))
        val curve = ResponseCurve(eq, Effect.EQ, 48000)
        assertEquals(-5.0, curve.output(650.0), .00001)
        assertEquals(200.0, curve.input(1.0/3), .00001)
        assertEquals(2000.0, curve.input(2.0/3), .00001)
    }

    @Test fun compressorIncludesKneeAndMakeupAndMatchesSettledSignal() {
        val r = Recipe(threshold = -18f, knee = 6f, ratio = 2f, makeup = 2f, chain = listOf(Effect.COMP))
        val curve = ResponseCurve(r, Effect.COMP, 48000)
        assertEquals(-18.0, curve.initial, .00001)
        assertEquals(-16.375, curve.output(-18.0), .00001)
        assertEquals(-10.0, curve.output(-6.0), .00001)
        for (level in listOf(-32.0, -18.0, -12.0, -4.0, 0.0)) {
            val samples = FloatArray(24000) { amplitude(level).toFloat() }
            Processor(48000, 1, r).process(samples, samples.size, 0f, false)
            assertEquals(curve.output(level), 20 * log10(samples.last().toDouble()), .001)
        }
    }

    @Test fun dynamicsReadoutShowsSteadyStateAndDoesNotMaskOvers() {
        val t = ResponseCurve(Recipe(trim = 18f), Effect.TRIM, 48000)
        assertEquals(-72.0, t.input(-.1), 0.0)
        assertEquals(12.0, t.input(1.1), 0.0)
        assertEquals(18.0, t.output(0.0), 0.0)
        val level = ResponseCurve(Recipe(gate = -48f, target = -20f, range = 6f), Effect.LEVEL, 48000)
        assertEquals(-48.0, level.output(-48.0), 0.0)
        assertEquals(-34.0, level.output(-40.0), 0.0)
        assertEquals(-20.0, level.output(-18.0), 0.0)
        val limiter = ResponseCurve(Recipe(ceiling = -3f), Effect.LIMIT, 48000)
        assertEquals(-3.0, limiter.output(4.0), 0.0)
        assertEquals(-8.0, limiter.output(-8.0), 0.0)
    }
}
