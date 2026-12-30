package dev.sona.recorder

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import java.util.function.LongConsumer
import kotlin.math.round

object AudioFiles {
    private const val BLOCK = 8192
    private const val PCM24_SCALE = 1 shl 23
    private const val FLAC = MediaFormat.MIMETYPE_AUDIO_FLAC
    private const val EOS = MediaCodec.BUFFER_FLAG_END_OF_STREAM

    fun encode(
        raw: File, dest: File, format: String, rate: Int, channels: Int,
        process: ((FloatArray, Int) -> Unit)? = null
    ) {
        require(rate in 8000..384000 && channels in 1..2)
        val bytes = raw.length()
        require(bytes > 0 && bytes % (4 * channels) == 0L) { "Неполная запись" }
        DataInputStream(raw.inputStream().buffered()).use { input ->
            val data = ByteBuffer.allocate(BLOCK * 4).order(LITTLE_ENDIAN)
            val floats = data.asFloatBuffer()
            encodePcm(raw, dest, format, rate, channels, bytes / 4 / channels) { samples, count ->
                input.readFully(data.array(), 0, count * 4)
                floats.position(0)
                floats.get(samples, 0, count)
                process?.invoke(samples, count)
                count
            }
        }
    }

    /** Pull one block at a time. A short source cannot silently truncate the destination. */
    internal fun encodePcm(
        source: File, dest: File, format: String, rate: Int, channels: Int, frames: Long,
        verifyProgress: LongConsumer? = null,
        read: (FloatArray, Int) -> Int
    ) {
        val originalBytes = source.length()
        writeSafe(source, dest) { temp ->
            if (format == Lecture.FORMAT) {
                require(rate == Lecture.RATE && channels == 1 && frames > 0)
                Lecture.Output(temp).use { writer ->
                    val samples = FloatArray(BLOCK)
                    var left = frames
                    while (left > 0) {
                        val count = minOf(left, BLOCK.toLong()).toInt()
                        check(read(samples, count) == count)
                        writer.append(samples, count)
                        left -= count
                    }
                }
            } else temp.outputStream().buffered().use { out ->
                streamPcm(out, format, rate, channels, frames, read)
            }
            check(source.length() == originalBytes) { "Размер исходника изменился при экспорте" }
            if (format == "FLAC" && frames > 4096) finishFlac(temp, frames)
            check(verify(temp, format, rate, channels, frames, verifyProgress)) { "Кодер не сохранил запись полностью" }
        }
    }

    /** The entire WAV header is known up front, including RF64 size and odd-byte padding. */
    internal fun streamWave(out: OutputStream, format: String, rate: Int, channels: Int, frames: Long,
                            read: (FloatArray, Int) -> Int) {
        require(format != "FLAC")
        streamPcm(out, format, rate, channels, frames, read)
    }

    private fun streamPcm(out: OutputStream, format: String, rate: Int, channels: Int, frames: Long,
                          read: (FloatArray, Int) -> Int) {
        require(rate in 8000..384000 && channels in 1..2)
        require(frames in 1..(Long.MAX_VALUE - 94) / (4 * channels))
        val bits = when (format) {
            "WAV32" -> 32
            "WAV24", "FLAC" -> 24
            "WAV16" -> 16
            else -> error("Неизвестный формат $format")
        }
        val samples = FloatArray(BLOCK)
        var remaining = frames
        fun pull(capacity: Int): Int {
            val count = minOf(remaining, (minOf(capacity, BLOCK) / channels).toLong()).toInt() * channels
            check(count > 0 && read(samples, count) == count) { "Неполный блок аудио" }
            remaining -= count / channels
            return count
        }
        if (format == "FLAC" && frames <= 4096) {
            pull(BLOCK)
            out.write(singleFlac(samples, frames.toInt(), rate, channels))
        } else if (format == "FLAC") {
            val spec = MediaFormat.createAudioFormat(FLAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
            }
            val codec = MediaCodec.createEncoderByType(FLAC)
            var headerWritten = false
            pump(codec, spec, { buf, info ->
                info.presentationTimeUs = (frames - remaining) * 1_000_000L / rate
                val n = pull(buf.capacity() / 4)
                // Supply exact 24-bit values so a codec's halfway rounding policy cannot
                // change the PCM relative to WAV24. Each value is representable in float32.
                for (i in 0 until n) {
                    samples[i] = quantize(samples[i], PCM24_SCALE) / PCM24_SCALE.toFloat()
                }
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
            val data = ByteBuffer.allocate(BLOCK * 4).order(LITTLE_ENDIAN)
            val floats = data.asFloatBuffer()
            out.write(wavHeader(rate, channels, bits, frames))
            while (remaining > 0) {
                val n = pull(BLOCK)
                data.clear()
                when (bits) {
                    32 -> { floats.position(0); floats.put(samples, 0, n) }
                    16 -> for (i in 0 until n) data.putShort(quantize(samples[i], 32768).toShort())
                    24 -> for (i in 0 until n) {
                        val v = quantize(samples[i], PCM24_SCALE)
                        data.putShort(v.toShort())
                        data.put((v shr 16).toByte())
                    }
                }
                out.write(data.array(), 0, n * bits / 8)
            }
            if ((frames * channels * (bits / 8)) % 2 != 0L) out.write(0)
        }
        check(remaining == 0L) { "Кодер не сохранил запись полностью" }
    }

    /** Reads only the container header, leaving ownership of the stream with the caller. */
    fun matchesHeader(input: InputStream, format: String, rate: Int, channels: Int, frames: Long): Boolean =
        try {
            readHeader(DataInputStream(input)).matches(format, rate, channels, frames)
        } catch (_: Exception) { false }

    /** A valid header alone does not establish that the last data block reached the provider. */
    internal fun matchesStoredAudio(input: InputStream, take: Take, size: Long): Boolean {
        val header = readHeader(DataInputStream(input))
        val c = take.config
        if (!header.matches(c.format, c.rate, c.channels, take.frames)) return false
        if (header.fileBytes > 0 && take.audioBytes > 0 && header.fileBytes != take.audioBytes) return false
        // Old FLAC metadata has no encoded length. Full decoding still runs before export.
        val expected = if (header.format == Lecture.FORMAT) Lecture.bytes(take.frames)
            else maxOf(header.fileBytes, take.audioBytes)
        if (take.audioBytes > 0 && take.audioBytes != expected) return false
        if (expected == 0L) return input.read() != -1
        if (size >= 0L) return size == expected

        // Only a pipe with no size advertised by its provider needs a sequential count.
        var left = expected - if (header.format == "FLAC") 42L else header.dataOffset
        val block = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(block, 0, minOf(block.size.toLong(), left).toInt())
            if (n <= 0) return false
            left -= n
        }
        return left == 0L && input.read() == -1
    }

    fun verify(file: File, format: String, rate: Int, channels: Int, frames: Long,
               progress: LongConsumer? = null): Boolean =
        try {
            val header = file.inputStream().buffered().use { readHeader(DataInputStream(it)) }
            frames > 0 && header.matches(format, rate, channels, frames) &&
                when (format) {
                    Lecture.FORMAT -> Lecture.inspect(file, progress = progress) == frames
                    "FLAC" -> streamFlac(file, null, progress)
                    else -> file.length() == header.fileBytes
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { false }

    fun openPcm(file: File, format: String, rate: Int, channels: Int, frames: Long): PcmReader =
        PcmReader(file, format, rate, channels, frames)

    /** Single-owner PCM stream. Positions are frames, but read() returns interleaved sample counts. */
    class PcmReader internal constructor(
        file: File, format: String, rate: Int, private val channels: Int, private val frames: Long
    ) : Closeable {
        private val header = file.inputStream().buffered().use { readHeader(DataInputStream(it)) }
        private val bytes = ByteBuffer.allocate(BLOCK * header.width).order(LITTLE_ENDIAN)
        private val wav: RandomAccessFile?
        private var opus: Lecture.Reader? = null
        private var flac = 0L
        private var position = 0L
        private var closed = false

        init {
            require(frames > 0 && header.matches(format, rate, channels, frames)) {
                "Формат исходника не совпадает с метаданными"
            }
            if (format == Lecture.FORMAT) {
                wav = null
                opus = Lecture.Reader(file, frames)
            } else if (format == "FLAC") {
                wav = null
                try {
                    System.loadLibrary("sona_flac")
                    flac = openFlac(file.absolutePath, rate, channels, frames)
                } catch (e: UnsatisfiedLinkError) {
                    throw IllegalStateException("Декодер FLAC недоступен", e)
                }
                check(flac != 0L) { "Не удалось открыть FLAC" }
            } else {
                wav = RandomAccessFile(file, "r")
                try {
                    require(wav.length() == header.fileBytes) { "Неполный WAV" }
                    seek(0)
                } catch (e: Exception) {
                    wav.close()
                    throw e
                }
            }
        }

        fun seek(frame: Long) {
            check(!closed)
            require(frame in 0..frames)
            if (wav != null) {
                wav.seek(header.dataOffset + frame * channels * header.width)
            } else if (opus != null) {
                opus!!.seek(frame)
            } else if (frame < frames) {
                check(seekFlac(flac, frame)) { "Не удалось перейти к позиции FLAC" }
            }
            position = frame
        }

        fun read(out: FloatArray, limit: Int = out.size): Int {
            check(!closed)
            require(limit in channels..out.size)
            if (position == frames) return 0
            val n = minOf(frames - position, (limit / channels).toLong()).toInt() * channels
            if (wav != null) {
                var at = 0
                while (at < n) {
                    val count = minOf(n - at, BLOCK)
                    wav.readFully(bytes.array(), 0, count * header.width)
                    bytes.clear()
                    for (i in at until at + count) {
                        val v = if (header.width == 4) bytes.float else integerSample(bytes, header.width)
                        require(v.isFinite()) { "Повреждённый отсчёт WAV" }
                        out[i] = v
                    }
                    at += count
                }
            } else {
                if (opus != null) opus!!.read(out, n) else check(readFlac(flac, out, n)) { "Повреждённый блок FLAC" }
            }
            position += n / channels
            return n
        }

        override fun close() {
            if (closed) return
            closed = true
            wav?.close()
            opus?.close()
            if (flac != 0L) closeFlac(flac)
        }
    }

    fun decode(file: File, raw: File) {
        writeSafe(file, raw) { temp ->
            DataInputStream(file.inputStream().buffered()).use { input ->
                val header = readHeader(input)
                if (header.format == Lecture.FORMAT) {
                    val frames = Lecture.inspect(file)
                    openPcm(file, header.format, header.rate, 1, frames).use { reader ->
                        temp.outputStream().buffered().use { out ->
                            val samples = FloatArray(BLOCK)
                            val bytes = ByteBuffer.allocate(BLOCK * 4).order(LITTLE_ENDIAN)
                            while (true) {
                                val n = reader.read(samples)
                                if (n == 0) break
                                bytes.asFloatBuffer().put(samples, 0, n)
                                out.write(bytes.array(), 0, n * 4)
                            }
                        }
                    }
                    return@writeSafe
                }
                require(header.frames > 0)
                if (header.format == "FLAC") {
                    check(streamFlac(file, temp)) { "FLAC декодирован не полностью" }
                } else {
                    require(file.length() == header.fileBytes) { "Неполный WAV" }
                    temp.outputStream().buffered().use { decodeWav(input, it, header) }
                }
                check(temp.length() == header.frames * header.channels * 4L) { "Аудио декодировано не полностью" }
            }
        }
    }

    private fun writeSafe(source: File, dest: File, write: (File) -> Unit) {
        require(source.canonicalFile != dest.canonicalFile)
        val temp = File.createTempFile("sona-", ".part", dest.absoluteFile.parentFile)
        try {
            write(temp)
            check(temp.length() > 0) { "Не удалось сохранить ${dest.name}" }
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    // Round half to even for unbiased conversion of equal positive and negative samples.
    private fun quantize(sample: Float, scale: Int) =
        round(sample * scale).toInt().coerceIn(-scale, scale - 1)

    /** Exactly 94 bytes, so an in-progress RIFF recording can become RF64 in place. */
    fun waveCaptureHeader(rate: Int, channels: Int, frames: Long): ByteArray {
        require(rate in 8000..384000 && channels in 1..2 && frames in 0..(Long.MAX_VALUE - 94) / (4 * channels))
        return wavHeader(rate, channels, 32, frames, reserve = true)
    }

    internal fun waveSize(rate: Int, channels: Int, format: String, frames: Long): Long {
        require(rate in 8000..384000 && channels in 1..2 && frames in 1..(Long.MAX_VALUE - 94) / (4 * channels))
        val bits = when (format) {
            "WAV16" -> 16
            "WAV24" -> 24
            "WAV32" -> 32
            else -> error("Ожидается WAV")
        }
        val payload = frames * channels * (bits / 8)
        return wavHeader(rate, channels, bits, frames).size + payload + payload % 2
    }

    private fun wavHeader(rate: Int, channels: Int, bits: Int, frames: Long, reserve: Boolean = false): ByteArray {
        val align = channels * (bits / 8)
        val size = frames * align
        val float = bits == 32
        val header = if (float) 58 else 44
        val regular = size + size % 2 + header - 8
        val rf64 = regular + (if (reserve) 36 else 0) > 0xffffffffL
        val extra = if (rf64 || reserve) 36 else 0
        val buf = ByteBuffer.allocate(header + extra).order(LITTLE_ENDIAN)
        with(buf) {
            put((if (rf64) "RF64" else "RIFF").toByteArray())
            putInt(if (rf64) -1 else (regular + extra).toInt())
            put("WAVE".toByteArray())
            if (rf64) {
                put("ds64".toByteArray()).putInt(28).putLong(regular + extra).putLong(size).putLong(frames).putInt(0)
            } else if (reserve) {
                put("JUNK".toByteArray()).putInt(28).put(ByteArray(28))
            }
            put("fmt ".toByteArray()).putInt(if (float) 18 else 16)
            putShort(if (float) 3 else 1).putShort(channels.toShort())
            putInt(rate).putInt(rate * align).putShort(align.toShort()).putShort(bits.toShort())
            if (float) putShort(0).put("fact".toByteArray()).putInt(4).putInt(minOf(frames, 0xffffffffL).toInt())
            put("data".toByteArray()).putInt(if (rf64) -1 else size.toInt())
        }
        return buf.array()
    }

    private data class Header(val format: String, val rate: Int, val channels: Int, val frames: Long,
                              val fileBytes: Long = 0, val width: Int = 0, val dataOffset: Long = 0) {
        fun matches(fmt: String, hz: Int, count: Int, length: Long) =
            format == fmt && rate == hz && channels == count &&
                (if (format == Lecture.FORMAT) length > 0 else frames == length)
    }

    private fun readHeader(input: DataInputStream): Header = with(input) {
        fun discard(count: Int) {
            if (count == 0) return
            // Some document providers return pipes where skip() cannot seek.
            val scratch = ByteArray(minOf(count, 4096))
            var left = count
            while (left > 0) {
                val n = minOf(left, scratch.size)
                readFully(scratch, 0, n)
                left -= n
            }
        }
        val magic = readInt()
        if (magic == 0x4f676753) {
            Lecture.readHead(this)
            return Header(Lecture.FORMAT, Lecture.RATE, 1, -1, dataOffset = Lecture.HEAD)
        }
        if (magic == 0x664c6143) { // fLaC, first metadata block must be STREAMINFO.
            require(readInt() and 0x7fffffff == 34)
            val minBlock = readUnsignedShort()
            require(minBlock >= 16 && readUnsignedShort() >= minBlock)
            discard(6)
            val info = readLong()
            val rate = (info ushr 44).toInt()
            val channels = (info ushr 41 and 7).toInt() + 1
            require(rate > 0 && channels <= 2 && (info ushr 36 and 31) + 1 == 24L)
            readLong()
            readLong()
            return Header("FLAC", rate, channels, info and 0xfffffffffL)
        }

        fun u16() = java.lang.Short.reverseBytes(readShort()).toInt() and 0xffff
        fun u32() = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
        fun i64() = java.lang.Long.reverseBytes(readLong())
        val rf64 = magic == 0x52463634
        require(rf64 || magic == 0x52494646)
        var riff = u32()
        require(!rf64 || riff == 0xffffffffL)
        require(readInt() == 0x57415645) // WAVE
        var position = 12L
        var rfSize = -1L
        var rfFrames = -1L
        var fact = -1L
        var bits = 0
        var channels = 0
        var rate = 0
        // Bound scans on non-seekable SAF streams with malformed metadata.
        while (position <= 1024 * 1024) {
            val id = readInt()
            val length = u32()
            position += 8
            if (id == 0x64617461) { // data
                require(bits > 0)
                val size = if (rf64) rfSize else length
                val align = channels * (bits / 8)
                require(!rf64 || length == 0xffffffffL)
                require(size in 0..(Long.MAX_VALUE - position - 1) && size % align == 0L)
                val frames = size / align
                require(!rf64 || frames == rfFrames)
                require(fact == -1L || fact == minOf(frames, 0xffffffffL))
                val fileBytes = position + size + size % 2
                require(riff == fileBytes - 8)
                return Header("WAV$bits", rate, channels, frames, fileBytes, bits / 8, position)
            }
            require(length <= 1024 * 1024 - position)
            val used = when (id) {
                0x64733634 -> { // ds64
                    require(rf64 && position == 20L && length >= 28)
                    riff = i64()
                    rfSize = i64()
                    rfFrames = i64()
                    24
                }
                0x666d7420 -> { // fmt
                    require(length >= 16 && bits == 0)
                    val tag = u16()
                    channels = u16()
                    rate = u32().toInt()
                    val bytesPerSecond = u32()
                    val align = u16()
                    bits = u16()
                    require((tag == 1 && (bits == 16 || bits == 24)) || (tag == 3 && bits == 32))
                    require(channels in 1..2 && rate in 8000..384000)
                    require(align == channels * (bits / 8) && bytesPerSecond == rate.toLong() * align)
                    16
                }
                0x66616374 -> { // fact
                    require(length >= 4)
                    fact = u32()
                    4
                }
                else -> 0
            }
            val padded = length + length % 2
            discard(padded.toInt() - used)
            position += padded
        }
        error("Нет блока данных WAV")
    }

    private fun integerSample(src: ByteBuffer, width: Int): Float {
        val low = src.short.toInt()
        return if (width == 2) low / 32768f else ((low and 65535) or (src.get().toInt() shl 16)) / 8388608f
    }

    private fun decodeWav(input: DataInputStream, out: OutputStream, header: Header) {
        val width = header.width
        var left = header.frames * header.channels * width
        val src = ByteBuffer.allocate(BLOCK * width).order(LITTLE_ENDIAN)
        val dst = ByteBuffer.allocate(BLOCK * 4).order(LITTLE_ENDIAN)
        while (left > 0) {
            val bytes = minOf(left, src.capacity().toLong()).toInt()
            input.readFully(src.array(), 0, bytes)
            left -= bytes
            if (width == 4) {
                out.write(src.array(), 0, bytes)
            } else {
                src.clear()
                dst.clear()
                repeat(bytes / width) { dst.putFloat(integerSample(src, width)) }
                out.write(dst.array(), 0, dst.position())
            }
        }
    }

    // Streaming encoders cannot seek back to fill STREAMINFO's 36-bit total sample count.
    // The Android 10 OMX encoder can return its header twice and drop all audio when
    // finish() emits the very first frame. One verbatim frame needs no codec state.
    // RFC 9639 §§8.2, 9.1–9.3. All fields here are big-endian.
    private fun singleFlac(samples: FloatArray, frames: Int, rate: Int, channels: Int): ByteArray {
        require(frames in 1..4096)
        val data = ByteBuffer.allocate(42 + 8 + channels * (1 + frames * 3) + 2)
        data.putInt(0x664c6143).putInt(0x80000022.toInt()) // fLaC, final STREAMINFO
        val block = maxOf(16, frames).toShort()
        data.putShort(block).putShort(block)
        data.position(18) // encoded frame sizes unknown
        data.putLong((rate.toLong() shl 44) or ((channels - 1L) shl 41) or (23L shl 36) or frames.toLong())
        data.position(42) // no optional digest
        fun crc(bits: Int, polynomial: Int): Int {
            var value = 0
            for (i in 42 until data.position()) {
                value = value xor ((data[i].toInt() and 255) shl (bits - 8))
                repeat(8) {
                    value = value shl 1
                    if (value and (1 shl bits) != 0) value = value xor polynomial
                }
            }
            return value
        }
        data.putShort(0xfff8.toShort()).put(0x70) // fixed, explicit 16-bit count
        data.put((((channels - 1) shl 4) or 0x0c).toByte()).put(0)
        data.putShort((frames - 1).toShort()).put(crc(8, 0x07).toByte())
        for (c in 0 until channels) {
            data.put(2) // verbatim subframe
            for (i in 0 until frames) {
                val v = quantize(samples[i * channels + c], PCM24_SCALE)
                data.put((v shr 16).toByte()).putShort(v.toShort())
            }
        }
        data.putShort(crc(16, 0x8005).toShort())
        return data.array()
    }

    private fun finishFlac(file: File, frames: Long) {
        require(frames < 1L shl 36)
        RandomAccessFile(file, "rw").use { f ->
            f.seek(18)
            val info = f.readLong()
            f.seek(18)
            f.writeLong((info ushr 36 shl 36) or frames)
        }
    }

    // A null output still decodes every PCM frame. Checking stream metadata alone can hide a lost block.
    private fun streamFlac(input: File, output: File?, progress: LongConsumer? = null): Boolean = try {
        System.loadLibrary("sona_flac")
        decodeFlac(input.absolutePath, output?.absolutePath, progress)
    } catch (_: UnsatisfiedLinkError) { false }

    private external fun decodeFlac(input: String, output: String?, progress: LongConsumer?): Boolean
    private external fun openFlac(input: String, rate: Int, channels: Int, frames: Long): Long
    private external fun seekFlac(handle: Long, frame: Long): Boolean
    private external fun readFlac(handle: Long, out: FloatArray, samples: Int): Boolean
    private external fun closeFlac(handle: Long)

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
