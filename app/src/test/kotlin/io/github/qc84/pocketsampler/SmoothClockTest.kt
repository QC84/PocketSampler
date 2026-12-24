package io.github.qc84.pocketsampler

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val RATE = 48_000
private const val PICTURES = 90 // per second
private const val STEP = RATE.toDouble() / PICTURES // what the sound advances by during one picture

class SmoothClockTest {
    /** The cursor at each picture. [error] is how far off Android is, in seconds. */
    private fun play(seconds: Int, error: (Int) -> Double): List<Double> {
        val clock = SmoothClock(RATE)
        return List(seconds * PICTURES) { i ->
            val now = 1_000_000_000L + i * 1_000_000_000L / PICTURES
            clock.at(now, i * STEP + error(i) * RATE)
        }
    }

    private fun steps(places: List<Double>) = places.zipWithNext { a, b -> b - a }

    @Test
    fun `the cursor neither stops nor jumps when Android is unsure`() {
        val random = Random(1)
        val places = play(20) { (random.nextDouble() - 0.5) * 0.04 } // 20 ms early or late
        for (step in steps(places)) assertEquals(STEP, step, STEP * 0.11)
        // After the first second, it is where the sound is.
        places.withIndex().drop(PICTURES).forEach { (i, place) -> assertEquals(i * STEP, place, 0.01 * RATE) }
    }

    @Test
    fun `one answer too far ahead does not freeze it`() {
        val places = play(3) { if (it == 100) 0.15 else 0.0 }
        for (step in steps(places)) assertTrue("$step", step > STEP * 0.89)
    }

    @Test
    fun `a wrong first answer is corrected`() {
        val places = play(4) { if (it == 0) 0.1 else 0.0 }
        assertTrue(steps(places).all { it > 0 })
        assertTrue(abs(places.last() - (places.size - 1) * STEP) < 0.005 * RATE)
    }

    /** Quentin's Bluetooth earphones: the cursor started, then jumped back. */
    @Test
    fun `it does not go back when the first answers are too far ahead`() {
        val places = play(4) { if (it < PICTURES / 2) 0.3 else 0.0 }
        assertTrue(steps(places).all { it > STEP * 0.49 })
        val later = 5 * PICTURES / 2 // two seconds after the answers became right
        assertEquals(later * STEP, places[later], 0.01 * RATE)
    }

    @Test
    fun `it follows at once when the sound was interrupted`() {
        val places = play(2) { if (it >= 90) -1.5 else 0.0 }
        assertEquals((90 * STEP) - 1.5 * RATE, places[90], 1.0)
    }
}
