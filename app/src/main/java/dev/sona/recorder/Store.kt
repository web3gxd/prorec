package dev.sona.recorder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.core.net.toUri
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

object Store {
    private fun root(ctx:Context)=File(ctx.filesDir,"takes").apply{ mkdirs() }
    private fun folder(ctx:Context,id:String)=File(root(ctx),id).apply{ mkdirs() }
    private fun meta(ctx:Context,id:String)=File(folder(ctx,id),"take.json")
    private fun capture(ctx: Context, id: String) = CaptureFiles(folder(ctx,id))
    fun raw(ctx: Context, id: String) = capture(ctx, id).raw
    fun openCapture(ctx: Context, t: Take) = capture(ctx, t.id).open(t)
    fun newTake(c:Config):Take {
        val now=Date()
        return Take(SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(now) + "_" + kotlin.random.Random.nextInt(100000,1000000),
            SimpleDateFormat("d MMMM · HH:mm:ss", Locale.forLanguageTag("ru")).format(now), c)
    }
    private fun write(path:File,t:Take) {
        val file=AtomicFile(path)
        val out=file.startWrite()
        try {
            out.write(t.json().toString().toByteArray())
            file.finishWrite(out)
        }catch(e:Exception) {
            file.failWrite(out)
            throw e
        }
    }
    fun checkpoint(ctx:Context,t:Take)=write(capture(ctx,t.id).journal,t)
    private fun parse(file:File)=runCatching {
        Take.parse(JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8)))
    }.getOrNull()
    fun list(ctx:Context):List<Take> = root(ctx).listFiles().orEmpty().filter{it.isDirectory}
        .mapNotNull { dir -> parse(File(dir,"take.json"))?.takeIf { it.id == dir.name } }.sortedByDescending{it.created}
    private fun local(ctx:Context,t:Take)=capture(ctx,t.id).audio(t)
    fun original(ctx:Context,t:Take):Uri = if(local(ctx,t).isFile) Uri.fromFile(local(ctx,t)) else t.media.toUri()
    private fun copyOriginal(ctx:Context,t:Take,dst:File) {
        val src=original(ctx,t)
        require(src.toString().isNotBlank()){"Файл недоступен. Выбери папку ещё раз"}
        ctx.contentResolver.openInputStream(src)!!.use { input->dst.outputStream().use{input.copyTo(it,256*1024)} }
    }
    fun update(ctx: Context, t: Take) {
        write(meta(ctx, t.id), t)
        Session.revision.update { it + 1 }
        if (t.sidecar.isNotBlank()) {
            try {
                val saved = TakeFolder(ctx.contentResolver, t.config.folder).update(t)
                if (saved != t) {
                    write(meta(ctx, t.id), saved)
                    Session.revision.update { it + 1 }
                }
            } catch (_: Exception) {
                Session.status.value = "Правки сохранены в prorec. Не удалось обновить настройки в выбранной папке"
            }
        }
    }
    fun finish(ctx: Context, t: Take) {
        val files = capture(ctx, t.id)
        val c = t.config
        Session.status.value = "Сохраняю запись…"
        var result = files.finish(t) { checkpoint(ctx, it) } ?: run {
            Session.status.value = "Нет данных с микрофона"
            return
        }
        val audio = files.audio(result)
        var note = if (c.format != result.config.format) "Ошибка FLAC. Сохранён WAV float" else ""
        write(meta(ctx, t.id), result)
        files.cleanupAfterCommit()
        if (c.folder.isNotEmpty()) {
            try {
                Session.status.value = "Копирую в выбранную папку…"
                val copied = TakeFolder(ctx.contentResolver, c.folder).save(result, audio)
                write(meta(ctx, t.id), copied)
                if (parse(meta(ctx, t.id)) == copied) {
                    audio.delete()
                    result = copied
                } else error("Не удалось записать путь")
            } catch (_: Exception) {
                note = "Не удалось проверить копию в папке. Оригинал сохранён в prorec"
            }
        }
        Session.revision.update { it + 1 }
        Session.status.value=note.ifBlank{"Сохранено · "+formats[result.config.format]}
    }
    fun recover(ctx: Context) {
        if (Session.live.value != null) return
        var failed = false
        for (dir in root(ctx).listFiles().orEmpty()) {
            if (!dir.isDirectory) continue
            try {
                CaptureFiles(dir).recover(::parse) { finish(ctx, it) }
            } catch (_: Exception) {
                failed = true
            }
        }
        if (failed) Session.status.value = "Не все дубли удалось восстановить. Черновики сохранены в prorec"
    }
    fun importFolder(ctx: Context, path: String): Int {
        val count = TakeFolder(ctx.contentResolver, path).scan(
            existing = { id -> parse(File(root(ctx), "$id/take.json")) },
            add = { t -> write(meta(ctx,t.id), t) }
        )
        Session.revision.update { it + 1 }
        return count
    }
    private fun render(ctx:Context,t:Take,file:File,format:String) {
        val config=t.config
        val src=local(ctx,t)
        val copy=if(src.isFile)src else File(file.parentFile,"source."+t.ext)
        val raw=File(file.parentFile,"render.f32")
        try{
            if(!src.isFile)copyOriginal(ctx,t,copy)
            AudioFiles.decode(copy,raw)
            require(t.frames>0 && raw.length()%(4*config.channels)==0L &&
                raw.length()/(4*config.channels)==t.frames){"Длина исходника не совпадает с метаданными"}
            val dsp=Processor(config.rate,config.channels,config.recipe)
            val changes=if(t.originalGain)t.gains.sortedBy{it.frame} else emptyList()
            var at=0L
            var point=0
            var db=if(t.originalGain)config.gain else 0f
            val tmp=FloatArray(8192)
            AudioFiles.encode(raw,file,format,config.rate,config.channels){samples,count->
                var done=0
                while(done<count){
                    while(point<changes.size && changes[point].frame<=at)db=changes[point++].db
                    val framesLeft=(count-done)/config.channels
                    val segment=if(point<changes.size)minOf(framesLeft.toLong(),changes[point].frame-at).toInt() else framesLeft
                    val n=segment*config.channels
                    samples.copyInto(tmp,0,done,done+n)
                    dsp.process(tmp,n,(db+t.offset).coerceIn(-60f,36f),config.protect)
                    tmp.copyInto(samples,done,0,n)
                    done+=n
                    at+=segment
                }
            }
        }finally{
            raw.delete()
            if(copy!=src)copy.delete()
        }
    }
    fun export(ctx:Context,t:Take,processed:Boolean,resolve:Boolean=false,fps:Double=25.0,tc:String="01:00:00:00",includeAuto:Boolean=false,fmt:String=t.config.format):File{
        val dir=File(ctx.cacheDir,"share/"+UUID.randomUUID()).apply{mkdirs()}
        val extension=if(processed){if(fmt=="FLAC")"flac" else "wav"}else t.ext
        val base=t.title.replace(Regex("[^А-Яа-яЁёA-Za-z0-9 _.-]"),"_").take(60).trim().ifBlank{t.basename}
        val file=File(dir,base+(if(processed)"_mix" else "")+"."+extension)
        if(processed)render(ctx,t,file,fmt) else copyOriginal(ctx,t,file)
        if(!resolve)return file
        val marks=t.marks.filter{includeAuto||it.kind!="auto"}
        val xmlEdl=Markers.export(file,marks,t.config.rate,t.config.channels,t.frames,fps,tc)
        val zip=File(dir,file.nameWithoutExtension+"_Resolve.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z->
            z.setLevel(0)
            for(part in listOf(file)+xmlEdl){
                z.putNextEntry(ZipEntry(part.name))
                part.inputStream().use{it.copyTo(z,256*1024)}
                z.closeEntry()
            }
        }
        file.delete()
        return zip
    }
    fun download(ctx:Context,file:File) {
        val cr=ctx.contentResolver
        val values=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,file.name)
            put(MediaStore.MediaColumns.MIME_TYPE,when(file.extension){"zip"->"application/zip";"flac"->"audio/flac";else->"audio/x-wav"})
            put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/prorec")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val uri=checkNotNull(cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values))
        try{
            cr.openOutputStream(uri)!!.use{out->file.inputStream().use{it.copyTo(out,256*1024)}}
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING,0)
            check(cr.update(uri,values,null,null)>0)
        }catch(e:Exception){
            cr.delete(uri,null,null)
            throw e
        }
    }
}
