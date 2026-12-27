package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class DspTest {
    @Test fun repeatedOverloadsUseASlidingSecondAcrossTheFirstHitBoundary() {
        for (rate in listOf(44100, 48000, 96000)) {
            val p = Processor(rate, 1, Recipe())
            val data = FloatArray(rate * 2)
            for (ms in listOf(0, 900, 1050, 1200)) data[ms * rate / 1000] = 1f
            p.process(data, data.size, 0f, true)
            assertEquals(-3f, p.autoDb, .01f)
        }
    }

    @Test fun aThirdHitCannotBeReusedInTheNextTrimStep() {
        val p = Processor(48000, 1, Recipe())
        val data = FloatArray(48000)
        for (ms in listOf(0, 100, 200, 300, 400)) data[ms * 48] = 2f
        p.process(data, data.size, 0f, true)
        assertEquals(-3f, p.autoDb, .01f)
    }

    @Test fun aQuieterSectionReleasesOnlyTheStepsItNoLongerNeeds() {
        val p = Processor(8000, 1, Recipe())
        val data = FloatArray(8000)
        repeat(3) { data.fill(10f); p.process(data, data.size, 0f, true) }
        assertEquals(-18f, p.autoDb, .02f)
        repeat(9) { data.fill(1.1f); p.process(data, data.size, 0f, true) }
        assertEquals(-18f, p.autoDb, .02f)
        repeat(8) { data.fill(1.1f); p.process(data, data.size, 0f, true) }
        assertEquals(-3f, p.autoDb, .02f)
        repeat(17) { data.fill(.97f); p.process(data, data.size, 0f, true) }
        assertEquals(0f, p.autoDb, .02f)
    }

    @Test fun exactInputAcceptsRussianAndAsciiDecimalsWithoutRounding() {
        fun db(text: String) = parseParameter(text, -24f, 18f, .5f)
        assertEquals(-12.5f, db(" −12,50 ")!!, 0f)
        assertEquals(-.5f, db("-,5")!!, 0f)
        assertEquals(.5f, db("+0.5")!!, 0f)
        assertEquals(-24f, db("-24")!!, 0f)
        assertEquals(18f, db("18,0")!!, 0f)
        for (invalid in listOf("", "−", "1,", "-0.25", "2,5.0", "1e1", "3f", "NaN", "18.5", "-24.01"))
            assertNull(invalid, db(invalid))
        assertEquals(.3f, parseParameter("0,3", .2f, 12f, .1f)!!, 0f)
        assertNull(parseParameter("0,1", .2f, 12f, .1f))
    }

    @Test fun eqCenterFollowsTheRecordingRate() {
        for (rate in listOf(8000, 16000, 32000, 44100, 48000, 192000)) {
            val hz = effectiveHz(20000f, rate)
            assertTrue(hz < rate / 2.0)
            assertEquals(min(20000.0, .48 * rate), hz, 1e-8)
            val filter = Biquad(rate, 1, 20000f, 12f, -18f)
            assertEquals(-18.0, filter.responseDb(hz / rate), .00001)
        }
    }

    @Test fun bypassPreservesFloatBitsEvenWithAnActiveChain() {
        val samples = floatArrayOf(-0f, Float.fromBits(0x7fc00007), Float.NEGATIVE_INFINITY, 3f)
        val bits = samples.map { it.toRawBits() }
        val p = Processor(44100, 2, Recipe(bypass = true, chain = Effect.entries, trim = 18f))
        p.process(samples, samples.size, 24f, true)
        assertEquals(bits, samples.map { it.toRawBits() })
        assertEquals(0f, p.autoDb, 0f)
    }

    @Test fun malformedFloatSamplesCannotPoisonLaterFrames() {
        val samples = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.MAX_VALUE, -Float.MAX_VALUE)
        val p = Processor(48000, 1, Recipe(chain = listOf(Effect.TRIM, Effect.LIMIT), trim = 18f))
        p.process(samples, samples.size, 24f, true)
        assertTrue(samples.all { it.isFinite() && abs(it) <= .89126f })
        val normal = FloatArray(24000) { .001f }
        p.process(normal, normal.size, 24f, true)
        assertTrue(normal.all { it.isFinite() })
        assertTrue(normal.last() > .1f)
    }

    @Test fun positivePcm16FullScaleTriggersProtectionAfterThreeHits() {
        val p = Processor(48000, 1, Recipe())
        val x = FloatArray(24000)
        for (frame in listOf(100, 5200, 11000)) x[frame] = 32767f / 32768f
        p.process(x, x.size, 0f, true)
        assertEquals(-3f, p.autoDb, .01f)
    }

    @Test fun dryRemainsBitExactAndHonorsLength() {
        val x = floatArrayOf(.2f, -.3f, 1.4f, -2f)
        val y = x.copyOf()
        Processor(48000, 2, factoryPresets.last()).process(y, 4, 24f, true)
        assertArrayEquals(x, y, 0f)
        Processor(48000, 2, Recipe()).process(y, 2, 6f, true)
        assertTrue(y[0] > x[0])
        assertEquals(x[2], y[2], 0f)
        assertEquals(x[3], y[3], 0f)
    }

    @Test fun noDelayLinkedStereoAndSamplePeakCeiling() {
        val x = FloatArray(96000)
        x[200] = 2f
        x[201] = -.5f
        val processor = Processor(48000, 2, Recipe())
        processor.process(x, x.size, 6f, true)
        assertEquals(amplitude(-1.0), x[200].toDouble(), .00001)
        assertEquals(-.25f * x[200], x[201], .00001f)
        assertEquals(2, x.count { it != 0f })
        assertEquals(0f, processor.autoDb, .001f)
    }

    @Test fun repeatedClipsTrimOnlyWhenEnabled() {
        val p = Processor(48000, 1, Recipe())
        val x = FloatArray(48000) { .8f }
        p.process(x, x.size, 12f, true)
        assertTrue(p.autoDb < -3f)
        assertTrue(x.all { abs(it) <= .89126f })
        p.process(x, x.size, 0f, false)
        assertEquals(0f, p.autoDb, 0f)
    }

    @Test fun sameResultRegardlessOfBufferSize() {
        val source = FloatArray(48000 * 2) { (.7 * sin(it * .03)).toFloat() }
        val preset = factoryPresets[1].copy(chain = Effect.entries)
        val expected = source.copyOf()
        Processor(48000, 2, preset).process(expected, source.size, 14f, true)
        val processor = Processor(48000, 2, preset)
        val result = FloatArray(source.size)
        for (i in source.indices step 762) {
            val block = source.copyOfRange(i, min(i + 762, source.size))
            processor.process(block, block.size, 14f, true)
            block.copyInto(result, i)
        }
        assertArrayEquals(expected, result, 0f)
    }

    @Test fun filterRemovesDcAndDoesNotBleedBetweenChannels() {
        val samples = FloatArray(96000) { if (it % 2 == 0) .5f else 0f }
        Processor(48000, 2, Recipe(chain = listOf(Effect.HIGH))).process(samples, samples.size, 0f, true)
        assertTrue(samples[0] > .45f)
        assertTrue(samples.indices.all { it % 2 == 0 || samples[it] == 0f })
        assertEquals(0f, samples[samples.lastIndex - 1], .00001f)
    }

    @Test fun levelerReturnsToUnityInPauses() {
        val x = FloatArray(48000) { .01f }
        val p = Processor(48000, 1, factoryPresets[2])
        p.process(x, x.size, 0f, true)
        assertEquals(.02f, x.last(), .001f)
        x.fill(.001f)
        p.process(x, x.size, 0f, true)
        assertEquals(.001f, x.last(), .0001f)
    }

    @Test fun compressionCurveMatchesEditor() {
        val r = factoryPresets[1]
        assertEquals(-3.0, r.compressionDb(-12.0), .00001)
        assertEquals(0.0, r.compressionDb(-30.0), .00001)
        assertEquals(0.0, r.copy(knee = 0f).compressionDb(-18.0), .00001)
    }

    @Test fun eqMatchesPlottedCenterAndDisablingIsTransparent() {
        val tone = FloatArray(48000) { (.05 * sin(it * 2 * PI * 1000 / 48000)).toFloat() }
        val bands = listOf(Band(1000f, 6f, 2f), Band(4000f), Band(9000f))
        val recipe = Recipe(chain = listOf(Effect.EQ), bands = bands)
        val actual = tone.copyOf()
        Processor(48000, 1, recipe).process(actual, tone.size, 0f, false)
        val expected = Biquad(48000, 1, 1000f, 2f, 6f).responseDb(1000.0 / 48000)
        assertEquals(6.0, expected, .001)
        assertEquals(amplitude(expected), actual[47988].toDouble() / tone[47988], .0001)
        val bypass = tone.copyOf()
        Processor(48000, 1, recipe.copy(disabled = setOf(Effect.EQ))).process(bypass, tone.size, 0f, false)
        assertArrayEquals(tone, bypass, 0f)
    }

    @Test fun orderChangesEffectiveOutput() {
        val recipe = Recipe(chain = listOf(Effect.TRIM, Effect.LIMIT), trim = 12f)
        val x = floatArrayOf(.5f)
        val y = x.copyOf()
        Processor(48000, 1, recipe).process(x, 1, 0f, false)
        Processor(48000, 1, recipe.copy(chain = recipe.chain.reversed())).process(y, 1, 0f, false)
        assertTrue(x[0] < 1f)
        assertTrue(y[0] > 1f)
    }

    @Test fun protectionWaitsForSafeInputBeforeReturningToUnity() {
        val p = Processor(8000, 1, Recipe())
        val x = FloatArray(8000)
        repeat(2) { x.fill(.8f); p.process(x, x.size, 12f, true) }
        val correction = p.autoDb
        assertTrue(correction < -6f)
        repeat(12) {
            x.fill(.8f)
            p.process(x, x.size, 12f, true)
            assertEquals(correction, p.autoDb, .01f)
        }
        repeat(17) { x.fill(.01f); p.process(x, x.size, 12f, true) }
        assertEquals(0f, p.autoDb, .01f)
    }
}
