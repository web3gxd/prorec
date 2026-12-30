package dev.sona.recorder

import android.media.MediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class Config(
    val rate:Int=48000, val channels:Int=1, val format:String="WAV32", val deviceId:Int=0,
    val source:Int=MediaRecorder.AudioSource.UNPROCESSED, val protect:Boolean=true,
    val recipe:Recipe=factoryPresets.first(), val gain:Float=0f, val folder:String="",
    val deviceName:String="", val duplicateDeviceName:Boolean=false
) {
    fun json()=JSONObject().put("rate",rate).put("channels",channels).put("format",format)
        .put("deviceId",deviceId).put("source",source).put("protect",protect).put("recipe",recipe.json())
        .put("gain",gain.toDouble()).put("folder",folder).put("deviceName",deviceName)
        .put("duplicateDeviceName",duplicateDeviceName)
    companion object {
        fun parse(o:JSONObject) = Config(o.getInt("rate"),o.getInt("channels"),o.getString("format"),
            o.optInt("deviceId"),o.optInt("source",9),o.optBoolean("protect",true),
            Recipe.parse(o.getJSONObject("recipe")),o.optDouble("gain",0.0).toFloat(),
            o.optString("folder"),o.optString("deviceName"),o.optBoolean("duplicateDeviceName")).also {
                require(it.rate in 8000..192000 && it.channels in 1..2 && it.format in formats)
                require(it.format != Lecture.FORMAT || (it.rate == Lecture.RATE && it.channels == 1))
                require(it.gain in -24f..24f)
            }
    }
}
val formats=linkedMapOf("WAV32" to "WAV · 32-bit float", "FLAC" to "FLAC · без потерь", "WAV24" to "WAV · 24 бит", "WAV16" to "WAV · 16 бит", Lecture.FORMAT to "Лекция · Opus")
val types=linkedMapOf("note" to "Метка", "good" to "Удачный дубль", "redo" to "Переснять", "sync" to "Синхронизация","custom" to "Своя метка")
data class Mark(val frame:Long,val label:String,val kind:String)
data class Gain(val frame:Long,val db:Float)
private fun List<Gain>.points()=JSONArray(map { JSONArray().put(it.frame).put(it.db.toDouble()) })
private fun <T> JSONArray?.readAll(f:(JSONArray)->T)=if(this==null) emptyList() else List(length()){f(getJSONArray(it))}
data class Take(
    val id:String, val title:String, val config:Config, val frames:Long=0, val marks:List<Mark> = emptyList(),
    val gains:List<Gain> = emptyList(), val peaks:List<Float> = emptyList(), val input:String="",
    val autos:List<Gain> = emptyList(), val info:String="", val offset:Float=0f, val originalGain:Boolean=true,
    val media:String="", val sidecar:String="", val created:Long=System.currentTimeMillis(),
    val legacyName:Boolean=false, val audioBytes:Long=0L
) {
    val ext get()=audioExtension(config.format)
    // Keep files and persisted URIs from 1.0 exactly where the user left them.
    val basename get()=(if(legacyName)"SONA_" else "prorec_")+id
    val sideName get()=basename+if(legacyName)".sona.json" else ".prorec.json"
    val millis get()=frames*1000/config.rate
    fun json()=JSONObject().put("version",1).put("legacyName",legacyName).put("id",id).put("title",title).put("config",config.json())
        .put("frames",frames).put("input",input).put("info",info).put("created",created)
        .put("marks",JSONArray(marks.map { JSONArray().put(it.frame).put(it.label).put(it.kind) }))
        .put("gains",gains.points()).put("autos",autos.points()).put("peaks",JSONArray(peaks))
        .put("offset",offset.toDouble()).put("originalGain",originalGain).put("media",media).put("sidecar",sidecar)
        .put("audioBytes",audioBytes)
    companion object {
        fun parse(o:JSONObject):Take {
            val p=o.optJSONArray("peaks")
            val id=o.getString("id")
            require(id.matches(Regex("[0-9_]{10,30}")) && o.getInt("version")==1)
            fun line(k:String)=o.optJSONArray(k).readAll { Gain(it.getLong(0),it.getDouble(1).toFloat()) }
            val frames = o.getLong("frames")
            require(frames in 0..Long.MAX_VALUE / 1000)
            require((p?.length() ?: 0) <= 4096)
            val take = Take(id,o.getString("title"),Config.parse(o.getJSONObject("config")),frames,
                o.optJSONArray("marks").readAll{Mark(it.getLong(0),it.getString(1),it.getString(2))},
                line("gains"),List(p?.length()?:0){p!!.getDouble(it).toFloat()},o.optString("input"),
                line("autos"),o.optString("info"),o.optDouble("offset",0.0).toFloat(),
                o.optBoolean("originalGain",true),o.optString("media"),o.optString("sidecar"),o.optLong("created"),
                o.optBoolean("legacyName",true),o.optLong("audioBytes",0L))
            require(take.audioBytes >= 0L)
            require(take.offset in -24f..24f && take.title.length <= 256)
            require(take.peaks.all { it in 0f..1f })
            require(take.marks.all { it.frame in 0..frames && it.label.length <= 512 })
            require(take.gains.all { it.frame in 0..frames && it.db in -24f..24f })
            require(take.autos.all { it.frame in 0..frames && it.db in -24f..0f })
            return take
        }
    }
}
data class Live(val take: Take, val paused: Boolean = false, val peak: Float = 0f, val out: Float = 0f,
                val autoDb: Float = 0f, val gain: Float = 0f, val message: String = "",
                val wave: List<Float> = emptyList(), val stereo: StereoPeaks? = null)
object Session {
    // Read the latest completed audio block on tap, independently of Compose redraws.
    @Volatile var latestFrame = 0L
    val live=MutableStateFlow<Live?>(null)
    val status=MutableStateFlow("")
    val config=MutableStateFlow(Config())
    val starting=MutableStateFlow(false)
    val busy=MutableStateFlow(false)
    val revision=MutableStateFlow(0)
    val tasks=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.IO)
}

internal fun audioExtension(format: String) = when (format) {
    Lecture.FORMAT -> "opus"
    "FLAC" -> "flac"
    else -> "wav"
}
