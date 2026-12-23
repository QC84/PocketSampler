package io.github.qc84.pocketsampler

import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs

/**
 * Writes FLAC: exactly the same sound as WAV, in a smaller file.
 *
 * Why not Android's own encoder? It gives no way to write tags, leaves the
 * length out of the file, and can't be tested without a phone.
 *
 * How it works, for each block of 4096 frames:
 *  1. guess each value from the ones before it (a "fixed predictor");
 *  2. keep only the errors, which are small numbers;
 *  3. write them with few bits (a "Rice code").
 *
 * The format: https://www.rfc-editor.org/rfc/rfc9639
 */
object Flac {
    private const val BLOCK = 4096
    private const val BITS = 24
    private const val MAX_ORDER = 4
    private const val PARTITION_ORDER = 4 // each block has 16 parts, each with its own Rice code
    private const val MAX_RICE = 30
    private const val PART = 32 * BLOCK // what one core works on at a time, in frames
    private const val MAX_CORES = 4 // leave some to the app that plays

    // How the two channels are written. MID_SIDE: their average and difference,
    // which is smaller when left and right are alike.
    private const val LEFT_RIGHT = 1
    private const val MID_SIDE = 10

    fun write(sound: Snapshot, rate: Int, tags: Map<String, String>, out: OutputStream) {
        out.write("fLaC".toByteArray())
        out.write(streamInfo(sound, rate))
        out.write(comments(tags))
        // The parts don't depend on each other: several cores work on them, a few parts
        // ahead of what is written, so that little memory is needed.
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_CORES)
        val workers = Executors.newFixedThreadPool(cores)
        try {
            val waiting = ArrayDeque<Future<Bits>>()
            for (first in 0 until sound.size step PART) {
                if (waiting.size == 2 * cores) waiting.removeFirst().get().writeTo(out)
                waiting.addLast(workers.submit(Callable { part(sound, first) }))
            }
            for (part in waiting) part.get().writeTo(out)
        } finally {
            workers.shutdownNow()
        }
    }

    /** The blocks from frame [first], up to the next part. */
    private fun part(sound: Snapshot, first: Int): Bits {
        val left = IntArray(BLOCK)
        val right = IntArray(BLOCK)
        val bits = Bits()
        for (start in first until minOf(first + PART, sound.size) step BLOCK) {
            val size = minOf(BLOCK, sound.size - start)
            for (i in 0 until size) {
                left[i] = sound.sample(start + i, 0)
                right[i] = sound.sample(start + i, 1)
            }
            frame(bits, start / BLOCK, left, right, size)
        }
        return bits
    }

    private fun metadata(type: Int, last: Boolean, content: Bits): ByteArray {
        val bits = Bits()
        bits.put(if (last) 1 else 0, 1)
        bits.put(type, 7)
        bits.put(content.length, 24)
        return bits.toByteArray() + content.toByteArray()
    }

    private fun streamInfo(sound: Snapshot, rate: Int): ByteArray {
        val bits = Bits()
        bits.put(BLOCK, 16)
        bits.put(BLOCK, 16)
        bits.put(0, 24) // smallest and largest frame: 0 means "not told"
        bits.put(0, 24)
        bits.put(rate, 20)
        bits.put(CHANNELS - 1, 3)
        bits.put(BITS - 1, 5)
        bits.put(0, 4) // the length has 36 bits; ours never needs the first 4
        bits.put(sound.size, 32)
        for (byte in md5(sound)) bits.put(byte.toInt() and 0xFF, 8)
        return metadata(0, last = false, bits)
    }

    /** The sound's fingerprint: players and `flac -t` can check the file with it. */
    private fun md5(sound: Snapshot): ByteArray {
        val digest = MessageDigest.getInstance("MD5")
        sound.forEachPart(digest::update) // in memory, it already has the format that MD5 wants
        return digest.digest()
    }

    private fun comments(tags: Map<String, String>): ByteArray {
        val bits = Bits()
        fun text(value: String) {
            val bytes = value.toByteArray()
            bits.put(Integer.reverseBytes(bytes.size), 32) // the only part with the lowest byte first
            for (byte in bytes) bits.put(byte.toInt() and 0xFF, 8)
        }
        text("PocketSampler")
        bits.put(Integer.reverseBytes(tags.size), 32)
        for ((name, value) in tags) text("$name=$value")
        return metadata(4, last = true, bits)
    }

    private fun frame(bits: Bits, number: Int, left: IntArray, right: IntArray, size: Int) {
        val start = bits.length
        val mid = IntArray(size) { (left[it] + right[it]) shr 1 }
        val side = IntArray(size) { left[it] - right[it] }
        val plain = listOf(Channel(left, size, BITS), Channel(right, size, BITS))
        val joint = listOf(Channel(mid, size, BITS), Channel(side, size, BITS + 1))
        val useJoint = joint.sumOf { it.cost } < plain.sumOf { it.cost }

        bits.put(0b11111111_11111000, 16) // a frame starts; all blocks have the same size
        bits.put(0b0111, 4) // the size is written below
        bits.put(0b0000, 4) // the rate is at the start of the file
        bits.put(if (useJoint) MID_SIDE else LEFT_RIGHT, 4)
        bits.put(0b110, 3) // 24 bits
        bits.put(0, 1)
        utf8(bits, number)
        bits.put(size - 1, 16)
        bits.put(crc8(bits.bytes, start, bits.length), 8)
        for (channel in if (useJoint) joint else plain) channel.write(bits)
        bits.align()
        bits.put(crc16(bits.bytes, start, bits.length), 16)
    }

    /** The frame's number, written the way UTF-8 writes a letter's number. */
    private fun utf8(bits: Bits, number: Int) {
        if (number < 0x80) {
            bits.put(number, 8)
            return
        }
        var extra = 1 // bytes after the first
        while (number shr (5 * extra + 6) != 0) extra++
        bits.put((0xFF00 shr (extra + 1)) and 0xFF or (number shr (6 * extra)), 8)
        for (i in extra - 1 downTo 0) bits.put(0x80 or ((number shr (6 * i)) and 0x3F), 8)
    }

    /** One channel of one block: finds the cheapest way to write it. */
    private class Channel(private val values: IntArray, private val size: Int, private val width: Int) {
        private val constant = (1 until size).all { values[it] == values[0] }
        private val order = if (constant) 0 else bestOrder()
        private val errors = if (constant) IntArray(0) else predict(order)

        // A short last block can't be cut in 16.
        private val partitions = if (size == BLOCK) PARTITION_ORDER else 0
        private val rice = if (constant) IntArray(0) else IntArray(1 shl partitions) { bestRice(it) }
        private val riceBits = rice.indices.sumOf { riceCost(it, rice[it]) }
        private val verbatim = !constant && riceBits + order * width >= size.toLong() * width

        /** In bits, near enough to compare. */
        val cost: Long = when {
            constant -> width.toLong()
            verbatim -> size.toLong() * width
            else -> riceBits + order * width
        }

        fun write(bits: Bits) {
            when {
                constant -> {
                    bits.put(0b0_000000_0, 8)
                    bits.put(values[0], width)
                }
                verbatim -> {
                    bits.put(0b0_000001_0, 8)
                    for (i in 0 until size) bits.put(values[i], width)
                }
                else -> {
                    bits.put((0b001000 or order) shl 1, 8)
                    for (i in 0 until order) bits.put(values[i], width)
                    bits.put(0b01, 2) // Rice codes with a 5-bit parameter
                    bits.put(partitions, 4)
                    for (part in rice.indices) {
                        bits.put(rice[part], 5)
                        for (i in range(part)) bits.rice(zigzag(errors[i]), rice[part])
                    }
                }
            }
        }

        private fun range(part: Int): IntRange {
            val length = size shr partitions
            return maxOf(order, part * length) until (part + 1) * length
        }

        /** What is left of each value once it was guessed from the [order] values before it. */
        private fun predict(order: Int): IntArray {
            val errors = values.copyOf(size)
            // The error of each order is the change in the error of the one before.
            repeat(order) { done -> for (i in size - 1 downTo done + 1) errors[i] -= errors[i - 1] }
            return errors
        }

        /** The order with the smallest errors. All are tried at once: it's the slowest part. */
        private fun bestOrder(): Int {
            val sums = LongArray(MAX_ORDER + 1)
            var last0 = 0
            var last1 = 0
            var last2 = 0
            var last3 = 0
            for (i in 0 until size) {
                val error0 = values[i]
                val error1 = error0 - last0
                val error2 = error1 - last1
                val error3 = error2 - last2
                val error4 = error3 - last3
                if (i >= MAX_ORDER) {
                    sums[0] += abs(error0).toLong()
                    sums[1] += abs(error1).toLong()
                    sums[2] += abs(error2).toLong()
                    sums[3] += abs(error3).toLong()
                    sums[4] += abs(error4).toLong()
                }
                last0 = error0
                last1 = error1
                last2 = error2
                last3 = error3
            }
            return (0..minOf(MAX_ORDER, size - 1)).minBy { sums[it] }
        }

        private fun bestRice(part: Int): Int {
            val range = range(part)
            var sum = 0L
            for (i in range) sum += zigzag(errors[i])
            val count = maxOf(1, range.count())
            val near = 63 - java.lang.Long.numberOfLeadingZeros(maxOf(1L, sum / count))
            return (maxOf(0, near - 1)..minOf(MAX_RICE, near + 1)).minBy { riceCost(part, it) }
        }

        private fun riceCost(part: Int, k: Int): Long {
            val range = range(part)
            var cost = 5L + range.count() * (1L + k)
            for (i in range) cost += zigzag(errors[i]) ushr k
            return cost
        }
    }

    /** 0, -1, 1, -2, 2... -> 0, 1, 2, 3, 4... */
    private fun zigzag(value: Int) = (value shl 1) xor (value shr 31)

    private val CRC8 = IntArray(256) { crcEntry(it, 8, 0x07) }
    private val CRC16 = IntArray(256) { crcEntry(it, 16, 0x8005) }

    private fun crcEntry(byte: Int, width: Int, polynomial: Int): Int {
        var crc = byte shl (width - 8)
        repeat(8) {
            crc = if (crc and (1 shl (width - 1)) != 0) (crc shl 1) xor polynomial else crc shl 1
        }
        return crc and ((1 shl width) - 1)
    }

    private fun crc8(bytes: ByteArray, start: Int, end: Int): Int {
        var crc = 0
        for (i in start until end) crc = CRC8[crc xor (bytes[i].toInt() and 0xFF)]
        return crc
    }

    private fun crc16(bytes: ByteArray, start: Int, end: Int): Int {
        var crc = 0
        for (i in start until end) {
            crc = ((crc shl 8) and 0xFFFF) xor CRC16[(crc shr 8) xor (bytes[i].toInt() and 0xFF)]
        }
        return crc
    }

    /** Bytes filled one bit at a time, the highest first. */
    private class Bits {
        var bytes = ByteArray(BLOCK * FRAME_BYTES + 64)
            private set
        var length = 0 // whole bytes
            private set
        private var pending = 0L
        private var count = 0 // bits waiting in `pending`, always fewer than 8

        fun put(value: Int, width: Int) {
            pending = (pending shl width) or (value.toLong() and ((1L shl width) - 1))
            count += width
            while (count >= 8) {
                count -= 8
                if (length == bytes.size) bytes = bytes.copyOf(length * 2)
                bytes[length++] = (pending shr count).toByte()
            }
        }

        fun rice(value: Int, k: Int) {
            var zeros = value ushr k
            while (zeros > 31) {
                put(0, 31)
                zeros -= 31
            }
            put(1, zeros + 1)
            if (k > 0) put(value, k)
        }

        fun align() {
            if (count > 0) put(0, 8 - count)
        }

        fun writeTo(out: OutputStream) = out.write(bytes, 0, length)

        fun toByteArray() = bytes.copyOf(length)
    }
}
