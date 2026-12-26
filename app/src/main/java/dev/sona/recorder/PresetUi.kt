package dev.sona.recorder

import androidx.core.content.edit

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

private val presetSymbols = listOf("soundwave", "microphone-3", "dialog", "music-note", "history")
private val presetDescriptions = listOf(
    "Естественная динамика" to "Для повседневной записи, музыки и атмосферы. Лимитер сдерживает резкие пики. Тихие звуки остаются тихими.",
    "Близкая речь и озвучка" to "Фильтр ослабляет низкий гул, компрессор смягчает громкие слоги. Глубокий голос может стать тоньше.",
    "Интервью и лекции" to "Сближает громкость реплик, когда говорят по очереди. Вместе с тихим голосом может усилиться фон.",
    "Концерты и репетиции" to "Оставляет запас на выходе. Если перегружен сам вход, снизь уровень на микрофоне или приёмнике.",
    "Сигнал от Android" to "Диктофон обходит все эффекты, автозащиту и ручное усиление. Твои правки сохраняются."
)

private enum class Stage(val label: String, val note: String) {
    HIGH("Фильтр верхних частот", "Фильтр Баттерворта второго порядка, Q 0,707. Ослабляет гул и вибрацию ниже частоты среза."),
    LEVEL("Уровень реплик", "Считает RMS блоков по 10 мс выше порога за последнюю секунду. На паузах плавно возвращает поправку к 0 дБ. Голоса в одном канале не разделяет."),
    EQ("Эквалайзер", "Три параметрические полосы. Чем выше добротность Q, тем уже полоса. Центр ограничен 48% частоты дискретизации."),
    TRIM("Цифровой уровень", "Меняет громкость в этой точке цепочки. Чувствительность микрофона не меняется."),
    COMP("Компрессор", "Пики в любом канале снижают уровень обоих каналов. Атака и восстановление задают скорость изменения уровня. Компенсация усиливает или ослабляет сигнал после сжатия."),
    LIMIT("Лимитер", "Ограничивает пики отдельных отсчётов без задержки. Межсэмпловые пики могут превышать потолок. Перегруз на входе необратим."),
    DRY("Обход обработки", "Усиление приложения 0 дБ. Фильтры и динамика выключены, индикация пиков работает. Системная обработка зависит от устройства и входа.")
}

@Composable
private fun StageIcon(stage: Stage, ink: Color = LocalContentColor.current) {
    Canvas(Modifier.size(23.dp)) {
        val u = size.width / 24f
        val path = Path()
        fun point(x: Float, y: Float) = Offset(x * u, y * u)
        fun start(x: Float, y: Float) = path.moveTo(x * u, y * u)
        fun to(x: Float, y: Float) = path.lineTo(x * u, y * u)
        when (stage) {
            Stage.HIGH -> {
                start(2f,20f)
                path.cubicTo(7*u,20*u,6*u,5*u,13*u,5*u)
                to(22f,5f)
            }
            Stage.EQ -> {
                start(2f,13f)
                path.cubicTo(6*u,13*u,5*u,5*u,9*u,5*u)
                path.cubicTo(13*u,5*u,12*u,18*u,16*u,18*u)
                path.cubicTo(19*u,18*u,19*u,11*u,22*u,11*u)
            }
            Stage.LEVEL -> {
                for(i in 0..4) {
                    val x=4f+i*4
                    val length=if(i%2==0)3f else 6f
                    start(x,12f-length)
                    to(x,12f+length)
                }
                start(3f,3f); to(21f,3f)
            }
            Stage.TRIM -> {
                start(3f,7f); to(11f,7f)
                start(7f,3f); to(7f,11f)
                start(13f,17f); to(21f,17f)
                start(3f,21f); to(21f,3f)
            }
            Stage.COMP,Stage.LIMIT,Stage.DRY -> {
                start(3f,20f); to(13f,10f)
                to(22f,when(stage){Stage.COMP->6f;Stage.LIMIT->10f;else->1f})
                if(stage!=Stage.DRY)drawCircle(ink,2.4f*u,point(13f,10f))
                if(stage==Stage.LIMIT){start(3f,4f);to(22f,4f)}
            }
        }
        drawPath(path, ink, style=Stroke(1.9f*u,cap=StrokeCap.Round,join=StrokeJoin.Round))
    }
}

private fun Float.num(): String {
    val n = (this * 10).roundToInt()
    return (if (n < 0) "−" else "") + (abs(n) / 10).toString() +
        (if (n % 10 == 0) "" else "," + abs(n) % 10)
}

private fun Float.signed() = (if ((this * 10).roundToInt() > 0) "+" else "") + num()

private fun Recipe.summary(s: Stage) = when (s) {
    Stage.HIGH -> "${cutoff.num()} Гц · 12 дБ/окт"
    Stage.LEVEL -> "${target.num()} dBFS RMS · до ±${range.num()} дБ"
    Stage.TRIM -> "${trim.signed()} дБ · все каналы"
    Stage.EQ -> bands.joinToString("  ·  ") { "${it.gain.signed()} дБ" }
    Stage.COMP -> "${threshold.num()} dBFS · ${ratio.num()}:1 · ${attack.num()} / ${release.num()} мс"
    Stage.LIMIT -> "${ceiling.num()} dBFS · пики отсчётов"
    Stage.DRY -> "0 дБ · эффекты выключены"
}

private val recipeSaver = Saver<Recipe, String>(
    save = { it.json().toString() },
    restore = { runCatching { Recipe.parse(JSONObject(it)) }.getOrNull() }
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PresetSheet(initial: Recipe, onApply: (Recipe) -> Unit, onDismiss: () -> Unit, rate: Int = Session.config.value.rate) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("sona_presets", 0) }
    var saved by remember {
        val array = runCatching { JSONArray(prefs.getString("library", "[]") ?: "[]") }.getOrElse { JSONArray() }
        mutableStateOf(List(array.length()) { i -> array.optJSONObject(i)?.let { Recipe.parse(it) } }.filterNotNull())
    }
    fun storeLibrary(updated: List<Recipe>) {
        saved = updated
        prefs.edit { putString("library", JSONArray(updated.map { it.json() }).toString()) }
    }
    val c = MaterialTheme.colorScheme
    val style = MaterialTheme.typography
    var chosen by rememberSaveable(stateSaver = recipeSaver) { mutableStateOf(initial) }
    var editor by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(stateSaver = recipeSaver) { mutableStateOf(initial) }
    var name by rememberSaveable { mutableStateOf("") }
    var editingSaved by rememberSaveable { mutableStateOf(false) }
    val replace = chosen.takeIf { editingSaved && it in saved }
    var delete by remember { mutableStateOf<Recipe?>(null) }
    var expanded by rememberSaveable { mutableStateOf<Stage?>(null) }
    val seed = chosen.copy(bypass = false)
    fun edit(duplicate: Boolean) {
        draft = seed
        editingSaved = !duplicate && chosen in saved
        name = if (editingSaved) chosen.name else ""
        editor = true
        expanded = null
    }
    fun choose(item: Recipe) {
        chosen = item
        expanded = null
        editor = false
    }
    val dirty by rememberUpdatedState(editor && (draft != seed || name != replace?.name.orEmpty()))
    var discard by rememberSaveable { mutableStateOf(false) }
    val close = {
        when {
            dirty -> discard = true
            editor -> choose(chosen)
            else -> onDismiss()
        }
    }
    val factoryIndex = factoryPresets.indexOf(chosen)
    val nameError = when {
        name.trim().length > 48 -> "В названии допустимо до 48 знаков"
        name.isNotEmpty() && name.isBlank() -> "Введи название"
        (factoryPresets + saved).any { it != replace && it.name.equals(name.trim(), ignoreCase = true) } ->
            "Название уже занято"
        else -> null
    }
    val current = if (editor) draft else chosen
    val steps = if (current.bypass) listOf(Stage.DRY) else current.chain.map { Stage.valueOf(it.name) }
    var adding by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = { if (dirty) discard = true else onDismiss() },
        sheetState = rememberBottomSheetState(
            SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
            confirmValueChange = { target ->
                if (target == SheetValue.Hidden && dirty) {
                    discard = true
                    false
                } else true
            }),
        containerColor = c.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 6.dp).size(34.dp, 4.dp)
            .background(c.onSurfaceVariant.copy(alpha = .4f), CircleShape)) }
    ) {
        val largeText = LocalDensity.current.fontScale > 1.25f
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = if (largeText) 10.dp else 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (!editor) "Обработка" else if (replace == null) "Новый пресет" else "Настройка",
                    Modifier.weight(1f).padding(start = 4.dp), style = style.headlineSmall, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = close, modifier = Modifier.semantics {
                    contentDescription = if (editor) "Отменить правки" else "Закрыть без применения"
                }) { Glyph("close-circle", 26, c.onSurfaceVariant) }
            }
            val scroll = key(editor) { rememberScrollState() }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll).padding(vertical = 8.dp)) {
                if (editor) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it }, singleLine = true,
                        label = { Text("Название пресета") }, placeholder = { Text("Например, Лекция в зале") },
                        isError = nameError != null, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()
                    )
                    if (nameError != null) Text(nameError, modifier = Modifier.padding(top = 4.dp), color = c.error, style = style.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("На основе «${seed.name}»", Modifier.weight(1f), color = c.onSurfaceVariant, style = style.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { draft = seed }, enabled = draft != seed) {
                            Glyph("restart", 17)
                            Spacer(Modifier.width(6.dp))
                            Text("Сбросить")
                        }
                    }
                } else {
                    PresetStrip(chosen) { choose(it) }
                    if (saved.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            saved.forEach { item ->
                                FilterChip(selected = chosen == item, onClick = { choose(item) }, label = { Text(item.name) },
                                    shape = CircleShape)
                            }
                        }
                    }
                    val (title, summary) = presetDescriptions.getOrNull(factoryIndex)
                        ?: (chosen.name to if (chosen in saved) "Твой пресет. Изменения в библиотеке не затронут прошлые записи."
                            else "Настройки из этой записи. Можно сохранить их как новый пресет.")
                    Text(title, Modifier.padding(start = 4.dp, top = 16.dp), style = style.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(summary, Modifier.padding(start = 4.dp, end = 4.dp, top = 5.dp, bottom = 14.dp),
                        style = style.bodyMedium, color = c.onSurfaceVariant)
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    steps.forEach { stage ->
                        key(stage) {
                            StageControl(current, stage, editor, expanded == stage, rate,
                                toggle = { expanded = if (expanded == stage) null else stage },
                                change = { draft = it })
                        }
                    }
                }
                if (editor && steps.size < Effect.entries.size) {
                    Box {
                        FilledTonalButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Glyph("add-circle", 20)
                            Spacer(Modifier.width(6.dp))
                            Text("Добавить эффект")
                        }
                        DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                            Effect.entries.filterNot { it in draft.chain }.forEach { effect ->
                                val stage = Stage.valueOf(effect.name)
                                DropdownMenuItem(text = { Text(stage.label) }, leadingIcon = { StageIcon(stage) },
                                    onClick = {
                                        val chain = draft.chain.toMutableList()
                                        val position = if (chain.lastOrNull() == Effect.LIMIT) chain.lastIndex else chain.size
                                        chain.add(position, effect)
                                        draft = draft.copy(chain = chain, disabled = draft.disabled - effect)
                                        expanded = stage
                                        adding = false
                                    })
                            }
                        }
                    }
                }
                if (!current.bypass) {
                    val lastIsLimiter = current.chain.lastOrNull { it !in current.disabled } == Effect.LIMIT
                    Text(if (lastIsLimiter) "Ручное усиление и отдельная автозащита действуют перед последним лимитером."
                        else "Без лимитера в конце цепочки пики могут превысить 0 dBFS. Ручное усиление и автозащита действуют после эффектов.",
                        Modifier.padding(horizontal = 5.dp, vertical = 10.dp), style = style.bodySmall, color = c.onSurfaceVariant)
                }
                if (!editor) {
                    FlowRow(Modifier.fillMaxWidth()) {
                        TextButton(onClick = { edit(false) }) {
                            Glyph("pen", 18)
                            Spacer(Modifier.width(6.dp))
                            Text(if (chosen in saved) "Изменить" else "Создать свой пресет")
                        }
                        if (chosen in saved) {
                            TextButton(onClick = { edit(true) }) {
                                Glyph("add-circle", 18)
                                Spacer(Modifier.width(5.dp))
                                Text("Копия")
                            }
                            IconButton(onClick = { delete = chosen }, modifier = Modifier.semantics { contentDescription = "Удалить пресет" }) {
                                Glyph("trash-bin-trash", 21, c.error)
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (editor) {
                    if (!largeText) TextButton(onClick = close) { Text("Отмена") }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = {
                            val item = draft.copy(name = name.trim())
                            val before = replace
                            storeLibrary(if (before == null) saved + item else saved.map { if (it == before) item else it })
                            choose(item)
                        },
                        enabled = name.isNotBlank() && nameError == null && draft.chain.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 50.dp)
                    ) { Text("Сохранить") }
                } else {
                    if (!largeText) {
                        Glyph("lock", 17, c.onSurfaceVariant)
                        Text("Исходник цел", Modifier.padding(start = 6.dp).weight(1f), style = style.bodySmall, color = c.onSurfaceVariant)
                    } else Spacer(Modifier.weight(1f))
                    Button(onClick = { onApply(chosen) }, modifier = Modifier.heightIn(min = 52.dp)) {
                        Text("Применить", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (discard) {
        AlertDialog(onDismissRequest = { discard = false }, title = { Text("Отменить правки?") },
            text = { Text("Изменения пресета ещё не сохранены.") },
            confirmButton = {
                TextButton({ discard = false; choose(chosen) }) { Text("Отменить правки", color = c.error) }
            },
            dismissButton = { TextButton({ discard = false }) { Text("К редактору") } }
        )
    }
    delete?.let { item ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("Удалить «${item.name}»?") },
            text = { Text("В записях, где ты использовал этот пресет, настройки останутся.") },
            confirmButton = {
                TextButton(onClick = {
                    storeLibrary(saved - item)
                    choose(factoryPresets.first())
                    delete = null
                }) { Text("Удалить", color = c.error) }
            },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun PresetStrip(chosen: Recipe, select: (Recipe) -> Unit) {
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val width = maxOf((maxWidth - 16.dp) / 5, (58 * fontScale).dp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            factoryPresets.forEachIndexed { index, item ->
                val selected = chosen == item
                val radius by animateDpAsState(if (selected) 16.dp else 28.dp, label = "Форма пресета")
                val background by animateColorAsState(if (selected) c.primary else c.surfaceContainerHighest, label = "Цвет пресета")
                Column(Modifier.width(width).clip(RoundedCornerShape(16.dp))
                    .selectable(selected, role = Role.RadioButton, onClick = { select(item) }),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(54.dp).background(background, RoundedCornerShape(radius)),
                        contentAlignment = Alignment.Center) {
                        Glyph(presetSymbols[index], 26, if (selected) c.onPrimary else c.onSurface)
                        if (selected) Box(Modifier.align(Alignment.TopEnd).padding(5.dp)) { Glyph("check-circle", 13, c.onPrimary) }
                    }
                    Text(item.name, Modifier.padding(top = 6.dp), maxLines = 1, fontSize = 12.sp, letterSpacing = (-.2).sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) c.primary else c.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun StageControl(
    r: Recipe, stage: Stage, editor: Boolean, expanded: Boolean, rate: Int, toggle: () -> Unit, change: (Recipe) -> Unit
) {
    val c = MaterialTheme.colorScheme
    val style = MaterialTheme.typography
    val effect = if (stage == Stage.DRY) null else Effect.valueOf(stage.name)
    val enabled = effect !in r.disabled
    val dark = c.surface.luminance() < .5f
    val (bg, accent) = when (stage) {
        Stage.COMP, Stage.LEVEL -> if (dark) Color(0xFF174E44) to Color(0xFF9FF1DC) else Color(0xFFC9EFE5) to Color(0xFF075B52)
        Stage.LIMIT, Stage.TRIM -> if (dark) Color(0xFF653921) to Color(0xFFFFCEB1) else Color(0xFFFFDFCC) to Color(0xFF963B0E)
        else -> c.primaryContainer to c.onPrimaryContainer
    }
    val shape = when (stage) {
        Stage.COMP, Stage.LEVEL -> RoundedCornerShape(14.dp)
        Stage.LIMIT, Stage.TRIM -> RoundedCornerShape(16.dp, 16.dp, 10.dp, 10.dp)
        else -> CircleShape
    }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "Параметры")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(c.surface)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle)
            .semantics { stateDescription = if (expanded) "Раскрыто" else "Свёрнуто" }
            .padding(horizontal = 13.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).background(if (enabled) bg else c.surfaceContainerHighest, shape),
                contentAlignment = Alignment.Center) {
                StageIcon(stage, if (enabled) accent else c.onSurfaceVariant)
            }
            Column(Modifier.weight(1f)) {
                Text(stage.label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(if (enabled) r.summary(stage) else "Выключено", modifier = Modifier.padding(top = 3.dp),
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.onSurfaceVariant)
            }
            Box(Modifier.rotate(rotation)) { Glyph("alt-arrow-down", 19, c.onSurfaceVariant) }
        }
        if (editor && effect != null) {
            val position = r.chain.indexOf(effect)
            fun shift(to: Int) {
                val list = r.chain.toMutableList()
                list.removeAt(position)
                list.add(to, effect)
                change(r.copy(chain = list))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = enabled, onCheckedChange = { on ->
                    change(r.copy(disabled = if (on) r.disabled - effect else r.disabled + effect))
                }, modifier = Modifier.semantics { contentDescription = stage.label })
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { shift(position - 1) }, enabled = position > 0,
                    modifier = Modifier.semantics { contentDescription = "Переместить выше · ${stage.label}" }) {
                    Glyph("arrow-up", 20)
                }
                IconButton(onClick = { shift(position + 1) }, enabled = position < r.chain.lastIndex,
                    modifier = Modifier.semantics { contentDescription = "Переместить ниже · ${stage.label}" }) {
                    Glyph("arrow-down", 20)
                }
                IconButton(onClick = {
                    change(r.copy(chain = r.chain - effect, disabled = r.disabled - effect))
                    if (expanded) toggle()
                }, modifier = Modifier.semantics { contentDescription = "Убрать · ${stage.label}" }) {
                    Glyph("trash-bin-trash", 20, c.error)
                }
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Text(stage.note, style = style.bodySmall, lineHeight = 18.sp,
                    color = c.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
                if (stage != Stage.DRY) {
                    TransferPlot(r, stage, accent, rate)
                    StageParams(r, stage, editor, rate, change)
                }
            }
        }
    }
}

@Composable
private fun ParameterEntry(
    title: String, value: Float, low: Float, high: Float, unit: String, step: Float,
    dismiss: () -> Unit, apply: (Float) -> Unit
) {
    var input by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        val text = value.num().replace('−', '-')
        mutableStateOf(TextFieldValue(text, TextRange(0, text.length)))
    }
    val focus = remember { FocusRequester() }
    val parsed = parseParameter(input.text, low, high, step)
    val invalid = parsed == null && input.text.isNotBlank()
    fun commit() { parsed?.let { apply(it); dismiss() } }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val c = MaterialTheme.colorScheme
        Surface(
            Modifier.safeDrawingPadding().padding(horizontal = 12.dp, vertical = 6.dp)
                .widthIn(max = 400.dp).fillMaxWidth(),
            shape = RoundedCornerShape(28.dp), color = c.surfaceContainerHigh
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = input, onValueChange = { input = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = title },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { commit() }),
                        isError = invalid,
                        shape = RoundedCornerShape(16.dp),
                        trailingIcon = if (low < 0f) {
                            { TextButton(onClick = {
                                val raw = input.text.trim().replace('−', '-').removePrefix("+")
                                val changed = if (raw.startsWith("-")) raw.drop(1) else "-$raw"
                                input = TextFieldValue(changed, TextRange(changed.length))
                            }, modifier = Modifier.semantics { contentDescription = "Изменить знак" }) { Text("±") } }
                        } else null
                    )
                    val range = listOf("От ${low.num()} до ${high.num()}", unit).filter { it.isNotBlank() }.joinToString(" ")
                    Text("$range · шаг ${step.num()}", Modifier.padding(top = 5.dp),
                        style = MaterialTheme.typography.bodySmall, color = if (invalid) c.error else c.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = dismiss) { Text("Отмена") }
                    Button(onClick = ::commit, enabled = parsed != null) { Text("Готово") }
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageParams(r: Recipe, stage: Stage, editor: Boolean, rate: Int, change: (Recipe) -> Unit) {
    @Composable fun field(
        label: String, value: Float, low: Number, high: Number, unit: String, step: Float = 1f,
        log: Boolean = false, signed: Boolean = false, onChange: (Float) -> Recipe
    ) {
        val formatted = (if (signed) value.signed() else value.num()) +
            (if (unit.isEmpty() || unit == ":1") unit else " $unit")
        val c = MaterialTheme.colorScheme
        var exact by rememberSaveable { mutableStateOf(false) }
        fun apply(raw: Float) {
            val quantized = ((raw / step).roundToInt() * step).coerceIn(low.toFloat(), high.toFloat())
            change(onChange(quantized))
        }
        HorizontalDivider(color = c.surfaceContainerHighest)
        FlowRow(Modifier.fillMaxWidth().padding(top = 9.dp, bottom = if (editor) 0.dp else 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.align(Alignment.CenterVertically).padding(end = 4.dp),
                color = c.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
            if (editor) {
                Row(Modifier.heightIn(min = 48.dp).clip(CircleShape).background(c.primaryContainer)
                    .clickable(onClickLabel = "Ввести точное значение", role = Role.Button) {
                        exact = true
                    }.semantics { contentDescription = label }
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(formatted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.onPrimaryContainer)
                    Spacer(Modifier.width(6.dp))
                    Glyph("pen", 14, c.onPrimaryContainer)
                }
            } else Text(formatted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
        if (editor) {
            val start = if (log) ln(low.toFloat()) else low.toFloat()
            val end = if (log) ln(high.toFloat()) else high.toFloat()
            Slider(
                state = rememberControlledSlider(if (log) ln(value) else value, start..end),
                onValueChange = { position -> apply(if (log) exp(position) else position) },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label; stateDescription = formatted }
            )
            if (exact) ParameterEntry(
                label, value, low.toFloat(), high.toFloat(), unit, step,
                dismiss = { exact = false }, apply = { change(onChange(it)) }
            )
        }
    }
    when (stage) {
        Stage.HIGH -> field("Частота среза", r.cutoff, 20, 300, "Гц", log = true) { r.copy(cutoff = it) }
        Stage.LEVEL -> {
            field("Целевой уровень RMS", r.target, -36, -12, "dBFS", .5f) { r.copy(target = it) }
            field("Предел коррекции ±", r.range, 1, 12, "дБ", .5f) { r.copy(range = it) }
            field("Порог активности", r.gate, -72, -30, "dBFS") { r.copy(gate = it) }
        }
        Stage.TRIM -> field("Поправка", r.trim, -24, 18, "дБ", .5f, signed = true) { r.copy(trim = it) }
        Stage.COMP -> {
            field("Порог", r.threshold, -48, 0, "dBFS", .5f) { r.copy(threshold = it) }
            field("Соотношение", r.ratio, 1, 12, ":1", .1f) { r.copy(ratio = it) }
            field("Атака", r.attack, 1, 100, "мс", log = true) { r.copy(attack = it) }
            field("Восстановление", r.release, 20, 800, "мс", 5f, log = true) { r.copy(release = it) }
            field("Мягкость колена", r.knee, 0, 18, "дБ", .5f) { r.copy(knee = it) }
            field("Компенсация", r.makeup, -12, 12, "дБ", .5f, signed = true) { r.copy(makeup = it) }
        }
        Stage.LIMIT -> {
            field("Потолок", r.ceiling, -12, 0, "dBFS", .1f) { r.copy(ceiling = it) }
            field("Удержание", r.hold, 0, 30, "мс") { r.copy(hold = it) }
            field("Восстановление", r.recovery, 20, 800, "мс", 5f, log = true) { r.copy(recovery = it) }
        }
        Stage.EQ -> {
            var selectedBand by rememberSaveable { mutableIntStateOf(0) }
            if (editor) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    r.bands.indices.forEach { index ->
                        FilterChip(selected = selectedBand == index, onClick = { selectedBand = index },
                            label = { Text("Полоса ${index + 1}", fontSize = 12.sp) }, shape = CircleShape)
                    }
                }
            }
            for (i in r.bands.indices) {
                val band = r.bands[i]
                val actual = effectiveHz(band.hz, rate).toFloat()
                if (editor && selectedBand == i) {
                    fun update(b: Band) = r.copy(bands = r.bands.toMutableList().apply { set(i, b) })
                    field("Частота", band.hz, 20, 20000, "Гц", log = true) { update(band.copy(hz = it)) }
                    if (actual < band.hz) Text("Для записи $rate Гц центр ограничен до ${actual.num()} Гц.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    field("Усиление", band.gain, -18, 18, "дБ", .5f, signed = true) { update(band.copy(gain = it)) }
                    field("Добротность Q", band.q, .2f, 12, "", .1f) { update(band.copy(q = it)) }
                } else if (!editor) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
                    Text("${actual.num()} Гц  ·  ${band.gain.signed()} дБ  ·  Q ${band.q.num()}",
                        modifier = Modifier.padding(vertical = 8.dp), fontSize = 13.sp)
                }
            }
        }
        Stage.DRY -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransferPlot(r: Recipe, stage: Stage, ink: Color, nyquistRate: Int) {
    val c = MaterialTheme.colorScheme
    val curve = remember(r, stage, nyquistRate) { ResponseCurve(r, Effect.valueOf(stage.name), nyquistRate) }
    // A moving cursor should never rebuild hundreds of filter responses on every frame.
    val values = remember(curve) { DoubleArray(301) { curve.output(curve.input(it / 300.0)) } }
    var cursor by rememberSaveable(stage) { mutableDoubleStateOf(Double.NaN) }
    val x = if (cursor.isNaN()) curve.position(curve.initial) else cursor
    val input = curve.input(x)
    val level = curve.output(input)
    val caption = when {
        curve.frequency -> "АЧХ · " + (nyquistRate / 1000f).num() + " кГц"
        stage == Stage.LEVEL -> "Вход RMS → выход"
        else -> "Вход → выход"
    }
    val readout = if (curve.frequency)
        "${input.roundToInt()} Гц  ·  ${level.toFloat().signed()} дБ"
    else "${input.toFloat().signed()} → ${level.toFloat().signed()} dBFS"
    fun inspect(at: Float, width: Int) {
        if (width > 0) cursor = (at.toDouble() / width).coerceIn(0.0, 1.0)
    }
    val diagram = remember { BringIntoViewRequester() }
    LaunchedEffect(stage) { diagram.bringIntoView() }
    val corner = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(diagram).padding(bottom = 10.dp).background(c.surfaceContainerLow, corner).padding(10.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(caption, fontSize = 11.sp, color = c.onSurfaceVariant)
            Text(readout, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ink)
        }
        Canvas(Modifier.fillMaxWidth().padding(vertical = 5.dp).height(98.dp)
            .pointerInput(stage) { detectTapGestures { inspect(it.x, size.width) } }
            .pointerInput(stage) {
                detectHorizontalDragGestures(onDragStart = { inspect(it.x, size.width) }) { change, _ ->
                    inspect(change.position.x, size.width)
                }
            }
            .semantics {
                contentDescription = "График · " + stage.label
                stateDescription = readout
                progressBarRangeInfo = ProgressBarRangeInfo(x.toFloat(), 0f..1f)
                setProgress { value ->
                    if (!value.isFinite()) false
                    else { cursor = value.toDouble().coerceIn(0.0, 1.0); true }
                }
            }) {
            val width = size.width
            val height = size.height
            val grid = c.outline.copy(alpha = .18f)
            fun y(v: Double) = (height * ((curve.high - v) / (curve.high - curve.low)).coerceIn(0.0, 1.0)).toFloat()
            for (i in 0..4) {
                val gy = height * i / 4
                drawLine(grid, Offset(0f, gy), Offset(width, gy))
            }
            for (i in 0..6) {
                val gx = width * i / 6
                drawLine(grid, Offset(gx, 0f), Offset(gx, height))
            }
            drawLine(c.outline.copy(alpha = .55f), Offset(0f, y(0.0)), Offset(width, y(0.0)), 1.dp.toPx())
            if (!curve.frequency) drawLine(c.outline.copy(alpha = .5f), Offset(0f, height), Offset(width, 0f), 1.dp.toPx())
            val path = Path()
            path.moveTo(0f, y(values.first()))
            for (i in 1..values.lastIndex) path.lineTo(width * i / values.lastIndex, y(values[i]))
            drawPath(path, ink, style = Stroke(width = 2.4.dp.toPx()))
            for (anchor in curve.anchors) {
                val point = Offset(width * curve.position(anchor).toFloat(), y(curve.output(anchor)))
                drawCircle(c.surfaceContainerLow, 4.dp.toPx(), point)
                drawCircle(ink, 2.6.dp.toPx(), point)
            }
            val gx = width * x.toFloat()
            val point = Offset(gx, y(level))
            drawLine(ink.copy(alpha = .6f), Offset(gx, 0f), Offset(gx, height), 1.dp.toPx())
            drawCircle(ink.copy(alpha = .18f), 10.dp.toPx(), point)
            drawCircle(c.surfaceContainerLow, 6.dp.toPx(), point)
            drawCircle(ink, 4.5.dp.toPx(), point)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val compact = LocalDensity.current.fontScale > 1.25f
            val labels = when {
                curve.frequency && (compact || curve.upperHz < 20000) -> listOf("20 Гц", "${curve.upperHz.roundToInt()} Гц")
                curve.frequency -> listOf("20 Гц", "200", "2к", "20 кГц")
                compact -> listOf("−72", "+12")
                else -> listOf("−72", "−44", "−16", "+12")
            }
            labels.forEach { Text(it, color = c.onSurfaceVariant, fontSize = 11.sp) }
        }
    }
}
