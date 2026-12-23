package io.github.qc84.pocketsampler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelsTest {
    private val levels = Levels(1000)

    private fun play(seconds: Int, level: Float) = repeat(seconds * 10) {
        levels.add(FloatArray(100 * CHANNELS) { level }, 100)
    }

    @Test
    fun `silence is only reported after a while, and ends at once`() {
        play(4, 0f)
        assertEquals(Verdict.OK, levels.verdict)
        play(1, 0f)
        assertEquals(Verdict.SILENT, levels.verdict)
        play(1, 0.5f)
        assertEquals(Verdict.OK, levels.verdict)
    }

    @Test
    fun `very quiet sound isn't silence`() {
        play(10, 0.01f) // -40 dB
        assertEquals(Verdict.QUIET, levels.verdict)
    }

    @Test
    fun `clipping is forgotten after 10 seconds`() {
        play(1, 1f)
        assertEquals(Verdict.CLIPPING, levels.verdict)
        play(8, 0.5f)
        assertEquals(Verdict.CLIPPING, levels.verdict)
        play(3, 0.5f)
        assertEquals(Verdict.OK, levels.verdict)
    }

    @Test
    fun `meters fall 20 dB per second`() {
        play(1, 1f)
        assertEquals(0f, levels.meters[0], 0.01f)
        play(1, 0f)
        assertEquals(-20f, levels.meters[0], 0.1f)
        play(9, 0f)
        assertTrue(levels.meters[1] == FLOOR_DB)
    }
}
