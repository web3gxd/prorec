package dev.sona.recorder

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.onFocusChanged
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.util.*
import kotlin.math.*

@Composable
internal fun Library(takes: List<Take>, back: () -> Unit, select: (LibraryHit) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var search by rememberSaveable { mutableStateOf("") }
    val shown = remember(takes, search) { findTakes(takes, search) }
    val duration = remember(shown) { shown.sumOf { it.take.millis } }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    fun update(value: String) {
        search = value.take(128)
        list.requestScrollToItem(0)
    }
    BackHandler(enabled = search.isNotEmpty()) { update(""); focus.clearFocus() }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Header("Записи", back)
        if (takes.isEmpty()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
            ) {
                Box(Modifier.size(108.dp).background(colors.primaryContainer, RoundedCornerShape(38.dp)),
                    contentAlignment = Alignment.Center) {
                    Glyph("music-library-2", 48, colors.onPrimaryContainer)
                }
                Text("Пока нет записей", fontWeight = FontWeight.SemiBold, fontSize = 24.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
                Text("После остановки дубль появится здесь вместе с метками и обработкой.",
                    textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
                Button(back, Modifier.padding(top = 18.dp).heightIn(min = 52.dp)) { Text("К диктофону") }
            }
            return@Column
        }
        OutlinedTextField(
            value = search, onValueChange = ::update, singleLine = true,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Найти запись или метку" },
            placeholder = { Text("Запись или метка", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            shape = CircleShape,
            trailingIcon = if (search.isEmpty()) null else {
                { IconButton(onClick = { update("") }, modifier = Modifier.semantics {
                    contentDescription = "Очистить поиск"
                }) { Glyph("close-circle") } }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
        )
        LazyColumn(
            state = list, modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 36.dp)
        ) {
            item(key = "count") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp).padding(top = 14.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    val label = if (search.isBlank()) "Всего" else "Найдено"
                    Text("$label  ·  ${shown.size}", fontWeight = FontWeight.SemiBold)
                    Text(clock(duration), color = colors.onSurfaceVariant)
                }
            }
            if (shown.isEmpty()) item {
                Text("Совпадений нет", Modifier.padding(12.dp), color = colors.onSurfaceVariant)
            }
            items(shown, key = { it.take.id }) { hit ->
                RecordingCard(hit) { focus.clearFocus(); select(hit) }
            }
        }
    }
}

@Composable
private fun RecordingCard(hit: LibraryHit, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val take = hit.take
    val manual = remember(take.marks) { take.manualCount }
    val events = take.marks.size - manual
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(colors.surfaceContainer)
            .clickable(onClick = open, role = Role.Button,
                onClickLabel = if (hit.marker != null) "Открыть на найденной метке" else "Открыть запись")
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(take.title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(clock(take.millis), color = colors.primary, fontWeight = FontWeight.Bold)
        }
        Wave(take.peaks, Modifier.fillMaxWidth().height(62.dp).background(LocalRecorderPalette.current.monitor.panel, RoundedCornerShape(16.dp))
            .padding(8.dp), marks = take.marks, end = take.frames, rate = take.config.rate,
            position = hit.marker?.let { hit.startFrame.toFloat() / take.frames.coerceAtLeast(1L) })
        val marker = hit.marker
        if (marker != null) {
            MarkerCaption(marker, frameClock(hit.startFrame, take.config.rate), search = true)
        } else {
            val summary = take.config.short() + " · " + take.config.hz() + " · " + take.config.recipe.name
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(summary, Modifier.padding(end = 6.dp), color = colors.onSurfaceVariant, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, fontSize = 13.sp, lineHeight = 17.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (manual != 0) {
                        Glyph("bookmark-bold", 15, colors.primary)
                        Text("$manual", fontSize = 14.sp, modifier = Modifier.clearAndSetSemantics {
                            contentDescription = "Ручных меток · $manual"
                        })
                    }
                    if (events != 0) {
                        Text("Авто $events", fontSize = 13.sp, color = colors.onSurfaceVariant)
                    }
                    Glyph("alt-arrow-right", 16)
                }
            }
        }
    }
}

@Composable
private fun MarkerTiming(
    at: Long, end: Long, rate: Int, position: Long?, fields: List<String>,
    edit: (Int, String) -> Unit, move: (Long) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val scale = LocalDensity.current.fontScale
    val stamp = position?.let { frameClock(it, rate) } ?: "Проверь время"
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Уточнить время метки") {
            expanded = !expanded
            focus.clearFocus()
        }.heightIn(min = 52.dp).padding(horizontal = 15.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph("history", 20, colors.primary)
            Text(stamp, Modifier.weight(1f), color = if (position == null) colors.error else colors.onSurface,
                fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            if (scale <= 1.25f) Text("Время", color = colors.onSurfaceVariant, fontSize = 14.sp)
            Glyph(if (expanded) "alt-arrow-up" else "alt-arrow-down", 18, colors.primary)
        }
        if (expanded) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                val limit = markerFields(end, rate)
                val names = listOf("ч", "мин", "с", "мс")
                val descriptions = listOf("Часы", "Минуты", "Секунды", "Миллисекунды")
                val first = if (end < 3600L * rate && maxWidth >= 235.dp * scale) 1 else 0
                val columns = if (maxWidth >= 78.dp * scale * (4 - first)) 4 - first else 2
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (indices in (first..3).chunked(columns)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (i in indices) {
                                val value = fields[i]
                                var selected by remember(i) { mutableStateOf(TextRange(value.length)) }
                                OutlinedTextField(
                                    value = TextFieldValue(value, selected),
                                    onValueChange = { field ->
                                        if (field.text.length <= limit[i].length && field.text.all { it in '0'..'9' }) {
                                            selected = field.selection
                                            if (value != field.text) edit(i, field.text)
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                        .semantics { contentDescription = descriptions[i] }
                                        .onFocusChanged { if (it.isFocused) selected = TextRange(0, value.length) },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
                                    label = { Text(names[i]) }, shape = RoundedCornerShape(15.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number,
                                        imeAction = if (i == 3) ImeAction.Done else ImeAction.Next),
                                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                                )
                            }
                        }
                    }
                    if (position == null) Text("Укажи время от начала до " + frameClock(end, rate),
                        fontSize = 13.sp, color = colors.error)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        for (sign in listOf(-1, 1)) {
                            TextButton({
                                focus.clearFocus()
                                if (position != null) move(nudgeMarker(position, sign, rate, end))
                            }, enabled = position != null && if (sign < 0) position > 0 else position < end,
                                contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(if (sign < 0) "−100 мс" else "+100 мс")
                            }
                        }
                        TextButton({ focus.clearFocus(); move(at) }, enabled = at != position || fields != markerFields(at, rate),
                            contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Сбросить") }
                    }
                }
            }
        }
    }
}

@Composable
fun MarkEditor(
    at: Long, rate: Int, accept: (Mark) -> Unit, close: () -> Unit, end: Long? = null,
    existing: Mark? = null, remove: (() -> Unit)? = null
) {
    var reference by rememberSaveable(at) { mutableLongStateOf(at) }
    var fields by rememberSaveable(at) { mutableStateOf(markerFields(at, rate)) }
    val position = if (end == null) at else markerPosition(fields, reference, rate, end)
    var kind by rememberSaveable{mutableStateOf(existing?.kind?:"note")}
    var label by rememberSaveable{mutableStateOf(existing?.label?:"")}
    Sheet(if(existing==null)"Новая метка" else "Изменить метку",close){
        OutlinedTextField(label,{label=it.take(100)},Modifier.fillMaxWidth(),placeholder={Text("Название метки")},singleLine=true,shape=RoundedCornerShape(18.dp))
        if (end == null) {
            Text("Позиция · " + frameClock(at, rate), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else MarkerTiming(at, end, rate, position, fields,
            edit = { i, value -> fields = fields.mapIndexed { index, old -> if (i == index) value else old } },
            move = { reference = it; fields = markerFields(it, rate) })
        val choices = if (existing?.kind == "auto") mapOf("auto" to "Событие диктофона") + types else types
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, v) in choices) {
                val selected = k == kind
                val colors = MaterialTheme.colorScheme
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
                    .background(if (selected) colors.primaryContainer else colors.surfaceContainer)
                    .selectable(selected, role = Role.RadioButton) { kind = k }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(26.dp).background(LocalRecorderPalette.current.monitor.panel, CircleShape), contentAlignment = Alignment.Center) {
                        Glyph(if (k == "auto") "soundwave" else "bookmark-bold", 15, markColor(k))
                    }
                    Text(v, Modifier.weight(1f))
                    if (selected) Glyph("check-circle-bold", 22, colors.primary)
                }
            }
        }
        val confirm = @Composable { modifier: Modifier ->
            Button({
                if (position != null) accept(Mark(position, label.trim().ifBlank { choices[kind] ?: "Метка" }, kind))
            }, modifier.heightIn(min = 52.dp), enabled = position != null) { Text("Сохранить") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (remove == null) confirm(Modifier.fillMaxWidth())
            else if (maxWidth < 238.dp * LocalDensity.current.fontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    confirm(Modifier.fillMaxWidth())
                    OutlinedButton(remove, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Удалить") }
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(remove, Modifier.heightIn(min = 52.dp)) { Text("Удалить") }
                confirm(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MarkerCaption(mark: Mark, time: String, search: Boolean = false, edit: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val automatic = mark.kind == "auto"
    val symbol = @Composable {
        Box(Modifier.size(if (search) 26.dp else 34.dp).background(LocalRecorderPalette.current.monitor.panel, CircleShape), contentAlignment = Alignment.Center) {
            Glyph(if (automatic) "soundwave" else "bookmark-bold", if (search) 15 else 18, markColor(mark.kind))
        }
    }
    val label = @Composable { modifier: Modifier ->
        Text(mark.label, modifier, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp,
            maxLines = if (search) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
    }
    val stamp = @Composable { modifier: Modifier ->
        Text(if (automatic) "$time   ·   Авто" else time, modifier, fontSize = 13.sp,
            color = if (search) colors.primary else colors.onSurfaceVariant, lineHeight = 18.sp)
    }
    val pencil = @Composable {
        if (edit != null) CircleAction("pen", "Изменить метку $time", edit, size = 17)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 144.dp * LocalDensity.current.fontScale + (if (search) 42.dp else 105.dp)
        if (narrow) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    symbol()
                    stamp(Modifier.weight(1f))
                    pencil()
                }
                label(Modifier.padding(end = if (search) 0.dp else 8.dp, bottom = 3.dp))
            }
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            symbol()
            Column(Modifier.weight(1f)) {
                label(Modifier)
                stamp(Modifier)
            }
            pencil()
        }
    }
}

internal fun frameClock(frame: Long, rate: Int): String {
    val ms = frame * 1000 / rate
    return clock(ms) + ".%03d".format(Locale.US, ms % 1000)
}

@Composable
private fun MixOption(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .toggleable(checked, role = Role.Switch, onValueChange = change)
            .heightIn(min = 48.dp).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun PreviewSwitch(mix: Boolean, change: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val monitor = LocalRecorderPalette.current.monitor
    Row(modifier.clip(CircleShape).background(monitor.tabs).selectableGroup().padding(3.dp)) {
        listOf("Оригинал", "Микс").forEachIndexed { index, name ->
            val selected = mix == (index == 1)
            Box(
                Modifier.weight(1f).clip(CircleShape).background(if (selected) monitor.wave else Color.Transparent)
                    .selectable(selected, role = Role.Tab) { if (!selected) change(index == 1) }
                    .heightIn(min = 46.dp).padding(horizontal = 3.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(name, color = if (selected) monitor.panel else Color.White, fontWeight = FontWeight.Medium,
                    fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun TransportRow(
    mix: Boolean, bypass: Boolean, playing: Boolean, preparing: Boolean,
    play: () -> Unit, add: () -> Unit, change: (Boolean) -> Unit
) {
    val monitor = LocalRecorderPalette.current.monitor
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val tight = maxWidth < 150.dp * LocalDensity.current.fontScale + 120.dp
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val caption = if (preparing) "Отмена" else if (playing) "Пауза" else "Слушать"
                if (tight || bypass) {
                    Button(onClick = play, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = monitor.played, contentColor = monitor.panel),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
                        Glyph(if (playing || preparing) "pause-bold" else "play-bold", 20, monitor.panel)
                        Spacer(Modifier.width(6.dp))
                        Text(caption)
                    }
                } else {
                    CircleAction(if (playing || preparing) "pause-bold" else "play-bold",
                        if (preparing) "Отменить подготовку" else if (playing) "Пауза" else "Воспроизвести",
                        play, monitor.played, monitor.panel, 56, 24)
                    PreviewSwitch(mix, change, Modifier.weight(1f))
                }
                CircleAction("bookmark-plus", "Добавить метку", add, monitor.add, monitor.addIcon)
            }
            if (tight && !bypass) PreviewSwitch(mix, change, Modifier.fillMaxWidth())
        }
    }
}

@Composable fun Detail(initial: Take, startFrame: Long, savingEdits: Boolean, back: () -> Unit) {
    val ctx=LocalContext.current
    val app=ctx.applicationContext
    val colors=MaterialTheme.colorScheme
    val monitor = LocalRecorderPalette.current.monitor
    val t = initial
    var markerGroup by rememberSaveable(t.id) { mutableStateOf(MarkerGroup.ALL) }
    val rows = remember(t.marks, markerGroup) { MarkerRows(t.marks, markerGroup) }
    var modal by rememberSaveable(t.id){mutableStateOf("")}
    var index by rememberSaveable(t.id){mutableIntStateOf(-1)}
    var frame by rememberSaveable(t.id) { mutableLongStateOf(startFrame.coerceIn(0L, t.frames)) }
    var mix by rememberSaveable(t.id) { mutableStateOf(!t.config.recipe.bypass) }
    var playing by remember{mutableStateOf(false)}
    var preparing by remember{mutableStateOf(false)}
    var player by remember{mutableStateOf<Preview?>(null)}
    var task by remember{mutableStateOf<Job?>(null)}
    var dragging by remember(t.id){mutableStateOf<Long?>(null)}
    var offset by remember(t.id, t.offset){mutableFloatStateOf(t.offset)}
    val scope=rememberCoroutineScope()
    val owner=LocalLifecycleOwner.current
    val busy by Session.busy.collectAsState()
    val revision by Session.revision.collectAsState()
    val localOnly by produceState(false, t.id, t.media, revision) {
        value = t.media.isNotEmpty() && withContext(Dispatchers.IO) { Store.hasLocalEdits(app, t.id) }
    }
    var retrying by remember(t.id) { mutableStateOf(false) }
    var failure by remember(t.id, revision) { mutableStateOf("") }
    fun release() {
        task?.cancel()
        task=null
        player=null
        playing=false
        preparing=false
    }
    DisposableEffect(owner){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP)release()}
        owner.lifecycle.addObserver(observer)
        onDispose{owner.lifecycle.removeObserver(observer);release()}
    }
    fun save(updated:Take){
        if(t.config!=updated.config||t.offset!=updated.offset||t.originalGain!=updated.originalGain)release()
        TakeEdits.save(app, updated)
    }
    fun seek(to: Long) {
        frame = to.coerceIn(0L, t.frames)
        player?.seek(frame)
    }
    val transcript by produceState<Transcript?>(null,t.id,modal,revision) {
        if (modal.isEmpty()) value = withContext(Dispatchers.IO) { Transcript.read(speechFile(app,t)) }
    }
    val detailList = rememberLazyListState()
    fun jump(to: Long) {
        seek(to.coerceAtMost((t.frames - 1).coerceAtLeast(0L)))
        scope.launch { detailList.animateScrollToItem(1) }
    }
    fun play() {
        if (preparing || playing) { release(); return }
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (frame >= t.frames) frame = 0
        val preview = Preview(frame)
        player = preview
        preparing = true
        task = scope.launch {
            try {
                preview.play(app, t, mix) { current ->
                    if (player === preview) {
                        frame = current
                        preparing = false
                        playing = true
                    }
                }
                if (player === preview) frame = 0L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (player === preview) Session.status.value = when (e) {
                    is java.io.FileNotFoundException, is SecurityException -> "Нет доступа к записи. Выбери папку ещё раз."
                    else -> "Не удалось воспроизвести запись. Проверь исходник и аудиовыход."
                }
            } finally {
                if (player === preview) {
                    player = null
                    task = null
                    playing = false
                    preparing = false
                }
            }
        }
    }
    val close={modal=""}
    fun open(value:String){release();modal=value}
    Column(Modifier.fillMaxSize().padding(horizontal=17.dp)){
        Header("Дубль",back){
            CircleAction("info-circle","О записи",{open("info")})
            CircleAction("share","Экспорт",{open("export")})
        }
        LazyColumn(Modifier.fillMaxSize(),state=detailList,verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=40.dp)){
            item{
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.clickable{open("name")}.padding(vertical=4.dp)){
                    Text(t.title,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=24.sp,letterSpacing=(-.6).sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Glyph("pen",20,colors.primary)
                }
                Text(t.config.short()+"  ·  "+t.config.hz()+"  ·  "+t.config.channel(),color=colors.onSurfaceVariant,fontSize=14.sp)
            }
            item{
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(monitor.panel).padding(16.dp)){
                    val cursor = dragging ?: frame
                    val rate = t.config.rate
                    val elapsed = frameClock(cursor, rate)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stack = maxWidth < 212.dp * LocalDensity.current.fontScale
                        val duration = @Composable {
                            if (preparing) CircularProgressIndicator(Modifier.size(16.dp),color=monitor.wave,strokeWidth=2.dp)
                            else Text(clock(t.millis), color = monitor.wave, fontSize = 14.sp)
                        }
                        val position = @Composable { Text(elapsed, color = monitor.played, fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold) }
                        if (stack) Column { position(); duration() }
                        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) { position(); duration() }
                    }
                    val progress = cursor.toFloat() / t.frames.coerceAtLeast(1L)
                    Wave(t.peaks, Modifier.fillMaxWidth().padding(vertical = 10.dp).height(102.dp).pointerInput(t.frames) {
                        detectTapGestures { seek((t.frames * (it.x.toDouble() / size.width)).roundToLong()) }
                    }, marks = rows.points, end = t.frames, rate = rate, position = progress)
                    Slider(
                        rememberControlledSlider(progress),
                        { dragging = (it.toDouble() * t.frames).roundToLong().coerceIn(0L, t.frames) },
                        Modifier.fillMaxWidth().semantics {
                            contentDescription = "Позиция в записи"
                            stateDescription = elapsed
                        },
                        onValueChangeFinished = { dragging?.let { seek(it) }; dragging = null },
                        colors = SliderDefaults.colors(thumbColor = monitor.played, activeTrackColor = monitor.played,
                            inactiveTrackColor = monitor.track)
                    )
                    TransportRow(mix, t.config.recipe.bypass, playing, preparing,
                        play = ::play, add = { index = -1; open("mark") }, change = { release(); mix = it })
                }
            }
            transcript?.let { text ->
                item { PlaybackText(t,text,dragging ?: frame,playing,{open("speech")},::seek) }
            }
            item {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({open("edit")},Modifier.weight(1f),enabled=!busy && !savingEdits) {
                        Text("Редактировать")
                    }
                    FilledTonalButton({open("video")},Modifier.weight(1f),enabled=!busy) { Text("Видео") }
                }
            }
            item{
                Column(Modifier.fillMaxWidth().background(colors.surfaceContainer,RoundedCornerShape(24.dp)).padding(13.dp)){
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
                        .clickable(onClickLabel = "Настроить обработку", role = Role.Button) { open("preset") }
                        .heightIn(min = 48.dp).padding(5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Glyph("tuning-2", 25, colors.primary)
                        Column(Modifier.weight(1f)) {
                            Text(t.config.recipe.name, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (t.config.recipe.bypass) "Обработка выключена" else "Обработка",
                                color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp)
                        }
                        Glyph("alt-arrow-right", 17, colors.primary)
                    }
                    if (!t.config.recipe.bypass) {
                        Row(Modifier.padding(horizontal = 5.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Поправка усиления", Modifier.weight(1f), fontSize = 14.sp)
                            Text(gainText(offset), color = colors.primary, fontWeight = FontWeight.SemiBold)
                        }
                        Slider(rememberControlledSlider(offset, -24f..24f), { offset=(it*2).roundToInt()/2f },
                            onValueChangeFinished = { save(t.copy(offset = offset)); mix = true },
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription = "Поправка усиления"
                                stateDescription = gainText(offset)
                            })
                        MixOption("Усиление из дубля", t.originalGain) {
                            save(t.copy(originalGain = it)); mix = true
                        }
                        MixOption("Автозащита", t.config.protect) {
                            save(t.copy(config = t.config.copy(protect = it))); mix = true
                        }
                    }
                }
            }
            item {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val audio = @Composable { modifier: Modifier ->
                        FilledTonalButton({ open("export") }, modifier.heightIn(min = 54.dp), enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                            Glyph("share", 19)
                            Spacer(Modifier.width(6.dp))
                            Text("Аудио")
                        }
                    }
                    val resolve = @Composable { modifier: Modifier ->
                        Button({ open("resolve") }, modifier.heightIn(min = 54.dp), enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                            Glyph("folder-with-files", 20)
                            Spacer(Modifier.width(6.dp))
                            Text("Для Resolve")
                        }
                    }
                    if (maxWidth < 248.dp * LocalDensity.current.fontScale) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            audio(Modifier.fillMaxWidth())
                            resolve(Modifier.fillMaxWidth())
                        }
                    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        audio(Modifier.weight(1f))
                        resolve(Modifier.weight(1.4f))
                    }
                }
            }
            if (speechEnabled && transcript==null) item {
                FilledTonalButton({ open("speech") }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !busy) {
                    Glyph("pen", 18)
                    Spacer(Modifier.width(8.dp))
                    Text("Расшифровка")
                }
            }
            item {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val tight = maxWidth < 282.dp * LocalDensity.current.fontScale
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Метки · ${rows.points.size}", Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                        if (tight) CircleAction("history", "История усиления", { open("history") })
                        else TextButton({ open("history") }) { Text("История gain") }
                    }
                }
            }
            if (rows.mixed) item {
                Segments(MarkerGroup.entries.map { it.label }, markerGroup.ordinal) {
                    markerGroup = MarkerGroup.entries[it]
                }
            }
            itemsIndexed(rows.points) { i, m ->
                val time = frameClock(m.frame, t.config.rate)
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainer)
                        .clickable(onClickLabel = "Перейти к метке", role = Role.Button) { jump(m.frame) }
                        .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp)
                ) {
                    MarkerCaption(m, time) { index = rows.sourceIndex(i); open("mark") }
                }
            }
            item{
                TextButton({open("delete")},enabled=!busy){Text("Удалить из библиотеки",color=colors.error)}
            }
        }
    }
    when(modal){
        "edit" -> TrimSheet(t,close)
        "video" -> ExportSheet(t,false,close,video=true)
        "speech" -> SpeechPanel(t, close, ::jump)
        "name"->{
            var value by rememberSaveable{mutableStateOf(t.title)}
            Sheet("Название",close){
                OutlinedTextField(value,{value=it.take(70)},singleLine=true,modifier=Modifier.fillMaxWidth())
                Button({save(t.copy(title=value.trim()));close()},enabled=value.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Сохранить")}
            }
        }
        "info"->Sheet("Об исходнике",close){
            Text(t.input.ifBlank{"Микрофон"},fontWeight=FontWeight.SemiBold)
            Text(t.info)
            Text("Файл · "+formats[t.config.format]+"\n"+t.frames+" аудиокадров\n"+t.basename+"."+t.ext)
            Text(if(t.media.isEmpty())"Внутренняя память prorec" else t.media.toUri().lastPathSegment.orEmpty())
            if (localOnly) {
                Text(failure.ifBlank { "Последние правки пока только в prorec. Подключи папку, чтобы обновить метки и настройки рядом с аудио." },
                    color = colors.onSurfaceVariant)
                OutlinedButton(
                    onClick = {
                        retrying = true
                        scope.launch {
                            try {
                                failure = withContext(Dispatchers.IO) {
                                    if (Store.syncEdit(app, t.id)) "" else Session.status.value
                                }
                            } finally {
                                retrying = false
                            }
                        }
                    },
                    enabled = !retrying && !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) { Text(if (retrying) "Обновляю…" else "Обновить в папке") }
            }
        }
        "history"->Sheet("История усиления",close){
            Text("При смене эффектов автозащита рассчитывается заново. Здесь показаны значения во время записи.",fontSize=14.sp,color=colors.onSurfaceVariant)
            val events=(t.gains.map{it to "Вручную"}+t.autos.map{it to "Авто"}).sortedBy{it.first.frame}
            events.takeLast(250).forEach{(event,name)->
                Text(frameClock(event.frame,t.config.rate)+"   ·   "+name+"   "+gainText(event.db),Modifier.fillMaxWidth().clickable{jump(event.frame);close()}.padding(8.dp))
            }
            if(events.size>250)Text("Показано 250 последних изменений.")
        }
        "preset"->PresetSheet(t.config.recipe,{save(t.copy(config=t.config.copy(recipe=it)));mix=!it.bypass;close()},close,t.config.rate)
        "mark"->{
            val m=t.marks.getOrNull(index)
            val at = m?.frame ?: frame.coerceIn(0L, (t.frames - 1).coerceAtLeast(0L))
            MarkEditor(at, t.config.rate, { mark ->
                if (!markerGroup.includes(mark)) markerGroup = MarkerGroup.ALL
                val updated = t.marks.toMutableList()
                if (m == null) updated.add(mark) else updated[index] = mark
                save(t.copy(marks = updated.sortedBy { it.frame }))
                if (mark.frame != at) frame = mark.frame
                close()
            }, close, t.frames, m, if (m == null) null else ({
                save(t.copy(marks = t.marks.filterIndexed { i, _ -> i != index }))
                close()
            }))
        }
        "export","resolve"->ExportSheet(t,modal=="resolve",close)
        "delete"->AlertDialog(onDismissRequest=close,title={Text("Удалить запись?")},
            text = { Text(when {
                t.media.isBlank() -> "Исходник, метки и настройки этого дубля будут удалены безвозвратно."
                localOnly || savingEdits ->
                    "Последние правки есть только в prorec. При удалении они пропадут. Аудио в выбранной папке останется."
                else -> "Удалится запись из библиотеки prorec. Файлы в выбранной папке приложение не тронет."
            }) },
            confirmButton={TextButton({
                release()
                TakeEdits.remove(app, t)
                close();back()
            }){Text("Удалить",color=colors.error)}},dismissButton={TextButton(close){Text("Отмена")}})
    }
}
