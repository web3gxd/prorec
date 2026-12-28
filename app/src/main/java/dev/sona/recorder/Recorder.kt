@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.sona.recorder

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.*
import java.util.Locale

val Coral=Color(0xFFFF825F)
val Lilac=Color(0xffcfbaff)
val Mint=Color(0xff8ce6cb)
val Ink=Color(0xff251d34)
fun markColor(kind:String)=when(kind){
    "good"->Mint;"redo"->Coral;"sync"->Color(0xff96c7ff);"custom"->Lilac;"auto"->Color(0xffff9a70);else->Color(0xffffd681)
}

@Composable
fun Recorder(
    config: Config, live: Live?, busy: Boolean, last: Take?, status: String, starting: Boolean,
    nameMarker: (Long) -> Unit, action: (String) -> Unit
) {
    val context = LocalContext.current
    val c = live?.take?.config ?: config
    val recording = live != null
    val marks = live?.take?.marks.orEmpty()
    val userMarks = remember(marks) { marks.filterNot { it.kind == "auto" } }
    var gain by remember(recording, c.gain) { mutableFloatStateOf(live?.gain ?: c.gain) }
    fun change(db: Float) {
        val next = (db * 2).roundToInt().coerceIn(-48, 48) * .5f
        if (gain == next) return
        gain = next
        if (recording) command(context, "gain") { putExtra("db", next) }
        else setConfig(context, c.copy(gain = next))
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 560.dp && maxWidth > maxHeight * 1.25f
        val short = maxHeight < 660.dp
        val compact = maxHeight < 740.dp
        val pad = if (compact || maxWidth < 360.dp) 12.dp else 18.dp
        val buttonSize = when { short -> 68.dp; compact -> 78.dp; else -> 94.dp }
        val high = maxHeight
        val feedback = when {
            live?.paused == true -> "Пауза"
            recording -> "Идёт запись"
            starting -> "Подключаю микрофон…"
            status.isNotBlank() -> status
            busy -> "Подготовка…"
            else -> "Готов к записи"
        }
        val heading = @Composable { BrandHeader(recording, userMarks.size, compact, action) }
        val clock = @Composable {
            TimePanel(c, live, busy, feedback, compact, short) { action("format") }
        }
        val monitor = @Composable {
            SignalPanel(c, live, busy, userMarks.lastOrNull(), high, compact, short) { action("test") }
        }
        val gainPanel = @Composable { GainPanel(c, live, gain, ::change) }
        val controls = @Composable {
            Transport(live, last, busy, buttonSize, short, nameMarker, action)
        }
        val options = @Composable {
            if (live == null) Setup(c, action)
            else CaptureMessage(live)
        }
        if (live != null && speechEnabled) {
            FocusRecording(live,gain,::change,userMarks.size,compact,short,wide,busy,controls)
        } else if (wide) {
            Row(Modifier.widthIn(max = 1080.dp).fillMaxHeight().padding(horizontal = pad),
                horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(.88f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    heading()
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        clock()
                    }
                    controls()
                }
                Column(Modifier.weight(1.12f).fillMaxHeight().verticalScroll(rememberScrollState())
                    .heightIn(min = high).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                    monitor()
                    gainPanel()
                    options()
                }
            }
        } else {
            Column(Modifier.widthIn(max = 550.dp).fillMaxHeight().padding(horizontal = pad),
                horizontalAlignment = Alignment.CenterHorizontally) {
                heading()
                val reserve = if (short) 86.dp else 132.dp
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = (high - buttonSize - reserve).coerceAtLeast(236.dp)),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
                    clock()
                    Spacer(Modifier.height(if (short) 5.dp else 9.dp))
                    monitor()
                    Spacer(Modifier.height(if (short) 5.dp else 9.dp))
                    gainPanel()
                    if (!recording) Spacer(Modifier.height(7.dp))
                    options()
                }
                controls()
            }
        }
    }
}

@Composable
private fun BrandHeader(recording: Boolean, count: Int, compact: Boolean, action: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val side = if (compact) 27.dp else 30.dp
    Row(Modifier.fillMaxWidth().padding(top = if (compact) 2.dp else 8.dp, bottom = if (compact) 3.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.launcher_fg), null, Modifier.size(side).clip(RoundedCornerShape(29))
            .background(Brush.linearGradient(listOf(Color(0xff403066), Color(0xff181222)))))
        Spacer(Modifier.width(side * (26f / 108)))
        Icon(painterResource(R.drawable.prorec_type), "prorec", Modifier.width(side * (330f / 108)).height(side),
            tint = colors.onBackground)
        Spacer(Modifier.weight(1f))
        if (recording) {
            Surface(shape = CircleShape, color = colors.surfaceContainer) {
                Row(Modifier.clearAndSetSemantics { contentDescription = "Ручных меток $count" }
                    .padding(horizontal = 15.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Glyph("bookmark-bold", 16, colors.primary)
                    Text(count.toString(), fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            CircleAction("music-library-2", "Записи", { action("library") })
            Spacer(Modifier.width(8.dp))
            CircleAction("settings", "Настройки", { action("settings") })
        }
    }
}

@Composable
private fun TimePanel(c: Config, live: Live?, busy: Boolean, label: String,
                      compact: Boolean, short: Boolean, format: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ms = live?.take?.millis ?: 0L
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 310.dp || LocalDensity.current.fontScale > 1.25f
        val base = when { short -> 44; ms >= 3600000 -> 50; compact -> 54; else -> 70 }
        val factor = when { ms >= 360000000 -> 5.6f; ms >= 36000000 -> 5.0f; ms >= 3600000 -> 4.4f; else -> 3.65f }
        val width = maxWidth
        val size = with(LocalDensity.current) { minOf(base.toFloat(), (width / factor).toSp().value).sp }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(9.dp).clip(CircleShape)
                    .background(if (live != null && !live.paused) Coral else colors.tertiary))
                Text(label, fontWeight = FontWeight.Medium, color = if (label.startsWith("Сохранено")) colors.tertiary
                    else colors.onSurfaceVariant, fontSize = 15.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            Text(buildAnnotatedString {
                append(clock(ms))
                withStyle(SpanStyle(color = colors.primary, fontSize = .58.em, letterSpacing = (-.03).em)) {
                    append(".%02d".format(Locale.US, ms / 10 % 100))
                }
            }, style = TextStyle(fontFamily = Onest, fontSize = size, fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum", letterSpacing = (-.04).em),
                maxLines = 1, softWrap = false, modifier = Modifier.padding(vertical = if (short) 0.dp else 3.dp)
                    .clearAndSetSemantics { contentDescription = "Длительность " + clock(ms) })
            if (live == null || !speechEnabled) Row(Modifier.clip(CircleShape).background(colors.surfaceContainer)
                .clickable(enabled = live == null && !busy, role = Role.Button, onClickLabel = "Формат", onClick = format)
                .padding(horizontal = if (narrow) 11.dp else 15.dp, vertical = if (short) 6.dp else 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val sep = if (narrow) " · " else "   ·   "
                Text(c.short() + sep + c.hz() + sep + c.channel(), Modifier.weight(1f, fill = false),
                    color = colors.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center)
                if (live == null) Glyph("alt-arrow-down", 15, colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SignalPanel(c: Config, live: Live?, busy: Boolean, lastMark: Mark?, high: Dp,
                        compact: Boolean, short: Boolean, test: () -> Unit) {
    var showMark by remember { mutableStateOf(false) }
    LaunchedEffect(lastMark) {
        if (lastMark != null) {
            showMark = true
            delay(1800)
        }
        showMark = false
    }
    val monitor = LocalRecorderPalette.current.monitor
    val shape = RoundedCornerShape(if (short) 24.dp else 31.dp)
    val context = LocalContext.current
    val space by produceState<Long?>(null, c.format, c.rate, c.channels, busy, live == null) {
        if (live == null) {
            value = withContext(Dispatchers.IO) {
                val free = android.os.StatFs(context.filesDir.absolutePath).availableBytes
                (free - 64L * 1024 * 1024).coerceAtLeast(0) / c.captureBytesPerSecond
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape)
        .background(Brush.linearGradient(listOf(monitor.top, monitor.bottom)))) {
        val tight = maxWidth < 326.dp || LocalDensity.current.fontScale > 1.25f
        val eventWidth = maxWidth * .45f
        val largeText = LocalDensity.current.fontScale > 1.55f
        val graphHeight = when {
            short -> if (live != null) 50.dp else 61.dp
            compact -> 74.dp
            else -> (high * .137f).coerceIn(88.dp, 140.dp)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = if (tight) 12.dp else 17.dp,
            vertical = when { short -> 9.dp; compact -> 12.dp; else -> 16.dp })) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (!largeText) Glyph("microphone-3-bold", 18, monitor.wave)
                val input = live?.take?.input?.ifBlank { "Подключение…" } ?: c.deviceName.ifBlank { "Автовыбор" }
                Text(input, Modifier.weight(1f), fontSize = 14.sp, maxLines = if (largeText) 2 else 1,
                    overflow = TextOverflow.Ellipsis, color = monitor.title, fontWeight = FontWeight.Medium)
                if (live == null) {
                    Text(if (tight) "Проверить" else "Проверить вход", Modifier.clip(CircleShape)
                        .background(monitor.button).clickable(enabled = !busy, role = Role.Button, onClick = test)
                        .padding(horizontal = 12.dp, vertical = if (short) 7.dp else 10.dp),
                        color = monitor.buttonText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                } else {
                    val text = when {
                        showMark && lastMark != null -> "✓ " + lastMark.label
                        live.paused -> "Пауза"
                        tight -> "dBFS"
                        else -> "PEAK  ·  dBFS"
                    }
                    Text(text, color = if (live.paused || showMark) monitor.played else monitor.wave, fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = eventWidth))
                }
            }
            val scale = live != null && !short && !tight
            val graph = Modifier.padding(vertical = if (short) 3.dp else 6.dp).fillMaxWidth()
                .height(if (scale) graphHeight - 13.dp else graphHeight)
            if (live != null) {
                Wave(live.wave, graph, live = true, marks = live.take.marks, end = live.take.frames, rate = c.rate)
                key(live.paused) {
                    Meter("Вход", live.peak, live.take.frames, stereo = live.stereo?.input)
                    Spacer(Modifier.height(2.dp))
                    Meter("Выход", live.out, live.take.frames, stereo = live.stereo?.output)
                    if (scale) MeterScale(live.stereo != null)
                }
            } else {
                Ribbon(graph)
                val seconds = space
                val time = if (seconds == null) "Оценка места…" else when {
                    seconds < 60 -> "Меньше минуты"
                    seconds < 3600 -> "≈ ${seconds / 60} мин"
                    else -> "≈ ${seconds / 3600} ч ${seconds / 60 % 60} мин"
                }
                val protected = c.protect && !c.recipe.bypass
                val tint = if (protected) monitor.played else monitor.wave
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (tight || seconds == null || seconds < 60) time else "Доступно $time", Modifier.weight(1f),
                        fontSize = 12.sp, color = if (seconds != null && seconds < 60) Coral else monitor.hint)
                    Glyph("shield-check", 16, tint)
                    Text(if (protected) "Автозащита" else "Вручную", color = tint, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun FocusRecording(live: Live, gain: Float, change: (Float) -> Unit, count: Int,
                           compact: Boolean, short: Boolean, wide: Boolean, busy: Boolean,
                           controls: @Composable () -> Unit) {
    val c = live.take.config
    val colors = MaterialTheme.colorScheme
    val monitor = LocalRecorderPalette.current.monitor
    var details by remember(live.take.id) { mutableStateOf(false) }
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, tween(280, easing=FastOutSlowInEasing)) }
    val title = @Composable {
        Column(Modifier.graphicsLayer {
            alpha=enter.value
            translationY=(enter.value-1f)*12.dp.toPx()
        }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Glyph("bookmark-bold",19,colors.primary)
                    Text("$count",fontWeight=FontWeight.Bold)
                }
                FilledTonalButton({ details=true },contentPadding=PaddingValues(horizontal=15.dp)) {
                    Glyph("tuning-2",19)
                    Spacer(Modifier.width(7.dp))
                    Text(if(c.recipe.bypass) "Вход" else gainText(gain), fontWeight=FontWeight.Bold)
                }
            }
            TimePanel(c,live,busy,if(live.paused) "Пауза" else "Идёт запись",compact,short) {}
        }
    }
    val dock = @Composable {
        Box(Modifier.graphicsLayer {
            alpha=.55f+.45f*enter.value
            translationY=(1f-enter.value)*10.dp.toPx()
        }) { controls() }
    }
    val graph = @Composable {
        Column(Modifier.fillMaxWidth().graphicsLayer {
            alpha=enter.value
            scaleY=.80f+.20f*enter.value
        }.clip(RoundedCornerShape(if(compact) 26.dp else 34.dp))
            .background(Brush.linearGradient(listOf(monitor.top,monitor.bottom)))
            .clickable(onClickLabel="Уровни и усиление") { details=true }
            .padding(horizontal=16.dp,vertical=if(compact) 9.dp else 15.dp)) {
            Wave(live.wave, Modifier.fillMaxWidth().height(if(short) 64.dp else if(compact) 86.dp else 116.dp),
                live=true,marks=live.take.marks,end=live.take.frames,rate=c.rate)
            Spacer(Modifier.height(6.dp))
            Meter("Вход",live.peak,live.take.frames,stereo=live.stereo?.input)
        }
        if(live.message.isNotBlank()) Text(live.message, color=colors.error,
            fontWeight=FontWeight.Medium, fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.padding(top=6.dp).semantics { liveRegion=LiveRegionMode.Polite })
    }
    val caption = @Composable { modifier: Modifier ->
        LiveText(live,modifier.graphicsLayer {
            alpha=enter.value
            translationY=(1f-enter.value)*22.dp.toPx()
        },compact)
    }
    if(wide) {
        Row(Modifier.widthIn(max=1100.dp).fillMaxHeight().padding(horizontal=16.dp),
            horizontalArrangement=Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment=Alignment.CenterHorizontally) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { title() }
                dock()
            }
            Column(Modifier.weight(1.25f).fillMaxHeight()) {
                graph()
                caption(Modifier.fillMaxWidth().weight(1f))
            }
        }
    } else {
        Column(Modifier.widthIn(max=550.dp).fillMaxHeight().padding(horizontal=if(compact) 12.dp else 18.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val height=maxHeight.coerceAtLeast(if(compact) 405.dp else 525.dp)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(height),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    title()
                    Spacer(Modifier.height(if(compact) 6.dp else 14.dp))
                    graph()
                    Spacer(Modifier.height(if(compact) 6.dp else 14.dp))
                    caption(Modifier.fillMaxWidth().weight(1f))
                }
            }
            dock()
        }
    }
    if(details) Sheet("Звук", { details=false }) {
        GainPanel(c,live,gain,change)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(monitor.panel).padding(14.dp)) {
            Meter("Вход",live.peak,live.take.frames,stereo=live.stereo?.input)
            Meter("Выход",live.out,live.take.frames,stereo=live.stereo?.output)
            MeterScale(live.stereo!=null)
        }
        Text(live.take.input.ifBlank { c.deviceName.ifBlank { "Автовыбор" } },fontWeight=FontWeight.SemiBold)
        Caption(c.short()+" · "+c.hz()+" · "+c.channel())
        CaptureMessage(live)
    }
}

@Composable
private fun GainPanel(c: Config, live: Live?, gain: Float, change: (Float) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(colors.surfaceContainer)
        .padding(horizontal = 14.dp, vertical = 7.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (c.recipe.bypass) "Оригинал · gain выключен" else "Усиление", Modifier.weight(1f),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            if (!c.recipe.bypass) {
                if (live != null && live.autoDb < -.05f) {
                    Text("Авто " + gainText(live.autoDb), Modifier.padding(end = 8.dp),
                        fontSize = 12.sp, color = colors.error)
                }
                Text(gainText(gain), color = colors.primary, fontWeight = FontWeight.Bold,
                    fontSize = 17.sp, style = TextStyle(fontFamily = Onest, fontFeatureSettings = "tnum"))
            }
        }
        if (!c.recipe.bypass) GainControl(gain, change)
        else Text("Обработка отключена", color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(6.dp))
    }
}

@Composable
private fun CaptureMessage(live: Live) {
    val c = live.take.config
    val colors = MaterialTheme.colorScheme
    val info = when {
        live.message.isNotEmpty() -> live.message
        c.recipe.bypass -> "Оригинал · обработка отключена"
        c.protect -> c.recipe.name + "   ·   Автозащита включена"
        else -> c.recipe.name + "   ·   Ручной режим"
    }
    Text(info, Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (live.message.isEmpty()) colors.onSurfaceVariant else colors.error,
        fontSize = 14.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
}

@Composable
private fun Setup(c: Config, action: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Choice("microphone-3", "Микрофон", c.deviceName.ifBlank { "Автовыбор" }, Modifier.weight(1f), false) { action("input") }
        Choice("tuning-2", "Обработка", c.recipe.name, Modifier.weight(1f), true) { action("preset") }
    }
}

@Composable
private fun Choice(icon: String, label: String, value: String, modifier: Modifier, accent: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fg = if (accent) colors.onPrimaryContainer else colors.onSurface
    BoxWithConstraints(modifier.clip(RoundedCornerShape(22.dp))
        .background(if (accent) colors.primaryContainer else colors.surfaceContainer)
        .clickable(role = Role.Button, onClick = onClick)) {
        val tight = maxWidth < 150.dp || LocalDensity.current.fontScale > 1.15f
        Row(Modifier.padding(horizontal = 13.dp, vertical = if (tight) 10.dp else 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            if (!tight) Glyph(icon, 22, fg)
            Column(Modifier.weight(1f)) {
                Text(label, color = fg.copy(alpha = .8f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(value, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Transport(live: Live?, last: Take?, busy: Boolean, size: Dp, short: Boolean,
                      nameMarker: (Long) -> Unit, action: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val recording = live != null
    val corner by animateDpAsState(if (recording) size * .29f else size * .5f,
        spring(dampingRatio = .66f, stiffness = 450f), label = "record")
    val large = LocalDensity.current.fontScale > 1.35f
    Column(Modifier.fillMaxWidth().padding(top = if (short) 4.dp else 8.dp, bottom = if (short) 4.dp else 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = size + 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            if (recording) {
                val press = remember { MutableInteractionSource() }
                var captured by remember { mutableLongStateOf(-1L) }
                LaunchedEffect(press) {
                    press.interactions.collect { event ->
                        when (event) {
                            is PressInteraction.Press -> captured = Session.latestFrame
                            is PressInteraction.Cancel -> captured = -1
                        }
                    }
                }
                fun markPosition(): Long {
                    val frame = if (captured < 0L) Session.latestFrame else captured
                    captured = -1
                    return frame
                }
                ActionTile("bookmark-bold", "Метка", large, press, {
                    val frame = markPosition()
                    command(context, "mark") { putExtra("frame", frame) }
                }, { nameMarker(markPosition()) })
            }
            Box(Modifier.size(size + 10.dp).border(2.dp, Coral.copy(alpha = .65f), RoundedCornerShape(corner + 4.dp))
                .padding(5.dp).clip(RoundedCornerShape(corner)).background(Coral)
                .clickable(enabled = !busy, role = Role.Button) {
                    if (recording) command(context, "stop") else action("start")
                }.semantics { contentDescription = when {
                    recording -> "Стоп"
                    busy -> "Подготовка"
                    else -> "Начать запись"
                } }, contentAlignment = Alignment.Center) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(32.dp), color = Ink)
                    recording -> Box(Modifier.size(size * .34f)
                        .background(Color(0xff4c1a10), RoundedCornerShape(size * .085f)))
                    else -> Glyph("microphone-3-bold", if (short) 35 else 42, Color(0xff4c1a10))
                }
            }
            if (live != null) {
                ActionTile(if (live.paused) "play-bold" else "pause-bold",
                    if (live.paused) "Дальше" else "Пауза", large, remember { MutableInteractionSource() },
                { command(context, if (live.paused) "resume" else "pause") })
            }
        }
        if (!short && !large) {
            when {
                recording && speechEnabled -> Spacer(Modifier.height(9.dp))
                recording -> Text("Удерживай метку, чтобы выбрать тип", color = colors.onSurfaceVariant,
                    fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                last != null -> Text("Последняя  ·  " + last.title + "   ›", fontSize = 13.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = colors.primary,
                    modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { action("recent") }
                        .padding(horizontal = 12.dp, vertical = 10.dp))
                else -> Text("Начать запись", color = colors.onSurfaceVariant, fontSize = 14.sp,
                    modifier = Modifier.padding(9.dp))
            }
        }
    }
}

@Composable
private fun ActionTile(icon: String, label: String, large: Boolean, source: MutableInteractionSource,
                       tap: () -> Unit, hold: (() -> Unit)? = null) {
    Column(Modifier.width(78.dp).heightIn(min = 60.dp).clip(RoundedCornerShape(23.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .combinedClickable(interactionSource = source, indication = LocalIndication.current, role = Role.Button,
            onClick = tap, onLongClick = hold, onLongClickLabel = if (hold != null) "Выбрать тип метки" else null)
        .semantics { if (large) contentDescription = label }
        .padding(vertical = 11.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
        Glyph(icon, if (large) 28 else 24, MaterialTheme.colorScheme.primary)
        if (!large) Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable fun GainControl(value:Float,change:(Float)->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        IconButton(onClick={change((value-.5f).coerceAtLeast(-24f))}){Text("−",fontSize=25.sp,modifier=Modifier.semantics{contentDescription="Убавить усиление"})}
        Slider(state=rememberControlledSlider(value,-24f..24f),onValueChange={change((it*2).roundToInt()*.5f)},
            modifier=Modifier.weight(1f).semantics{contentDescription="Усиление";stateDescription=gainText(value)})
        IconButton(onClick={change((value+.5f).coerceAtMost(24f))}){Text("+",fontSize=24.sp,modifier=Modifier.semantics{contentDescription="Добавить усиление"})}
    }
}
private val meterLabel = 45.dp
private val meterValue = 42.dp
private val meterChannel = 11.dp
private val meterTicks = intArrayOf(-60, -48, -36, -24, -12, 0)

/** Center the labels on segment boundaries. Leave the values readable at large font scales instead. */
@Composable
private fun MeterScale(stereo: Boolean) {
    val start = 4.dp + meterLabel + 7.dp + if (stereo) meterChannel + 6.dp else 0.dp
    val end = 4.dp + meterValue + 6.dp
    Layout(
        modifier = Modifier.fillMaxWidth().padding(start = start, end = end).clearAndSetSemantics {},
        content = {
            for (db in meterTicks) {
                Text(db.toString().replace('-', '−'), fontSize = 10.sp, lineHeight = 13.sp,
                    color = LocalRecorderPalette.current.monitor.scale, style = TextStyle(fontFamily = Onest, fontFeatureSettings = "tnum"))
            }
        }
    ) { items, constraints ->
        val labels = items.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        layout(constraints.maxWidth, labels.maxOf { it.height }) {
            labels.forEachIndexed { index, label ->
                val x = constraints.maxWidth * index / labels.lastIndex
                label.place(x - label.width / 2, 0)
            }
        }
    }
}

@Composable
fun Meter(label: String, amplitude: Float, frame: Long, modifier: Modifier = Modifier, stereo: ChannelPeaks? = null) {
    val roomy = LocalDensity.current.fontScale > 1.25f
    val monitor = LocalRecorderPalette.current.monitor
    Row(modifier.fillMaxWidth().background(monitor.meter, RoundedCornerShape(8.dp))
        .padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(label, Modifier.width(if (roomy) 62.dp else meterLabel).clearAndSetSemantics {},
            color = monitor.meterLabel, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(Modifier.weight(1f)) {
            if (stereo == null) MeterLine(label, amplitude, frame, roomy)
            else {
                MeterLine("$label, левый", stereo.left, frame, roomy, "L")
                MeterLine("$label, правый", stereo.right, frame, roomy, "R")
            }
        }
    }
}

@Composable
private fun MeterLine(label: String, amplitude: Float, frame: Long, roomy: Boolean, channel: String = "") {
    val level = db(amplitude)
    val hold = remember(label) { PeakHold() }
    var held by remember(label) { mutableFloatStateOf(level) }
    // Consecutive identical peaks (including clipping) refresh the hold until the last block.
    LaunchedEffect(label, frame, level) {
        do {
            held = hold.update(android.os.SystemClock.elapsedRealtime(), level)
            if (held <= level) break
            delay(40)
        } while (true)
    }
    val current = segmentIndex(level)
    val highest = segmentIndex(held)
    val shown = if (held < -90f) "−∞" else "%.1f".format(Locale.US, held)
    val stereo = channel.isNotEmpty()
    val monitor = LocalRecorderPalette.current.monitor
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$label, пик $shown dBFS" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (stereo) Text(channel, Modifier.width(if (roomy) 17.dp else meterChannel), color = monitor.wave,
            fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1, fontWeight = FontWeight.SemiBold)
        Canvas(Modifier.weight(1f).height(if (stereo) 7.dp else 10.dp)) {
            val step = size.width / 40
            val gap = minOf(1.6.dp.toPx(), step * .34f)
            repeat(40) { i ->
                val tint = when {
                    i >= 38 -> Coral
                    i >= 32 -> Color(0xffffdb83)
                    else -> Mint
                }
                drawRoundRect(if (i <= current || i == highest) tint else monitor.meterOff,
                    Offset(step * i, 0f), Size((step - gap).coerceAtLeast(.5f), size.height),
                    CornerRadius(minOf(step, 3.dp.toPx())))
            }
        }
        Text(shown, Modifier.width(if (roomy) 68.dp else meterValue), maxLines = 1,
            textAlign = TextAlign.End, color = if (held >= -.1f) Coral else monitor.meterValue,
            fontSize = 12.sp, lineHeight = if (stereo) 15.sp else 20.sp,
            style = TextStyle(fontFamily = Onest, fontFeatureSettings = "tnum"))
    }
}

@Composable fun Wave(points:List<Float>,modifier:Modifier,live:Boolean=false,marks:List<Mark> = emptyList(),end:Long=0,rate:Int=48000,position:Float?=null){
    val monitor = LocalRecorderPalette.current.monitor
    // A small playout buffer lets the display scroll at refresh rate between audio packets.
    val cursor = remember(live,rate) { mutableLongStateOf(end) }
    if (live) {
        val target by rememberUpdatedState(end)
        LaunchedEffect(rate) {
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val step = (now-last)*rate/1_000_000_000L
                last = now
                val lag = target-cursor.longValue
                cursor.longValue = when {
                    lag < 0 || lag > rate/2 -> target
                    lag > 0 -> minOf(target, cursor.longValue + (step + (lag-rate/12)/8).coerceAtLeast(step/2 + 1))
                    else -> target
                }
                if (cursor.longValue == target) {
                    snapshotFlow { target }.first { it != cursor.longValue }
                    last = withFrameNanos { it }
                }
            }
        }
    }
    Canvas(modifier.clipToBounds()){
        val mid=size.height/2
        val n=(size.width/3.5.dp.toPx()).toInt().coerceIn(20,140)
        val dx=size.width/n
        val start=if(live)points.size-n else 0
        val full=if(live)1f else (points.maxOrNull()?:1f).coerceAtLeast(.001f)
        val overview = if (live) null else PeakColumns(points, end, rate, n)
        val shift = if (live) (ceil(end * 25.0 / rate) - cursor.longValue * 25.0 / rate).toFloat().coerceIn(0f,14f) else 0f
        val thin = 1.dp.toPx()
        val width = dx*.61f
        if (live) drawLine(monitor.silent,Offset(0f,mid),Offset(size.width,mid),thin)
        for (i in -ceil(shift).toInt() until n) {
            val v = overview?.peak(i) ?: points.getOrNull(start + i) ?: 0f
            val h=if (live) mid*.94f*waveHeight(v) else max(thin,mid*.94f*(v/full).coerceIn(0f,1f).pow(.62f))
            if (live && h < thin*.5f) continue
            val x=(i+.5f+shift)*dx
            val color=when{v>=INPUT_PEAK->Coral;v>.7f->Color(0xffffd39c);v==0f->monitor.silent;position!=null&&i<n*position->monitor.played;else->monitor.wave}
            drawLine(color,Offset(x,mid-h),Offset(x,mid+h),if(live) min(width,h*1.5f) else width,StrokeCap.Round)
        }
        if(end>0 && size.width >= 4f)marks.forEach{m->
            val f=if(live) liveMarkFraction(m.frame, end, rate, n) + shift/n else m.frame.toFloat()/end
            if(f in 0f..1f){
                val x=(size.width*f).coerceIn(2f,size.width-2)
                drawLine(markColor(m.kind),Offset(x,0f),Offset(x,size.height),1.2.dp.toPx())
                drawCircle(markColor(m.kind),3.dp.toPx(),Offset(x,4.dp.toPx()))
            }
        }
        if(position!=null)drawLine(Color.White,Offset(position*size.width,0f),Offset(position*size.width,size.height),2.dp.toPx())
    }
}
@Composable private fun Ribbon(modifier:Modifier){
    val monitor = LocalRecorderPalette.current.monitor
    val gradient = remember(monitor) { Brush.horizontalGradient(listOf(monitor.played, monitor.wave, Color(0xffffa780))) }
    Canvas(modifier){
        val mid=size.height*.51f
        repeat(13){j->
            val a=j/12f
            val path=Path()
            for(i in 0..180){
                val x=i/180f
                val env=sin(PI*x).toFloat().pow(1.3f)
                val ph=x*PI*4.4+a*1.72
                val y=mid+mid*env*(sin(ph)*.68+sin(x*PI*7.6-a*2.7)*.29).toFloat()
                if(i==0)path.moveTo(0f,y) else path.lineTo(x*size.width,y)
            }
            drawPath(path,gradient,alpha=.32f+.56f*a,style=androidx.compose.ui.graphics.drawscope.Stroke(width=(.75f+a*.42f).dp.toPx()))
        }
    }
}
