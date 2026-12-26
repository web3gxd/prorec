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
    @Test fun delayedReaderRecoversTwoAndAHalfSecondsWithoutWritingAudio() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        check(Session.live.value == null && !Session.busy.value)
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.waitForIdleSync()
            val config = Config(rate = 48_000, channels = 1)
            Mic(context, config).use { mic ->
                mic.start()
                val block = FloatArray(config.rate / 100)
                fun drain(): Long {
                    var frames = 0L
                    val deadline = SystemClock.elapsedRealtime() + 2000L
                    while (true) {
                        val n = mic.read(block)
                        check(n >= 0)
                        if (n == 0) return frames
                        frames += n
                        check(SystemClock.elapsedRealtime() < deadline)
                    }
                }
                Thread.sleep(500)
                check(drain() > 0)
                val start = SystemClock.elapsedRealtime()
                Thread.sleep(2500)
                val stalled = SystemClock.elapsedRealtime() - start
                val captured = drain() * 1000 / config.rate
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("stream", "\nPROREC_STALL delayMs=$stalled capturedMs=$captured\n")
                })
                check(captured >= 2400) { "Saved only $captured ms after a $stalled ms reader stall" }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
