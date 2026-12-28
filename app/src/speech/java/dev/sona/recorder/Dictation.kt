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
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.*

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
    val current = state.takeIf { it.id == live.take.id }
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
                    fontSize=16.sp, lineHeight=22.sp, maxLines=2, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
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
                key(row.start) { FormingText(row.text,current.draft,compact,accent) }
            }
        }
    }
}

@Composable
private fun FormingText(text: String,draft: Boolean,compact: Boolean,accent: androidx.compose.ui.graphics.Color) {
    val ink = MaterialTheme.colorScheme.onSurface
    val tick = remember { Animatable(0f) }
    val births = remember { mutableListOf<Long>() }
    var previous by remember { mutableStateOf("") }
    var origin by remember { mutableLongStateOf(0L) }
    val draftAlpha by animateFloatAsState(if(draft) .64f else 1f,tween(220),label="draft")
    LaunchedEffect(text) {
        val now = android.os.SystemClock.uptimeMillis()
        val prefix = previous.commonPrefixWith(text).length.coerceAtMost(births.size)
        births.subList(prefix,births.size).clear()
        for(i in prefix until text.length) births += now + min(160,(i-prefix)*17)
        previous=text
        origin=now
        tick.snapTo(0f)
        tick.animateTo(930f,tween(930,easing=LinearEasing))
    }
    val last = text.lastIndexOf(' ')+1
    val elapsed = tick.value
    val body = buildAnnotatedString {
        append(text)
        for(i in text.indices) {
            val age = elapsed + (origin - (births.getOrNull(i) ?: origin))
            val p = (age/265f).coerceIn(0f,1f)
            val ease = 1f-(1f-p).pow(3)
            val tint = lerp(accent,ink,((age-145)/600f).coerceIn(0f,1f))
            val alpha = ease * if(i>=last) draftAlpha else 1f
            if (age < 750 || alpha < 1f) addStyle(SpanStyle(color=tint.copy(alpha=alpha),
                baselineShift=BaselineShift(-.21f*(1f-ease))),i,i+1)
        }
    }
    Text(body,fontSize=if(compact) 20.sp else 25.sp,lineHeight=if(compact) 27.sp else 34.sp,
        fontWeight=FontWeight.Medium,letterSpacing=(-.4).sp,color=ink)
}
