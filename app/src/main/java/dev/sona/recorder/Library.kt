package dev.sona.recorder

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
import kotlinx.coroutines.sync.*
import java.io.File
import java.util.*
import kotlin.math.*

@Composable fun Library(takes:List<Take>,back:()->Unit,select:(Take)->Unit){
    val colors=MaterialTheme.colorScheme
    var search by rememberSaveable{mutableStateOf("")}
    val shown=remember(takes,search){takes.filter{t->t.title.contains(search,true)||t.marks.any{it.label.contains(search,true)}}}
    Column(Modifier.fillMaxSize().padding(horizontal=18.dp),horizontalAlignment=Alignment.CenterHorizontally){
        Header("Записи",back)
        if(takes.isEmpty()){
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(112.dp).background(colors.primaryContainer,RoundedCornerShape(38.dp)),contentAlignment=Alignment.Center){Glyph("music-library-2",50,colors.onPrimaryContainer)}
            Text("Пока нет записей",fontWeight=FontWeight.SemiBold,fontSize=24.sp,modifier=Modifier.padding(top=22.dp,bottom=8.dp))
            Text("После остановки дубль появится здесь\nвместе с метками и обработкой.",textAlign=TextAlign.Center,color=colors.onSurfaceVariant)
            Button(back,Modifier.padding(top=18.dp).height(52.dp)){ Text("К диктофону") }
            Spacer(Modifier.weight(1.3f))
        }else{
            OutlinedTextField(search,{search=it},Modifier.fillMaxWidth(),placeholder={Text("Найти запись или метку")},shape=CircleShape,singleLine=true)
            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=16.dp),horizontalArrangement=Arrangement.SpaceBetween){
                Text("Всего  ·  "+shown.size,fontWeight=FontWeight.SemiBold)
                Text(clock(shown.sumOf{it.millis}),color=colors.onSurfaceVariant)
            }
            LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(9.dp),contentPadding=PaddingValues(bottom=32.dp)){
                items(shown,key={it.id}) { take->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.surfaceContainer).clickable{select(take)}.padding(16.dp),
                        verticalArrangement=Arrangement.spacedBy(9.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(take.title,Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(clock(take.millis),color=colors.primary,fontWeight=FontWeight.Bold)
                        }
                        Wave(take.peaks,Modifier.fillMaxWidth().height(64.dp).background(Ink,RoundedCornerShape(14.dp)).padding(8.dp),marks=take.marks,end=take.frames)
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            Text(take.config.short()+" · "+take.config.hz()+" · "+take.config.recipe.name,Modifier.weight(1f),color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                            Glyph("bookmark",16,colors.primary)
                            Text(take.marks.size.toString(),fontSize=14.sp)
                            Glyph("alt-arrow-right",16)
                        }
                    }
                }
            }
        }
    }
}

@Composable fun MarkEditor(accept:(String,String)->Unit,close:()->Unit,existing:Mark?=null,remove:(()->Unit)?=null){
    var kind by rememberSaveable{mutableStateOf(existing?.kind?:"note")}
    var label by rememberSaveable{mutableStateOf(existing?.label?:"")}
    Sheet(if(existing==null)"Новая метка" else "Изменить метку",close){
        OutlinedTextField(label,{label=it.take(100)},Modifier.fillMaxWidth(),placeholder={Text("Название метки")},singleLine=true,shape=RoundedCornerShape(18.dp))
        for((k,v)in types){
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(if(k==kind)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)
                .clickable{kind=k}.padding(horizontal=16.dp,vertical=13.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Box(Modifier.size(26.dp).background(Ink,CircleShape),contentAlignment=Alignment.Center){Glyph("bookmark-bold",15,markColor(k))}
                Text(v,Modifier.weight(1f))
                if(k==kind)Glyph("check-circle-bold",22,MaterialTheme.colorScheme.primary)
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            if(remove!=null)OutlinedButton(remove,Modifier.height(52.dp)){Text("Удалить")}
            Button({accept(kind,label.trim().ifBlank{types[kind]?:"Метка"})},Modifier.weight(1f).height(52.dp)){Text("Сохранить")}
        }
    }
}

private fun frameClock(frame: Long, rate: Int): String {
    val ms = frame * 1000 / rate
    return clock(ms) + ".%03d".format(Locale.US, ms % 1000)
}

private val saves=Mutex()
@Composable fun Detail(initial:Take,back:()->Unit){
    val ctx=LocalContext.current
    val app=ctx.applicationContext
    val colors=MaterialTheme.colorScheme
    var t by remember(initial.id){mutableStateOf(initial)}
    var modal by rememberSaveable(t.id){mutableStateOf("")}
    var index by rememberSaveable(t.id){mutableIntStateOf(-1)}
    var frame by rememberSaveable(t.id){mutableLongStateOf(0)}
    var mix by rememberSaveable(t.id){mutableStateOf(false)}
    var playing by remember{mutableStateOf(false)}
    var preparing by remember{mutableStateOf(false)}
    var player by remember{mutableStateOf<Preview?>(null)}
    var task by remember{mutableStateOf<Job?>(null)}
    var dragging by remember(t.id){mutableStateOf<Long?>(null)}
    var offset by remember(t.id){mutableFloatStateOf(t.offset)}
    val scope=rememberCoroutineScope()
    val owner=LocalLifecycleOwner.current
    val busy by Session.busy.collectAsState()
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
        t=updated
        Session.tasks.launch(start=CoroutineStart.UNDISPATCHED){
            saves.withLock {
                withContext(Dispatchers.IO){
                    runCatching { Store.update(app,updated) }.onFailure { Session.status.value="Ошибка сохранения правок" }
                }
            }
        }
    }
    fun seek(to: Long) {
        frame = to.coerceIn(0L, t.frames)
        player?.seek(frame)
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
        LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=40.dp)){
            item{
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.clickable{open("name")}.padding(vertical=4.dp)){
                    Text(t.title,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=24.sp,letterSpacing=(-.6).sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Glyph("pen",20,colors.primary)
                }
                Text(t.config.short()+"  ·  "+t.config.hz()+"  ·  "+t.config.channel(),color=colors.onSurfaceVariant,fontSize=14.sp)
            }
            item{
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink).padding(16.dp)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text(frameClock(dragging ?: frame, t.config.rate),color=Mint,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                        Text(clock(t.millis),color=Lilac)
                    }
                    val progress=(dragging ?: frame).toFloat()/t.frames.coerceAtLeast(1L)
                    Wave(t.peaks,Modifier.fillMaxWidth().padding(vertical=10.dp).height(102.dp).pointerInput(t.frames){
                        detectTapGestures { seek((t.frames * (it.x.toDouble() / size.width)).roundToLong()) }
                    },marks=t.marks,end=t.frames,position=progress)
                    Slider(rememberControlledSlider(progress), { dragging = (it.toDouble() * t.frames).roundToLong().coerceIn(0L, t.frames) },
                        Modifier.fillMaxWidth().heightIn(min = 40.dp),
                        onValueChangeFinished = { dragging?.let { seek(it) }; dragging = null }, colors=SliderDefaults.colors(thumbColor=Mint,activeTrackColor=Mint,inactiveTrackColor=Color(0xff54486b)))
                    Row(Modifier.fillMaxWidth().padding(top=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        CircleAction(if(playing||preparing)"pause-bold" else "play-bold",if(preparing)"Отменить подготовку" else if(playing)"Пауза" else "Воспроизвести",{play()},Mint,Ink,56,24)
                        Row(Modifier.weight(1f).clip(CircleShape).background(Color(0xff3d3252)).padding(3.dp)){
                            listOf("Оригинал","Микс").forEachIndexed{i,name->
                                val enabled=mix==(i==1)
                                Text(name,Modifier.weight(1f).clip(CircleShape).background(if(enabled)Lilac else Color.Transparent).clickable{
                                    release();mix=i==1
                                }.padding(vertical=12.dp),color=if(enabled)Ink else Color.White,fontWeight=FontWeight.Medium,fontSize=13.sp,textAlign=TextAlign.Center)
                            }
                        }
                        CircleAction("bookmark-plus","Добавить метку",{index=-1;open("mark")},Color(0xff46385f),Lilac)
                    }
                    if(preparing)Text("Подготовка аудио…",Modifier.padding(top=7.dp),fontSize=13.sp,color=Lilac)
                }
            }
            item{
                Column(Modifier.fillMaxWidth().background(colors.surfaceContainer,RoundedCornerShape(24.dp)).padding(13.dp)){
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).clickable{open("preset")}.padding(5.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        Glyph("tuning-2",25,colors.primary)
                        Text(t.config.recipe.name,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=18.sp)
                        Text("Эффекты",color=colors.primary,fontSize=13.sp)
                        Glyph("alt-arrow-right",17,colors.primary)
                    }
                    if(!t.config.recipe.bypass){
                        Row(Modifier.padding(horizontal=5.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                            Text("Поправка усиления",Modifier.weight(1f),fontSize=14.sp)
                            Text(gainText(offset),color=colors.primary,fontWeight=FontWeight.SemiBold)
                        }
                        Slider(rememberControlledSlider(offset,-24f..24f),{offset=(it*2).roundToInt()/2f},onValueChangeFinished={save(t.copy(offset=offset));mix=true},modifier=Modifier.height(32.dp))
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text("Усиление из дубля",Modifier.weight(1f),fontSize=14.sp)
                            Switch(t.originalGain,{save(t.copy(originalGain=it));mix=true})
                        }
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text("Автозащита",Modifier.weight(1f),fontSize=14.sp)
                            Switch(t.config.protect,{save(t.copy(config=t.config.copy(protect=it)));mix=true})
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilledTonalButton({open("export")},Modifier.weight(1f).height(54.dp),enabled=!busy,contentPadding=PaddingValues(horizontal=10.dp)){
                        Glyph("share",19);Spacer(Modifier.width(6.dp));Text("Аудио")
                    }
                    Button({open("resolve")},Modifier.weight(1.4f).height(54.dp),enabled=!busy,contentPadding=PaddingValues(horizontal=8.dp)){
                        Glyph("folder-with-files",20);Spacer(Modifier.width(6.dp));Text("Для Resolve")
                    }
                }
            }
            item{
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Метки · "+t.marks.size,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=21.sp)
                    TextButton({open("history")}){Text("История gain")}
                }
            }
            itemsIndexed(t.marks){i,m->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(colors.surfaceContainer).clickable{seek(m.frame)}.padding(start=12.dp,end=4.dp,top=4.dp,bottom=4.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    Box(Modifier.size(34.dp).background(Ink,CircleShape),contentAlignment=Alignment.Center){Glyph("bookmark-bold",18,markColor(m.kind))}
                    Text(m.label,Modifier.weight(1f),fontSize=15.sp)
                    Text(frameClock(m.frame,t.config.rate),fontSize=13.sp,color=colors.onSurfaceVariant)
                    CircleAction("pen","Изменить метку",{index=i;open("mark")},size=17)
                }
            }
            item{
                TextButton({open("delete")},enabled=!busy){Text("Удалить из библиотеки",color=colors.error)}
            }
        }
    }
    when(modal){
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
        }
        "history"->Sheet("История усиления",close){
            Text("При смене эффектов автозащита рассчитывается заново. Здесь показаны значения во время записи.",fontSize=14.sp,color=colors.onSurfaceVariant)
            val events=(t.gains.map{it to "Вручную"}+t.autos.map{it to "Авто"}).sortedBy{it.first.frame}
            events.takeLast(250).forEach{(event,name)->
                Text(frameClock(event.frame,t.config.rate)+"   ·   "+name+"   "+gainText(event.db),Modifier.fillMaxWidth().clickable{seek(event.frame);close()}.padding(8.dp))
            }
            if(events.size>250)Text("Показано 250 последних изменений.")
        }
        "preset"->PresetSheet(t.config.recipe,{save(t.copy(config=t.config.copy(recipe=it)));mix=true;close()},close,t.config.rate)
        "mark"->{
            val m=t.marks.getOrNull(index)
            MarkEditor({kind,label->
                val mark=Mark(m?.frame?:frame.coerceIn(0L, (t.frames-1).coerceAtLeast(0L)),label,kind)
                save(t.copy(marks=(t.marks.filterIndexed{i,_->i!=index}+mark).sortedBy{it.frame}))
                close()
            },close,m,if(m==null)null else {{save(t.copy(marks=t.marks.filterIndexed{i,_->i!=index}));close()}})
        }
        "export","resolve"->ExportSheet(t,modal=="resolve",close)
        "delete"->AlertDialog(onDismissRequest=close,title={Text("Удалить запись?")},
            text={Text(if(t.media.isBlank())"Исходник, метки и настройки этого дубля будут удалены безвозвратно." else "Удалится запись из библиотеки prorec. Файлы в выбранной папке приложение не тронет.")},
            confirmButton={TextButton({
                release()
                val id=t.id
                Session.tasks.launch { saves.withLock{
                    val dir=File(app.filesDir,"takes/"+id)
                    if(dir.canonicalFile.parentFile==File(app.filesDir,"takes").canonicalFile&&File(dir,"take.json").isFile){
                        if(!dir.deleteRecursively())Session.status.value="Не удалось удалить запись полностью"
                        Session.revision.value++
                    }
                }}
                close();back()
            }){Text("Удалить",color=colors.error)}},dismissButton={TextButton(close){Text("Отмена")}})
    }
}
