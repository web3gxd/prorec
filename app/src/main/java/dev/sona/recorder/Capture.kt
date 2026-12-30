package dev.sona.recorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock.elapsedRealtime
import android.os.SystemClock.elapsedRealtimeNanos
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.concurrent.thread
import kotlin.math.abs

class Capture : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var commands = CaptureCommands<Intent> { it.action }
    private var session = 0L
    private var running = false
    private var latestStartId = 0
    @Volatile private var stopping = false
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent != null && intent.getLongExtra("session", session) != session) {
            if (!running) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (running) {
            if (intent?.action == "start") {
                if (Session.live.value != null || stopping) Session.starting.value = false
            } else if (intent != null && !stopping) {
                val captured = Session.latestFrame
                intent.putExtra("boundary", captured)
                if (intent.action == "mark" && !intent.hasExtra("frame")) {
                    intent.putExtra("frame", captured)
                }
                // The worker needs the tap boundary before a slow notification binder call.
                commands.offer(intent)
                if (intent.action == "stop") startSaving()
            }
        } else if (intent?.action == "start" && !Session.busy.value) {
            Session.starting.value = true
            stopping = false
            val config = Session.config.value
            try {
                getSystemService(NotificationManager::class.java)!!.createNotificationChannel(
                    NotificationChannel("capture", "Запись", NotificationManager.IMPORTANCE_LOW).apply {
                        setSound(null, null)
                        enableVibration(false)
                    }
                )
                session = elapsedRealtimeNanos()
                commands = CaptureCommands { it.action }
                val initial = notification(false, 0)
                if (Build.VERSION.SDK_INT >= 30) {
                    startForeground(61, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } else startForeground(61, initial)
                Session.latestFrame = 0L
                running = true
                Session.status.value = ""
                thread(name = "prorec capture") { capture(config) }
            } catch (_: RuntimeException) {
                running = false
                Session.starting.value = false
                Session.status.value = "Не удалось открыть микрофон. Проверь разрешения"
                if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
            }
        } else {
            if (intent?.action == "start") Session.starting.value = false
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        if (running) {
            commands.offer(Intent("stop").putExtra("boundary", Session.latestFrame))
            startSaving()
        }
        Session.starting.value = false
        super.onDestroy()
    }

    private fun notification(paused: Boolean, durationMs: Long, saving: Boolean = false,
                             text: String = "", waiting: Boolean = false, marks: Int = 0): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun action(id: String, text: String, icon: Int): Notification.Action {
            val intent = Intent(this, Capture::class.java).setAction(id).putExtra("session", session)
            return Notification.Action.Builder(Icon.createWithResource(this, icon), text,
                PendingIntent.getService(this, session.hashCode(), intent, flags)).build()
        }
        val timer = !paused && !saving && !waiting
        val notice = Notification.Builder(this, "capture")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(when {
                saving -> "Сохраняю запись…"
                paused -> "Пауза  ·  ${clock(durationMs)}"
                waiting -> "Нет сигнала"
                else -> "Идёт запись"
            })
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(timer)
            .setWhen(System.currentTimeMillis() - durationMs).setUsesChronometer(timer)
        if (marks > 0) notice.setSubText("Метки · $marks")
        if (text.isNotBlank()) notice.setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        if (!saving) notice
            .addAction(action("mark", "Метка", android.R.drawable.ic_menu_add))
            .addAction(action(if (paused) "resume" else "pause", if (paused) "Продолжить" else "Пауза",
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause))
            .addAction(action("stop", "Стоп", android.R.drawable.ic_menu_save))
        if (Build.VERSION.SDK_INT >= 31) notice.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return notice.build()
    }

    private fun updateNotification(paused: Boolean, durationMs: Long, saving: Boolean = false,
                                   text: String = "", waiting: Boolean = false, marks: Int = 0) {
        val id = session
        main.post {
            if (id != session || destroyed || !running || stopping != saving) return@post
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return@post
            runCatching {
                getSystemService(NotificationManager::class.java)!!
                    .notify(61, notification(paused, durationMs, saving, text, waiting, marks))
            }
        }
    }

    // Serialize only the state transition with publication. Never hold this lock for I/O.
    private fun startSaving() {
        synchronized(this) {
            if (stopping) return
            stopping = true
            Session.busy.value = true
            Session.starting.value = false
            Session.live.value = null
            Session.status.value = "Сохраняю запись…"
        }
        updateNotification(false, 0, saving = true)
    }

    private fun capture(config: Config) {
        try {
            val wake = getSystemService(PowerManager::class.java)!!
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prorec:Capture")
            wake.setReferenceCounted(false)
            wake.acquire(30 * 60_000L)
            try {
                val recording = Recording(config, wake)
                var failure: String? = null
                try {
                    recording.record()
                } catch (e: Exception) {
                    failure = when (e) {
                        is SecurityException -> "Проверь доступ к микрофону"
                        is java.io.IOException -> "Ошибка записи на диск. Проверь свободное место"
                        else -> e.message ?: "Ошибка записи"
                    }
                }
                if (recording.opened) {
                    wake.acquire(60 * 60_000L)
                    Store.finish(this, recording.take)
                    recording.speech?.saveWhenReady()
                } else if (failure == null) {
                    Session.status.value = "Нет данных с микрофона"
                }
                if (failure != null) Session.status.value = failure
            } finally {
                if (wake.isHeld) wake.release()
            }
        } catch (e: Exception) {
            Session.status.value = "Не удалось завершить запись · " + (e.message ?: "ошибка хранения")
        } finally {
            main.post {
                Session.live.value = null
                Session.starting.value = false
                running = false
                if (!destroyed && stopSelfResult(latestStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
                Session.busy.value = false
            }
        }
    }

    private inner class Recording(private val config: Config, private val wake: PowerManager.WakeLock) {
        private val rate = config.rate
        private val channels = config.channels
        private var gain = config.gain
        var take = Store.newTake(config).copy(gains = listOf(Gain(0L, gain)))
            private set
        var opened = false
            private set
        var speech: LiveSpeech? = null
            private set
        private val mic = Mic(this@Capture, config)
        private var processor = runCatching { Processor(rate, channels, config.recipe) }.getOrNull()
        private val samples = FloatArray(rate / 100 * channels)
        private val bytes = ByteArray(samples.size * 4)
        private val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        private val signal = CaptureSignal(rate, channels)
        private val clock = CaptureClock(rate)
        private var paused = false
        private var resumeError = ""
        private var noticeText = ""
        private var noticePaused = false
        private var manualMarks = 0
        private var noticeMarks = 0
        private var clippedUntil = 0L
        private var outputClippedUntil = 0L
        private val quiet = QuietDetector(rate, channels)
        private val loss = InputLoss()
        private var routeId = 0
        private var wasMuted = false
        private var spaceWarning: String? = null
        private var lastData = 0L
        private var gapUntil = 0L
        private var invalidUntil = 0L

        private fun mark(label: String, frame: Long = signal.frames) {
            val marks = take.marks + Mark(frame, label, "auto")
            take = take.copy(marks = if (frame < (take.marks.lastOrNull()?.frame ?: 0L))
                marks.sortedBy { it.frame } else marks)
        }

        private fun flagGap(gap: CaptureClock.Gap) {
            mark("Возможный пропуск около ${gap.millis} мс", gap.frame)
            gapUntil = signal.frames + rate * 4
        }

        private fun reportRoute() {
            val device = mic.actual
            if (device != null && device.id != routeId) {
                clock.finish(lastData, signal.frames)?.let(::flagGap)
                clock.reset(signal.frames)
                quiet.reset(signal.frames)
                routeId = device.id
                val name = inputLabel(device)
                if (take.input.isNotBlank()) mark("Вход · $name")
                take = take.copy(input = name)
            }
            if (mic.muted != wasMuted) {
                wasMuted = mic.muted
                mark(if (wasMuted) "Android отключил микрофон" else "Звук восстановлен")
            }
            if (take.info != mic.info) take = take.copy(info = mic.info)
        }

        private fun openInput() {
            mic.startBuffered(signal.frames) { Session.latestFrame = it }
            reportRoute()
            clock.reset(signal.frames)
            quiet.reset(signal.frames)
            lastData = elapsedRealtime()
        }

        private fun command(intent: Intent) {
            when (intent.action) {
                "pause", "resume" -> {
                    // A second tap on the same button must not reopen a paused microphone.
                    if ((intent.action == "pause") == paused) return
                    resumeError = ""
                    if (paused && !stopping) {
                        try {
                            openInput()
                            paused = false
                        } catch (e: RuntimeException) {
                            mic.close()
                            resumeError = if (e is SecurityException) "Проверь доступ к микрофону"
                                else "Вход недоступен. Проверь микрофон и нажми «Продолжить»"
                        }
                    } else {
                        clock.finish(lastData, signal.frames)?.let(::flagGap)
                        mic.close()
                        Session.latestFrame = signal.frames
                        paused = true
                    }
                    signal.clearMeters()
                    quiet.reset(signal.frames)
                    clippedUntil = 0
                    outputClippedUntil = 0
                    invalidUntil = 0
                    loss.end(elapsedRealtime())
                }
                "mark" -> {
                    val kind = intent.getStringExtra("kind") ?: "note"
                    manualMarks++
                    val label = intent.getStringExtra("label").orEmpty().trim().ifBlank { "Метка $manualMarks" }
                    val at = intent.getLongExtra("frame", signal.frames).coerceIn(0L, signal.frames)
                    take = take.copy(marks = (take.marks + Mark(at, label, kind)).sortedBy { it.frame })
                }
                "gain" -> {
                    val value = intent.getFloatExtra("db", gain)
                    if (!value.isFinite()) return
                    val db = value.coerceIn(-24f, 24f)
                    if (db == gain) return
                    gain = db
                    val previous = take.gains
                    val same = previous.lastOrNull()?.frame == signal.frames
                    take = take.copy(gains = (if (same) previous.dropLast(1) else previous) + Gain(signal.frames, db))
                }
            }
        }

        private fun process(count: Int) {
            val frame = signal.frames
            val input = signal.input(samples, count)
            if (input >= INPUT_PEAK) {
                val at = frame + firstPeakFrame(samples, count, channels, input = true)
                if (at >= clippedUntil) mark("Пик на входе", at)
                clippedUntil = at + rate * 2
            }
            quiet.read(samples, count, frame, mic.muted)?.let { mark("Тишина", it) }
            processor?.let { dsp ->
                try {
                    dsp.process(samples, count, gain, config.protect)
                    if (signal.output(samples, count, input)) {
                        val at = frame + firstPeakFrame(samples, count, channels, input = false)
                        if (at >= outputClippedUntil) mark("Пик на выходе", at)
                        outputClippedUntil = at + rate * 2
                    }
                    val auto = dsp.autoDb
                    val prior = take.autos.lastOrNull()?.db ?: 0f
                    if (abs(auto - prior) >= 1f || prior != 0f && abs(auto) < .05f) {
                        take = take.copy(autos = take.autos + Gain(frame, if (abs(auto) < .05f) 0f else auto))
                    }
                } catch (_: Exception) {
                    processor = null
                    mark("Ошибка обработки · оригинал сохранён")
                }
            }
        }

        private fun write(output: FileOutputStream, n: Int, now: Long): Boolean {
            var saveNow = false
            check(n % channels == 0) { "Неполный аудиокадр" }
            if (loss.active) mark("Вход восстановлен · возможный пропуск ${loss.end(now)} мс")
            lastData = now
            // NaN or infinity from a driver must not poison the filters or the rest of the take.
            val bad = replaceInvalidSamples(samples, n)
            // Keep the clean client samples before processing the monitoring copy.
            if (output is Lecture.Output) output.append(samples, n) else {
                floats.position(0)
                floats.put(samples, 0, n)
                output.write(bytes, 0, n * 4)
            }
            speech?.submit(samples, n)
            if (bad >= 0) {
                if (signal.frames >= invalidUntil) {
                    mark("Сбой входа · неверные отсчёты", signal.frames + bad / channels)
                    saveNow = true
                }
                invalidUntil = signal.frames + 4L * rate
            }
            process(n)
            return saveNow
        }

        // A button describes the input at the tap, not the last block flushed to disk.
        // Consume only frames already captured then, even if the microphone kept running.
        private fun drain(output: FileOutputStream, until: Long) {
            while (signal.frames < until) {
                val n = mic.read(samples, until)
                if (n <= 0) break
                write(output, n, elapsedRealtime())
            }
        }

        private fun publish() {
            if (stopping) return
            take = take.copy(frames = signal.frames)
            val message = when {
                paused -> resumeError
                loss.active -> "Нет сигнала · восстанавливаем вход"
                mic.muted -> mic.warning
                take.frames < invalidUntil -> "Сбой входа · неверные отсчёты заменены тишиной"
                take.frames < clippedUntil -> "Перегруз на входе · снизь уровень на микрофоне"
                take.frames < outputClippedUntil -> "Пик выше 0 dBFS · снизь усиление"
                take.frames < gapUntil -> "Возможный пропуск · метка добавлена"
                spaceWarning != null -> spaceWarning.orEmpty()
                mic.warning.isNotEmpty() -> mic.warning
                quiet.active -> "Тишина"
                processor == null -> "Ошибка обработки · пишется оригинал"
                else -> ""
            }
            val live = Live(take, paused, signal.peak, signal.out, processor?.autoDb ?: 0f, gain, message,
                signal.wave(), signal.stereo())
            synchronized(this@Capture) {
                if (stopping) return
                Session.live.value = live
                Session.starting.value = false
            }
            signal.clearMeters()
            val text = message.ifBlank { take.input }
            if (noticePaused != paused || text != noticeText || noticeMarks != manualMarks) {
                noticePaused = paused
                noticeText = text
                noticeMarks = manualMarks
                updateNotification(paused, take.millis, text = text, waiting = loss.active, marks = manualMarks)
            }
        }

        private fun snapshot() {
            take = take.copy(frames = signal.frames, peaks = signal.overview())
        }

        fun record() {
            val journal = Executors.newSingleThreadExecutor()
            val schedule = CaptureJournal()
            try {
                val path = filesDir.absolutePath
                val disk = StatFs(path)
                check(disk.availableBytes > 32L * 1024 * 1024) { "Недостаточно места для записи" }
                // Finish synchronous storage setup before the microphone begins filling its buffer.
                Store.checkpoint(this@Capture, take)
                Store.openCapture(this@Capture, take).use { output ->
                    opened = true
                    speech = runCatching { startSpeech(this@Capture, take) }.getOrNull()
                    var pending: Future<*>? = null
                    var nextUi = 0L
                    var nextSave = 0L
                    var nextSpace = 0L
                    var renewAt = elapsedRealtime() + 10 * 60_000L
                    try {
                        if (stopping) return@use
                        openInput()
                        var nextRoute = elapsedRealtime() + 250
                        publish()
                        while (true) {
                            var intent = if (paused) commands.take() else commands.poll()
                            if (paused || elapsedRealtime() >= renewAt) {
                                wake.acquire(30 * 60_000L)
                                renewAt = elapsedRealtime() + 10 * 60_000L
                            }
                            var saveNow = paused
                            var remaining = 32
                            while (intent != null) {
                                if (!paused) drain(output, intent.getLongExtra("boundary", signal.frames))
                                if (intent.action == "stop") break
                                if (intent.action != "gain") saveNow = true
                                command(intent)
                                intent = if (--remaining > 0 || stopping) commands.poll() else null
                            }
                            if (intent?.action == "stop") break
                            if (paused) {
                                // No active microphone here. Persist even if the previous save was in flight.
                                publish()
                                pending?.get()
                                pending = null
                                snapshot()
                                output.fd.sync()
                                Store.checkpoint(this@Capture, take)
                                wake.release()
                                continue
                            }
                            val n = try {
                                // Drain the audio server before making any potentially slow routing queries.
                                var count = mic.read(samples)
                                if (count == 0 && elapsedRealtime() >= nextRoute) {
                                    mic.refresh()
                                    reportRoute()
                                    nextRoute = elapsedRealtime() + 250
                                    count = mic.read(samples)
                                }
                                count
                            } catch (e: RuntimeException) {
                                if (e is SecurityException) throw e
                                -1
                            }
                            val now = elapsedRealtime()
                            if (n > 0) {
                                if (write(output, n, now)) saveNow = true
                            } else if (n < 0 || now - lastData > 1500) {
                                if (loss.begin(now, lastData)) {
                                    clock.finish(lastData, signal.frames)?.let(::flagGap)
                                    mark("Потеря входа")
                                    saveNow = true
                                    publish()
                                }
                                mic.close()
                                check(!loss.expired(now)) { "Микрофон недоступен. Запись остановлена" }
                                Thread.sleep(150)
                                if (!stopping) runCatching { openInput() }.onFailure { if (it is SecurityException) throw it }
                            } else {
                                if (!loss.active && signal.frames > 0) {
                                    clock.observe(lastData, signal.frames)?.let {
                                        flagGap(it)
                                        saveNow = true
                                    }
                                }
                                Thread.sleep(4)
                            }
                            if (now >= nextSpace) {
                                disk.restat(path)
                                val space = CaptureSpace(config, disk.availableBytes, signal.frames)
                                spaceWarning = space.warning
                                check(space.canContinue) { "Запись остановлена. Заканчивается место" }
                                nextSpace = now + 3000
                            }
                            if (saveNow) nextSave = 0
                            if (now >= nextSave && pending?.isDone != false) {
                                pending?.get()
                                val state = if (schedule.needsSnapshot(take, now, saveNow)) {
                                    snapshot()
                                    take
                                } else null
                                pending = journal.submit {
                                    output.fd.sync()
                                    if (state != null) Store.checkpoint(this@Capture, state)
                                }
                                nextSave = now + 3000
                            }
                            if (saveNow || now >= nextUi) {
                                publish()
                                // The audio clock and waveform stay at full resolution with the screen off.
                                nextUi = now + if (Session.live.subscriptionCount.value == 0) 400L else 40L
                            }
                        }
                    } finally {
                        startSaving()
                        mic.close()
                        pending?.get()
                        output.fd.sync()
                    }
                }
            } finally {
                startSaving()
                mic.close()
                speech?.stop()
                journal.shutdown()
                clock.finish(lastData, signal.frames)?.let(::flagGap)
                snapshot()
            }
        }
    }
}
