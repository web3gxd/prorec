package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class CaptureSignalTest {
    @Test fun clippingCuesUseTheFirstActualSampleOfEitherChannel() {
        val samples = floatArrayOf(.1f, 0f, .9989f, -.999f, 1f, -.99f, .02f, -1.02f)
        assertEquals(1, firstPeakFrame(samples, 8, 2, input = true))
        assertEquals(3, firstPeakFrame(samples, 8, 2, input = false))
        assertEquals(3, firstPeakFrame(samples, 8, 1, input = true))
        assertEquals(-1, firstPeakFrame(samples, 6, 2, input = false))
        assertEquals(-1, firstPeakFrame(samples, 2, 1, input = true))
    }

    @Test fun silenceIsConfirmedAfterThreeSecondsButMarkedAtItsStart() {
        for (rate in listOf(44100, 48000, 96000)) for (channels in 1..2) {
            val detector = QuietDetector(rate, channels)
            val start = 6L * 3600 * rate
            detector.reset(start)
            val prefix = FloatArray(13 * channels)
            prefix[8 * channels - 1] = -.02f
            assertNull(detector.read(prefix, prefix.size, start, false))
            val quiet = FloatArray((rate * 3 - 6) * channels) { -.00055f }
            assertNull(detector.read(quiet, quiet.size, start + 13, false))
            assertFalse(detector.active)
            val last = start + 13 + quiet.size / channels
            assertEquals(start + 8, detector.read(quiet, channels, last, false))
            assertTrue(detector.active)
            assertNull(detector.read(quiet, channels, last + 1, false))
            assertNull(detector.read(prefix, prefix.size, last + 2, false))
            assertFalse(detector.active)
        }
    }

    @Test fun muteAndPauseDoNotTurnIntoFalseRoomSilence() {
        val detector = QuietDetector(48000, 2)
        val zeros = FloatArray(48000 * 2 * 4)
        assertNull(detector.read(zeros, zeros.size, 0, true))
        assertNull(detector.read(zeros, 96000, 192000, false))
        detector.reset(240000)
        assertNull(detector.read(zeros, 192000, 240000, false))
        val tail = FloatArray(96000 + 4)
        tail[96001] = .002f
        assertEquals(240000L, detector.read(tail, tail.size, 336000, false))
        assertFalse(detector.active)
    }

    @Test fun stereoPeaksCoverTheSameBlocksBeforeAndAfterDsp() {
        val signal = CaptureSignal(48000, 2)
        val first = signal.input(floatArrayOf(.25f, -.0625f, -.75f, .5f), 4)
        signal.output(floatArrayOf(.125f, -.25f, -.375f, .25f), 4, first)
        val second = signal.input(floatArrayOf(-.125f, .875f), 2)
        signal.output(floatArrayOf(.0625f, .4375f), 2, second)
        val meters = checkNotNull(signal.stereo())
        assertEquals(ChannelPeaks(.75f, .875f), meters.input)
        assertEquals(ChannelPeaks(.375f, .4375f), meters.output)
        assertEquals(.875f, signal.peak, 0f)
        assertEquals(.4375f, signal.out, 0f)
        signal.clearMeters()
        assertEquals(ChannelPeaks(0f, 0f), signal.stereo()!!.input)
        assertEquals(ChannelPeaks(0f, 0f), signal.stereo()!!.output)
        assertEquals(ChannelPeaks(.75f, .875f), meters.input)
        assertEquals(3L, signal.frames)
        assertNull(CaptureSignal(48000, 1).stereo())
    }

    @Test fun silentChannelRemainsIndependentWhileTheOtherClipsAcrossAColumn() {
        val signal = CaptureSignal(44100, 2)
        val count = 2 * 44100 / 25
        val samples = FloatArray(count + 4)
        samples[count - 2] = .25f
        samples[count + 2] = -1.02f
        val input = signal.input(samples, samples.size)
        signal.output(samples, samples.size, input)
        assertEquals(ChannelPeaks(1.02f, 0f), signal.stereo()!!.input)
        assertEquals(listOf(.25f, 1f), signal.wave())
        assertEquals(1766, signal.frames.toInt())
    }

    @Test fun aBrokenDriverSampleCannotPoisonTheTakeOrTheOtherChannel() {
        val samples = floatArrayOf(-0f, 1.15f, -.4f, Float.NaN, Float.NEGATIVE_INFINITY, -.006f, Float.POSITIVE_INFINITY)
        assertEquals(3, replaceInvalidSamples(samples, 6))
        assertArrayEquals(floatArrayOf(-0f, 1.15f, -.4f, 0f, 0f, -.006f, Float.POSITIVE_INFINITY), samples, 0f)
        assertEquals((-0.0f).toRawBits(), samples.first().toRawBits())
        assertEquals(-1, replaceInvalidSamples(samples, 6))
        assertEquals(6, replaceInvalidSamples(samples, samples.size))
    }

    @Test fun liveColumnsFollowFramesAndBothChannelsAcrossIrregularReads() {
        for (rate in listOf(44_100, 48_000, 96_000)) {
            val signal = CaptureSignal(rate, 2)
            val column = rate / 25
            val before = FloatArray(2 * (column - 1))
            before[0] = -.1f
            signal.input(before, before.size)
            val first = signal.wave()
            repeat(10) {
                signal.clearMeters()
                assertEquals(first, signal.wave())
            }
            // A single interleaved read straddles the 40 ms boundary.
            signal.input(floatArrayOf(.2f, -.8f, -.4f, .1f), 4)
            assertEquals(listOf(.1f), first)
            assertEquals(listOf(.8f, .4f), signal.wave())
            assertEquals(column + 1L, signal.frames)
            signal.input(before, before.size)
            assertEquals(listOf(.8f, .4f), signal.wave())
            signal.input(floatArrayOf(.2f, -1.5f), 2)
            assertEquals(listOf(.8f, .4f, 1f), signal.wave())
            assertEquals(1.5f, signal.peak, 0f)
        }
    }

    @Test fun overviewAndWaveRespectDifferentBoundariesAndRemainBounded() {
        val signal = CaptureSignal(1000, 1)
        val samples = FloatArray(204_801)
        samples[99] = -.7f
        samples[100] = -.9f
        samples[204_799] = .2f
        samples[204_800] = -.6f
        signal.input(samples, 101)
        assertEquals(listOf(.7f, .9f), signal.overview())
        val tail = samples.copyOfRange(101, samples.size)
        signal.input(tail, tail.size)
        val bins = signal.overview()
        assertEquals(1025, bins.size)
        assertEquals(.9f, bins.first(), 0f)
        assertEquals(listOf(.2f, .6f), bins.takeLast(2))
        assertEquals(140, signal.wave().size)
        assertEquals(listOf(.2f, .6f), signal.wave().takeLast(2))
    }

    @Test fun rawPeakCannotCreateAFalseOutputWarningOnTheFollowingBlock() {
        val signal = CaptureSignal(48_000, 1)
        val loud = signal.input(floatArrayOf(-1f), 1)
        assertFalse(signal.output(floatArrayOf(1.2f), 1, loud))
        val quiet = signal.input(floatArrayOf(.1f), 1)
        assertFalse(signal.output(floatArrayOf(.3f), 1, quiet))
        assertEquals(1.2f, signal.out, 0f)
        assertTrue(signal.output(floatArrayOf(-1.1f), 1, quiet))
        signal.clearMeters()
        assertEquals(0f, signal.out, 0f)
        assertEquals(0f, signal.peak, 0f)
    }

    @Test fun invalidMeterSamplesDoNotPoisonMetadataOrMutateInput() {
        val signal = CaptureSignal(48_000, 1)
        val samples = floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, -.25f, .9f)
        val peak = signal.input(samples, 3)
        assertEquals(.25f, peak, 0f)
        assertFalse(signal.output(samples, 3, peak))
        assertTrue(samples[0].isNaN())
        assertEquals(listOf(.25f), signal.overview())
        assertEquals(listOf(.25f), signal.wave())
        assertEquals(3L, signal.frames)
    }

    @Test fun backlogThatCatchesUpAndIntentionalPausesAreNotGaps() {
        val clock = CaptureClock(48_000)
        assertEquals(0L, clock.drained(0, 0))
        assertEquals(0L, clock.drained(1200, 24_000))
        assertEquals(0L, clock.drained(1300, 24_000))
        assertEquals(0L, clock.drained(1500, 72_000))
        clock.reset(72_000)
        assertEquals(0L, clock.drained(98_000, 72_000))
        assertEquals(0L, clock.drained(100_000, 73_000))
        assertEquals(0L, clock.drained(100_500, 97_000))
    }

    @Test fun persistentGapIsReportedOnceAndOnlyAfterAudioResumes() {
        val clock = CaptureClock(48_000)
        assertEquals(0L, clock.drained(0, 0))
        assertEquals(0L, clock.drained(1200, 24_000))
        assertEquals(0L, clock.drained(1500, 24_000))
        assertEquals(700L, clock.drained(1550, 40_800))
        assertEquals(24_000L, clock.gapFrame)
        assertEquals(0L, clock.drained(2050, 64_800))
    }

    @Test fun gapLocationUsesFirstObservationAndIsClearedWhenBacklogDrains() {
        val clock = CaptureClock(48_000)
        clock.drained(0, 0)
        assertEquals(0L, clock.drained(900, 12_000))
        assertEquals(0L, clock.drained(1200, 57_600))
        assertEquals(0L, clock.drained(2020, 74_880))
        assertEquals(460L, clock.drained(2280, 87_360))
        assertEquals(74_880L, clock.gapFrame)
        clock.reset(87_360L)
        assertEquals(0L, clock.drained(6_000, 88_320L))
    }

    @Test fun smallAudioServersStillGetTheLongestBufferTheyCanStart() {
        for (rate in listOf(44100, 48000)) {
            val mono = rate * 4
            val stereo = mono * 2
            val shared = 2 * 1024 * 1024
            assertEquals(10 * mono, captureBuffers(mono, 4096).first { it < shared })
            assertEquals(5 * stereo, captureBuffers(stereo, 4096).first { it < shared })
            assertEquals(5 * mono, captureBuffers(mono, 4096).first { it < shared / 2 })
        }
    }

    @Test fun recordingBuffersLeaveHeadroomAndAlwaysIncludeTheDeviceMinimum() {
        assertArrayEquals(intArrayOf(2304000, 1920000, 1536000, 960000, 768000, 384000, 192000, 96000), captureBuffers(192000, 4096))
        assertArrayEquals(intArrayOf(3840000, 3072000, 1536000, 768000, 384000), captureBuffers(768000, 4096))
        assertArrayEquals(intArrayOf(2304000, 1920000, 1536000, 960000, 768000, 400000), captureBuffers(192000, 200000))
    }

    @Test fun bufferChoicesCoverBothPcmEncodingsAndAllInputLayouts() {
        for (rate in listOf(44100, 48000, 96000)) for (channels in 1..2) for (bytes in listOf(2, 4)) {
            val perSecond = rate * channels * bytes
            val capacities = captureBuffers(perSecond, 4096).toList()
            assertTrue(capacities.zipWithNext().all { (a, b) -> a > b })
            assertTrue(capacities.all { it in 8192..4 * 1024 * 1024 && it % (channels * bytes) == 0 })
            assertTrue(capacities.containsAll(listOf(4 * perSecond, 2 * perSecond, perSecond, perSecond / 2)))
            if (perSecond <= 192000) assertEquals(12 * perSecond, capacities.first())
            assertEquals(listOf(5000000), captureBuffers(perSecond, 2500000).toList())
        }
    }

    @Test fun sixHoursAt96kWithClockDriftDoNotAccumulateFalseGaps() {
        val clock = CaptureClock(96_000)
        for (s in 0L..21_600L) {
            assertEquals(0L, clock.drained(s * 1001, s * 96_000))
        }
    }

    @Test fun sliderFloodPreservesMarkersPausesAndTheStopBoundary() {
        val queue = CaptureCommands<String> { it.substringBefore(' ') }
        repeat(10_000) { queue.offer("gain $it") }
        for (command in listOf("mark", "gain 8", "gain 7", "pause", "gain 6", "gain 5", "stop",
            "gain 3", "mark", "pause", "stop")) queue.offer(command)
        assertEquals(listOf("gain 9999", "mark", "gain 7", "pause", "gain 5", "stop"),
            generateSequence { queue.poll() }.toList())
    }

    @Test fun gainAlreadyTakenByWorkerIsNeverReplaced() {
        val queue = CaptureCommands<Int> { "gain" }
        queue.offer(1)
        val first = queue.poll()
        queue.offer(2)
        queue.offer(3)
        assertEquals(1, first)
        assertEquals(3, queue.poll())
        assertNull(queue.poll())
    }
}
