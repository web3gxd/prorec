package dev.sona.recorder

/**
 * One producer and one consumer. A full buffer applies back pressure to AudioRecord
 * instead of replacing the beginning of a take. No lock is held for disk or driver I/O.
 */
internal class InputBuffer(capacityFrames: Int, private val channels: Int, start: Long) {
    private val data = FloatArray(capacityFrames * channels)
    private var head = 0
    private var size = 0
    private var failure = 0
    var captured = start
        private set

    @Synchronized fun write(source: FloatArray, samples: Int): Boolean {
        require(samples in 1..minOf(data.size, source.size) && samples % channels == 0)
        if (samples > data.size - size) return false
        val index = (head + size) % data.size
        val n = minOf(samples, data.size - index)
        source.copyInto(data, index, 0, n)
        if (n < samples) source.copyInto(data, 0, n, samples)
        size += samples
        captured += samples / channels
        return true
    }

    /** Stop precisely at the captured frame associated with a control, even after a stall. */
    @Synchronized fun read(destination: FloatArray, until: Long = Long.MAX_VALUE): Int {
        if (size == 0) return failure
        val readFrame = captured - size / channels
        if (until <= readFrame) return 0
        val samples = minOf((minOf(size, destination.size) / channels).toLong(), until - readFrame).toInt() * channels
        val n = minOf(samples, data.size - head)
        data.copyInto(destination, 0, head, head + n)
        if (n < samples) data.copyInto(destination, n, 0, samples - n)
        head = (head + samples) % data.size
        size -= samples
        return samples
    }

    @Synchronized fun fail(code: Int) { failure = code }
}
