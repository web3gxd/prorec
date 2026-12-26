package dev.sona.recorder

/**
 * Only this loop hands samples to an output. It can be exercised against a silent sink.
 * A new request supersedes a pending seek. Progress is based on the playback head, not
 * on how many frames have been enqueued in the output device.
 */
internal interface PreviewSink {
    fun flush()
    fun write(data: FloatArray, offset: Int, count: Int): Int
    fun play()
    fun endOfInput(sent: Long)
    fun head(): Int
}

internal class Preview(start: Long) {
    private class Jump(val frame: Long)
    @Volatile private var request = Jump(start)
    fun seek(frame: Long) { request = Jump(frame) }

    fun stream(
        input: TakeStream, channels: Int, sink: PreviewSink, checkRunning: () -> Unit,
        progress: (frame: Long, current: () -> Boolean) -> Unit
    ) {
        val samples = FloatArray(4096)
        var current: Jump? = null
        var sent = 0L
        var heard = 0L
        var lastHead = 0
        var offset = 0
        var size = 0
        var lastUpdate = 0L
        var lastMove = 0L
        var ended = false
        while (true) {
            checkRunning()
            val target = request
            if (current !== target) {
                sink.flush()
                current = target
                if (!input.seek(target.frame, { target === request }, checkRunning)) continue
                size = 0
                offset = 0
                sent = 0
                heard = 0
                ended = false
                lastHead = sink.head()
                lastMove = System.nanoTime()
                lastUpdate = 0
                if (target !== request) continue
            }
            if (offset >= size && !ended) {
                size = input.read(samples)
                for (i in 0 until size) samples[i] = samples[i].coerceIn(-1f, 1f)
                offset = 0
                ended = size == 0
                if (ended && sent > 0) sink.endOfInput(sent)
            }
            checkRunning()
            if (target !== request) continue
            var written = 0
            if (size > 0) {
                written = sink.write(samples, offset, size - offset)
                check(written in 0..(size - offset) && written % channels == 0) { "Ошибка аудиовыхода" }
                if (sent == 0L && written > 0) {
                    checkRunning()
                    if (target !== request) continue
                    sink.play()
                }
                sent += written / channels
                offset += written
            }
            val head = sink.head()
            val now = System.nanoTime()
            val delta = (head - lastHead).toLong() and 0xffffffffL
            if (delta > 0) {
                heard += delta
                lastHead = head
                lastMove = now
            }
            if (target !== request) continue
            if (size == 0 && heard >= sent) return
            check(now - lastMove < 5_000_000_000L) { "Аудиовыход не отвечает" }
            if (sent > 0 && (lastUpdate == 0L || now - lastUpdate >= 40_000_000L)) {
                progress(target.frame + minOf(heard, sent)) { target === request }
                lastUpdate = now
            }
            if (written == 0) Thread.sleep(4)
        }
    }
}
