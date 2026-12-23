package io.github.qc84.pocketsampler

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** The phone is too full to open or save something. */
class NoSpace : IOException("not enough space")

/** Its summary for drawing would take too much memory. */
class TooLong : IOException("too long")

private const val MAX_FRAMES = 1 shl 29 // 3 hours at 48 kHz: 67 MB of peaks
private const val SPARE = 200L * 1024 * 1024 // never fill the phone completely
private const val FINE = 64 // frames summed up by one pair of peaks
private const val COARSE = 32 // fine blocks in a coarse one, used to draw a long recording

/**
 * A recording opened for cutting. The file it comes from is only read once.
 *
 * Unpacked, 10 minutes take 165 MB: too much for the memory, where the buffer may
 * already be. So the sound goes to a temporary file, in the same format as [Ring],
 * and only a summary for drawing stays in memory: the lowest and highest value of
 * every small block.
 *
 * The temporary file is deleted as soon as it is open. Android really frees the
 * space when [close] is called, or when the app ends, even after a crash.
 */
class Recording private constructor(
    val name: String,
    val rate: Int,
    val size: Int, // in frames
    val cutShort: Boolean, // the end of the file is damaged or missing
    private val file: RandomAccessFile,
    private val fine: Peaks,
    private val coarse: Peaks,
) : Closeable {
    override fun close() = file.close()

    /** Copies bytes to [into], from its place [at] on. Returns how many: fewer than [count] at the end. */
    fun readBytes(first: Int, into: ByteArray, at: Int, count: Int): Int = synchronized(file) {
        // Not a FileChannel: it closes for good when a thread that reads is interrupted.
        file.seek(first.toLong() * FRAME_BYTES)
        var done = 0
        while (done < count) {
            val more = file.read(into, at + done, count - done)
            if (more < 0) break
            done += more
        }
        done
    }

    /** The sound between two markers. [end] is the first frame that isn't in it. */
    fun slice(start: Int, end: Int): Sound = object : Sound {
        override val size = end - start

        override fun read(first: Int, left: IntArray, right: IntArray, count: Int) {
            val bytes = ByteArray(count * FRAME_BYTES)
            if (readBytes(start + first, bytes, 0, bytes.size) < bytes.size) throw IOException("the sound is gone")
            for (i in 0 until count) {
                left[i] = from24Bits(bytes, i * FRAME_BYTES)
                right[i] = from24Bits(bytes, i * FRAME_BYTES + SAMPLE_BYTES)
            }
        }

        override fun forEachPart(use: (ByteArray, Int, Int) -> Unit) {
            val bytes = ByteArray(PART * FRAME_BYTES)
            for (first in start until end step PART) {
                val count = minOf(PART, end - first) * FRAME_BYTES
                if (readBytes(first, bytes, 0, count) < count) throw IOException("the sound is gone")
                use(bytes, 0, count)
            }
        }
    }

    private var frames = ByteArray(0) // reused: the screen asks for them at each picture

    /**
     * For drawing: cuts the view in [count] columns, and gives the lowest and highest
     * value of each, from -1 to 1. Left is at 2 * column, right just after.
     */
    fun columns(view: View, count: Int, low: FloatArray, high: FloatArray) {
        val step = view.span / count // frames per column
        if (step < 1) return betweenFrames(view, count, low, high)
        // Always cut at multiples of `step`, at most half a column away. Otherwise a
        // loud frame would jump between two columns, and the drawing shimmer.
        val first = Math.round(view.left / step)
        val peaks = listOf(coarse, fine).firstOrNull { step >= 2 * it.block }
        if (peaks != null) {
            for (column in 0 until count) {
                val from = ((first + column) * step / peaks.block).toInt()
                val to = ((first + column + 1) * step / peaks.block).toInt()
                for (channel in 0 until CHANNELS) {
                    peaks.between(from, to, channel) { lowest, highest ->
                        low[column * CHANNELS + channel] = lowest / 32768f
                        high[column * CHANNELS + channel] = highest / 32768f
                    }
                }
            }
            return
        }
        val offset = (first * step).toInt()
        val got = load(offset, ((first + count) * step).toInt() + 1 - offset)
        for (column in 0 until count) {
            val from = ((first + column) * step).toInt() - offset
            val to = maxOf(from + 1, ((first + column + 1) * step).toInt() - offset)
            for (channel in 0 until CHANNELS) {
                var lowest = Int.MAX_VALUE
                var highest = Int.MIN_VALUE
                for (frame in from until minOf(to, got)) {
                    val value = value(frame, channel)
                    if (value < lowest) lowest = value
                    if (value > highest) highest = value
                }
                val nothing = lowest > highest
                low[column * CHANNELS + channel] = if (nothing) 0f else lowest / FULL
                high[column * CHANNELS + channel] = if (nothing) 0f else highest / FULL
            }
        }
    }

    /** Zoomed in so far that some columns hold no frame: follow the line that joins them. */
    private fun betweenFrames(view: View, count: Int, low: FloatArray, high: FloatArray) {
        val offset = view.left.toInt()
        val got = load(offset, view.span.toInt() + 3)
        val step = view.span / count
        fun line(column: Int, channel: Int): Float {
            if (got == 0) return 0f
            val place = (view.left - offset + column * step).coerceIn(0.0, (got - 1).toDouble())
            val before = place.toInt()
            val after = minOf(before + 1, got - 1)
            val share = (place - before).toFloat()
            return (value(before, channel) * (1 - share) + value(after, channel) * share) / FULL
        }
        for (channel in 0 until CHANNELS) {
            var last = line(0, channel)
            for (column in 0 until count) {
                val next = line(column + 1, channel)
                low[column * CHANNELS + channel] = minOf(last, next)
                high[column * CHANNELS + channel] = maxOf(last, next)
                last = next
            }
        }
    }

    /** Puts frames in [frames], and returns how many there were. */
    private fun load(first: Int, count: Int): Int {
        if (frames.size < count * FRAME_BYTES) frames = ByteArray(count * FRAME_BYTES)
        return try {
            readBytes(first, frames, 0, count * FRAME_BYTES) / FRAME_BYTES
        } catch (_: IOException) { // just closed: one last empty picture
            0
        }
    }

    private fun value(frame: Int, channel: Int) = from24Bits(frames, frame * FRAME_BYTES + channel * SAMPLE_BYTES)

    companion object {
        private const val PART = 32 * 1024
        private const val FULL = 8_388_608f // 2^23

        /**
         * Reads a FLAC file completely. [folder] is for the temporary file.
         * [progress] gets a number from 0 to 1, and returns false to give up: the result is then null.
         */
        @Suppress("UsableSpace") // Android could empty other apps' caches for us: not worth asking
        fun open(input: InputStream, name: String, folder: File, progress: (Float) -> Boolean): Recording? {
            val flac = Unflac(input)
            if (flac.length > MAX_FRAMES) throw TooLong()
            if (folder.usableSpace < flac.length * FRAME_BYTES + SPARE) throw NoSpace()
            val temporary = File.createTempFile("carve", null, folder)
            val file = RandomAccessFile(temporary, "rw")
            var keep = false
            try {
                temporary.delete()
                val fine = Peaks(FINE)
                var size = 0
                var bytes = ByteArray(0)
                var wanted = true
                flac.read { left, right, count ->
                    if (bytes.size < count * FRAME_BYTES) bytes = ByteArray(count * FRAME_BYTES)
                    if (count > MAX_FRAMES - size) throw TooLong()
                    // The file didn't say how long it is, so this wasn't checked before.
                    if (flac.length == 0L && folder.usableSpace < SPARE) throw NoSpace()
                    var at = 0
                    for (i in 0 until count) {
                        put24Bits(left[i], bytes, at)
                        put24Bits(right[i], bytes, at + SAMPLE_BYTES)
                        at += FRAME_BYTES
                    }
                    file.write(bytes, 0, at)
                    fine.add(left, right, count)
                    size += count
                    wanted = progress(if (flac.length > 0) size.toFloat() / flac.length else 0f)
                    wanted
                }
                if (!wanted) return null
                keep = true
                return Recording(name, flac.rate, size, flac.cutShort, file, fine, fine.grouped(COARSE))
            } finally {
                if (!keep) file.close()
            }
        }
    }
}

/** The lowest and highest value of every [block] frames, in 16 bits: plenty for a screen. */
private class Peaks(val block: Int) {
    private var low = ShortArray(1 shl 12)
    private var high = ShortArray(1 shl 12)
    private var frames = 0

    fun add(left: IntArray, right: IntArray, count: Int) {
        val needed = ((frames + count - 1) / block + 1) * CHANNELS
        if (needed > low.size) {
            low = low.copyOf(maxOf(needed, low.size * 2))
            high = high.copyOf(low.size)
        }
        add(left, 0, count)
        add(right, 1, count)
        frames += count
    }

    private fun add(values: IntArray, channel: Int, count: Int) {
        var i = 0
        while (i < count) {
            val frame = frames + i
            val at = frame / block * CHANNELS + channel
            val begun = frame % block // a block may begin in one call and end in the next
            var lowest = if (begun == 0) Int.MAX_VALUE else low[at].toInt()
            var highest = if (begun == 0) Int.MIN_VALUE else high[at].toInt()
            val end = minOf(count, i + block - begun)
            while (i < end) {
                val value = values[i++] shr 8
                if (value < lowest) lowest = value
                if (value > highest) highest = value
            }
            low[at] = lowest.toShort()
            high[at] = highest.toShort()
        }
    }

    /** The same, with blocks [times] times longer. */
    fun grouped(times: Int): Peaks {
        val longer = Peaks(block * times)
        val count = (frames + longer.block - 1) / longer.block
        longer.low = ShortArray(count * CHANNELS)
        longer.high = ShortArray(count * CHANNELS)
        longer.frames = frames
        for (i in 0 until count) for (channel in 0 until CHANNELS) {
            between(i * times, (i + 1) * times, channel) { lowest, highest ->
                longer.low[i * CHANNELS + channel] = lowest.toShort()
                longer.high[i * CHANNELS + channel] = highest.toShort()
            }
        }
        return longer
    }

    /** From block [from] to block [to], not included. */
    inline fun between(from: Int, to: Int, channel: Int, use: (Int, Int) -> Unit) {
        val end = minOf(to, (frames + block - 1) / block)
        if (from >= end) return use(0, 0)
        var lowest = Int.MAX_VALUE
        var highest = Int.MIN_VALUE
        for (i in from until end) {
            val at = i * CHANNELS + channel
            if (low[at] < lowest) lowest = low[at].toInt()
            if (high[at] > highest) highest = high[at].toInt()
        }
        use(lowest, highest)
    }
}
