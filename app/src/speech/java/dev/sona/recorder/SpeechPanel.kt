package dev.sona.recorder

import android.content.ClipData
import android.content.ClipboardManager
import android.util.AtomicFile
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import java.io.File

internal const val speechEnabled = true

internal val languages = listOf("ru", "en", "uk")
internal data class Transcript(val code: String, val split: Boolean, val lines: List<Line>, val preview: Boolean = false) {
    fun save(file: AtomicFile) {
        val data = JSONArray().put(code).put(split).put(preview)
        for (line in lines) data.put(JSONArray().put(line.start).put(line.speaker).put(line.text))
        val out = file.startWrite()
        try {
            out.write(data.toString().encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    companion object {
        fun read(file: AtomicFile): Transcript? = runCatching {
            val data = JSONArray(file.readFully().decodeToString())
            Transcript(data.getString(0), data.getBoolean(1), (3 until data.length()).map {
                val row = data.getJSONArray(it)
                Line(row.getLong(0), row.getInt(1), row.getString(2))
            }, data.getBoolean(2))
        }.getOrNull()
    }
}

@Composable
internal fun SpeechPanel(t: Take, close: () -> Unit, jump: (Long) -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val file = remember(t.id) { AtomicFile(File(app.filesDir, "takes/${t.id}/speech.json")) }
    var saved by remember(t.id) { mutableStateOf<Transcript?>(null) }
    var options by remember { mutableStateOf(false) }
    var language by remember { mutableIntStateOf(0) }
    var split by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf("Открываю…") }
    var error by remember { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(t.id) {
        saved = withContext(Dispatchers.IO) { Transcript.read(file) }
        language = languages.indexOf(saved?.code).coerceAtLeast(0)
        split = saved?.split ?: true
        progress = ""
    }
    fun start() {
        progress = "Открываю модель…"
        error = ""
        job = scope.launch {
            try {
                val rows = transcribe(app, t, languages[language], split) { progress = it }
                ensureActive()
                if (rows.isEmpty()) error = "Не нашёл речь. Проверь язык записи."
                else {
                    val result = Transcript(languages[language], split, rows)
                    withContext(Dispatchers.IO) { result.save(file) }
                    saved = result
                    copied = false
                    options = false
                    query = ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Не удалось обработать запись. Проверь доступ к оригиналу и свободное место."
            } catch (_: LinkageError) {
                error = "Эта сборка не поддерживает распознавание на устройстве."
            } finally { progress = ""; job = null }
        }
    }
    Sheet("Расшифровка", close) {
        val original = saved
        if (progress.isNotEmpty()) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(progress)
            if (job != null) {
                Caption("Оставь окно открытым до завершения.")
                TextButton({ job?.cancel() }) { Text("Отменить") }
            }
        } else if (options || original == null) {
            Label("Язык записи")
            Segments(listOf("Русский","English","Українська"), language) { language = it }
            Row(Modifier.fillMaxWidth().clickable { split = !split },
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Разделять спикеров", Modifier.weight(1f))
                Switch(split, onCheckedChange = { split = it })
            }
            Caption("TinyASR работает на телефоне. Текст сохранится в приложении вместе с записью.")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            Button({ start() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(if (original == null) "Расшифровать" else "Заменить расшифровку")
            }
            if (original != null) TextButton({ options = false }) { Text("Вернуться к тексту") }
        } else {
            if (original.preview) Caption("Текст с записи · «Уточнить» заново проверит речь и спикеров.")
            val rows = remember(query, original) {
                original.lines.filter { it.text.contains(query.trim(), ignoreCase = true) }
            }
            val list = rememberLazyListState()
            LaunchedEffect(query) { list.scrollToItem(0) }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Найти в записи") }, shape = RoundedCornerShape(20.dp))
            Caption(if (rows.isEmpty()) "Совпадений нет" else "Нажми на реплику для перехода к записи.")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 350.dp), state = list,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(rows) { line ->
                    val colors = MaterialTheme.colorScheme
                    Surface(onClick = { close(); jump(line.start * t.config.rate / 16000) },
                        shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth(),
                        color = if (line.speaker % 2 == 1) colors.primaryContainer else colors.surfaceContainer) {
                        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            val label = if (line.speaker > 0) "    Спикер ${line.speaker}" else ""
                            Text(clock(line.start / 16) + label, fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelLarge)
                            Text(line.text)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ options = true; error = "" }) { Text(if (original.preview) "Уточнить" else "Заново") }
                FilledTonalButton({
                    val text = original.lines.joinToString("\n") {
                        val label = if (it.speaker > 0) "Спикер ${it.speaker} · " else ""
                        clock(it.start / 16) + "  " + label + it.text
                    }
                    if (text.encodeToByteArray().size < 350000) {
                        runCatching {
                            app.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText(t.title, text))
                        }.onSuccess { copied = true }.onFailure { error = "Буфер обмена недоступен" }
                    } else error = "Текст слишком большой для буфера обмена"
                }) { Text(if (copied) "Скопировано" else "Копировать") }
            }
            if (error.isNotEmpty()) Caption(error)
        }
    }
}
