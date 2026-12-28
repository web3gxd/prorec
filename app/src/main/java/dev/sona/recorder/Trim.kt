package dev.sona.recorder

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.roundToLong

internal data class Span(val a: Long, val b: Long) {
    init { require(a >= 0 && b > a) }
    val length get() = b-a
}

internal fun List<Span>.edit(a: Long,b: Long,keep: Boolean): List<Span> = buildList {
    for (s in this@edit) {
        if (keep) {
            if (maxOf(a,s.a)<minOf(b,s.b)) add(Span(maxOf(a,s.a),minOf(b,s.b)))
        } else {
            if (s.a < a) add(Span(s.a,minOf(s.b,a)))
            if (s.b > b) add(Span(maxOf(s.a,b),s.b))
        }
    }
}

internal fun Take.trimmed(parts: List<Span>,fresh: Take): Take {
    val gain = mutableListOf<Gain>()
    val marksOut = mutableListOf<Mark>()
    var at = 0L
    val curve = gains.sortedBy { it.frame }
    for (part in parts) {
        gain += Gain(at,curve.lastOrNull { it.frame <= part.a }?.db ?: config.gain)
        for (g in curve) if (g.frame > part.a && g.frame < part.b) gain += g.copy(frame=at+g.frame-part.a)
        for (m in marks) if (m.frame >= part.a && m.frame < part.b) marksOut += m.copy(frame=at+m.frame-part.a)
        at += part.length
    }
    return fresh.copy(title=title.take(75)+" · Монтаж",frames=at,gains=gain,marks=marksOut,input=input,
        originalGain=originalGain,offset=offset)
}

internal fun Transcript.trimmed(parts: List<Span>,rate: Int): Transcript {
    val out = mutableListOf<Line>()
    var at = 0L
    for (part in parts) {
        val a = part.a*16000/rate
        val b = part.b*16000/rate
        val shift = at*16000/rate-a
        for ((i,line) in lines.withIndex()) {
            if (line.words.isEmpty()) {
                // Older rows have no word boundaries. Never include a partly deleted sentence.
                val end = lines.getOrNull(i+1)?.start ?: Long.MAX_VALUE
                if (line.start >= a && end <= b) out += line.copy(start=line.start+shift)
                continue
            }
            val words = line.words.filter { it.start >= a && it.end <= b && it.start < b }
                .map { it.copy(start=it.start+shift,end=it.end+shift) }
            if (words.isNotEmpty()) out += Line(words.first().start,line.speaker,words.phrase(),words)
        }
        at += part.length
    }
    return copy(lines=out)
}

@Composable
internal fun TrimSheet(t: Take,close: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val rate = t.config.rate
    val history = remember { mutableStateListOf(listOf(Span(0,t.frames))) }
    val parts = history.last()
    var selection by remember { mutableStateOf(0f..1f) }
    val a = (selection.start.toDouble()*t.frames).roundToLong()
    val b = (selection.endInclusive.toDouble()*t.frames).roundToLong()
    val busy by Session.busy.collectAsState()
    fun apply(keep: Boolean) { history += parts.edit(a,b,keep); selection=0f..1f }
    Sheet("Монтаж",close) {
        Caption("Выдели фрагмент на исходной шкале. Затем оставь его или вырежи. Можно сделать несколько вырезов.")
        val monitor = LocalRecorderPalette.current.monitor
        val shade = monitor.wave.copy(alpha=.20f)
        Box(Modifier.fillMaxWidth().background(monitor.panel,RoundedCornerShape(18.dp)).padding(12.dp)) {
            Wave(t.peaks, Modifier.fillMaxWidth().height(100.dp).drawBehind {
                drawRect(shade,Offset(size.width*selection.start,0f),Size(size.width*(selection.endInclusive-selection.start),size.height))
            },marks=t.marks,end=t.frames,rate=rate)
            Spacer(Modifier.fillMaxWidth().height(100.dp).drawBehind {
                var last = 0L
                for (p in parts) {
                    drawRect(monitor.panel.copy(alpha=.9f),Offset(size.width*last/t.frames,0f),Size(size.width*(p.a-last)/t.frames,size.height))
                    last=p.b
                }
                drawRect(monitor.panel.copy(alpha=.9f),Offset(size.width*last/t.frames,0f),Size(size.width*(t.frames-last)/t.frames,size.height))
            })
        }
        RangeSlider(selection,{selection=it},modifier=Modifier.padding(horizontal=12.dp),enabled=!busy)
        fun nudge(start: Boolean,delta: Int) {
            val step = delta*rate/10L
            selection = if (start) (a+step).coerceIn(0,b).toFloat()/t.frames..selection.endInclusive
                else selection.start..(b+step).coerceIn(a,t.frames).toFloat()/t.frames
        }
        for (start in listOf(true,false)) Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text((if(start) "От   " else "До   ")+frameClock(if(start) a else b,rate),Modifier.weight(1f))
            TextButton({nudge(start,-1)},enabled=!busy) { Text("−0,1 с") }
            TextButton({nudge(start,1)},enabled=!busy) { Text("+0,1 с") }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for (keep in listOf(true,false)) {
                val changed = parts.edit(a,b,keep)
                FilledTonalButton({apply(keep)},Modifier.weight(1f),
                    enabled=!busy && a<b && changed.isNotEmpty() && changed!=parts) {
                    Text(if (keep) "Оставить" else "Вырезать")
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text("Итог   "+frameClock(parts.sumOf { it.length },rate),Modifier.weight(1f))
            TextButton({history.removeAt(history.lastIndex)},enabled=history.size>1 && !busy) { Text("Отменить") }
        }
        Caption("Новая копия появится в библиотеке prorec. Оригинал останется без изменений.")
        Button({
            if (Session.busy.compareAndSet(false,true)) {
                close()
                Session.tasks.launch {
                    try {
                        Session.status.value="Сохраняю монтаж…"
                        Store.trim(ctx,t,parts)
                        Session.status.value="Копия сохранена в библиотеке"
                    } catch (_: Exception) {
                        Session.status.value="Не удалось сохранить монтаж. Проверь место и доступ к оригиналу."
                    } finally { Session.busy.value=false }
                }
            }
        },Modifier.fillMaxWidth(),enabled=!busy && history.size>1) { Text("Сохранить копию") }
    }
}
