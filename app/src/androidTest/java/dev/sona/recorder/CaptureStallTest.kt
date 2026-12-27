package dev.sona.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

/** Optional stress test on a dedicated device. Like CaptureTest it uses the mic and never plays audio. */
class CaptureStallTest {
    @Test fun delayedWriterPreservesStereoUntilTheButtonFrame() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        check(Session.live.value == null && !Session.busy.value)
        val activity = runner.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            runner.waitForIdleSync()
            val args = InstrumentationRegistry.getArguments()
            val delayMs = args.getString("stallMs")?.toLong() ?: 7500L
            val channels = args.getString("stallChannels")?.toInt() ?: 2
            val rate = args.getString("stallRate")?.toInt() ?: 48000
            require(channels in 1..2 && delayMs in 2500L..10000L && rate in setOf(44100,48000,96000))
            val config = Config(rate = rate, channels = channels)
            val origin = 123456L
            val input = java.util.concurrent.atomic.AtomicLong(origin)
            val block = FloatArray(rate / 100 * channels)
            Mic(context, config).use { mic ->
                mic.startBuffered(origin) { input.set(it) }
                Thread.sleep(500)
                var frame = origin
                fun saveTo(end: Long) {
                    while (frame < end) {
                        val n = mic.read(block, end)
                        check(n > 0 && n % channels == 0) { "Missing audio before $end at $frame" }
                        for (i in 0 until n) check(block[i].isFinite())
                        frame += n / channels
                    }
                    check(frame == end && mic.read(block, end) == 0)
                }
                val start = input.get()
                check(start > origin)
                saveTo(start)
                val before = SystemClock.elapsedRealtime()
                Thread.sleep(delayMs / 2)
                val mark = input.get()
                Thread.sleep(delayMs - delayMs / 2)
                val stop = input.get()
                val elapsed = SystemClock.elapsedRealtime() - before
                val recorded = (stop - start) * 1000 / rate
                check(mark > start && mark < stop)
                Thread.sleep(200)
                check(input.get() > stop)
                saveTo(mark)
                saveTo(stop)
                runner.sendStatus(2, Bundle().apply {
                    putString("stream", "\nPROREC_BUFFER hz=$rate channels=$channels stalled=$elapsed savedMs=$recorded mark=$mark stop=$stop actual=$frame\n")
                })
                check(recorded >= delayMs - 100)
            }
            val closed = input.get()
            Thread.sleep(100)
            check(input.get() == closed)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test fun delayedReaderRecoversBufferedAudioWithoutWritingFiles() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        check(Session.live.value == null && !Session.busy.value)
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.waitForIdleSync()
            val options = InstrumentationRegistry.getArguments()
            val delayMs = options.getString("stallMs")?.toLong() ?: 2500L
            require(delayMs in 2500L..12000L)
            val channels = options.getString("stallChannels")?.toInt() ?: 1
            require(channels in 1..2)
            val config = Config(rate = 48_000, channels = channels)
            Mic(context, config).use { mic ->
                mic.start()
                val block = FloatArray(config.rate / 100 * channels)
                fun drain(): Long {
                    var frames = 0L
                    val deadline = SystemClock.elapsedRealtime() + 2000L
                    while (true) {
                        val n = mic.read(block)
                        check(n >= 0)
                        if (n == 0) return frames
                        check(n % channels == 0)
                        frames += n / channels
                        check(SystemClock.elapsedRealtime() < deadline)
                    }
                }
                Thread.sleep(500)
                check(drain() > 0)
                val start = SystemClock.elapsedRealtime()
                Thread.sleep(delayMs)
                val stalled = SystemClock.elapsedRealtime() - start
                val captured = drain() * 1000 / config.rate
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("stream", "\nPROREC_STALL channels=$channels delayMs=$stalled capturedMs=$captured\n")
                })
                check(captured >= delayMs - 100) { "Saved only $captured ms after a $stalled ms reader stall" }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
