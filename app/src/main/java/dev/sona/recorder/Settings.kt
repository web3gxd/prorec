package dev.sona.recorder

import android.content.Context
import android.app.NotificationManager
import android.provider.Settings as AndroidSettings
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder.AudioSource
import android.net.Uri
import androidx.core.net.toUri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.roundToInt

private val sources = linkedMapOf(
    AudioSource.UNPROCESSED to ("Минимум обработки" to "UNPROCESSED · запрос исходного сигнала"),
    AudioSource.VOICE_RECOGNITION to ("Для речи" to "VOICE_RECOGNITION · обработка зависит от устройства"),
    AudioSource.MIC to ("Стандартный" to "MIC · настройка производителя"),
    AudioSource.CAMCORDER to ("Камера" to "CAMCORDER · звук при съёмке видео")
)

@Composable
internal fun Caption(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Label(text: String) {
    Text(text, color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Choice(title: String, description: String, selected: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(if (selected) 24.dp else 15.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceContainer
    ) {
        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = choose)
            .padding(horizontal = 16.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                if (description.isNotEmpty()) Caption(description)
            }
            RadioButton(selected, onClick = null)
        }
    }
}

@Composable
internal fun Segments(items: List<String>, index: Int, choose: (Int) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val minWidth = 48.dp + 8.dp * items.maxOf { it.length } * LocalDensity.current.fontScale
    if (maxWidth < minWidth * items.size) {
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items.forEachIndexed { i, label -> Choice(label, "", i == index) { choose(i) } }
        }
        return@BoxWithConstraints
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        items.forEachIndexed { i, label ->
            SegmentedButton(
                selected = i == index, onClick = { choose(i) },
                shape = SegmentedButtonDefaults.itemShape(i, items.size)
            ) { Text(label, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun InputOptions(c: Config, change: (Config) -> Unit) {
    val ctx = LocalContext.current
    val audio = remember { ctx.getSystemService(AudioManager::class.java)!! }
    var devices by remember { mutableStateOf(inputs(ctx)) }
    DisposableEffect(audio) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { devices = inputs(ctx) }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { devices = inputs(ctx) }
        }
        audio.registerAudioDeviceCallback(callback, null)
        onDispose { audio.unregisterAudioDeviceCallback(callback) }
    }
    val selection = remember(c.deviceId, c.deviceName, c.duplicateDeviceName) {
        InputSelection(c.deviceId, c.deviceName, c.duplicateDeviceName)
    }
    val selected = remember(selection, devices) { selection.select(devices.map { it.asPort() }) }
    val groups = remember(devices) { devices.groupBy { inputLabel(it) } }
    Label("Устройство")
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Choice("Автоматически", "Вход выбирает Android", c.deviceId == 0) {
            change(c.copy(deviceId = 0, deviceName = "", duplicateDeviceName = false))
        }
        devices.forEach { device ->
            val name = inputLabel(device)
            val peers = groups[name].orEmpty()
            val title = if (peers.size > 1) "$name · вход ${peers.indexOf(device) + 1}" else name
            val profile = remember(device) { inputCapabilities(device.channelCounts, device.sampleRates) }
            val detail = if (profile.isNotBlank()) "Android · $profile" else when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Микрофон телефона"
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "Внешний цифровой вход"
                else -> "Внешний микрофон"
            }
            Choice(title, detail, selected == device.id) {
                change(c.copy(deviceId = device.id, deviceName = name, duplicateDeviceName = peers.size > 1))
            }
        }
    }
    if (c.deviceId != 0 && selected == null) {
        Text(if (selection.ambiguous) "Есть похожие входы. Выбери нужный ещё раз."
            else "Выбранный вход отключён. При записи попробуем встроенный микрофон.",
            color = MaterialTheme.colorScheme.error)
    }
    Label("Режим Android")
    val raw = remember { audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED).toBoolean() }
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        sources.forEach { (id, option) ->
            val note = if (id == AudioSource.UNPROCESSED && !raw)
                "UNPROCESSED не заявлен. Запросим VOICE_RECOGNITION." else option.second
            Choice(option.first, note, c.source == id) { change(c.copy(source = id)) }
        }
    }
    Caption("В списке указаны режимы, которые сообщает Android. Фактический формат виден в проверке входа и сведениях о дубле. Gain в prorec цифровой. Если клиппинг уже на входе, снизь чувствительность на приёмнике или отодвинь микрофон.")
}

@Composable
private fun FormatOptions(c: Config, change: (Config) -> Unit) {
    Label("Исходник")
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        formats.forEach { (format, title) ->
            val note = when (format) {
                Lecture.FORMAT -> "48 кбит/с · моно · около 24 МБ/ч"
                "WAV32" -> "Максимальный запас при обработке"
                "FLAC" -> "24 бита · 44,1 или 48 кГц"
                "WAV24" -> "24-битный PCM для монтажа"
                else -> "16-битный PCM для совместимости"
            }
            Choice(title, note, c.format == format) {
                if (format == Lecture.FORMAT) change(c.copy(format = format, rate = Lecture.RATE, channels = 1))
                else change(c.copy(format = format, rate = if (format == "FLAC") minOf(48000, c.rate) else c.rate))
            }
        }
    }
    if (c.format == Lecture.FORMAT) {
        Caption("Для длинных разговоров и лекций. Запись сразу в Opus с потерями · 48 кГц · моно. Два часа займут около 48 МБ.")
        return
    }
    Label("Частота дискретизации, кГц")
    val rates = if (c.format == "FLAC") listOf(44100, 48000) else listOf(44100, 48000, 96000)
    Segments(rates.map { if (it == 44100) "44,1" else (it / 1000).toString() }, rates.indexOf(c.rate)) {
        change(c.copy(rate = rates[it]))
    }
    Label("Каналы")
    Segments(listOf("Моно", "Стерео"), c.channels - 1) { change(c.copy(channels = it + 1)) }
    val bytes = when (c.format) { "WAV32" -> 4; "WAV16" -> 2; else -> 3 }
    val mb = (c.rate * c.channels * bytes * 3600.0 / 1e6).roundToInt()
    val size = if (c.format == "FLAC") "До сжатия около $mb МБ/ч" else "Около $mb МБ/ч"
    val space = if (c.format == "WAV32") "Запись ведётся сразу в WAV." else "На время кодирования нужна дополнительная память."
    Caption("$size. $space Разрядность, частота и стерео на входе зависят от микрофона.")
}

private fun folderLabel(ctx: Context, tree: Uri, checkWritable: Boolean): String {
    val id = DocumentsContract.getTreeDocumentId(tree)
    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_FLAGS)
    return checkNotNull(ctx.contentResolver.query(uri, columns, null, null, null)).use {
        check(it.moveToFirst())
        if (checkWritable) check(it.getInt(1) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0)
        if (tree.authority == "com.android.externalstorage.documents" && id.startsWith("primary:"))
            "На телефоне · " + id.substringAfter(':')
        else it.getString(0) ?: "Выбранная папка"
    }
}

@Composable
private fun Storage(c: Config) {
    val ctx = LocalContext.current.applicationContext
    val busy by Session.busy.collectAsState()
    val live by Session.live.collectAsState()
    var note by remember { mutableStateOf("") }
    val location by produceState("Проверяем доступ…", c.folder) {
        value = if (c.folder.isBlank()) "В приложении prorec" else withContext(Dispatchers.IO) {
            runCatching { folderLabel(ctx, c.folder.toUri(), true) }.getOrElse { "Папка недоступна" }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && Session.busy.compareAndSet(false, true)) {
            note = "Проверяем папку…"
            Session.tasks.launch {
                try {
                    ctx.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                    folderLabel(ctx, uri, true)
                    withContext(Dispatchers.Main) {
                        setConfig(ctx, Session.config.value.copy(folder = uri.toString()))
                        note = "Ищем записи prorec…"
                    }
                    var skipped = 0
                    val count = Store.importFolder(ctx, uri.toString()) { skipped = it }
                    note = buildString {
                        append(if (count > 0) "Добавлено или переподключено · $count" else "Папка подключена")
                        if (skipped > 0) append("\nПропущено · $skipped. Проверь аудио и файлы настроек рядом с ним.")
                    }
                } catch (_: Exception) {
                    note = "Нет доступа к папке. Проверь подключение или выбери другую."
                } finally {
                    Session.busy.value = false
                }
            }
        }
    }
    Label("Место сохранения")
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Glyph("folder-open", 24, MaterialTheme.colorScheme.primary)
                Text(location, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            Caption(if (c.folder.isEmpty()) "Локальные записи удалятся вместе с приложением."
                else "Рядом с аудио сохраняются метки и настройки обработки в .prorec.json.")
            if (note.isNotBlank()) Caption(note)
            val enabled = !busy && live == null
            FilledTonalButton(onClick = {
                try { picker.launch(c.folder.takeIf { it.isNotBlank() }?.let(Uri::parse)) }
                catch (_: android.content.ActivityNotFoundException) {
                    note = "В Android нет доступного приложения для выбора папки"
                }
            },
                enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Выбрать папку") }
            if (c.folder.isNotEmpty()) TextButton(
                onClick = { setConfig(ctx, c.copy(folder = "")); note = "" }, enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Новые записи хранить в prorec") }
        }
    }
}

@Composable
private fun PalettePicker(appearance: Appearance, change: (Appearance) -> Unit) {
    val palette = LocalRecorderPalette.current
    val system = palette.system ?: return
    Label("Палитра")
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val stack = maxWidth < 222.dp * LocalDensity.current.fontScale + 32.dp
        @Composable
        fun PaletteOption(modifier: Modifier, name: String, preview: ColorScheme, sync: Boolean) {
            val selected = sync == appearance.systemColors
            val colors = MaterialTheme.colorScheme
            val fill = if (selected) colors.primaryContainer else colors.surfaceContainer
            val shape = RoundedCornerShape(22.dp)
            Column(
                modifier.clip(shape).background(fill)
                    .selectable(selected, role = Role.RadioButton) {
                        if (!selected) change(appearance.copy(systemColors = sync))
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Canvas(Modifier.size(56.dp, 24.dp)) {
                        val radius = size.height / 2
                        fun swatch(x: Float, color: Color) {
                            val center = Offset(x, radius)
                            drawCircle(fill, radius + 1.5.dp.toPx(), center)
                            drawCircle(color, radius, center)
                        }
                        swatch(radius, preview.primary)
                        swatch(size.width / 2, preview.secondary)
                        swatch(size.width - radius, preview.tertiary)
                    }
                    RadioButton(selected, onClick = null)
                }
                Text(name, color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                    fontWeight = FontWeight.Medium, fontSize = 15.sp)
            }
        }
        if (stack) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PaletteOption(Modifier.fillMaxWidth(), "Фиолетовая", palette.purple, false)
                PaletteOption(Modifier.fillMaxWidth(), "Системная", system, true)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PaletteOption(Modifier.weight(1f), "Фиолетовая", palette.purple, false)
                PaletteOption(Modifier.weight(1f), "Системная", system, true)
            }
        }
    }
    Caption("Системная палитра повторяет цвета Material You из настроек Android.")
}

@Composable
internal fun Settings(c: Config, section: String, appearance: Appearance, theme: (Appearance) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var expanded by remember(section) { mutableStateOf(section) }
    val change: (Config) -> Unit = { setConfig(ctx, it) }
    val title = when (section) { "input" -> "Микрофон"; "format" -> "Формат записи"; else -> "Настройки" }
    Sheet(title, close) {
        if (section == "settings") {
            Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer) {
                Column {
                    for (id in listOf("input", "format")) {
                        val mic = id == "input"
                        Row(Modifier.fillMaxWidth().clickable { expanded = if (expanded == id) "" else id }.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Glyph(if (mic) "microphone-3" else "high-quality", 24, colors.primary)
                            Column(Modifier.weight(1f)) {
                                Text(if (mic) "Микрофон" else "Формат записи", fontWeight = FontWeight.Medium)
                                Caption(if (mic) (c.deviceName.ifBlank { "Авто" }) + " · " + sources[c.source]?.first
                                    else "${c.short()} · ${c.hz()} · ${c.channel()}")
                            }
                            Glyph(if (expanded == id) "alt-arrow-up" else "alt-arrow-down", 20)
                        }
                    }
                }
            }
        }
        if (expanded == "input") InputOptions(c, change)
        if (expanded == "format") FormatOptions(c, change)
        if (section != "settings") {
            Button(close, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Готово") }
        } else {
            val enabled = !c.recipe.bypass
            Row(Modifier.fillMaxWidth().toggleable(c.protect && enabled, enabled = enabled, role = Role.Switch) {
                change(c.copy(protect = it))
            }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Glyph("shield-check", 25, colors.primary)
                Column(Modifier.weight(1f)) {
                    Text("Автозащита", fontWeight = FontWeight.Medium)
                    Caption(if (enabled) "Снижает усиление при повторных перегрузах после обработки."
                        else "В пресете «Оригинал» защита выключена.")
                }
                Switch(checked = enabled && c.protect, onCheckedChange = null, enabled = enabled)
            }
            Storage(c)
            NotificationAccess()
            SpeechSettings()
            Label("Тема")
            Segments(listOf("Система", "Светлая", "Тёмная"), appearance.mode) {
                theme(appearance.copy(mode = it))
            }
            PalettePicker(appearance, theme)
            val links = LocalUriHandler.current
            var linkError by remember { mutableStateOf(false) }
            fun follow(url: String) { linkError = runCatching { links.openUri(url) }.isFailure }
            Caption("Иконки Solar от 480 Design. Адаптированы для Android и перекрашены под тему.")
            Row {
                TextButton({ follow("https://icon-sets.iconify.design/solar/") }) { Text("Solar") }
                TextButton({ follow("https://creativecommons.org/licenses/by/4.0/") }) { Text("CC BY 4.0") }
            }
            if (linkError) Caption("Не удалось открыть ссылку. Проверь, установлен ли браузер.")
        }
    }
}

private fun Context.openPermissions(notifications: Boolean = false): Boolean {
    val intent = if (notifications) Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName)
    else Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    return runCatching { startActivity(intent) }.isSuccess
}

@Composable
internal fun MicAccessDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Доступ к микрофону") },
        text = { Text("Открой «Разрешения» → «Микрофон» в настройках prorec. После возврата нажми кнопку ещё раз.") },
        confirmButton = {
            TextButton({
                if (!ctx.openPermissions()) Session.status.value = "Открой настройки prorec вручную"
                close()
            }) { Text("Настройки") }
        },
        dismissButton = { TextButton(close) { Text("Закрыть") } }
    )
}

@Composable
private fun NotificationAccess() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var blocked by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val manager = ctx.getSystemService(NotificationManager::class.java) ?: return@repeatOnLifecycle
            val asked = ctx.getSharedPreferences("sona", 0).getBoolean("asked", false)
            blocked = (android.os.Build.VERSION.SDK_INT < 33 || asked) && (!manager.areNotificationsEnabled() ||
                manager.getNotificationChannel("capture")?.importance == NotificationManager.IMPORTANCE_NONE)
        }
    }
    if (!blocked) return
    Caption(if (error) "Включи уведомления в системных настройках prorec."
        else "Чтобы ставить метки и управлять записью из шторки, разреши уведомления prorec.")
    FilledTonalButton({ error = !ctx.openPermissions(notifications = true) }, Modifier.fillMaxWidth()) {
        Text("Настроить уведомления")
    }
}

private data class Probe(
    val input: String = "Подключаем микрофон…",
    val info: String = "",
    val warning: String = "",
    val seconds: Float = 0f,
    val peak: Float = 0f,
    val maximum: Float = 0f,
    val processed: Float = 0f,
    val complete: Boolean = false,
    val stereo: ChannelPeaks? = null
)

private suspend fun measure(ctx: Context, c: Config, report: (Probe) -> Unit) = withContext(Dispatchers.IO) {
    val active = c.recipe.chain.filterNot { it in c.recipe.disabled }
    // Measure before the final limiter and automatic trim, so they cannot mask excess gain.
    val chain = if (active.lastOrNull() == Effect.LIMIT) active.dropLast(1) else active
    val dsp = Processor(c.rate, c.channels, c.recipe.copy(chain = chain))
    val samples = FloatArray(c.rate / 100 * c.channels)
    Mic(ctx, c).use { mic ->
        mic.start()
        val started = SystemClock.elapsedRealtime()
        var refresh = started
        var lastUi = started
        var route = 0
        val meter = CaptureSignal(c.rate, c.channels)
        var left = 0f
        var right = 0f
        var maximum = 0f
        var processed = 0f
        var frames = 0
        while (frames < c.rate * 5) {
            ensureActive()
            val now = SystemClock.elapsedRealtime()
            check(now - started < 9000)
            if (now >= refresh) {
                mic.refresh()
                refresh = now + 250
                val id = mic.actual?.id ?: 0
                if (route != 0 && id != 0 && id != route || mic.muted) {
                    report(Probe(warning = if (mic.muted) mic.warning else "Вход изменился. Повтори проверку.", complete = true, input = "Проверка прервана"))
                    return@withContext
                }
                if (id != 0) route = id
            }
            val count = mic.read(samples)
            check(count >= 0)
            if (count == 0) { delay(4); continue }
            if (replaceInvalidSamples(samples, count) >= 0) {
                report(Probe(input = "Проверка прервана", warning = "Некорректный сигнал. Повтори проверку.", complete = true))
                return@withContext
            }
            maximum = maxOf(meter.input(samples, count), maximum)
            dsp.process(samples, count, 0f, false)
            for (i in 0 until count) processed = maxOf(processed, abs(samples[i]))
            frames += count / c.channels
            val done = frames >= c.rate * 5
            if (now - lastUi >= 50 || done) {
                val stereo = meter.stereo()?.input?.let {
                    left = maxOf(left, it.left)
                    right = maxOf(right, it.right)
                    if (done) ChannelPeaks(left, right) else it
                }
                report(Probe(mic.actual?.let(::inputLabel) ?: "Вход Android", mic.info, mic.warning,
                    frames.toFloat() / c.rate, if (done) maximum else meter.peak, maximum, processed, done, stereo))
                lastUi = now
                meter.clearMeters()
            }
        }
    }
}

@Composable
fun TestInput(c: Config, close: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var run by remember { mutableIntStateOf(0) }
    var probe by remember(run) { mutableStateOf(Probe()) }
    LaunchedEffect(owner, run, c) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (probe.complete) return@repeatOnLifecycle
            probe = Probe()
            try {
                measure(ctx, c) { probe = it }
            } catch (e: CancellationException) {
                if (!probe.complete) probe = Probe("Проверка прервана", warning = "Возобнови проверку вручную.", complete = true)
                throw e
            } catch (_: Exception) {
                probe = Probe("Проверка прервана", warning = "Нет сигнала. Проверь микрофон и формат.", complete = true)
            }
        }
    }
    val p = probe
    val colors = MaterialTheme.colorScheme
    val advice = if (p.complete) c.recipe.gainAdvice(p.maximum, p.processed) else null
    val reason = when {
        p.warning.isNotBlank() -> p.warning
        p.maximum >= INPUT_PEAK -> "Перегруз на входе. Отодвинь микрофон или снизь уровень на приёмнике."
        c.recipe.bypass -> "Оригинал · gain выключен"
        !p.complete -> "Скажи несколько слов обычным голосом, затем чуть громче."
        advice == null -> "Слишком тихо для оценки. Поднеси микрофон ближе."
        else -> ""
    }
    Sheet("Проверка микрофона", close) {
        Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Glyph("microphone-3-bold", 26, colors.primary)
                    Text(p.input, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (p.complete) "Готово" else "${(5 - p.seconds.toInt()).coerceAtLeast(1)} с", color = colors.primary)
                }
                Meter(if (p.complete) "Пик" else "Вход", p.peak, (p.seconds * c.rate).toLong(),
                    stereo = p.stereo)
                if (!p.complete) LinearProgressIndicator(progress = { (p.seconds / 5).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                if (p.info.isNotBlank()) Caption(p.info)
            }
        }
        if (reason.isNotEmpty()) Text(reason, color = if (p.warning.isNotEmpty() || p.maximum >= INPUT_PEAK) colors.error else colors.onSurface)
        else if (advice != null) {
            val suggested = advice.gain
            val expected = "%.1f".format(java.util.Locale.forLanguageTag("ru"), advice.expected)
            Text("Усиление " + gainText(suggested), fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
            Caption("Сейчас " + gainText(c.gain) + ". Расчётный пик для «${c.recipe.name}» до защиты и финального лимитера — $expected dBFS.")
            if (advice.clamped) {
                Caption("Цель ${advice.target.roundToInt()} dBFS за пределами ±24 дБ. " +
                    if (suggested > 0) "Попробуй поднести микрофон ближе." else "Уменьши уровень в цепочке эффектов.")
            }
            Button({ setConfig(ctx, c.copy(gain = suggested)); close() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(if (suggested == c.gain) "Оставить " + gainText(suggested) else "Применить " + gainText(suggested))
            }
        }
        if (p.complete) FilledTonalButton({ run++ }, Modifier.fillMaxWidth()) { Text("Проверить ещё раз") }
        Caption("Проверка длится 5 секунд. Звук не сохраняется и не воспроизводится.")
    }
}
