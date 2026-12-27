package dev.sona.recorder

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TakeStreamTest {
    @get:Rule val folder = TemporaryFolder()

    private fun wave(rate: Int, channels: Int, size: Int, cap: Float = .4f): Pair<File, FloatArray> {
        val rng = Random(1977)
        val pcm = FloatArray(size * channels) { (rng.nextFloat() - .5f) * 2 * cap }
        val file = folder.newFile()
        file.outputStream().use {
            it.write(AudioFiles.waveCaptureHeader(rate, channels, size.toLong()))
            val bytes = ByteBuffer.allocate(pcm.size * 4).order(LITTLE_ENDIAN)
            bytes.asFloatBuffer().put(pcm)
            it.write(bytes.array())
        }
        return file to pcm
    }

    private fun constantWave(rate: Int, pcm: FloatArray): File = folder.newFile().also { f ->
        f.outputStream().use { out ->
            out.write(AudioFiles.waveCaptureHeader(rate, 1, pcm.size.toLong()))
            val bytes = ByteBuffer.allocate(pcm.size * 4).order(LITTLE_ENDIAN)
            bytes.asFloatBuffer().put(pcm)
            out.write(bytes.array())
        }
    }

    @Test fun twoValidPositiveGainsAreNotSilentlyClamped() {
        val pcm = FloatArray(48000) { .001f }
        val file = constantWave(48000, pcm)
        val t = Take("1234567890", "Mix", Config(gain = 12f, protect = false),
            pcm.size.toLong(), offset = 24f, gains = listOf(Gain(0, 12f), Gain(24000, 24f)))
        for (enabled in listOf(true, false)) {
            TakeStream(file, t.copy(originalGain = enabled), true).use { stream ->
                val out = FloatArray(pcm.size)
                assertEquals(out.size, stream.read(out))
                assertEquals(.001 * amplitude(if (enabled) 36.0 else 24.0), out[0].toDouble(), 1e-6)
                assertEquals(.001 * amplitude(if (enabled) 48.0 else 24.0), out.last().toDouble(), 1e-6)
            }
        }
    }

    @Test fun seekingBetweenRmsWindowsPreservesTheirPhase() {
        for (rate in listOf(44100, 48000)) {
            val block = rate / 100
            val pcm = FloatArray(rate * 21) { if ((it / block) % 2 == 0) .005f else 0f }
            val file = constantWave(rate, pcm)
            val preset = factoryPresets.first { it.name == "Диалог" }
            val t = Take("1234567890", "Mix", Config(rate = rate, recipe = preset), pcm.size.toLong())
            Processor(rate, 1, preset).process(pcm, pcm.size, 0f, true)
            val start = rate * 20 + block / 2
            val out = FloatArray(block * 5)
            TakeStream(file, t, true).use { stream ->
                stream.seek(start.toLong())
                assertEquals(out.size, stream.read(out))
                assertArrayEquals(pcm.copyOfRange(start, start + out.size), out, 1e-6f)
            }
        }
    }

    @Test fun aJumpAfterAHotIntroDoesNotRaiseTheMixBySeventeenDb() {
        val rate = 48000
        val pcm = FloatArray(rate * 21) { if (it < rate * 2) .7f else .061f }
        val file = constantWave(rate, pcm)
        val config = Config(gain = 24f)
        val t = Take("1234567890", "Mix", config, pcm.size.toLong())
        Processor(rate, 1, config.recipe).process(pcm, pcm.size, 24f, true)
        val start = rate * 20
        val out = FloatArray(1024)
        TakeStream(file, t, true).use { stream ->
            stream.seek(start.toLong())
            assertEquals(out.size, stream.read(out))
            assertTrue(out[0] > .8f)
            assertArrayEquals(pcm.copyOfRange(start, start + out.size), out, 1e-5f)
        }
    }

    @Test fun automationIsSampleAccurateForAllPresetsAndBlockSizes() {
        val frames = 17117
        for (channels in 1..2) {
            val (file, pcm) = wave(48000, channels, frames)
            for (recipe in factoryPresets) {
                val t = Take("1234567890", "Mix", Config(channels = channels, recipe = recipe),
                    frames.toLong(), offset = 1f,
                    gains = listOf(Gain(4096, -6f), Gain(1, 4f), Gain(1, 6f), Gain(8193, 10f)))
                val expected = FloatArray(pcm.size)
                val dsp = Processor(48000, channels, recipe)
                val edges = listOf(0 to 1f, 1 to 7f, 4096 to -5f, 8193 to 11f, frames to 0f)
                for ((from, to) in edges.zipWithNext()) {
                    val block = pcm.copyOfRange(from.first * channels, to.first * channels)
                    dsp.process(block, block.size, from.second, true)
                    block.copyInto(expected, from.first * channels)
                }
                TakeStream(file, t, mix = true).use { stream ->
                    val samples = FloatArray(17297)
                    val read = FloatArray(pcm.size)
                    var pos = 0
                    while (true) {
                        val n = stream.read(samples, if (pos == 0) 17071 else 501)
                        if (n == 0) break
                        samples.copyInto(read, pos, 0, n)
                        pos += n
                        assertEquals(pos.toLong(), stream.position * channels)
                    }
                    assertArrayEquals(recipe.name, expected, read, 0f)
                    for (at in listOf(4109, 0, 16497, 4097, 1, 1, frames)) {
                        stream.seek(at.toLong())
                        val n = stream.read(samples, 18)
                        assertArrayEquals(expected.copyOfRange(at * channels, at * channels + n),
                            samples.copyOf(n), 0f)
                    }
                }
            }
        }
    }

    @Test fun dryAndDisabledAutomationPreserveTheirInputs() {
        val (file, pcm) = wave(48000, 2, 20123)
        val config = Config(channels = 2, gain = 8f)
        val t = Take("1234567890", "Mix", config, 20123, originalGain = false, offset = 1.5f,
            gains = listOf(Gain(0, -18f), Gain(4300, 24f)))
        val expected = pcm.copyOf()
        Processor(48000, 2, config.recipe).process(expected, expected.size, 1.5f, true)
        for (mix in listOf(false, true)) {
            TakeStream(file, t, mix).use { s ->
                val out = FloatArray(pcm.size)
                assertEquals(pcm.size, s.read(out))
                assertArrayEquals(if (mix) expected else pcm, out, 0f)
                s.seek(0)
                assertEquals(2, s.read(out, 3))
                assertEquals(1L, s.position)
            }
        }
    }

    @Test fun arbitrarySeekWarmsOnlyBoundedHistoryAndAcceptsCancellation() {
        val rate = 8000
        val frames = 50 * rate
        val (file, pcm) = wave(rate, 1, frames, .08f)
        val config = Config(rate = rate)
        val t = Take("1234567890", "Mix", config, frames.toLong(), gains = listOf(Gain(5, -4f)))
        val expected = pcm.copyOf()
        Processor(rate, 1, config.recipe).process(expected, expected.size, -4f, true)
        TakeStream(file, t, true).use { s ->
            var guard = 0
            s.seek((frames - 10L)) { guard++ }
            assertTrue(guard in 1..15)
            val samples = FloatArray(100)
            assertEquals(10, s.read(samples))
            assertArrayEquals(expected.copyOfRange(frames - 10, frames), samples.copyOf(10), 1e-6f)
            assertTrue(runCatching { s.seek(240000) { error("cancelled") } }.isFailure)
            s.seek(0)
            assertEquals(0L, s.position)
        }
    }

    @Test fun partialStreamsCannotReplaceAnExistingFile() {
        val (file, _) = wave(48000, 2, 1400)
        val dest = folder.newFile().apply { writeText("keep") }
        val aborted = runCatching {
            AudioFiles.encodePcm(file, dest, "WAV32", 48000, 2, 1400) { _, n -> n - 2 }
        }
        assertTrue(aborted.isFailure)
        assertEquals("keep", dest.readText())
        assertEquals(2, folder.root.listFiles()!!.size)
    }

    @Test fun silentSinkHandlesPartialWritesHeadWrapAndSeekToShortTail() {
        val (file, pcm) = wave(48000, 2, 17051, 1.3f)
        val t = Take("1234567890", "Mix", Config(channels = 2), 17051)
        val preview = Preview(0)
        val runs = mutableListOf<MutableList<Float>>()
        var cursor = Int.MAX_VALUE - 54
        var started = 0
        var finished = 0L
        var oldRequest: (() -> Boolean)? = null
        val sink = object : PreviewSink {
            override fun flush() { runs.add(mutableListOf()) }
            override fun head() = cursor
            override fun play() { started++ }
            override fun endOfInput(sent: Long) { finished = sent }
            override fun write(data: FloatArray, offset: Int, count: Int): Int {
                val n = minOf(count, 234)
                for (i in offset until offset + n) runs.last().add(data[i])
                cursor += n / 2
                if (runs.size == 1 && runs[0].size > 10000) preview.seek(t.frames - 9)
                return n
            }
        }
        TakeStream(file, t, false).use { input ->
            preview.stream(input, 2, sink, {}) { frame, current ->
                if (oldRequest == null) {
                    assertEquals(117L, frame)
                    oldRequest = current
                }
                assertTrue(frame in 0..t.frames)
            }
        }
        assertEquals(2, started)
        assertFalse(oldRequest!!.invoke())
        assertEquals(9L, finished)
        assertEquals(2, runs.size)
        assertEquals(18, runs.last().size)
        for ((i, run) in runs.withIndex()) {
            val start = if (i == 0) 0 else pcm.size - 18
            for (p in run.indices) assertEquals(pcm[start + p].coerceIn(-1f, 1f), run[p], 0f)
        }
    }

    @Test fun blockedSinkIsCancellableBeforeTheFirstFrame() {
        val (file, _) = wave(48000, 1, 1500)
        val t = Take("1234567890", "Mix", Config(), 1500)
        var attempts = 0
        val sink = object : PreviewSink {
            override fun flush() = Unit
            override fun head() = 0
            override fun play() = fail("output should remain silent")
            override fun endOfInput(sent: Long) = fail("premature EOF")
            override fun write(data: FloatArray, offset: Int, count: Int): Int { attempts++; return 0 }
        }
        val failure = runCatching {
            TakeStream(file, t, true).use { input ->
                Preview(0).stream(input, 1, sink, {
                    if (attempts == 2) throw java.util.concurrent.CancellationException()
                }) { _, _ -> fail("no progress") }
            }
        }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertEquals(2, attempts)
    }

    @Test fun aSecondJumpInterruptsDspWarmupWithinOneBuffer() {
        val rate = 48000
        val (file, _) = wave(rate, 1, rate * 20)
        val t = Take("1234567890", "Mix", Config(rate = rate), rate * 20L)
        val preview = Preview(t.frames - 1)
        TakeStream(file, t, true).use { input ->
            var changedAt = -1L
            var flushes = 0
            val sink = object : PreviewSink {
                override fun flush() {
                    if (++flushes == 2) {
                        assertTrue(changedAt > 0L)
                        assertTrue("Read ${input.position - changedAt} obsolete frames", input.position - changedAt <= 8192L)
                    }
                }
                override fun head() = 0
                override fun play() = fail("no output")
                override fun endOfInput(sent: Long) = fail("no frames submitted")
                override fun write(data: FloatArray, offset: Int, count: Int): Int = error("stale audio")
            }
            preview.stream(input, 1, sink, {
                if (input.position > rate * 5L && changedAt < 0L) {
                    changedAt = input.position
                    preview.seek(t.frames)
                }
            }) { _, _ -> fail("no stale progress") }
            assertEquals(2, flushes)
            assertEquals(t.frames, input.position)
        }
    }

    @Test fun jumpWhileDrainingTheLastFramesStillTakesEffect() {
        val (file, pcm) = wave(48000, 1, 2000)
        val t = Take("1234567890", "Mix", Config(), 2000)
        val preview = Preview(1990)
        val written = mutableListOf<Int>()
        var ended = false
        var head = 0
        val sink = object : PreviewSink {
            override fun flush() { ended = false; head = 0 }
            override fun head(): Int {
                if (ended && written.size == 1) preview.seek(100)
                return head
            }
            override fun play() = Unit
            override fun endOfInput(sent: Long) { ended = true }
            override fun write(data: FloatArray, offset: Int, count: Int): Int {
                val start = if (written.isEmpty()) 1990 else 100
                assertArrayEquals(pcm.copyOfRange(start, 2000), data.copyOfRange(offset, offset + count), 0f)
                written.add(count)
                head += count
                return count
            }
        }
        TakeStream(file, t, false).use { input ->
            preview.stream(input, 1, sink, {}) { _, _ -> }
        }
        assertEquals(listOf(10, 1900), written)
    }
}
