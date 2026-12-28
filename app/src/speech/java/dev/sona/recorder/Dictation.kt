package dev.sona.recorder

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle


@Composable
internal fun SpeechSettings() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("sona",0) }
    var on by remember { mutableStateOf(prefs.getBoolean("liveText",true)) }
    var split by remember { mutableStateOf(prefs.getBoolean("liveSpeakers",true)) }
    var lang by remember { mutableIntStateOf(prefs.getInt("liveLang",0)) }
    Label("Текст во время записи")
    fun toggle(value: Boolean) { on = value; prefs.edit { putBoolean("liveText",value) } }
    Row(Modifier.fillMaxWidth().clickable { toggle(!on) },verticalAlignment=Alignment.CenterVertically) {
        Text("Распознавать речь",Modifier.weight(1f))
        Switch(on,::toggle)
    }
    AnimatedVisibility(on) {
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Segments(listOf("Русский","English","Українська"),lang) { lang=it; prefs.edit { putInt("liveLang",it) } }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("Разделять спикеров",Modifier.weight(1f))
                Switch(split,{ split=it; prefs.edit { putBoolean("liveSpeakers",it) } })
            }
            Caption("Текст сохраняется на телефоне. Номера спикеров во время записи предварительные.")
        }
    }
}

@Composable
internal fun LiveText(live: Live, modifier: Modifier, compact: Boolean) {
    val state by captions.collectAsStateWithLifecycle()
    val incoming = state.takeIf { it.id == live.take.id }
    var displayed by remember(live.take.id) { mutableStateOf<CaptionState?>(null) }
    // Coalesce unstable partial revisions without delaying appends or final results.
    val latest by rememberUpdatedState(incoming)
    LaunchedEffect(live.take.id) {
        snapshotFlow { latest }.collect { next ->
            val old = displayed?.rows?.lastOrNull()?.text.orEmpty()
            val text = next?.rows?.lastOrNull()?.text.orEmpty()
            if (next?.draft == true && !text.startsWith(old)) {
                delay(180)
                // TinyASR may drop the last token briefly while replacing it.
                val pending = latest
                val revised = pending?.rows?.lastOrNull()?.text.orEmpty()
                if (pending?.draft == true && revised.length < old.length && old.startsWith(revised)) delay(150)
            }
            displayed = latest
        }
    }
    val current = displayed
    val row = current?.rows?.lastOrNull()
    val colors = MaterialTheme.colorScheme
    val speaker = row?.speaker ?: 0
    val accent by animateColorAsState(if (speaker > 0 && speaker%2 == 0) colors.tertiary else colors.primary,
        tween(200), label="voice")
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) {
        if (scroll.maxValue != Int.MAX_VALUE) scroll.animateScrollTo(scroll.maxValue, tween(180))
    }
    Column(modifier.padding(horizontal=7.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        val prior = current?.rows?.dropLast(1)?.lastOrNull()
        AnimatedVisibility(prior != null && !compact,
            enter = fadeIn(tween(190)) + expandVertically(tween(210)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(150))) {
            if (prior != null) {
                val label = if(prior.speaker > 0 && prior.speaker != speaker) "Спикер ${prior.speaker}   " else ""
                Text(label + prior.text.takeLast(88), color=colors.onSurfaceVariant.copy(alpha=.78f),
                    fontSize=16.sp, lineHeight=22.sp, minLines=2, maxLines=2, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Surface(shape=CircleShape,color=accent.copy(alpha=.12f),contentColor=accent) {
                Row(Modifier.padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Glyph("microphone-3",16,accent)
                    AnimatedContent(speaker,transitionSpec={
                        (fadeIn(tween(160))+slideInVertically { it/3 }) togetherWith fadeOut(tween(100))
                    },label="speaker") { id ->
                        Text(if(id>0) "Спикер $id" else "Текст",fontWeight=FontWeight.SemiBold, fontSize=14.sp)
                    }
                }
            }
            if (row!=null) Text(clock(row.start/16),color=colors.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
        }
        if(row==null) {
            Text(current?.note?.ifBlank { null } ?: when {
                live.paused -> "Запись на паузе"
                current==null -> "Распознавание выключено"
                else -> "Здесь появятся слова…"
            },color=colors.onSurfaceVariant,fontSize=if(compact) 18.sp else 22.sp)
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                FormingText(row.text,current.draft,compact,accent)
            }
        }
    }
}

@Composable
private fun FormingText(text: String,draft: Boolean,compact: Boolean,accent: androidx.compose.ui.graphics.Color) {
    val ink = MaterialTheme.colorScheme.onSurface
    val reveal = remember { Animatable(1f) }
    var shown by remember { mutableStateOf("") }
    var from by remember { mutableIntStateOf(0) }
    LaunchedEffect(text) {
        // A revised timestamp or spelling must never replay an existing sentence.
        val append = text.startsWith(shown)
        from = if (append) shown.length else text.length
        shown = text
        if (append) {
            reveal.snapTo(0f)
            reveal.animateTo(1f,tween(170,easing=LinearOutSlowInEasing))
        }
    }
    val draftAlpha by animateFloatAsState(if(draft) .78f else 1f,tween(160),label="draft")
    val body = buildAnnotatedString {
        append(shown)
        val last = shown.lastIndexOf(' ') + 1
        val t = reveal.value
        if (from < shown.length && t < 1f) {
            val tint = lerp(accent,ink,t).copy(alpha=.35f+.65f*t)
            addStyle(SpanStyle(color=tint),from,shown.length)
            if (draft) addStyle(SpanStyle(color=tint.copy(alpha=tint.alpha*draftAlpha)),maxOf(last,from),shown.length)
        } else if (draftAlpha < 1f && last < shown.length) {
            addStyle(SpanStyle(color=ink.copy(alpha=draftAlpha)),last,shown.length)
        }
    }
    Text(body,fontSize=if(compact) 20.sp else 25.sp,lineHeight=if(compact) 27.sp else 34.sp,
        fontWeight=FontWeight.Medium,letterSpacing=(-.4).sp,color=ink)
}
