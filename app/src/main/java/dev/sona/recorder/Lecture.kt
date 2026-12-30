package dev.sona.recorder

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.function.LongConsumer
import kotlin.random.Random

/** prorec's Ogg Opus profile: one 40 ms mono CBR packet per page.
 * Constant page size permits exact seeks and recovery without an in-memory index. */
internal object Lecture {
    const val FORMAT = "OPUS"
    const val RATE = 48000
    private const val BLOCK = 1920
    private const val SKIP = 312
    private const val PAGE = 268
    const val HEAD = 97L
    const val BYTES_PER_SECOND = PAGE * 25

    private external fun create(encode: Boolean): Long
    private external fun destroy(id: Long, encode: Boolean)
    private external fun packet(id: Long, encode: Boolean, pcm: FloatArray, page: ByteArray): Boolean

    private fun open(encode: Boolean): Long {
        System.loadLibrary("sona_flac")
        return create(encode).also { check(it != 0L) }
    }

    private val crc = IntArray(256) {
        var c = it shl 24
        repeat(8) { c = (c shl 1) xor if (c < 0) 0x04c11db7 else 0 }
        c
    }
    private fun checksum(page: ByteArray): Int {
        var c = 0
        for (v in page) c = (c shl 8) xor crc[(c ushr 24) xor (v.toInt() and 255)]
        return c
    }

    private fun ByteArray.le() = ByteBuffer.wrap(this).order(LITTLE_ENDIAN)
    private fun page(payload: ByteArray, serial: Int, index: Int): ByteArray {
        val bytes = ByteArray(28+payload.size)
        bytes.le().putInt(0x5367674f).put(0).put(if (index==0) 2.toByte() else 0.toByte())
            .putLong(0).putInt(serial).putInt(index).putInt(0).put(1).put(payload.size.toByte()).put(payload)
        bytes.le().putInt(22,checksum(bytes))
        return bytes
    }
    private fun header(serial: Int): ByteArray {
        val head = ByteArray(19).le().put("OpusHead".encodeToByteArray()).put(1).put(1)
            .putShort(SKIP.toShort()).putInt(RATE).putShort(0).put(0).array()
        val tags = ByteArray(22).le().put("OpusTags".encodeToByteArray()).putInt(6)
            .put("prorec".encodeToByteArray()).putInt(0).array()
        return page(head,serial,0) + page(tags,serial,1)
    }
    private fun serial(data: ByteArray): Int {
        val serial = data.le().getInt(14)
        require(data.contentEquals(header(serial))) { "Неизвестный профиль Opus" }
        return serial
    }
    fun readHead(input: DataInputStream) {
        val data = ByteArray(HEAD.toInt())
        data.le().putInt(0x5367674f)
        input.readFully(data,4,data.size-4)
        serial(data)
    }

    fun bytes(frames: Long) = HEAD + ((frames+SKIP+BLOCK-1)/BLOCK)*PAGE

    class Output(file: File) : FileOutputStream(file) {
        private val serial = Random.nextInt()
        private val page = Lecture.page(ByteArray(240),serial,2)
        private val buf = page.le()
        private val pcm = FloatArray(BLOCK)
        private var used = 0
        private var pages = 0L
        private var encoder = 0L
        init {
            try {
                write(header(serial))
                encoder = open(true)
            } catch (e: Throwable) { super.close(); throw e }
        }
        fun append(samples: FloatArray,n: Int) {
            var i = 0
            while (i<n) {
                val count = minOf(n-i,BLOCK-used)
                samples.copyInto(pcm,used,i,i+count)
                used+=count
                i+=count
                if (used==BLOCK) flushPacket()
            }
        }
        private fun flushPacket(end: Long? = null) {
            check(packet(encoder,true,pcm,page))
            buf.putInt(18,pages.toInt()+2)
            pages++
            buf.putLong(6,end ?: pages*BLOCK)
            if (end!=null) page[5]=4
            buf.putInt(22,0)
            buf.putInt(22,checksum(page))
            write(page)
            used=0
        }
        override fun close() {
            if (encoder==0L) return
            try {
                val end = pages*BLOCK+used+SKIP
                if (end>SKIP) {
                    pcm.fill(0f,used)
                    if (used+SKIP>BLOCK) { flushPacket(); pcm.fill(0f) }
                    flushPacket(end)
                }
                fd.sync()
            } finally {
                destroy(encoder,true)
                encoder=0
                super.close()
            }
        }
    }

    private fun valid(data: ByteArray,serial: Int,index: Long): Boolean {
        val buf=data.le()
        val sum=buf.getInt(22)
        buf.putInt(22,0)
        val ok=checksum(data)==sum
        buf.putInt(22,sum)
        val end=buf.getLong(6)
        return ok && buf.getInt(0)==0x5367674f && data[4].toInt()==0 && buf.getInt(14)==serial &&
            buf.getInt(18)==index.toInt()+2 && data[26].toInt()==1 && data[27]==240.toByte() &&
            (if (data[5].toInt()==4) end>index*BLOCK && end<=(index+1)*BLOCK
             else data[5].toInt()==0 && end==(index+1)*BLOCK)
    }

    /** A torn final write may be discarded, never a corrupt middle page. */
    fun inspect(file: File, recover: Boolean=false, progress: LongConsumer?=null): Long {
        RandomAccessFile(file,if(recover) "rw" else "r").use { f ->
            val serial=serial(ByteArray(HEAD.toInt()).also { f.readFully(it) })
            val count=(f.length()-HEAD)/PAGE
            val data=ByteArray(PAGE)
            var pages=0L
            while (pages<count) {
                f.readFully(data)
                if (!valid(data,serial,pages)) {
                    check(recover && pages==count-1)
                    break
                }
                pages++
                if (pages%250==0L) progress?.accept(pages*BLOCK-SKIP)
                if (data[5].toInt()==4) check(pages==count)
            }
            if (pages==0L) { check(recover); return 0L }
            val length=HEAD+pages*PAGE
            f.seek(length-PAGE)
            f.readFully(data)
            if (data[5].toInt()!=4 || f.length()!=length) {
                check(recover)
                data[5]=4
                data.le().putInt(22,0).putInt(22,checksum(data))
                f.seek(length-PAGE)
                f.write(data)
                f.setLength(length)
                f.fd.sync()
            }
            return data.le().getLong(6)-SKIP
        }
    }

    class Reader(file: File,private val frames: Long): Closeable {
        private val source=RandomAccessFile(file,"r")
        private val data=ByteArray(PAGE)
        private val pcm=FloatArray(BLOCK)
        private var at=0L
        private var offset=BLOCK
        private val serial: Int
        private var decoder=0L
        init {
            try {
                require(source.length()==bytes(frames))
                serial=Lecture.serial(ByteArray(HEAD.toInt()).also { source.readFully(it) })
                source.seek(source.length()-PAGE)
                source.readFully(data)
                check(valid(data,serial,(source.length()-HEAD)/PAGE-1) && data[5].toInt()==4 &&
                    data.le().getLong(6)==frames+SKIP)
                seek(0)
            } catch (e: Throwable) { close(); throw e }
        }
        private fun load() {
            source.readFully(data)
            check(valid(data,serial,at++) && packet(decoder,false,pcm,data))
            offset=0
        }
        fun seek(frame: Long) {
            if (frame==frames) return
            val next=open(false)
            if (decoder!=0L) destroy(decoder,false)
            decoder=next
            val target=frame+SKIP
            at=(target/BLOCK-5).coerceAtLeast(0)
            source.seek(HEAD+at*PAGE)
            while (at<=target/BLOCK) load()
            offset=(target%BLOCK).toInt()
        }
        fun read(out: FloatArray,n: Int) {
            var i=0
            while (i<n) {
                if (offset==BLOCK) load()
                val count=minOf(BLOCK-offset,n-i)
                pcm.copyInto(out,i,offset,offset+count)
                i+=count
                offset+=count
            }
        }
        override fun close() {
            if (decoder!=0L) destroy(decoder,false)
            decoder=0
            source.close()
        }
    }
}
