package dev.sona.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlin.math.abs

class Capture : Service() {
    private val commands = LinkedBlockingQueue<Intent>()
    private var running = false
    private var latestStartId = 0
    @Volatile private var stopping = false
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (running) {
            if (intent?.action == "start") {
                if (Session.live.value != null || stopping) Session.starting.value = false
            } else if (intent != null && !stopping) {
                if (intent.action == "stop") stopping = true
                commands.offer(intent)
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
                foreground(false, 0)
                running = true
                Session.status.value = ""
                commands.clear()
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
        Session.starting.value = false
        commands.offer(Intent("stop"))
        super.onDestroy()
    }

    private fun foreground(paused: Boolean, durationMs: Long, saving: Boolean = false) {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun action(id: String, text: String, icon: Int): Notification.Action {
            val intent = Intent(this, Capture::class.java).setAction(id)
            return Notification.Action.Builder(Icon.createWithResource(this, icon), text,
                PendingIntent.getService(this, 0, intent, flags)).build()
        }
        val notice = Notification.Builder(this, "capture")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(when {
                saving -> "Сохраняю запись…"
                paused -> "Запись на паузе"
                else -> "Идёт запись"
            })
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(!paused && !saving)
            .setWhen(System.currentTimeMillis() - durationMs).setUsesChronometer(!paused && !saving)
        if (!saving) notice
            .addAction(action("mark", "Метка", android.R.drawable.ic_menu_add))
            .addAction(action("pause", if (paused) "Продолжить" else "Пауза",
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause))
            .addAction(action("stop", "Стоп", android.R.drawable.ic_menu_save))
        if (Build.VERSION.SDK_INT >= 31) notice.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        startForeground(61, notice.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    private fun capture(config: Config) {
        var wake: PowerManager.WakeLock? = null
        try {
            wake = getSystemService(PowerManager::class.java)!!.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prorec:Capture")
            wake.acquire()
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
            stopping = true
            Session.busy.value = true
            Session.starting.value = false
            Session.live.value = null
            if (recording.take.frames > 0) {
                if (!destroyed) runCatching { foreground(false, 0, saving = true) }
                if (!wake.isHeld) wake.acquire()
                Store.finish(this, recording.take)
            } else if (failure == null) {
                Session.status.value = "Нет данных с микрофона"
            }
            if (failure != null) Session.status.value = failure
        } catch (e: Exception) {
            Session.status.value = "Не удалось завершить запись · " + (e.message ?: "ошибка хранения")
        } finally {
            runCatching { if (wake?.isHeld == true) wake.release() }
            Handler(Looper.getMainLooper()).post {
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
        private val mic = Mic(this@Capture, config)
        private var processor = runCatching { Processor(rate, channels, config.recipe) }.getOrNull()
        private val samples = FloatArray(rate / 100 * channels)
        private val bytes = ByteArray(samples.size * 4)
        private val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        private val wave = ArrayDeque<Float>(140)
        private val overview = ArrayList<Float>(2048)
        private var span = rate / 10L
        private var bin = 0f
        private var peak = 0f
        private var out = 0f
        private var paused = false
        private var clippedUntil = 0L
        private var outputClippedUntil = 0L
        private var lastSound = 0L
        private var silence = false
        private var lostSince = 0L
        private var routeId = 0
        private var wasMuted = false
        private var lowSpace = false
        private var lastData = 0L

        private fun mark(label: String, kind: String = "auto") {
            take = take.copy(marks = take.marks + Mark(take.frames, label, kind))
        }

        private fun reportRoute() {
            val device = mic.actual
            if (device != null && device.id != routeId) {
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
            mic.start()
            reportRoute()
            lastData = elapsedRealtime()
        }

        private fun command(intent: Intent) {
            when (intent.action) {
                "pause" -> {
                    if (paused) {
                        wake.acquire()
                        openInput()
                    } else {
                        mic.close()
                        wake.release()
                    }
                    paused = !paused
                    peak = 0f
                    out = 0f
                    lostSince = 0
                    foreground(paused, take.frames * 1000 / rate)
                }
                "mark" -> {
                    val kind = intent.getStringExtra("kind") ?: "note"
                    val label = intent.getStringExtra("label").orEmpty().trim()
                        .ifBlank { "Метка " + (take.marks.count { it.kind != "auto" } + 1) }
                    val at = intent.getLongExtra("frame", take.frames).coerceIn(0L, take.frames)
                    take = take.copy(marks = (take.marks + Mark(at, label, kind)).sortedBy { it.frame })
                }
                "gain" -> {
                    val db = intent.getFloatExtra("db", gain)
                    if (!db.isFinite() || db == gain) return
                    gain = db
                    val previous = take.gains
                    val same = previous.lastOrNull()?.frame == take.frames
                    take = take.copy(gains = (if (same) previous.dropLast(1) else previous) + Gain(take.frames, db))
                }
            }
        }

        private fun process(count: Int) {
            var input = 0f
            for (i in 0 until count) input = maxOf(input, abs(samples[i]))
            peak = maxOf(peak, input)
            val frame = take.frames
            if (input >= .999f) {
                if (frame >= clippedUntil) mark("Пик на входе")
                clippedUntil = frame + rate * 2
            }
            if (input > .00056f || mic.muted) lastSound = frame
            val quiet = frame - lastSound > 3L * rate
            if (quiet && !silence) mark("Тишина")
            silence = quiet
            bin = maxOf(input.coerceAtMost(1f), bin)
            if (frame + count / channels >= (overview.size + 1) * span) {
                overview.add(bin)
                bin = 0f
                if (overview.size == 2048) {
                    for (i in 0 until 1024) overview[i] = maxOf(overview[2 * i], overview[2 * i + 1])
                    overview.subList(1024, 2048).clear()
                    span *= 2
                }
            }
            processor?.let { dsp ->
                try {
                    dsp.process(samples, count, gain, config.protect)
                    for (i in 0 until count) out = maxOf(out, abs(samples[i]))
                    if (out > 1f && input < .999f) {
                        if (frame >= outputClippedUntil) mark("Пик на выходе")
                        outputClippedUntil = frame + rate * 2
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
            take = take.copy(frames = frame + count / channels)
        }

        private fun publish() {
            if (!paused) {
                if (wave.size == 140) wave.removeFirst()
                wave.addLast(peak.coerceIn(0f, 1f))
            }
            val message = when {
                lostSince != 0L -> "Нет сигнала · восстанавливаем вход"
                lowSpace -> "Заканчивается место на телефоне"
                take.frames < clippedUntil -> "Перегруз на входе · снизь уровень на микрофоне"
                take.frames < outputClippedUntil -> "Пик выше 0 dBFS · снизь усиление"
                mic.warning.isNotEmpty() -> mic.warning
                silence -> "Тишина"
                processor == null -> "Ошибка обработки · пишется оригинал"
                else -> ""
            }
            Session.live.value = Live(take, paused, peak, out, processor?.autoDb ?: 0f, gain, message, wave.toList())
            peak = 0f
            out = 0f
        }

        private fun snapshot() {
            take = take.copy(peaks = if (take.frames > overview.size * span) overview + bin else overview.toList())
        }

        fun record() {
            val file = Store.raw(this@Capture, take.id)
            val journal = Executors.newSingleThreadExecutor()
            var pending: Future<*>? = null
            try {
                check(filesDir.usableSpace > 32L * 1024 * 1024) { "Недостаточно места для записи" }
                openInput()
                Store.checkpoint(this@Capture, take)
                publish()
                Session.starting.value = false
                FileOutputStream(file).use { output ->
                    var nextUi = 0L
                    var nextRoute = 0L
                    var nextSave = 0L
                    while (!destroyed) {
                        var intent = if (paused) commands.take() else commands.poll()
                        var saveNow = paused && intent != null
                        while (intent != null) {
                            if (intent.action == "stop") break
                            if (intent.action != "gain") saveNow = true
                            command(intent)
                            intent = commands.poll()
                        }
                        if (intent?.action == "stop") break
                        val now = elapsedRealtime()
                        if (!paused) {
                            if (now >= nextRoute) {
                                mic.refresh()
                                reportRoute()
                                nextRoute = now + 250
                            }
                            val n = mic.read(samples)
                            if (n > 0) {
                                check(n % channels == 0) { "Неполный аудиокадр" }
                                if (lostSince != 0L) {
                                    mark("Вход восстановлен · возможный пропуск ${now - lostSince} мс")
                                    lostSince = 0
                                }
                                lastData = now
                                // Preserve the exact client samples before processing the monitoring copy.
                                floats.position(0)
                                floats.put(samples, 0, n)
                                output.write(bytes, 0, n * 4)
                                process(n)
                            } else if (n < 0 || now - lastData > 1500) {
                                if (lostSince == 0L) {
                                    lostSince = lastData
                                    mark("Потеря входа")
                                }
                                publish()
                                mic.close()
                                check(now - lostSince < 8000) { "Микрофон недоступен. Запись остановлена" }
                                Thread.sleep(150)
                                runCatching { openInput() }.onFailure { if (it is SecurityException) throw it }
                            } else Thread.sleep(3)
                        }
                        if (saveNow || now >= nextSave) {
                            // The source stays on disk until even a full-size WAV fallback has finished.
                            val free = filesDir.usableSpace - take.frames * channels * 4L
                            lowSpace = free < 128L * 1024 * 1024
                            check(free > 16L * 1024 * 1024) { "Запись остановлена. Заканчивается место" }
                            if (pending?.isDone != false) {
                                pending?.get()
                                snapshot()
                                val state = take
                                pending = journal.submit {
                                    output.fd.sync()
                                    Store.checkpoint(this@Capture, state)
                                }
                                nextSave = now + 3000
                            }
                        }
                        if (saveNow || now >= nextUi) {
                            publish()
                            nextUi = now + 40
                        }
                    }
                    pending?.get()
                    output.fd.sync()
                }
            } finally {
                mic.close()
                journal.shutdown()
                runCatching { pending?.get() }
                snapshot()
            }
        }
    }
}
