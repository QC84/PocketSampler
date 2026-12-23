package io.github.qc84.pocketsampler

/** 24-bit stereo: what the samples are made of, from capture to file. */
const val CHANNELS = 2
const val SAMPLE_BYTES = 3
const val FRAME_BYTES = CHANNELS * SAMPLE_BYTES

/**
 * Keeps the last [capacity] frames of sound in memory.
 *
 * The sound is cut into blocks. When a new one is needed, the oldest is
 * dropped, never written over. So a [snapshot] doesn't copy the sound: it only
 * notes which blocks were there, and they stay in memory for as long as it
 * needs them. Saving 10 minutes is instant and takes almost no extra memory.
 */
class Ring(val capacity: Int, private val blockFrames: Int) {
    private val blocks = ArrayDeque<ByteArray>()
    private var inLast = 0 // frames written in the newest block

    // The capture thread writes while another one takes a snapshot.
    private val lock = Any()

    init {
        require(capacity > 0 && blockFrames > 0)
    }

    /** How many frames can be saved now. */
    val size: Int
        get() = synchronized(lock) { minOf(capacity, held()) }

    private fun held() = if (blocks.isEmpty()) 0 else (blocks.size - 1) * blockFrames + inLast

    /** Add [frames] frames of [sound], where 1.0 is the loudest. Louder is cut. */
    fun write(sound: FloatArray, frames: Int) = synchronized(lock) {
        for (frame in 0 until frames) {
            if (blocks.isEmpty() || inLast == blockFrames) {
                blocks.addLast(ByteArray(blockFrames * FRAME_BYTES))
                inLast = 0
                // Without the oldest block, is there still enough?
                while ((blocks.size - 2) * blockFrames >= capacity) blocks.removeFirst()
            }
            val block = blocks.last()
            var at = inLast * FRAME_BYTES
            for (channel in 0 until CHANNELS) {
                val value = to24Bits(sound[frame * CHANNELS + channel])
                block[at++] = value.toByte()
                block[at++] = (value shr 8).toByte()
                block[at++] = (value shr 16).toByte()
            }
            inLast++
        }
    }

    /** Freeze what is held now, oldest first. New sound doesn't change it. */
    fun snapshot(): Snapshot = synchronized(lock) {
        val held = held()
        val size = minOf(capacity, held)
        Snapshot(blocks.toList(), blockFrames, held - size, size)
    }
}

class Snapshot(
    private val blocks: List<ByteArray>,
    private val blockFrames: Int,
    private val skipped: Int,
    val size: Int,
) {
    /** One value, from -2^23 to 2^23 - 1. */
    fun sample(frame: Int, channel: Int): Int {
        val position = skipped + frame
        val block = blocks[position / blockFrames]
        val at = (position % blockFrames * CHANNELS + channel) * SAMPLE_BYTES
        return (block[at].toInt() and 0xFF) or
            ((block[at + 1].toInt() and 0xFF) shl 8) or
            (block[at + 2].toInt() shl 16) // keeps the sign
    }

    /** Gives all the sound to [use], as raw bytes, in order: bytes, where to start, how many. */
    fun forEachPart(use: (ByteArray, Int, Int) -> Unit) {
        var frame = skipped
        val end = skipped + size
        while (frame < end) {
            val from = frame % blockFrames
            val count = minOf(blockFrames - from, end - frame)
            use(blocks[frame / blockFrames], from * FRAME_BYTES, count * FRAME_BYTES)
            frame += count
        }
    }
}

fun to24Bits(value: Float): Int {
    if (value.isNaN()) return 0
    return Math.round(value * (1 shl 23)).coerceIn(-(1 shl 23), (1 shl 23) - 1)
}
