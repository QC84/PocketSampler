package io.github.qc84.pocketsampler

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The file isn't sound we can read. */
class NotFlac(message: String) : IOException(message)

/**
 * Reads FLAC, from any program: the opposite of [Flac].
 *
 * Why not Android's own decoder? It may give 16 bits instead of 24, depending on
 * the phone, and can't be tested without one. A sample must be exactly the sound
 * of the recording.
 *
 * Create it, look at [rate] and [length], then call [read] once.
 */
class Unflac(private val input: InputStream) {
    val rate: Int
    val channels: Int

    /** In frames, as the file says. 0 when it doesn't say. */
    val length: Long

    /** True after [read] if the end is damaged or missing. What came before is fine. */
    var cutShort = false
        private set

    private val bits: Int
    private val maxBlock: Int

    init {
        if (!input.readNBytes(4).contentEquals("fLaC".toByteArray())) throw NotFlac("doesn't start like FLAC")
        var info: ByteBuffer? = null
        do {
            val header = ByteBuffer.wrap(exactly(4)).getInt()
            val size = header and 0xFFFFFF
            // The first block says what the sound is. The others hold tags, pictures...
            if (info == null) {
                if ((header ushr 24) and 0x7F != 0 || size != INFO_BYTES) throw NotFlac("no description of the sound")
                info = ByteBuffer.wrap(exactly(size))
            } else {
                exactly(size) // skipped
            }
        } while (header >= 0) // the highest bit marks the last one
        maxBlock = info.getShort(2).toInt() and 0xFFFF
        val packed = info.getLong(10)
        rate = (packed ushr 44).toInt()
        channels = ((packed ushr 41).toInt() and 7) + 1
        bits = ((packed ushr 36).toInt() and 31) + 1
        length = packed and 0xF_FFFF_FFFFL
        if (rate == 0 || maxBlock < 16) throw NotFlac("impossible description")
        if (channels > 2) throw NotFlac("$channels channels")
        if (bits !in 8..24) throw NotFlac("$bits bits")
    }

    private fun exactly(count: Int): ByteArray =
        input.readNBytes(count).also { if (it.size < count) throw EOFException() }

    // One whole frame must fit. The 8 more bytes let us always read 8 at a time.
    private val bytes = ByteArray(maxOf(1 shl 18, 2 * maxBlock * channels * 4))
    private val view = ByteBuffer.wrap(bytes)
    private var filled = 0
    private var at = 0 // the next bit to read

    /** Keep what isn't read yet, and add as much as fits. */
    private fun fill() {
        val used = at / 8
        System.arraycopy(bytes, used, bytes, 0, filled - used)
        filled -= used
        at = 0
        filled += input.readNBytes(bytes, filled, bytes.size - 8 - filled)
    }

    /**
     * Gives all the sound to [use], block after block: left, right, how many frames.
     * Always as 24-bit values. A mono file gives the same sound on both sides.
     * [use] returns false to stop.
     */
    fun read(use: (IntArray, IntArray, Int) -> Boolean) {
        val left = IntArray(maxBlock)
        val right = IntArray(maxBlock)
        var done = 0L
        try {
            while (length == 0L || done < length) {
                if (filled - at / 8 < bytes.size / 2) fill()
                if (at / 8 == filled) break
                val size = frame(left, right)
                done += size
                if (!use(left, right, size)) return
            }
        } catch (e: IndexOutOfBoundsException) { // the numbers in the file make no sense
            damaged(done, e)
        } catch (e: NotFlac) {
            damaged(done, e)
        } catch (e: EOFException) {
            damaged(done, e)
        }
        if (done == 0L) throw NotFlac("no sound")
        if (done < length) cutShort = true
    }

    private fun damaged(done: Long, e: Exception) {
        if (done == 0L) throw NotFlac("damaged from the start: $e")
        cutShort = true
    }

    /** [count] bits, at most 32, as a positive number (as an Int: 32 bits may look negative). */
    private fun take(count: Int): Int {
        if (count == 0) return 0
        val value = (view.getLong(at ushr 3) shl (at and 7)) ushr (64 - count)
        at += count
        return value.toInt()
    }

    private fun signed(count: Int): Int = if (count == 0) 0 else take(count) shl (32 - count) shr (32 - count)

    /** Counts the 0 bits before the next 1, and skips that 1. */
    private fun zeros(): Int {
        var count = 0
        while (true) {
            val next = view.getLong(at ushr 3) shl (at and 7)
            if (next != 0L) {
                val more = java.lang.Long.numberOfLeadingZeros(next)
                at += more + 1
                return count + more
            }
            val step = 64 - (at and 7)
            count += step
            at += step
            if (at ushr 3 >= filled) throw EOFException()
        }
    }

    /** Reads one block, and returns its size. */
    private fun frame(left: IntArray, right: IntArray): Int {
        val start = at / 8
        if (take(15) != 0b11111111_1111100) throw NotFlac("no frame here")
        take(1) // whether all blocks have the same size: we don't mind
        val sizeCode = take(4)
        val rateCode = take(4)
        val layout = take(4)
        val bitsCode = take(3)
        take(1)
        // The block's number, written like a letter in UTF-8: the first byte says how many follow.
        val first = take(8)
        if (first >= 0xC0) at += 8 * (Integer.numberOfLeadingZeros(first.inv() shl 24) - 1)
        val size = when (sizeCode) {
            1 -> 192
            in 2..5 -> 576 shl (sizeCode - 2)
            6 -> take(8) + 1
            7 -> take(16) + 1
            in 8..15 -> 256 shl (sizeCode - 8)
            else -> throw NotFlac("unknown block size")
        }
        if (size > maxBlock) throw NotFlac("block too big")
        at += when (rateCode) {
            12 -> 8
            13, 14 -> 16
            else -> 0
        }
        at += 8 // a checksum of what precedes; the one of the whole block is enough
        if (bitsCode != 0 && BITS[bitsCode] != bits) throw NotFlac("the number of bits changes")
        val joint = layout in LEFT_SIDE..MID_SIDE
        if (layout > MID_SIDE || (if (joint) 2 else layout + 1) != channels) throw NotFlac("the channels change")

        channel(left, size, if (layout == SIDE_RIGHT) bits + 1 else bits)
        if (channels == 2) channel(right, size, if (layout == LEFT_SIDE || layout == MID_SIDE) bits + 1 else bits)
        at = (at + 7) and 7.inv()
        val end = at / 8
        if (end + 2 > filled) throw EOFException()
        if (crc16(bytes, start, end) != take(16)) throw NotFlac("damaged block")

        when (layout) {
            LEFT_SIDE -> for (i in 0 until size) right[i] = left[i] - right[i]
            SIDE_RIGHT -> for (i in 0 until size) left[i] += right[i]
            MID_SIDE -> for (i in 0 until size) {
                val side = right[i]
                val sum = (left[i] shl 1) or (side and 1)
                left[i] = (sum + side) shr 1
                right[i] = (sum - side) shr 1
            }
        }
        val louder = 24 - bits
        if (louder > 0) for (i in 0 until size) {
            left[i] = left[i] shl louder
            right[i] = right[i] shl louder
        }
        if (channels == 1) System.arraycopy(left, 0, right, 0, size)
        return size
    }

    /** One channel of one block. [width]: the bits of each value. */
    private fun channel(values: IntArray, size: Int, width: Int) {
        take(1)
        val type = take(6)
        val empty = if (take(1) == 1) zeros() + 1 else 0 // the lowest bits, when they are always 0
        val kept = width - empty
        if (kept < 1) throw NotFlac("no bits left")
        when (type) {
            0 -> values.fill(signed(kept), 0, size)
            1 -> for (i in 0 until size) values[i] = signed(kept)
            in 8..12 -> fixed(values, size, kept, type - 8)
            in 32..63 -> linear(values, size, kept, type - 31)
            else -> throw NotFlac("unknown way to write a channel")
        }
        if (empty > 0) for (i in 0 until size) values[i] = values[i] shl empty
    }

    /** Each value is guessed from the ones before it, always in the same way. */
    private fun fixed(values: IntArray, size: Int, width: Int, order: Int) {
        for (i in 0 until order) values[i] = signed(width)
        errors(values, size, order)
        when (order) {
            1 -> for (i in 1 until size) values[i] += values[i - 1]
            2 -> for (i in 2 until size) values[i] += 2 * values[i - 1] - values[i - 2]
            3 -> for (i in 3 until size) values[i] += 3 * (values[i - 1] - values[i - 2]) + values[i - 3]
            4 -> for (i in 4 until size) {
                values[i] += 4 * (values[i - 1] + values[i - 3]) - 6 * values[i - 2] - values[i - 4]
            }
        }
    }

    /** The same, but the file says how much each value before counts. */
    private fun linear(values: IntArray, size: Int, width: Int, order: Int) {
        for (i in 0 until order) values[i] = signed(width)
        val precision = take(4) + 1
        val shift = signed(5)
        if (precision == 16 || shift < 0) throw NotFlac("impossible prediction")
        val weights = IntArray(order) { signed(precision) }
        errors(values, size, order)
        for (i in order until size) {
            var guess = 0L
            for (j in 0 until order) guess += weights[j].toLong() * values[i - 1 - j]
            values[i] += (guess shr shift).toInt()
        }
    }

    /** What the guesses got wrong: put where the values will be. */
    private fun errors(values: IntArray, size: Int, order: Int) {
        val method = take(2)
        if (method > 1) throw NotFlac("unknown code")
        val kBits = 4 + method
        val partitions = take(4)
        val length = size shr partitions
        if (length shl partitions != size || length < order) throw NotFlac("parts of the wrong size")
        var i = order
        for (part in 1..(1 shl partitions)) {
            val end = part * length
            val k = take(kBits)
            if (k == (1 shl kBits) - 1) { // not coded: plain numbers
                val width = take(5)
                while (i < end) values[i++] = signed(width)
                continue
            }
            while (i < end) {
                val high = zeros()
                val value = (high shl k) or take(k)
                values[i++] = (value ushr 1) xor -(value and 1)
            }
            if (at ushr 3 > filled) throw EOFException()
        }
    }

    private companion object {
        const val INFO_BYTES = 34
        const val LEFT_SIDE = 8
        const val SIDE_RIGHT = 9
        const val MID_SIDE = 10
        val BITS = intArrayOf(0, 8, 12, 0, 16, 20, 24, 32) // what each code means
    }
}

private const val COMMENTS = 4 // the kind of block that holds the tags

/** The tags written in a FLAC file: "GENRE" -> "drums; lo-fi". Only reads the start of the file. */
fun flacTags(input: InputStream): Map<String, String> {
    fun exactly(count: Int) = input.readNBytes(count).also { if (it.size < count) throw EOFException() }
    if (!exactly(4).contentEquals("fLaC".toByteArray())) throw NotFlac("doesn't start like FLAC")
    do {
        val header = ByteBuffer.wrap(exactly(4)).getInt()
        val size = header and 0xFFFFFF
        val block = ByteBuffer.wrap(exactly(size)).order(ByteOrder.LITTLE_ENDIAN)
        if ((header ushr 24) and 0x7F != COMMENTS) continue
        fun text(): String {
            val length = block.getInt()
            if (length !in 0..block.remaining()) throw NotFlac("impossible tags")
            return ByteArray(length).also(block::get).decodeToString()
        }
        return try {
            text() // the program that wrote the file
            List(block.getInt().coerceIn(0, size / 4)) { text() }
                .associate { it.substringBefore('=').uppercase() to it.substringAfter('=', "") }
        } catch (e: BufferUnderflowException) {
            throw NotFlac("impossible tags")
        }
    } while (header >= 0) // the highest bit marks the last one
    return emptyMap()
}
