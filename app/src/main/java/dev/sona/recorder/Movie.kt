package dev.sona.recorder

import android.content.Context
import android.graphics.*
import android.media.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.Closeable
import java.io.File
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.*

private const val WIDTH = 960
private const val HEIGHT = 544
private const val FPS = 8

internal fun exportMovie(ctx: Context,t: Take,mix: Boolean,caption: Boolean,share: Boolean,
                         progress: ExportProgress): File? {
    val folder = File(ctx.cacheDir,(if (share) "share/" else "source/movie-")+UUID.randomUUID())
    val file = File(folder,exportBasename(t.title,t.basename)+".mp4")
    check(folder.mkdirs())
    var keep = false
    try {
        val cues = if (caption) requireNotNull(Transcript.read(speechFile(ctx,t))).cues(t.millis).also {
            check(it.isNotEmpty())
        } else emptyList()
        withSource(ctx,t,{ progress("Открываю исходник",0,0) }) { source ->
            TakeStream(source,t,mix).use { stream ->
                encodeMovie(file,t,stream,MovieArt(ctx,t,cues),progress)
            }
        }
        val verify = MediaExtractor()
        try {
            verify.setDataSource(file.path)
            check(verify.trackCount==2)
            for (i in 0..1) {
                val fmt = verify.getTrackFormat(i)
                val duration = fmt.getLong(MediaFormat.KEY_DURATION)
                check(duration > 0 && abs(duration-t.millis*1000) <= 150000L)
                if (fmt.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/"))
                    check(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)==movieRate(t.config.rate))
            }
        } finally { verify.release() }
        if (share) { keep=true; return file }
        Store.download(ctx,file,progress=progress)
        return null
    } finally { if (!keep) folder.deleteRecursively() }
}

// Keep at most one encoded sample per track while waiting for the other encoder's format.
private class Track(format: MediaFormat): Closeable {
    val codec = MediaCodec.createEncoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    val info = MediaCodec.BufferInfo()
    var index = -1
    var buffer = -1
    var inputDone = false
    var done = false
    var time = 0L
    init {
        try {
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) { codec.release(); throw e }
    }
    fun pump(mux: MediaMuxer,feed: (Int)->Unit): Boolean {
        if (done || buffer>=0) return false
        var moved = false
        if (!inputDone) {
            val i = codec.dequeueInputBuffer(0)
            if (i>=0) { feed(i); moved=true }
        }
        val i = codec.dequeueOutputBuffer(info,if (moved) 0 else 2000)
        if (i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            index=mux.addTrack(codec.outputFormat)
            return true
        }
        if (i<0) return moved
        buffer=i
        if (info.size==0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) releaseBuffer()
        return true
    }
    fun releaseBuffer() {
        done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        codec.releaseOutputBuffer(buffer,false)
        buffer=-1
    }
    fun submit(i: Int,size: Int) {
        inputDone=size==0
        codec.queueInputBuffer(i,0,size,time,if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
    }
    override fun close() = codec.release()
}

private fun movieRate(rate: Int) = if (rate == 96000) 48000 else rate

// AAC encoders can silently negotiate a different rate for 96 kHz input.
// Low-pass before 2:1 decimation, retaining independent state across stereo blocks.
private class HalfRate(val channels: Int) {
    private val taps = FloatArray(63) { i ->
        val x = i - 31
        val sinc = if (x==0) .45 else sin(.45*PI*x)/(PI*x)
        (sinc*(.5+.5*cos(PI*x/31))).toFloat()
    }.apply {
        val scale = sum()
        for (i in indices) this[i] /= scale
    }
    private val tail = (taps.size-1)*channels
    private val buffer = FloatArray(tail+8192)
    fun read(input: TakeStream,out: FloatArray,limit: Int): Int {
        val n=input.read(out,limit*2)
        out.copyInto(buffer,tail,0,n)
        var dst=0
        for (frame in 0 until n step channels*2) for (ch in 0 until channels) {
            var value=0f
            for (k in taps.indices) value+=buffer[frame+ch+k*channels]*taps[k]
            out[dst++]=value
        }
        buffer.copyInto(buffer,0,n,n+tail)
        return dst
    }
}

private fun encodeMovie(file: File,t: Take,input: TakeStream,art: MovieArt,progress: ExportProgress) {
    val rate = t.config.rate
    val channels = t.config.channels
    val half = if (rate==96000) HalfRate(channels) else null
    val audio = MediaFormat.createAudioFormat("audio/mp4a-latm",movieRate(rate),channels).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE,96000*channels)
    }
    val video = MediaFormat.createVideoFormat("video/avc",WIDTH,HEIGHT).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE,1400000)
        setInteger(MediaFormat.KEY_FRAME_RATE,FPS)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2)
        setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
    }
    val tmp = FloatArray(2048*channels)
    val duration = t.frames*1000000/rate
    Track(audio).use { a -> Track(video).use { v ->
        val mux = MediaMuxer(file.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            var started = false
            var movedAt = System.nanoTime()
            var frame = 0L
            while (!a.done || !v.done) {
                progress("Создаю видео",minOf(a.time,v.time),duration)
                var moved = a.pump(mux) { i ->
                    val dst = a.codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                    dst.clear()
                    val limit = minOf(if (half==null) tmp.size else tmp.size/2,dst.remaining()/2/channels*channels)
                    val n = if (input.position>=t.frames) 0 else half?.read(input,tmp,limit) ?: input.read(tmp,limit)
                    for (j in 0 until n) dst.putShort((tmp[j]*32768).roundToInt().coerceIn(-32768,32767).toShort())
                    a.submit(i,n*2)
                    a.time=input.position*1000000/rate
                }
                if (v.pump(mux) { i ->
                    if (v.time >= duration) v.submit(i,0)
                    else {
                        art.fill(checkNotNull(v.codec.getInputImage(i)),v.time/1000)
                        v.submit(i,WIDTH*HEIGHT*3/2)
                        v.time=++frame*1000000/FPS
                    }
                }) moved=true
                if (!started && a.index>=0 && v.index>=0) { mux.start(); started=true }
                if (started && (a.done || a.buffer>=0) && (v.done || v.buffer>=0) && !(a.done && v.done)) {
                    val next = if (v.done || (!a.done && a.info.presentationTimeUs <= v.info.presentationTimeUs)) a else v
                    next.info.presentationTimeUs=next.info.presentationTimeUs.coerceAtLeast(0)
                    mux.writeSampleData(next.index,next.codec.getOutputBuffer(next.buffer)!!,next.info)
                    next.releaseBuffer()
                    moved=true
                }
                if (moved) movedAt=System.nanoTime()
                check(System.nanoTime()-movedAt < 15000000000L)
            }
            mux.stop()
        } finally { mux.release() }
    } }
}

private class MovieArt(ctx: Context,val take: Take,val cues: List<Cue>) {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface=Typeface.create(ctx.resources.getFont(R.font.onest),600,false)
    }
    val bitmap = Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val pixels = IntArray(WIDTH*HEIGHT)
    val y = ByteArray(pixels.size)
    val u = ByteArray(pixels.size/4)
    val v = ByteArray(u.size)
    var index = 0
    var last: Cue? = null
    var first = true

    private fun render(cue: Cue?) {
        canvas.drawColor(0xff17141e.toInt())
        paint.color=0xffd0baff.toInt()
        paint.textSize=26f
        canvas.drawText("prorec",55f,64f,paint)
        paint.color=Color.WHITE
        paint.textSize=35f
        canvas.drawText(TextUtils.ellipsize(take.title,paint,842f,TextUtils.TruncateAt.END).toString(),55f,126f,paint)
        val columns=PeakColumns(take.peaks,take.frames,take.config.rate,106)
        val center = if (cues.isEmpty()) 305f else 218f
        paint.color=0xffc7adff.toInt()
        for (i in 0 until 106) {
            val x=56f+8*i
            val h=1f+waveHeight(columns.peak(i))*(if (cues.isEmpty()) 130f else 68f)
            canvas.drawRoundRect(x,center-h,x+5f,center+h,3f,3f,paint)
        }
        if (cue!=null) {
            if (cue.speaker>0) {
                paint.textSize=25f
                paint.color=0xff8be4cc.toInt()
                canvas.drawText("Спикер "+cue.speaker,56f,341f,paint)
            }
            paint.textSize=36f
            paint.color=Color.WHITE
            val layout = StaticLayout.Builder.obtain(cue.text,0,cue.text.length,paint,848)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build()
            canvas.save()
            canvas.translate(56f,354f)
            layout.draw(canvas)
            canvas.restore()
        }
        bitmap.getPixels(pixels,0,WIDTH,0,0,WIDTH,HEIGHT)
        // BT.601 limited range. Recompute the static card only on subtitle changes.
        for (i in pixels.indices) {
            val c=pixels[i]
            val r=c shr 16 and 255
            val g=c shr 8 and 255
            val b=c and 255
            y[i]=(16+((66*r+129*g+25*b+128) shr 8)).toByte()
            if (i%2==0 && i/WIDTH%2==0) {
                val j=i/WIDTH/2*(WIDTH/2)+i%WIDTH/2
                u[j]=(128+((-38*r-74*g+112*b+128) shr 8)).toByte()
                v[j]=(128+((112*r-94*g-18*b+128) shr 8)).toByte()
            }
        }
    }

    fun fill(image: Image,ms: Long) {
        while (index<cues.size && cues[index].end<=ms) index++
        val cue=cues.getOrNull(index)?.takeIf { it.start<=ms }
        if (first || cue!=last) { render(cue); first=false; last=cue }
        for (row in 516..520) {
            val x = row*WIDTH+56
            y.fill(75,x,x+848)
            y.fill(225.toByte(),x,x+(ms*848/take.millis.coerceAtLeast(1)).toInt())
        }
        val planes=image.planes
        fun copy(p: Image.Plane,src: ByteArray,w: Int) {
            val buf=p.buffer
            val offset=buf.position()
            val stride=p.pixelStride
            if (stride==1 && p.rowStride==w) { buf.put(src); return }
            for (row in 0 until src.size/w) {
                val at=offset+row*p.rowStride
                if (stride==1) { buf.position(at); buf.put(src,row*w,w) }
                else for (col in 0 until w) buf.put(at+col*stride,src[row*w+col])
            }
        }
        copy(planes[0],y,WIDTH)
        copy(planes[1],u,WIDTH/2)
        copy(planes[2],v,WIDTH/2)
    }
}
