package io.github.qc84.pocketsampler

import kotlin.math.abs
import kotlin.math.log10
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietNoiseTest {
    private val values = quietNoise(12_000).let { bytes -> List(bytes.size / SAMPLE_BYTES) { from24Bits(bytes, it * SAMPLE_BYTES) } }

    @Test
    fun `it is far too quiet to be heard`() {
        assertTrue(20 * log10(values.maxOf(::abs) / 8_388_608.0) < -78)
    }

    @Test
    fun `it is still not silence in 16 bits, what Bluetooth earphones receive`() {
        assertTrue(values.chunked(100).all { part -> part.any { abs(it) >= 256 } })
    }
}
