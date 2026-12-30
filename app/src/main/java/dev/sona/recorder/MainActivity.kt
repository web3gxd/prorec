package dev.sona.recorder

import androidx.compose.ui.text.font.*
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.*

class MainActivity:ComponentActivity(){
    private var tileStart by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tileStart = RecordTile.consume(intent)
    }

    override fun onStop() {
        tileStart = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        tileStart = savedInstanceState == null && RecordTile.consume(intent)
        enableEdgeToEdge()
        window.decorView.isSoundEffectsEnabled=false
        if(!initialized){
            initialized=true
            val prefs=getSharedPreferences("sona",0)
            Session.config.value=runCatching{Config.parse(JSONObject(prefs.getString("config","")!!))}.getOrDefault(Config())
            val ctx=applicationContext
            Session.busy.value=true
            Session.tasks.launch {
                try {
                    File(ctx.cacheDir, "source").listFiles()?.forEach {
                        if (it.name.startsWith("input-")) it.delete()
                        if (it.name.startsWith("export-")) it.deleteRecursively()
                    }
                    File(ctx.cacheDir,"share").listFiles()?.filter{System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.deleteRecursively()}
                    if(Session.live.value==null)Store.recover(ctx)
                } finally { Session.busy.value=false }
            }
        }
        setContent{
            val prefs=remember{getSharedPreferences("sona",0)}
            var appearance by remember { mutableStateOf(Appearance.read(prefs)) }
            val dark = appearance.isDark(isSystemInDarkTheme())
            val palette = remember(dark, appearance.systemColors, LocalConfiguration.current) {
                RecorderPalette(this, dark, appearance.systemColors)
            }
            SideEffect { androidx.core.view.WindowCompat.getInsetsController(window,window.decorView).apply {
                isAppearanceLightStatusBars=!dark
                isAppearanceLightNavigationBars=!dark
            }}
            CompositionLocalProvider(LocalRecorderPalette provides palette) {
                val colors = palette.active
                MaterialExpressiveTheme(colorScheme = colors, typography = onestTypography) {
                    Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onBackground) {
                        Prorec(appearance,tileStart,{ tileStart=false }) {
                            appearance = it
                            it.save(prefs)
                        }
                    }
                }
            }
        }
    }
    companion object {private var initialized=false}
}

fun setConfig(ctx:Context,c:Config){
    Session.config.value=c
    ctx.getSharedPreferences("sona",0).edit { putString("config",c.json().toString()) }
}
fun command(ctx:Context,action:String,block:Intent.()->Unit={}){
    val i=Intent(ctx,Capture::class.java).setAction(action).apply(block)
    if(action=="start")ctx.startForegroundService(i) else ctx.startService(i)
}

@Composable
private fun Prorec(appearance: Appearance, tileStart: Boolean, consumeTile: () -> Unit, theme: (Appearance) -> Unit) {
    val context=LocalContext.current
    val c by Session.config.collectAsState()
    val live by Session.live.collectAsStateWithLifecycle()
    val busy by Session.busy.collectAsState()
    val starting by Session.starting.collectAsState()
    val status by Session.status.collectAsState()
    val savingDownload by downloadActive.collectAsState(false)
    val revision by Session.revision.collectAsState()
    var page by rememberSaveable { mutableStateOf("rec") }
    // Restoring an editor is useful. Restoring a microphone request requires another tap.
    var modal by rememberSaveable(stateSaver=Saver<String, String>(
        save={ if(it=="test") "" else it }, restore={ it }
    )) { mutableStateOf("") }
    var markAt by rememberSaveable { mutableLongStateOf(0L) }
    var chosen by rememberSaveable{mutableStateOf("")}
    var startFrame by rememberSaveable { mutableLongStateOf(0L) }
    val history = rememberSaveableStateHolder()
    var stored by remember { mutableStateOf(emptyList<Take>()) }
    val pendingEdits by TakeEdits.pending.collectAsState()
    val takes = remember(stored, pendingEdits) {
        if (pendingEdits.isEmpty()) stored else stored.map { TakeEdits.visible(it, pendingEdits) }
    }
    LaunchedEffect(revision) {
        stored = withContext(Dispatchers.IO) { Store.list(context) }
        TakeEdits.acknowledge(stored)
    }
    LaunchedEffect(status,busy){if(!busy&&status.isNotEmpty()){delay(4100);Session.status.compareAndSet(status,"")}}
    LaunchedEffect(live!=null){if(live!=null){page="rec";chosen=""}}
    var pending by rememberSaveable{mutableStateOf("")}
    fun launch(action:String){
        if(Session.busy.value||Session.live.value!=null||Session.starting.value)return
        if(action=="test")modal="test"
        else if(Session.starting.compareAndSet(false,true)){
            try { command(context,"start") }
            catch (_:Exception) {
                Session.starting.value=false
                Session.status.value="Не удалось начать запись. Проверь доступ к микрофону"
            }
        }
    }
    val activity = LocalActivity.current
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        val action = pending
        pending = ""
        if (action !in listOf("start", "test")) return@rememberLauncherForActivityResult
        if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)launch(action)
        else if (activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false) {
            modal = "micAccess"
        } else Session.status.value = "Без доступа к микрофону запись недоступна"
    }
    fun begin(action:String){
        if(busy||starting||live!=null)return
        val missing=mutableListOf<String>()
        if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)missing+=Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && askNotifications(action, Build.VERSION.SDK_INT,
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            context.getSharedPreferences("sona",0).getBoolean("asked",false))) {
            missing+=Manifest.permission.POST_NOTIFICATIONS
            context.getSharedPreferences("sona",0).edit { putBoolean("asked",true) }
        }
        if(missing.isNotEmpty()){pending=action;request.launch(missing.toTypedArray())}else launch(action)
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(tileStart,phase,busy) {
        if (!tileStart || phase != androidx.lifecycle.Lifecycle.State.RESUMED || busy) return@LaunchedEffect
        consumeTile()
        page="rec"
        chosen=""
        modal=""
        if (pending.isEmpty()) begin("start")
    }
    val selected=takes.find{it.id==chosen}
    BackHandler(enabled=page!="rec"&&modal.isEmpty()) {if(chosen.isNotEmpty())chosen="" else page="rec"}
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if(page=="library"&&selected!=null) Detail(selected, startFrame, savingEdits = selected.id in pendingEdits) { chosen="" }
            else if(page=="library") history.SaveableStateProvider("library") {
                Library(takes, {page="rec"}) { startFrame=it.startFrame; chosen=it.take.id }
            }
            else Recorder(c, live, busy || starting, takes.firstOrNull(), if (savingDownload) "Идёт экспорт" else status, starting,
                nameMarker={ frame -> markAt=frame; modal="mark" }, action={ target->
                if(starting)return@Recorder
                when(target){
                    "start","test"->begin(target)
                    "library"->page="library"
                    "recent"->{startFrame=0L;chosen=takes.firstOrNull()?.id?:"";page="library"}
                    else->modal=target
                }
            })
            if(status.isNotBlank()&&live==null&&page=="library"&&!status.startsWith("Сохранено · "))Surface(Modifier.align(Alignment.BottomCenter).padding(10.dp).clickable{Session.status.value=""},
                shape=RoundedCornerShape(22.dp),color=MaterialTheme.colorScheme.inverseSurface,contentColor=MaterialTheme.colorScheme.inverseOnSurface,shadowElevation=4.dp){
                Text(status,Modifier.padding(horizontal=18.dp,vertical=12.dp),fontSize=14.sp)
            }
        }
        DownloadProgress()
    }
    val close={modal=""}
    when(modal){
        "preset"->PresetSheet(c.recipe,{setConfig(context,c.copy(recipe=it));modal=""},close)
        "test"->TestInput(c,close)
        "micAccess" -> MicAccessDialog(close)
        "mark" -> if (live != null) MarkEditor(markAt, live?.take?.config?.rate ?: c.rate, { mark ->
            command(context, "mark") {
                putExtra("frame", mark.frame)
                putExtra("kind", mark.kind)
                putExtra("label", mark.label)
            }
            modal = ""
        }, close) else LaunchedEffect(Unit) { close() }
        "input","format","settings"->Settings(c, modal, appearance, theme, close)
    }
}

@Composable fun CircleAction(icon:String,desc:String,onClick:()->Unit,
                            fill:Color=MaterialTheme.colorScheme.surfaceContainer,
                            tint:Color=MaterialTheme.colorScheme.onSurface,diameter:Int=48,size:Int=24){
    Box(Modifier.size(diameter.dp).clip(CircleShape).background(fill).clickable(onClickLabel=desc,onClick=onClick)
        .semantics{contentDescription=desc;role=Role.Button},contentAlignment=Alignment.Center){ Glyph(icon,size,tint) }
}
@Composable fun Header(title:String,back:()->Unit,extra:@Composable RowScope.()->Unit={}){
    Row(Modifier.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        CircleAction("arrow-left","Назад",back)
        Text(title,Modifier.weight(1f),fontSize=26.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.8).sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        extra()
    }
}
// The engine and the precision buttons can both change the value outside a drag.
@Composable
internal fun rememberControlledSlider(value: Float, range: ClosedFloatingPointRange<Float> = 0f..1f): SliderState =
    remember(range) { SliderState(value, trackRange = range) }.also { it.value = value }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Sheet(title:String,close:()->Unit,content:@Composable ColumnScope.()->Unit){
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        shape=RoundedCornerShape(topStart=34.dp,topEnd=34.dp),containerColor=MaterialTheme.colorScheme.surface,
        dragHandle={BottomSheetDefaults.DragHandle(Modifier.padding(0.dp))}){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp).padding(bottom=26.dp).imePadding(),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(title,Modifier.weight(1f),fontSize=25.sp,letterSpacing=(-.7).sp,fontWeight=FontWeight.SemiBold)
                CircleAction("close-circle","Закрыть",close)
            }
            content()
        }
    }
}
fun clock(ms:Long):String {
    val s=ms/1000
    return if(s>=3600)"%d:%02d:%02d".format(Locale.US,s/3600,s/60%60,s%60)
    else "%02d:%02d".format(Locale.US,s/60,s%60)
}
fun gainText(db:Float)=if(abs(db)<.05) "0 дБ" else "%+.1f дБ".format(Locale.US,db).replace(".0 "," ")
fun db(v:Float)=20f*log10(v.coerceAtLeast(0.00001f))
fun Config.hz()=if(rate==44100)"44,1 кГц" else "${rate/1000} кГц"
fun Config.short()=when(format){"WAV32"->"WAV 32F";"WAV24"->"WAV 24";"WAV16"->"WAV 16";Lecture.FORMAT->"Opus 48";else->"FLAC"}
fun Config.channel()=if(channels==1)"Моно" else "Стерео"

internal val Onest = FontFamily((1..9).map { step ->
    val weight = FontWeight(step * 100)
    Font(R.font.onest, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
})

private val onestTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = Onest),
        displayMedium = displayMedium.copy(fontFamily = Onest),
        displaySmall = displaySmall.copy(fontFamily = Onest),
        headlineLarge = headlineLarge.copy(fontFamily = Onest),
        headlineMedium = headlineMedium.copy(fontFamily = Onest),
        headlineSmall = headlineSmall.copy(fontFamily = Onest),
        titleLarge = titleLarge.copy(fontFamily = Onest),
        titleMedium = titleMedium.copy(fontFamily = Onest),
        titleSmall = titleSmall.copy(fontFamily = Onest),
        bodyLarge = bodyLarge.copy(fontFamily = Onest),
        bodyMedium = bodyMedium.copy(fontFamily = Onest),
        bodySmall = bodySmall.copy(fontFamily = Onest),
        labelLarge = labelLarge.copy(fontFamily = Onest),
        labelMedium = labelMedium.copy(fontFamily = Onest),
        labelSmall = labelSmall.copy(fontFamily = Onest),
    )
}
