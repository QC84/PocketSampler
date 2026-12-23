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

    @Test
    fun `the marker waits, then falls, and never below the bar`() {
        play(1, 1f)
        repeat(7) { levels.add(FloatArray(100 * CHANNELS), 100) } // 0.7 s
        assertEquals(0f, levels.markers[0], 0.01f)
        assertEquals(-14f, levels.meters[0], 0.1f)
        play(1, 0f) // 1.7 s: it has been falling since 0.8 s
        assertEquals(-20f, levels.markers[0], 0.1f)
        play(5, 0f)
        assertEquals(FLOOR_DB, levels.markers[0])
    }

    @Test
    fun `CLIP stays for 2 seconds`() {
        assertEquals(false, levels.clip)
        play(1, 1f)
        play(1, 0.5f)
        assertEquals(true, levels.clip)
        play(1, 0.5f)
        assertEquals(false, levels.clip)
    }
}
