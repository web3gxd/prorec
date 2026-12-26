@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.sona.recorder

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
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
fun Recorder(config:Config, live:Live?, busy:Boolean, last:Take?, status:String, starting:Boolean, action:(String)->Unit){
    val ctx=LocalContext.current
    val colors=MaterialTheme.colorScheme
    val c=live?.take?.config?:config
    val paused=live?.paused==true
    val recording=live!=null
    val shots=live?.take?.marks.orEmpty()
    val seconds=remember(c.format,c.rate,c.channels,recording,busy) {
        val bytesPerSample = if (c.format == "WAV32") 4 else 8
        (ctx.filesDir.usableSpace-64L*1024*1024).coerceAtLeast(0)/(c.channels*c.rate*bytesPerSample)
    }
    var gain by remember(recording,c.gain){mutableFloatStateOf(live?.gain?:c.gain)}
    var showMark by remember{mutableStateOf(false)}
    LaunchedEffect(shots.size,recording){
        if(shots.isNotEmpty()){
            showMark=true
            delay(1800)
            showMark=false
        }else showMark=false
    }
    fun change(db:Float){
        gain=(db*2).roundToInt().coerceIn(-48,48)*.5f
        if(recording)command(ctx,"gain"){putExtra("db",gain)}
        else setConfig(ctx,c.copy(gain=gain))
    }
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
        val compact=maxHeight<740.dp
        val short=maxHeight<660.dp
        val pad=if(compact)12.dp else 18.dp
        val buttonSize=if(compact)78.dp else 94.dp
        val bodyHeight=maxHeight
        Column(Modifier.widthIn(max=550.dp).fillMaxHeight().padding(horizontal=pad),horizontalAlignment=Alignment.CenterHorizontally){
            Row(Modifier.fillMaxWidth().padding(top=if(compact)4.dp else 10.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically){
                Glyph("soundwave-bold",32,colors.primary)
                Text("prorec",Modifier.padding(start=5.dp),fontSize=27.sp,fontWeight=FontWeight.ExtraBold,letterSpacing=(-1.1).sp)
                Spacer(Modifier.weight(1f))
                if(recording){
                    Surface(shape=CircleShape,color=colors.surfaceContainer){
                        Row(Modifier.padding(horizontal=15.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                            Glyph("bookmark-bold",16,colors.primary);Text(shots.size.toString(),fontWeight=FontWeight.SemiBold)
                        }
                    }
                } else {
                    CircleAction("music-library-2","Записи",{action("library")})
                    Spacer(Modifier.width(8.dp))
                    CircleAction("settings","Настройки",{action("settings")})
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min=(bodyHeight-buttonSize-132.dp).coerceAtLeast(280.dp)),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.SpaceEvenly){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    val label=when{
                        paused -> "Пауза"
                        recording -> "Идёт запись"
                        starting -> "Подключаю микрофон…"
                        status.isNotBlank() -> status
                        busy -> "Подготовка…"
                        else -> "Готов к записи"
                    }
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Box(Modifier.size(9.dp).clip(CircleShape).background(if(recording&&!paused)Coral else colors.tertiary))
                        Text(label,fontWeight=FontWeight.Medium,color=if(label.startsWith("Сохранено"))colors.tertiary else colors.onSurfaceVariant,
                            fontSize=15.sp,textAlign=TextAlign.Center,modifier=Modifier.semantics{liveRegion=LiveRegionMode.Polite})
                    }
                    val ms=live?.take?.millis?:0
                    val base=if(compact)54 else if(ms>=3600000)50 else 70
                    Text(buildAnnotatedString{
                        append(clock(ms))
                        withStyle(SpanStyle(color=colors.primary,fontSize=(base*.58).sp,letterSpacing=(-1.5).sp)){
                            append(".%02d".format(Locale.US,ms/10%100))
                        }
                    },style=TextStyle(fontSize=base.sp,fontWeight=FontWeight.Medium,fontFeatureSettings="tnum",letterSpacing=(-2.8).sp),
                        maxLines=1,softWrap=false,modifier=Modifier.padding(vertical=3.dp))
                    Row(Modifier.clip(CircleShape).background(colors.surfaceContainer).clickable(enabled=!recording&&!busy){action("format")}.padding(horizontal=15.dp,vertical=9.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(c.short()+"   ·   "+c.hz()+"   ·   "+c.channel(),color=colors.onSurfaceVariant,fontSize=13.sp,fontWeight=FontWeight.Medium)
                        if(!recording)Glyph("alt-arrow-down",15,colors.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(31.dp)).background(Brush.linearGradient(listOf(Color(0xff332844),Color(0xff211b30)))).padding(horizontal=17.dp,vertical=if(compact)12.dp else 17.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        Glyph("microphone-3-bold",18,Lilac)
                        Text(if(recording)live!!.take.input.ifBlank{"Подключение…"} else c.deviceName.ifBlank{"Автовыбор"},
                            Modifier.weight(1f),fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=Color(0xfff3ecff),fontWeight=FontWeight.Medium)
                        if(!recording){
                            Text("Проверить вход",Modifier.clip(CircleShape).background(Color(0xff514364)).clickable(enabled=!busy){action("test")}.padding(horizontal=12.dp,vertical=9.dp),color=Color(0xfff2e8ff),fontSize=12.sp,fontWeight=FontWeight.Medium)
                        }else Text(if(showMark&&shots.isNotEmpty())"✓ "+shots.last().label else if(paused)"Пауза" else "PEAK  ·  dBFS",
                            color=if(paused||showMark)Mint else Lilac,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=156.dp))
                    }
                    val graph=Modifier.padding(vertical=6.dp).fillMaxWidth().height(if(compact)74.dp else (bodyHeight*.137f).coerceIn(88.dp,140.dp))
                    if(recording)Wave(live!!.wave,graph,live=true,marks=shots,end=live.take.frames,rate=c.rate) else Ribbon(graph)
                    if(recording){
                        Meter("Вход",live!!.peak)
                        Meter("Выход",live.out)
                    }else{
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                            Text("Доступно ≈ ${seconds/3600} ч ${seconds/60%60} мин",fontSize=12.sp,color=Color(0xffd0c4e3))
                            Row(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){
                                Glyph("shield-check",16,if(c.protect&&!c.recipe.bypass)Mint else Lilac)
                                Text(if(c.protect&&!c.recipe.bypass)"Автозащита" else "Вручную",color=if(c.protect&&!c.recipe.bypass)Mint else Lilac,fontSize=12.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(colors.surfaceContainer).padding(horizontal=14.dp,vertical=9.dp)){
                    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(if(c.recipe.bypass)"Оригинал · gain выключен" else "Усиление",fontWeight=FontWeight.SemiBold,fontSize=15.sp)
                        Spacer(Modifier.weight(1f))
                        if(!c.recipe.bypass) {
                            if(live!=null&&live.autoDb<-.05f)Text("Авто "+gainText(live.autoDb)+"   ",fontSize=12.sp,color=colors.error)
                            Text(gainText(gain),color=colors.primary,fontWeight=FontWeight.Bold,fontSize=17.sp)
                        }
                    }
                    if(!c.recipe.bypass)GainControl(gain,::change)
                    else Text("Обработка отключена",color=colors.onSurfaceVariant,fontSize=13.sp,modifier=Modifier.padding(6.dp))
                }
                if(recording){
                    val problem=live!!.message
                    Text(problem.ifBlank { "${c.recipe.name}   ·   "+if(c.protect&&!c.recipe.bypass)"Автозащита включена" else "Ручной режим" },
                        modifier=Modifier.padding(vertical=6.dp).semantics{liveRegion=LiveRegionMode.Polite},color=if(problem.isEmpty())colors.onSurfaceVariant else colors.error,
                        fontSize=14.sp,maxLines=2,textAlign=TextAlign.Center,fontWeight=FontWeight.Medium)
                } else {
                    Spacer(Modifier.height(7.dp))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        Choice("microphone-3","Микрофон",c.deviceName.ifBlank{"Автовыбор"},Modifier.weight(1f),false){action("input")}
                        Choice("tuning-2","Обработка",c.recipe.name,Modifier.weight(1f),true){action("preset")}
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().height(buttonSize+12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly){
                if(recording){
                    ActionTile("bookmark-bold","Метка",{command(ctx,"mark"){putExtra("frame",Session.latestFrame)}},{action("mark")})
                }else Spacer(Modifier.width(78.dp))
                val corner by animateDpAsState(if(recording)28.dp else 56.dp,spring(dampingRatio=.66f,stiffness=450f),label="record")
                Box(Modifier.size(buttonSize+10.dp).border(2.dp,Coral.copy(alpha=.65f),RoundedCornerShape(corner+4.dp)).padding(5.dp)
                    .clip(RoundedCornerShape(corner)).background(Coral).clickable(enabled=!busy){if(recording)command(ctx,"stop")else action("start")}
                    .semantics{contentDescription=if(recording)"Стоп" else "Начать запись";role=Role.Button},contentAlignment=Alignment.Center){
                    if(busy) CircularProgressIndicator(Modifier.size(32.dp),color=Ink)
                    else if(recording)Box(Modifier.size(30.dp).background(Color(0xff4c1a10),RoundedCornerShape(7.dp)))
                    else Glyph("microphone-3-bold",42,Color(0xff4c1a10))
                }
                if(recording)ActionTile(if(paused)"play-bold" else "pause-bold",if(paused)"Дальше" else "Пауза",{command(ctx,"pause")})
                else Spacer(Modifier.width(78.dp))
            }
            if(!short){
                if(recording)Text("Удерживай метку, чтобы выбрать тип",color=colors.onSurfaceVariant,fontSize=12.sp,modifier=Modifier.padding(8.dp))
                else if(last!=null)Text("Последняя  ·  "+last.title+"   ›",fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.primary,
                    modifier=Modifier.clip(CircleShape).clickable{action("recent")}.padding(horizontal=12.dp,vertical=10.dp))
                else Text("Начать запись",color=colors.onSurfaceVariant,fontSize=14.sp,modifier=Modifier.padding(9.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable private fun Choice(icon:String,label:String,value:String,modifier:Modifier,accent:Boolean,onClick:()->Unit){
    val colors=MaterialTheme.colorScheme
    val fg=if(accent)colors.onPrimaryContainer else colors.onSurface
    Row(modifier.clip(RoundedCornerShape(22.dp)).background(if(accent)colors.primaryContainer else colors.surfaceContainer).clickable(onClick=onClick)
        .padding(horizontal=13.dp,vertical=13.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Glyph(icon,22,fg)
        Column(Modifier.weight(1f)){
            Text(label,color=fg.copy(alpha=.75f),fontSize=12.sp,maxLines=1)
            Text(value,color=fg,fontWeight=FontWeight.SemiBold,fontSize=15.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable private fun ActionTile(icon:String,label:String,tap:()->Unit,hold:(()->Unit)?=null){
    Column(Modifier.width(78.dp).clip(RoundedCornerShape(23.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .combinedClickable(onClick=tap,onLongClick=hold).padding(vertical=11.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)){
        Glyph(icon,24,MaterialTheme.colorScheme.primary)
        Text(label,fontSize=13.sp,fontWeight=FontWeight.Medium)
    }
}

@Composable fun GainControl(value:Float,change:(Float)->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        IconButton(onClick={change((value-.5f).coerceAtLeast(-24f))}){Text("−",fontSize=25.sp,modifier=Modifier.semantics{contentDescription="Убавить усиление"})}
        Slider(value=value.coerceIn(-24f,24f),onValueChange={change((it*2).roundToInt()*.5f)},valueRange=-24f..24f,
            modifier=Modifier.weight(1f).semantics{contentDescription="Усиление";stateDescription=gainText(value)})
        IconButton(onClick={change((value+.5f).coerceAtMost(24f))}){Text("+",fontSize=24.sp,modifier=Modifier.semantics{contentDescription="Добавить усиление"})}
    }
}
@Composable fun Meter(label:String, amplitude:Float, modifier:Modifier=Modifier){
    val level=db(amplitude)
    var held by remember { mutableFloatStateOf(-100f) }
    LaunchedEffect(Unit){while(true){delay(800);held=-100f}}
    SideEffect{if(level>held)held=level}
    val track=(level+60)/60
    Row(modifier.fillMaxWidth().background(Color(0xff292138),RoundedCornerShape(8.dp)).padding(horizontal=4.dp,vertical=3.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        Text(label,Modifier.width(45.dp),color=Color(0xffe6dcf8),fontSize=12.sp,maxLines=1)
        Canvas(Modifier.weight(1f).height(9.dp)){
            val n=40
            val step=size.width/n
            repeat(n){i->
                val tint=when{ i>=38->Coral; i>=32->Color(0xffffdb83);else->Mint}
                drawRoundRect(if(i.toFloat()/n<track || i==((held+60f)/60f*n).toInt().coerceAtMost(n-1))tint else Color(0xff51465f),
                    Offset(step*i,0f),Size((step-1.6.dp.toPx()).coerceAtLeast(1f),size.height),CornerRadius(3f))
            }
        }
        Text(if(level < -90)"−∞" else "%.1f".format(Locale.US,level),Modifier.width(42.dp),textAlign=TextAlign.End,color=if(level>=-.1f)Coral else Color(0xffefe7fa),fontSize=12.sp)
    }
}
@Composable fun Wave(points:List<Float>,modifier:Modifier,live:Boolean=false,marks:List<Mark> = emptyList(),end:Long=0,rate:Int=48000,position:Float?=null){
    Canvas(modifier){
        val mid=size.height/2
        val n=(size.width/3.5.dp.toPx()).toInt().coerceIn(20,140)
        val dx=size.width/n
        val start=if(live)points.size-n else 0
        val full=if(live)1f else (points.maxOrNull()?:1f).coerceAtLeast(.001f)
        repeat(n){i->
            val v=if(live) points.getOrNull(start+i)?:0f else {
                val first=i*points.size/n
                val last=((i+1)*points.size/n).coerceAtLeast(first+1)
                var mx=0f
                for(idx in first until last)mx=max(mx,points.getOrNull(idx)?:0f)
                mx
            }
            val h=max(1.dp.toPx(),mid*.94f*(v/full).coerceIn(0f,1f).pow(if(live).32f else .62f))
            val x=(i+.5f)*dx
            val color=when{v>=.998f->Coral;v>.7f->Color(0xffffd39c);v==0f->Color(0xff6c627c);position!=null&&i<n*position->Mint;else->Lilac}
            drawLine(color,Offset(x,mid-h),Offset(x,mid+h),dx*.61f,StrokeCap.Round)
        }
        if(end>0)marks.forEach{m->
            val f=if(live) 1f-(end-m.frame).toFloat()/(rate*n*.04f) else m.frame.toFloat()/end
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
            drawPath(path,Brush.horizontalGradient(listOf(Mint,Lilac,Color(0xffffa780))),alpha=.32f+.56f*a,style=androidx.compose.ui.graphics.drawscope.Stroke(width=(.75f+a*.42f).dp.toPx()))
        }
    }
}
