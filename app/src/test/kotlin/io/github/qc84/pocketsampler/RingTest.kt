package io.github.qc84.pocketsampler

import org.junit.Assert.assertEquals
import org.junit.Test

class RingTest {
    /** Frames numbered from [from]: left is the number, right its opposite. */
    private fun numbered(from: Int, count: Int) =
        FloatArray(count * CHANNELS) { (from + it / 2) * (if (it % 2 == 0) 1 else -1) / 8388608f }

    private fun Snapshot.left() = List(size) { sample(it, 0) }

    @Test
    fun `starts empty`() {
        val ring = Ring(10, 4)
        assertEquals(0, ring.size)
        assertEquals(0, ring.snapshot().size)
    }

    @Test
    fun `keeps everything until it is full`() {
        val ring = Ring(10, 4)
        ring.write(numbered(1, 7), 7)
        assertEquals((1..7).toList(), ring.snapshot().left())
        assertEquals(-7, ring.snapshot().sample(6, 1))
    }

    @Test
    fun `then keeps exactly the last frames, at any point`() {
        val ring = Ring(10, 4)
        for (n in 1..50) {
            ring.write(numbered(n, 1), 1)
            assertEquals((maxOf(1, n - 9)..n).toList(), ring.snapshot().left())
            assertEquals(minOf(n, 10), ring.size)
        }
    }

    @Test
    fun `one write bigger than the ring keeps its end`() {
        val ring = Ring(10, 4)
        ring.write(numbered(1, 95), 95)
        assertEquals((86..95).toList(), ring.snapshot().left())
    }

    @Test
    fun `a snapshot doesn't change when sound keeps coming`() {
        val ring = Ring(10, 4)
        ring.write(numbered(1, 10), 10)
        val frozen = ring.snapshot()
        ring.write(numbered(11, 40), 40)
        assertEquals((1..10).toList(), frozen.left())
    }

    @Test
    fun `too loud is cut, and nonsense is silence`() {
        assertEquals(8388607, to24Bits(1f))
        assertEquals(8388607, to24Bits(7f))
        assertEquals(-8388608, to24Bits(-7f))
        assertEquals(0, to24Bits(Float.NaN))
    }

    @Test
    fun `no more than half of the memory`() {
        val mb = 1024L * 1024
        assertEquals(listOf(1, 2, 5, 10), bufferChoices(512 * mb))
        assertEquals(listOf(1, 2, 5), bufferChoices(256 * mb))
        assertEquals(listOf(1), bufferChoices(16 * mb)) // there is always one
    }

    @Test
    fun `the parts of a snapshot are its sound, in order`() {
        val ring = Ring(25, 10)
        ring.write(FloatArray(47 * CHANNELS) { it / 1000f }, 47) // starts and ends inside a block
        val snapshot = ring.snapshot()
        val parts = ArrayList<Byte>()
        snapshot.forEachPart { bytes, from, count -> for (i in from until from + count) parts += bytes[i] }
        val expected = (0 until snapshot.size * CHANNELS).flatMap {
            val value = snapshot.sample(it / CHANNELS, it % CHANNELS)
            listOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte())
        }
        assertEquals(25 * FRAME_BYTES, parts.size)
        assertEquals(expected, parts)
    }
}
