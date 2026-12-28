package dev.sona.recorder

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun TimedPhrase(line: Line, now: Long, onWord: (Long) -> Unit) {
    val ink = MaterialTheme.colorScheme
    val current = line.words.indexOfLast { it.start <= now }.takeIf { it >= 0 && now < line.words[it].end }
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val hit = rememberUpdatedState(onWord)
    val ranges = remember(line) {
        var offset = 0
        line.words.mapIndexed { i,w ->
            if (i > 0 && !w.join) offset++
            val start = offset
            offset += w.body.length
            start until offset
        }
    }
    val active = now >= 0
    val linkInk = if (active) ink.onSurface else ink.onSurfaceVariant
    val body = remember(line,linkInk) {
        buildAnnotatedString {
            append(line.text)
            fun link(range: IntRange, start: Long) {
                if (!range.isEmpty() && range.last < length)
                    addLink(LinkAnnotation.Clickable(start.toString(),
                        TextLinkStyles(style=SpanStyle(color=linkInk,textDecoration=androidx.compose.ui.text.style.TextDecoration.None),
                            pressedStyle=SpanStyle(background=ink.primaryContainer))) { hit.value(start) },range.first,range.last+1)
            }
            if (ranges.isEmpty()) link(line.text.indices,line.start)
            else ranges.forEachIndexed { i,range -> link(range,line.words[i].start) }
        }
    }

    val accent = if (line.speaker > 0 && line.speaker%2 == 0) ink.tertiary else ink.primary
    val fades = ranges.mapIndexed { i, range ->
        range to androidx.compose.animation.core.animateFloatAsState(if (current==i) 1f else 0f,tween(115))
    }
    Text(body,Modifier.fillMaxWidth().drawBehind {
        val l = layout ?: return@drawBehind
        for ((range,fade) in fades) {
            if (fade.value == 0f || range.isEmpty() || range.last >= l.layoutInput.text.length) continue
            val start = l.getLineForOffset(range.first)
            val end = l.getLineForOffset(range.last)
            for (row in start..end) {
                val left = l.getBoundingBox(maxOf(range.first,l.getLineStart(row)))
                val right = l.getBoundingBox(minOf(range.last,l.getLineEnd(row)-1))
                val pad = 2.dp.toPx()
                drawRoundRect(accent.copy(alpha=.28f*fade.value),Offset(left.left-pad,left.top),
                    Size((right.right-left.left).coerceAtLeast(0f)+2*pad,left.height),CornerRadius(6.dp.toPx()))
            }
        }
    },color=linkInk,fontSize=18.sp,lineHeight=27.sp,fontWeight=FontWeight.Medium,onTextLayout={layout=it})
}

@Composable
internal fun PlaybackText(t: Take, transcript: Transcript, frame: Long, playing: Boolean,
                         open: () -> Unit, seek: (Long) -> Unit) {
    val now = frame*16000/t.config.rate
    val rows = remember(transcript) { transcript.lines.flatMap { line ->
        if (line.words.size <= 10) listOf(line) else line.words.chunked(10).map {
            Line(it.first().start,line.speaker,it.phrase(),it)
        }
    } }
    if (rows.isEmpty()) return
    val found = rows.binarySearchBy(now) { it.start }
    val index = if (found >= 0) found else (-found-2).coerceAtLeast(0)
    val list = rememberLazyListState(index)
    val colors = MaterialTheme.colorScheme
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(index,follow,playing) {
        if (follow) list.animateScrollToItem(index)
    }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) follow=false }
    }
    Surface(shape=RoundedCornerShape(24.dp),color=colors.surfaceContainerLow) {
        Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Расшифровка",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                TextButton({ if (!follow) follow=true else open() }) {
                    Text(if (!follow) "К звуку" else if (transcript.preview || rows.first().words.isEmpty()) "Уточнить" else "Поиск")
                }
            }
            if (rows.first().words.isEmpty()) Caption("Для перехода по словам уточни расшифровку.")
            LazyColumn(Modifier.fillMaxWidth().height(192.dp),state=list,
                verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=100.dp)) {
                itemsIndexed(rows) { i,line ->
                    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text((if (line.speaker > 0) "Спикер "+line.speaker+"   " else "")+clock(line.start/16),
                            color=if (line.speaker>0 && line.speaker%2==0) colors.tertiary else colors.primary,
                            style=MaterialTheme.typography.labelLarge)
                        TimedPhrase(line,if (i==index) now else -1L) { follow=true; seek(wordFrame(t,it)) }
                    }
                }
            }
        }
    }
}
