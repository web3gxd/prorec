package dev.sona.recorder

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

// Only the sheet that requested an export can consume it, including after rotation.
private data class ExportResult(val token: String, val share: File? = null, val error: String? = null)
private val completedExport = MutableStateFlow<ExportResult?>(null)
private data class RunningExport(
    val token: String, val share: Boolean, val stage: String, val takeId: String, val title: String,
    val percent: Int = -1,
    val cancelled: AtomicBoolean = AtomicBoolean()
) {
    val label get() = if (percent >= 0) "$stage · $percent%" else stage
}
private val runningExport = MutableStateFlow<RunningExport?>(null)
internal val downloadActive = runningExport.map { it?.share == false }.distinctUntilChanged()

@Composable
internal fun DownloadProgress() {
    val progress by runningExport.collectAsState()
    val run = progress?.takeUnless { it.share } ?: return
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(24.dp), color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (run.percent < 0) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            else CircularProgressIndicator(
                progress = { run.percent / 100f }, modifier = Modifier.size(24.dp), strokeWidth = 3.dp
            )
            Column(Modifier.weight(1f)) {
                Text(run.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                Text(run.label, style = MaterialTheme.typography.bodySmall)
            }
            CancelExport(run)
        }
    }
}

@Composable
private fun CancelExport(run: RunningExport) {
    var stopping by remember(run.token) { mutableStateOf(run.cancelled.get()) }
    TextButton(onClick = {
        stopping = true
        run.cancelled.set(true)
    }, enabled = !stopping) {
        Text(if (stopping) "Отмена…" else "Отменить")
    }
}

@Composable
fun ExportSheet(t: Take, resolve: Boolean, close: () -> Unit, video: Boolean = false) {
    val context = LocalContext.current
    val app = context.applicationContext
    val colors = MaterialTheme.colorScheme
    val busy by Session.busy.collectAsState()
    val status by Session.status.collectAsState()
    val result by completedExport.collectAsState()
    val progress by runningExport.collectAsState()
    var pending by rememberSaveable(t.id, resolve) { mutableStateOf("") }
    var error by rememberSaveable(t.id, resolve) { mutableStateOf("") }
    var mix by rememberSaveable(t.id, resolve) { mutableStateOf(!resolve || t.config.format == Lecture.FORMAT) }
    var format by rememberSaveable(t.id, resolve) { mutableStateOf(if (resolve && t.config.format == Lecture.FORMAT) "WAV16" else t.config.format) }
    var speed by rememberSaveable(t.id) { mutableStateOf("25") }
    var digits by rememberSaveable(t.id) { mutableStateOf("01000000") }
    var automatic by rememberSaveable(t.id) { mutableStateOf(false) }
    val hasText by produceState(false,t.id) {
        if (video || resolve) value = kotlinx.coroutines.withContext(Dispatchers.IO) {
            Transcript.read(speechFile(app,t))?.lines?.isNotEmpty()==true
        }
    }
    var captions by rememberSaveable(t.id,video) { mutableStateOf(video) }
    val autoCount = t.marks.count { it.kind == "auto" }
    val fps = speed.substringBefore(' ').toDouble()
    val drop = speed.endsWith("DF")
    val tc = formatTc(digits, drop)
    val valid = !resolve || validTc(digits, fps.roundToInt(), drop)
    val focus = LocalFocusManager.current

    LaunchedEffect(result, pending) {
        val done = result ?: return@LaunchedEffect
        if (done.token != pending || !completedExport.compareAndSet(done, null)) return@LaunchedEffect
        pending = ""
        if (done.error != null) {
            error = done.error
            return@LaunchedEffect
        }
        try {
            if (done.share != null) shareExport(context, done.share)
            close()
        } catch (_: Exception) {
            error = "Не удалось открыть меню отправки. Сохрани файл в «Загрузки»."
            Session.status.value = error
        }
    }

    fun export(share: Boolean) {
        if (!valid || !Session.busy.compareAndSet(false, true)) return
        focus.clearFocus()
        val token = UUID.randomUUID().toString()
        pending = token
        error = ""
        val processed = mix
        val outputFormat = format
        val auto = automatic
        val withText = captions && hasText
        val stage = if (video) "Создаю видео…" else if (resolve) "Готовлю архив для Resolve…" else "Готовлю аудиофайл…"
        Session.status.value = if (share) stage else ""
        val run = RunningExport(token, share, stage, t.id, t.title)
        runningExport.value = run
        Session.tasks.launch(Dispatchers.IO) {
            val update: ExportProgress = { stage, done, total ->
                if (run.cancelled.get()) throw CancellationException()
                val percent = if (total > 0) ((done.toDouble() / total) * 100).toInt().coerceIn(0, 100) else -1
                val last = runningExport.value
                if (last?.stage != stage || last.percent != percent) {
                    runningExport.value = run.copy(stage = stage, percent = percent)
                }
            }
            try {
                val shareFile = if (video) {
                    exportMovie(app,t,processed,withText,share,update)
                } else if (share) {
                    Store.export(app, t, processed, resolve, fps, tc, auto, outputFormat, withText, update)
                } else {
                    Store.downloadExport(app, t, processed, resolve, fps, tc, auto, outputFormat, withText, update)
                    null
                }
                Session.status.value = if (share) "" else "Сохранено в «Загрузки/prorec»"
                completedExport.value = ExportResult(token, shareFile)
            } catch (_: CancellationException) {
                Session.status.value = "Экспорт отменён"
                completedExport.value = ExportResult(token)
            } catch (e: Exception) {
                val message = when (e) {
                    is SecurityException, is java.io.FileNotFoundException -> "Нет доступа к записи. Проверь папку с исходником."
                    is ExportSpaceNeeded -> checkNotNull(e.message)
                    is java.io.IOException -> "Не удалось записать файл. Проверь свободное место."
                    else -> if (video) "Не удалось создать видео. Проверь кодеки и свободное место."
                            else if (processed && outputFormat == "FLAC") "Не удалось создать FLAC. Попробуй WAV."
                            else "Не удалось подготовить файл. Проверь исходную запись."
                }
                Session.status.value = message
                completedExport.value = ExportResult(token, error = message)
            } finally {
                runningExport.value = null
                Session.busy.value = false
            }
        }
    }

    fun dismiss() {
        // There is no recipient picker after closing the share sheet. A download can continue.
        progress?.takeIf { it.token == pending && it.share }?.cancelled?.set(true)
        close()
    }
    Sheet(if (video) "Экспорт видео" else if (resolve) "DaVinci Resolve" else "Экспорт аудио", ::dismiss) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(48.dp).background(colors.primaryContainer, RoundedCornerShape(18.dp)), Alignment.Center) {
                Glyph(if (resolve) "folder-with-files" else "soundwave-bold", 26, colors.onPrimaryContainer)
            }
            Column(Modifier.weight(1f)) {
                Text(t.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${clock(t.millis)} · ${t.config.short()} · ${t.config.hz()} · ${t.config.channel()}",
                    fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(28.dp)).padding(4.dp)) {
            FlowRow(Modifier.fillMaxWidth().selectableGroup(),
                maxItemsInEachRow = if (maxWidth < 245.dp * LocalDensity.current.fontScale) 1 else 2) {
                for ((i, title) in listOf("Исходник", "Обработка").withIndex()) {
                    val selected = mix == (i == 1)
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(24.dp))
                        .background(if (selected) colors.primary else colors.surfaceContainer)
                        .selectable(selected, enabled = !busy, role = Role.RadioButton) { mix = i == 1 }
                        .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center) {
                        if (selected) {
                            Glyph("check-circle-bold", 18, colors.onPrimary)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            color = if (selected) colors.onPrimary else colors.onSurfaceVariant)
                    }
                }
            }
        }
        if (mix && !video) {
            val supported = formats.filterKeys {
                (it != "FLAC" || t.config.rate <= 48000) &&
                    (it != Lecture.FORMAT || (!resolve && t.config.rate == Lecture.RATE && t.config.channels == 1))
            }
            ExportMenu("Формат", formats.getValue(format), supported.values.toList(), !busy, Modifier.fillMaxWidth()) { label ->
                format = formats.entries.first { it.value == label }.key
            }
        }
        val size = remember(t.id, t.frames, t.audioBytes, mix, format) {
            t.estimatedAudioBytes(mix, format)?.let { " Около ${displayBytes(it)}." }.orEmpty()
        }
        if (video) Caption("MP4 · H.264 + AAC · 16:9. Волна и название записи на тёмном фоне.")
        else Text((if (mix) "Пресет «${t.config.recipe.name}» и правки уровня применятся к копии."
              else "Копия исходной записи без обработки и перекодирования.") + size,
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

        if (video || resolve) {
            if (hasText) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .toggleable(captions,enabled=!busy,role=Role.Switch) { captions=it }.padding(10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(if (video) "Субтитры поверх видео" else "Добавить субтитры SRT",Modifier.weight(1f))
                    Switch(captions,null,enabled=!busy)
                }
                if (resolve && captions) Caption("Импортируй SRT на дорожку субтитров с начала аудиоклипа.")
            } else if (speechEnabled) Caption("Для субтитров сначала создай расшифровку в дубле.")
        }
        if (resolve) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                @Composable fun FrameRate(modifier: Modifier) {
                    ExportMenu("Кадров/с", speed, listOf("23.976", "24", "25", "29.97", "29.97 DF",
                        "30", "48", "50", "59.94", "59.94 DF", "60"), !busy, modifier) { speed = it }
                }
                @Composable fun StartTime(modifier: Modifier) {
                    OutlinedTextField(
                        value = digits, onValueChange = { digits = it.filter { ch -> ch in '0'..'9' }.take(8) },
                        label = { Text("Старт EDL") }, singleLine = true, enabled = !busy,
                        modifier = modifier, isError = !valid, shape = RoundedCornerShape(18.dp),
                        visualTransformation = tcMask(drop),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                    )
                }
                if (maxWidth < 300.dp * LocalDensity.current.fontScale) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FrameRate(Modifier.fillMaxWidth())
                        StartTime(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FrameRate(Modifier.weight(.44f))
                        StartTime(Modifier.weight(.56f))
                    }
                }
            }
            if (!valid) Text("Введи 8 цифр таймкода. Проверь кадры для $speed кадр/с.",
                color = colors.error, style = MaterialTheme.typography.bodySmall)
            if (autoCount > 0) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .toggleable(automatic, enabled = !busy, role = Role.Switch) { automatic = it },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Добавить автометки · $autoCount", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = automatic, onCheckedChange = null, enabled = !busy)
                }
            }
            Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(22.dp))
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (captions && hasText) "ZIP · аудио, XML, EDL и SRT" else "ZIP · аудио, XML и EDL", fontWeight = FontWeight.SemiBold, color = colors.primary)
                Text(when {
                    t.marks.isEmpty() -> "В записи пока нет меток. Их можно добавить перед экспортом."
                    !automatic && autoCount == t.marks.size -> "В записи есть только автометки. Включи их, чтобы перенести в Resolve."
                    else -> "Распакуй архив. XML содержит метки клипа от начала аудио. Для таймлайна выбери Import → Timeline Markers from EDL. Старт EDL задаёт смещение только для таймлайна."
                },
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        if (error.isNotEmpty()) Text(error, color = colors.error)
        if (busy) {
            val running = progress?.takeIf { it.token == pending || (!it.share && it.takeId == t.id) }
            val percent = running?.percent ?: -1
            if (percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(running?.label ?: status.ifBlank { "Подготовка…" }, Modifier.weight(1f), color = colors.primary)
                if (running != null) CancelExport(running)
            }
        }
        Button(onClick = { export(false) }, enabled = !busy && valid,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Glyph("download-minimalistic", 22)
            Spacer(Modifier.width(10.dp))
            Text("Сохранить в «Загрузки»", fontSize = 16.sp)
        }
        FilledTonalButton(onClick = { export(true) }, enabled = !busy && valid,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Glyph("share", 21)
            Spacer(Modifier.width(8.dp))
            Text("Поделиться", fontSize = 16.sp)
        }
    }
}

@Composable
private fun ExportMenu(label: String, value: String, options: List<String>, enabled: Boolean,
                       modifier: Modifier, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(onClick = { open = true }, enabled = enabled, shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.heightIn(min = 58.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
                Glyph("alt-arrow-down", 18)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(20.dp)) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { select(option); open = false },
                    trailingIcon = { if (option == value) Glyph("check-circle-bold", 20, MaterialTheme.colorScheme.primary) })
            }
        }
    }
}

private fun formatTc(digits: String, drop: Boolean): String =
    digits.chunked(2).joinToString(":").let { if (drop && it.length > 8) it.replaceRange(8, 9, ";") else it }

private fun validTc(digits: String, base: Int, drop: Boolean): Boolean {
    if (digits.length != 8) return false
    val (h, m, s, f) = digits.chunked(2).map(String::toInt)
    return h < 24 && m < 60 && s < 60 && f < base && (!drop || m % 10 == 0 || s != 0 || f >= base / 15)
}

private fun tcMask(drop: Boolean) = VisualTransformation { original ->
    val text = formatTc(original.text, drop)
    TransformedText(AnnotatedString(text), object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = (offset + offset / 2).coerceAtMost(text.length)
        override fun transformedToOriginal(offset: Int) = (offset - offset / 3).coerceAtMost(original.length)
    })
}

private fun shareExport(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = when (file.extension) {
            "mp4" -> "video/mp4"
            "zip" -> "application/zip"
            "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            else -> "audio/wav"
        }
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться"))
}
