package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class InputBufferTest {
    @Test fun neverOverwritesOrSplitsAnInterleavedFrameOnWrap() {
        val q = InputBuffer(5, 2, 77L)
        val out = FloatArray(8)
        val first = FloatArray(8) { it.toFloat() }
        val next = FloatArray(8) { it + 8f }
        assertEquals(0, q.read(out))
        assertTrue(q.write(first, 8))
        assertEquals(81, q.captured)
        assertFalse(q.write(next, 8))
        assertEquals(6, q.read(out, 80))
        assertArrayEquals(first.copyOf(6), out.copyOf(6), 0f)
        assertTrue(q.write(next, 8))
        assertEquals(85, q.captured)
        q.fail(-6)
        assertEquals(8, q.read(out))
        assertArrayEquals(FloatArray(8) { it + 6f }, out, 0f)
        assertEquals(2, q.read(out))
        assertArrayEquals(floatArrayOf(14f, 15f), out.copyOf(2), 0f)
        assertEquals(-6, q.read(out))
    }

    @Test fun queuedGainPauseAndStopUseTheTapEvenWhenDiskIsBehind() {
        val q = InputBuffer(48000 * 10, 1, 1500L)
        val pcm = FloatArray(480) { it / 1024f }
        repeat(250) { assertTrue(q.write(pcm, pcm.size)) }
        val gain = q.captured
        repeat(70) { assertTrue(q.write(pcm, pcm.size)) }
        val stop = q.captured
        repeat(100) { assertTrue(q.write(pcm, pcm.size)) }
        var frames = 1500L
        val out = FloatArray(613)
        for (limit in listOf(gain, stop)) {
            while (true) {
                val n = q.read(out, limit)
                if (n == 0) break
                for (i in 0 until n) assertEquals(pcm[((frames + i - 1500) % 480).toInt()], out[i], 0f)
                frames += n
            }
            assertEquals(limit, frames)
        }
        assertEquals(155100L, frames)
        assertEquals(203100L, q.captured)
        assertEquals(0, q.read(out, stop))
    }

    @Test(timeout = 10000) fun producerAndWriterStayOrderedAcrossManyWraps() {
        val q = InputBuffer(401, 2, 0)
        val producer = thread(isDaemon = true) {
            val block = FloatArray(74)
            repeat(8000) { b ->
                for (i in block.indices) block[i] = (b * block.size + i).toFloat()
                while (!q.write(block, block.size)) Thread.yield()
            }
            q.fail(-6)
        }
        val block = FloatArray(102)
        var samples = 0
        while (true) {
            val n = q.read(block)
            if (n < 0) break
            if (n == 0) Thread.yield()
            for (i in 0 until n) assertEquals((samples++).toFloat(), block[i], 0f)
        }
        producer.join()
        assertEquals(8000 * 74, samples)
    }
}
