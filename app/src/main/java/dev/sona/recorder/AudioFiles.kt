package dev.sona.recorder

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt

object AudioFiles {
    private const val BLOCK = 8192
    private const val FLAC = MediaFormat.MIMETYPE_AUDIO_FLAC
    private const val EOS = MediaCodec.BUFFER_FLAG_END_OF_STREAM

    fun encode(
        raw: File, dest: File, format: String, rate: Int, channels: Int,
        process: ((FloatArray, Int) -> Unit)? = null
    ) {
        require(rate in 8000..384000 && channels in 1..2)
        val bytes = raw.length()
        require(bytes > 0 && bytes % (4 * channels) == 0L) { "Неполная запись" }
        val frames = bytes / 4 / channels
        val bits = when (format) {
            "WAV32" -> 32
            "WAV24", "FLAC" -> 24
            "WAV16" -> 16
            else -> error("Неизвестный формат $format")
        }
        writeSafe(raw, dest) { temp ->
            DataInputStream(raw.inputStream().buffered()).use { input ->
                val data = ByteBuffer.allocate(BLOCK * 4).order(LITTLE_ENDIAN)
                val floats = data.asFloatBuffer()
                val samples = FloatArray(BLOCK)
                var remaining = bytes
                fun readBlock(capacity: Int): Int {
                    val count = minOf(remaining / 4, minOf(capacity, BLOCK).toLong()).toInt()
                    input.readFully(data.array(), 0, count * 4)
                    remaining -= count * 4
                    if (process != null || bits != 32) {
                        floats.position(0)
                        floats.get(samples, 0, count)
                        process?.invoke(samples, count)
                    }
                    return count
                }
                temp.outputStream().buffered().use { out ->
                    if (format == "FLAC") {
                        val spec = MediaFormat.createAudioFormat(FLAC, rate, channels).apply {
                            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                            setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
                        }
                        val codec = MediaCodec.createEncoderByType(FLAC)
                        var headerWritten = false
                        pump(codec, spec, { buf, info ->
                            val capacity = buf.capacity() / (4 * channels) * channels
                            check(capacity > 0)
                            info.presentationTimeUs = (bytes - remaining) / (4 * channels) * 1_000_000L / rate
                            val n = readBlock(capacity)
                            buf.order(LITTLE_ENDIAN).asFloatBuffer().put(samples, 0, n)
                            info.size = n * 4
                            if (remaining == 0L) info.flags = EOS
                        }, { buf, config ->
                            if (config && headerWritten) return@pump
                            if (!headerWritten) {
                                check(config) { "Нет заголовка FLAC" }
                                headerWritten = true
                            }
                            out.writeBuffer(buf)
                        })
                    } else {
                        out.write(wavHeader(rate, channels, bits, frames))
                        while (remaining > 0) {
                            val n = readBlock(BLOCK)
                            data.clear()
                            when (bits) {
                                32 -> if (process != null) data.asFloatBuffer().put(samples, 0, n)
                                16 -> for (i in 0 until n) data.putShort(quantize(samples[i], 32768).toShort())
                                24 -> for (i in 0 until n) {
                                    val v = quantize(samples[i], 8388608)
                                    data.putShort(v.toShort())
                                    data.put((v shr 16).toByte())
                                }
                            }
                            out.write(data.array(), 0, n * bits / 8)
                        }
                        if ((frames * channels * (bits / 8)) % 2 != 0L) out.write(0)
                    }
                }
            }
            if (format == "FLAC") finishFlac(temp, rate, channels, frames)
        }
    }

    fun decode(file: File, raw: File) {
        writeSafe(file, raw) { temp ->
            RandomAccessFile(file, "r").use { input ->
                when (val type = input.readInt()) {
                    0x52494646, 0x52463634 -> temp.outputStream().buffered().use { decodeWav(input, it) }
                    0x664c6143 -> {
                        // Pixel's platform FLAC decoder can lose the final block or fail on 24-bit recordings.
                        System.loadLibrary("sona_flac")
                        check(decodeFlac(file.absolutePath, temp.absolutePath)) { "FLAC декодирован не полностью" }
                    }
                    else -> error("Неизвестный заголовок аудиофайла: $type")
                }
            }
        }
    }

    private fun writeSafe(source: File, dest: File, write: (File) -> Unit) {
        require(source.canonicalFile != dest.canonicalFile)
        val temp = File.createTempFile("sona-", ".part", dest.absoluteFile.parentFile)
        try {
            write(temp)
            check(temp.length() > 0) { "Не удалось сохранить ${dest.name}" }
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    private fun quantize(sample: Float, scale: Int) =
        (sample * scale).roundToInt().coerceIn(-scale, scale - 1)

    private fun wavHeader(rate: Int, channels: Int, bits: Int, frames: Long): ByteArray {
        val align = channels * (bits / 8)
        val size = frames * align
        val float = bits == 32
        val header = if (float) 58 else 44
        val riffSize = size + size % 2 + header - 8
        val rf64 = riffSize > 0xffffffffL
        val buf = ByteBuffer.allocate(header + if (rf64) 36 else 0).order(LITTLE_ENDIAN)
        with(buf) {
            put((if (rf64) "RF64" else "RIFF").toByteArray())
            putInt(if (rf64) -1 else riffSize.toInt())
            put("WAVE".toByteArray())
            if (rf64) {
                put("ds64".toByteArray()).putInt(28).putLong(riffSize + 36).putLong(size).putLong(frames).putInt(0)
            }
            put("fmt ".toByteArray()).putInt(if (float) 18 else 16)
            putShort(if (float) 3 else 1).putShort(channels.toShort())
            putInt(rate).putInt(rate * align).putShort(align.toShort()).putShort(bits.toShort())
            if (float) putShort(0).put("fact".toByteArray()).putInt(4).putInt(minOf(frames, 0xffffffffL).toInt())
            put("data".toByteArray()).putInt(if (rf64) -1 else size.toInt())
        }
        return buf.array()
    }

    private fun decodeWav(input: RandomAccessFile, out: OutputStream) = with(input) {
        seek(8)
        require(readInt() == 0x57415645)
        var rfSize = 0L
        var bits = 0
        while (true) {
            val id = readInt()
            val length = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
            val next = filePointer + length + length % 2
            when (id) {
                0x64733634 -> { // ds64
                    require(length >= 28)
                    readLong()
                    rfSize = java.lang.Long.reverseBytes(readLong())
                }
                0x666d7420 -> { // fmt
                    require(length >= 16)
                    val tag = java.lang.Short.reverseBytes(readShort()).toInt()
                    skipBytes(12)
                    bits = java.lang.Short.reverseBytes(readShort()).toInt()
                    require((tag == 1 && (bits == 16 || bits == 24)) || (tag == 3 && bits == 32))
                }
                0x64617461 -> { // data
                    var left = if (length == 0xffffffffL) rfSize else length
                    val width = bits / 8
                    require(width > 0 && left in 1..(length() - filePointer) && left % width == 0L)
                    val src = ByteBuffer.allocate(BLOCK * width).order(LITTLE_ENDIAN)
                    val dst = ByteBuffer.allocate(BLOCK * 4).order(LITTLE_ENDIAN)
                    while (left > 0) {
                        val bytes = minOf(left, src.capacity().toLong()).toInt()
                        readFully(src.array(), 0, bytes)
                        left -= bytes
                        if (bits == 32) {
                            out.write(src.array(), 0, bytes)
                        } else {
                            src.clear()
                            dst.clear()
                            repeat(bytes / width) {
                                val low = src.short.toInt()
                                val v = if (bits == 16) low / 32768f else
                                    ((low and 65535) or (src.get().toInt() shl 16)) / 8388608f
                                dst.putFloat(v)
                            }
                            out.write(dst.array(), 0, dst.position())
                        }
                    }
                    break
                }
            }
            seek(next)
        }
    }

    // Streaming encoders cannot seek back to fill STREAMINFO's 36-bit total sample count.
    private fun finishFlac(file: File, rate: Int, channels: Int, frames: Long) {
        RandomAccessFile(file, "rw").use { f ->
            check(f.length() > 42 && f.readInt() == 0x664c6143 && f.readInt() and 0x7fffffff == 34)
            f.seek(18)
            val info = f.readLong()
            check((info ushr 44).toInt() == rate && (info ushr 41 and 7) + 1 == channels.toLong())
            check((info ushr 36 and 31) + 1 == 24L) { "Кодек не поддерживает FLAC 24 бит" }
            require(frames < 1L shl 36)
            f.seek(18)
            f.writeLong((info ushr 36 shl 36) or frames)
        }
    }

    private external fun decodeFlac(input: String, output: String): Boolean

    private fun OutputStream.writeBuffer(buffer: ByteBuffer) {
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        write(bytes)
    }

    private fun pump(
        codec: MediaCodec, spec: MediaFormat,
        feed: (ByteBuffer, MediaCodec.BufferInfo) -> Unit,
        take: (ByteBuffer, Boolean) -> Unit
    ) {
        try {
            codec.configure(spec, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var finished = false
            var lastProgress = System.nanoTime()
            while (true) {
                val input = if (finished) -1 else codec.dequeueInputBuffer(0)
                if (input >= 0) {
                    info.set(0, 0, 0L, 0)
                    feed(checkNotNull(codec.getInputBuffer(input)), info)
                    codec.queueInputBuffer(input, 0, info.size, info.presentationTimeUs, info.flags)
                    finished = info.flags and EOS != 0
                    lastProgress = System.nanoTime()
                }
                val index = codec.dequeueOutputBuffer(info, if (input >= 0) 0 else 2000L)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    codec.outputFormat.getByteBuffer("csd-0")?.takeIf { it.hasRemaining() }?.let { take(it, true) }
                } else if (index >= 0) {
                    if (info.size > 0) {
                        val buf = checkNotNull(codec.getOutputBuffer(index))
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        take(buf, info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and EOS != 0) break
                    lastProgress = System.nanoTime()
                }
                check(System.nanoTime() - lastProgress < 15_000_000_000L) { "Кодек FLAC не отвечает" }
            }
        } finally {
            codec.release()
        }
    }
}
