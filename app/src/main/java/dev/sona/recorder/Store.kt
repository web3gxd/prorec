package dev.sona.recorder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

object Store {
    private fun root(ctx:Context)=File(ctx.filesDir,"takes").apply{ mkdirs() }
    private fun folder(ctx:Context,id:String)=File(root(ctx),id).apply{ mkdirs() }
    private fun meta(ctx:Context,id:String)=File(folder(ctx,id),"take.json")
    fun raw(ctx:Context,id:String)=File(folder(ctx,id),"capture.f32")
    private fun journal(ctx:Context,id:String)=File(folder(ctx,id),"pending.json")
    fun newTake(c:Config):Take {
        val now=Date()
        return Take(SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(now),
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
    fun checkpoint(ctx:Context,t:Take)=write(journal(ctx,t.id),t)
    private fun parse(file:File)=runCatching {
        Take.parse(JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8)))
    }.getOrNull()
    fun list(ctx:Context):List<Take> = root(ctx).listFiles().orEmpty().filter{it.isDirectory}
        .mapNotNull{parse(File(it,"take.json"))}.sortedByDescending{it.created}
    private fun local(ctx:Context,t:Take)=File(folder(ctx,t.id),t.basename+"."+t.ext)
    fun original(ctx:Context,t:Take):Uri = if(local(ctx,t).isFile) Uri.fromFile(local(ctx,t)) else Uri.parse(t.media)
    private fun copyOriginal(ctx:Context,t:Take,dst:File) {
        val src=original(ctx,t)
        require(src.toString().isNotBlank()){"Файл недоступен. Выбери папку ещё раз"}
        ctx.contentResolver.openInputStream(src)!!.use { input->dst.outputStream().use{input.copyTo(it,256*1024)} }
    }
    private fun create(ctx:Context,tree:Uri,name:String,mime:String):Uri {
        val parent=Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
        return checkNotNull(Docs.createDocument(ctx.contentResolver,parent,mime,name)){"Не удалось создать файл"}
    }
    private fun saveSide(ctx:Context,t:Take) {
        if(t.sidecar.isEmpty())return
        val public=t.copy(media="",sidecar="",config=t.config.copy(folder="",deviceId=0))
        checkNotNull(ctx.contentResolver.openOutputStream(Uri.parse(t.sidecar),"wt")).use {
            it.write(public.json().toString().toByteArray())
        }
    }
    fun update(ctx:Context,t:Take){
        write(meta(ctx,t.id),t)
        Session.revision.value++
        runCatching { saveSide(ctx,t) }.onFailure { Session.status.value="Правки сохранены в prorec. Нет доступа к файлу настроек" }
    }
    fun finish(ctx:Context,t:Take) {
        val input=raw(ctx,t.id)
        if(input.length()==0L) {
            Session.status.value="Нет данных с микрофона"
            return
        }
        val c=t.config
        val frameSize=c.channels*4
        if(input.length()%frameSize!=0L) RandomAccessFile(input,"rw").use { it.setLength(it.length()/frameSize*frameSize) }
        var result=t.copy(frames=input.length()/frameSize)
        checkpoint(ctx,result)
        Session.status.value="Сохраняю запись…"
        var note=""
        try {
            AudioFiles.encode(input,local(ctx,result),c.format,c.rate,c.channels)
        }catch(e:Exception) {
            if(c.format!="FLAC")throw e
            result=result.copy(config=c.copy(format="WAV32"))
            AudioFiles.encode(input,local(ctx,result),"WAV32",c.rate,c.channels)
            note="Кодек FLAC недоступен. Сохранён WAV float"
        }
        val audio=local(ctx,result)
        check(audio.length()>40)
        write(meta(ctx,t.id),result)
        journal(ctx,t.id).delete()
        input.delete()
        if(c.folder.isNotEmpty()){
            runCatching {
                val tree=Uri.parse(c.folder)
                val uri=create(ctx,tree,audio.name,if(result.ext=="wav")"audio/x-wav" else "audio/flac")
                val cr=ctx.contentResolver
                cr.openOutputStream(uri,"w")!!.use { out->audio.inputStream().use{it.copyTo(out,256*1024)} }
                val size=cr.openFileDescriptor(uri,"r")?.use { it.statSize } ?: -1L
                if(size>=0)check(size==audio.length())
                else cr.openInputStream(uri)!!.use { stream->
                    val buffer=ByteArray(256*1024)
                    var count=0L
                    while(count<=audio.length()){
                        val read=stream.read(buffer)
                        if(read<0)break
                        count+=read
                    }
                    check(count==audio.length())
                }
                val side=create(ctx,tree,t.sideName,"application/json")
                val copied=result.copy(media=uri.toString(),sidecar=side.toString())
                saveSide(ctx,copied)
                val restored=readSide(ctx,side)
                check(restored.id==copied.id && restored.frames==copied.frames)
                write(meta(ctx,t.id),copied)
                audio.delete()
                result=copied
            }.onFailure { note="Папка недоступна. Запись сохранена в prorec" }
        }
        Session.revision.value++
        Session.status.value=note.ifBlank{"Сохранено · "+formats[result.config.format]}
    }
    fun recover(ctx:Context) {
        if(Session.live.value!=null)return
        for(dir in root(ctx).listFiles().orEmpty()){
            val pending=File(dir,"pending.json")
            if(!pending.isFile||File(dir,"take.json").isFile)continue
            val t=parse(pending)?:continue
            if(!raw(ctx,t.id).isFile)continue
            runCatching { finish(ctx,t.copy(title=t.title+" · восстановлено")) }
                .onFailure{Session.status.value="Дубль сохранён частично. Освободи место и открой prorec снова"}
        }
    }
    private fun readSide(ctx:Context,uri:Uri):Take{
        val bytes=ctx.contentResolver.openInputStream(uri)!!.use { stream->
            val out=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true){val len=stream.read(buffer); if(len<0)break;require(out.size()+len<=8_000_000);out.write(buffer,0,len)}
            out.toByteArray()
        }
        return Take.parse(JSONObject(bytes.toString(Charsets.UTF_8)))
    }
    fun importFolder(ctx:Context,path:String):Int{
        val tree=Uri.parse(path)
        val children=Docs.buildChildDocumentsUriUsingTree(tree,Docs.getTreeDocumentId(tree))
        val files=mutableMapOf<String,Uri>()
        ctx.contentResolver.query(children,arrayOf(Docs.Document.COLUMN_DISPLAY_NAME,Docs.Document.COLUMN_DOCUMENT_ID),null,null,null)?.use { cursor->
            while(cursor.moveToNext()){
                val name=cursor.getString(0)?:continue
                if(name.startsWith("SONA_") || name.startsWith("prorec_"))files[name]=Docs.buildDocumentUriUsingTree(tree,cursor.getString(1))
            }
        }
        var n=0
        files.filterKeys{it.endsWith(".sona.json") || it.endsWith(".prorec.json")}.forEach { (name,side)->
            runCatching {
                val t=readSide(ctx,side)
                val media=files[t.basename+"."+t.ext]?:return@runCatching
                if(name!=t.sideName || meta(ctx,t.id).isFile)return@runCatching
                write(meta(ctx,t.id),t.copy(config=t.config.copy(folder=path),media=media.toString(),sidecar=side.toString()))
                n++
            }
        }
        Session.revision.value++
        return n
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
