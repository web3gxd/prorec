package dev.sona.recorder

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlin.math.abs
import kotlin.math.sqrt
import org.json.JSONObject
import org.junit.Test

class CaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val root = File(context.filesDir, "takes")

    private fun report(message: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nPROREC_TEST $message\n") })
    }

    private fun awaitState(step: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < until) { "Timeout: $step" }
            Thread.sleep(25)
        }
    }

    private fun send(action: String, extras: Intent.() -> Unit = {}) {
        val intent = Intent(context, Capture::class.java).setAction(action).apply(extras)
        if (action == "start") context.startForegroundService(intent) else context.startService(intent)
    }

    private fun action(label: String, markerCount: Int? = null): PendingIntent {
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        var result: PendingIntent? = null
        awaitState("notification · $label · $markerCount") {
            val notice = manager.activeNotifications.firstOrNull { it.id == 61 }?.notification
            val count = notice?.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            result = notice?.actions?.firstOrNull { it.title.toString() == label }?.actionIntent
            result != null && (markerCount == null || count == "Метки · $markerCount")
        }
        return checkNotNull(result)
    }

    @Test fun recordBoth() {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        if (Build.VERSION.SDK_INT >= 33) {
            check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        }
        check(Session.live.value == null && !Session.busy.value)
        check(root.listFiles().orEmpty().none { File(it, "pending.json").exists() }) { "Pending take" }
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        instrumentation.waitForIdleSync()
        val previous = Session.config.value
        val status = Session.status.value
        try {
            awaitState("activity") { activity.hasWindowFocus() && !Session.busy.value }
            val oldStop = verify("WAV32", null)
            val second = verify("FLAC", oldStop)
            verify("WAV32", second, 2)
            // Exercise the real built-in fallback without needing a USB receiver.
            for (rate in listOf(44100, 96000)) {
                val config = Config(rate=rate, channels=2, deviceId=Int.MAX_VALUE, deviceName="USB · SONA test")
                Mic(context,config).use { mic ->
                    mic.start()
                    val samples=FloatArray(rate/50)
                    var total=0
                    awaitState("fallback at $rate") {
                        val count=mic.read(samples)
                        check(count>=0 && count%2==0)
                        total+=count
                        total>=rate
                    }
                    mic.refresh()
                    check(mic.actual?.type==android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC)
                    check(mic.warning.isNotEmpty())
                    report("Absent receiver · "+mic.info.replace("\n"," / "))
                }
            }
        } finally {
            Session.config.value = previous
            Session.status.value = status
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun verify(format: String, oldStop: PendingIntent?, channels: Int = 1): PendingIntent {
        check(Session.live.value == null && !Session.busy.value)
        val before = root.list().orEmpty().toSet()
        val config = Config(format = format, folder = "", channels = channels)
        val rate = config.rate
        Session.config.value = config
        var id: String? = null
        try {
            send("start")
            awaitState("microphone") { Session.live.value != null }
            val first = checkNotNull(Session.live.value).take
            check(first.config == config && first.id !in before && first.id.matches(Regex("[0-9_]{10,30}")))
            id = first.id
            val dir = File(root, id)
            check(dir.canonicalFile.parentFile == root.canonicalFile)
            awaitState("frames") { (Session.live.value?.take?.frames ?: 0L) >= rate }
            oldStop?.send() // A notification from an earlier take must never stop this recording.
            send("gain") { putExtra("db", -6f) }
            awaitState("gain") { Session.live.value?.gain == -6f }
            awaitState("waveform") {
                Session.live.value?.let { it.take.frames >= rate * 1.6 && it.wave.any { p -> p > 0f } } == true
            }
            val snapshot = checkNotNull(Session.live.value)
            if (channels == 1) check(snapshot.stereo == null)
            else {
                val stereo = checkNotNull(snapshot.stereo)
                check(snapshot.peak == maxOf(stereo.input.left, stereo.input.right))
                check(snapshot.out == maxOf(stereo.output.left, stereo.output.right))
                report("Stereo L=${stereo.input.left} R=${stereo.input.right} post L=${stereo.output.left} R=${stereo.output.right}")
            }
            val pause = action("Пауза")
            pause.send()
            awaitState("pause") { Session.live.value?.paused == true }
            val pausedAt = checkNotNull(Session.live.value).take.frames
            check(Session.live.value?.peak == 0f && Session.live.value?.out == 0f)
            if (channels == 2) {
                val zero = ChannelPeaks(0f, 0f)
                check(Session.live.value?.stereo == StereoPeaks(zero, zero))
            }
            val resume = action("Продолжить")
            pause.send()
            action("Метка").send()
            awaitState("manual mark while paused") { Session.live.value?.take?.manualCount == 1 }
            check(Session.live.value?.paused == true)
            check(Session.live.value?.take?.marks?.single { it.kind != "auto" }?.frame == pausedAt)
            action("Продолжить", 1)
            Thread.sleep(450)
            val prefix = if (format == "WAV32") {
                val wav = File(dir, "capture.wav.incomplete").readBytes()
                val header = AudioFiles.waveCaptureHeader(rate, channels, 0)
                check(wav.copyOf(header.size).contentEquals(header))
                wav.copyOfRange(header.size, wav.size)
            } else File(dir, "capture.f32").readBytes()
            check(prefix.size.toLong() == pausedAt * 4 * channels && Session.live.value?.take?.frames == pausedAt)
            check(Session.latestFrame == pausedAt)
            resume.send()
            resume.send()
            awaitState("resume") { (Session.live.value?.take?.frames ?: 0L) > pausedAt + rate / 3 }
            val tapped = Session.latestFrame
            check(tapped >= Session.live.value!!.take.frames - rate / 10)
            Thread.sleep(100) // simulates the time spent naming a live marker
            send("mark") { putExtra("kind", "sync"); putExtra("frame", tapped); putExtra("label", "Проверка prorec") }
            awaitState("mark") { Session.live.value?.take?.marks?.any { it.kind == "sync" } == true }
            send("mark") { putExtra("kind", "good"); putExtra("frame", pausedAt - 1000); putExtra("label", "Важная фраза") }
            awaitState("second segment") { (Session.live.value?.take?.frames ?: 0L) >= pausedAt + rate }
            val stop = action("Стоп", 3)
            stop.send()
            awaitState("save") { Session.live.value == null && !Session.busy.value }

            val meta = File(dir, "take.json")
            val take = Take.parse(JSONObject(meta.readText()))
            check(take.id == id && take.config.format == format && take.config.folder.isEmpty())
            check(take.config.channels == channels)
            check(take.manualCount == 3 && take.marks.single { it.kind == "note" }.frame == pausedAt)
            check(take.peaks.isNotEmpty() && take.peaks.all { it in 0f..1f })
            check(take.input.isNotBlank() && take.info.isNotBlank())
            val gain = take.gains.single { it.db == -6f }
            val mark = take.marks.single { it.kind == "sync" }
            check(take.marks.single { it.kind == "good" }.frame == pausedAt - 1000)
            check(take.marks == take.marks.sortedBy { it.frame })
            check(gain.frame in 1 until pausedAt && mark.frame in (pausedAt + 1) until take.frames)
            check(mark.frame == tapped && mark.label == "Проверка prorec")
            val audio = File(dir, take.basename + "." + take.ext)
            val decoded = File.createTempFile("check-", ".f32", dir)
            try {
                AudioFiles.decode(audio, decoded)
                check(decoded.length() == 4L * take.frames * channels)
                val source = ByteBuffer.wrap(prefix).order(LITTLE_ENDIAN).asFloatBuffer()
                val actual = ByteBuffer.wrap(decoded.readBytes()).order(LITTLE_ENDIAN).asFloatBuffer()
                val tolerance = if (format == "WAV32") 0f else 2f / 8388608
                var peak = 0f
                var power = 0.0
                while (actual.hasRemaining()) {
                    val sample = actual.get()
                    check(sample.isFinite())
                    if (source.hasRemaining()) check(abs(sample - source.get()) <= tolerance) { "Source changed" }
                    peak = maxOf(peak, abs(sample))
                    power += sample.toDouble() * sample
                }
                check(peak > 0f && power > 0.0)
                report("$format Hz=$rate channels=$channels frames=${take.frames} gainAt=${gain.frame} pausedAt=$pausedAt " +
                    "markAt=${mark.frame} bytes=${audio.length()} peak=$peak rms=${sqrt(power / take.frames / channels)} " +
                    take.info.replace("\n", " / "))
            } finally {
                decoded.delete()
            }
            check(audio.delete() && meta.delete() && dir.delete()) { "Test cleanup failed" }
            Session.revision.value++
            return stop
        } catch (e: Throwable) {
            if (id != null && Session.live.value?.take?.id == id) {
                send("stop")
                awaitState("abort") { Session.live.value == null && !Session.busy.value }
            }
            report("FAILED $format testId=${id ?: "none"}")
            throw e
        }
    }
}
