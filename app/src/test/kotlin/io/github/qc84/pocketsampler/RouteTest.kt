package io.github.qc84.pocketsampler

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteTest {
    /** The frames that are played, when [slice] gives the markers before each chunk of [chunk] frames. */
    private fun play(route: Route, chunks: Int, chunk: Int, loop: Boolean = true, slice: (Int) -> Slice): List<Int> {
        val played = mutableListOf<Int>()
        repeat(chunks) { i ->
            var held = 0
            while (held < chunk) {
                val count = route.take(slice(i), loop, chunk - held)
                if (count == 0) return played
                played += route.first until route.first + count
                held += count
            }
        }
        return played
    }

    private fun checkCursor(route: Route, played: List<Int>) =
        played.forEachIndexed { heard, frame -> assertEquals("at $heard", frame, route.at(heard.toLong())) }

    @Test
    fun `a loop goes from the cursor to End, then round and round`() {
        val route = Route(13, Slice(10, 15))
        val played = play(route, 3, 4) { Slice(10, 15) }
        assertEquals(listOf(13, 14, 10, 11, 12, 13, 14, 10, 11, 12, 13, 14), played)
        checkCursor(route, played)
    }

    @Test
    fun `without the loop it stops at End`() {
        val route = Route(10, Slice(10, 15))
        assertEquals(listOf(10, 11, 12, 13, 14), play(route, 9, 4, loop = false) { Slice(10, 15) })
        assertEquals(15, route.at(5))
        assertEquals(15, route.at(100))
    }

    @Test
    fun `End moved before the sound sends it back to Start`() {
        val route = Route(0, Slice(0, 100))
        val played = play(route, 3, 4) { if (it < 2) Slice(0, 100) else Slice(0, 3) }
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 0, 1, 2, 0), played)
        checkCursor(route, played)
    }

    @Test
    fun `Start moved after the sound takes it there, and moved earlier it is used at the next round`() {
        val route = Route(0, Slice(0, 100))
        val played = play(route, 4, 4) { if (it == 0) Slice(0, 100) else if (it == 1) Slice(50, 56) else Slice(48, 56) }
        assertEquals(listOf(0, 1, 2, 3, 50, 51, 52, 53, 54, 55, 48, 49, 50, 51, 52, 53), played)
        checkCursor(route, played)
    }

    @Test
    fun `End moved before the sound ends it when there is no loop`() {
        val route = Route(0, Slice(0, 100))
        assertEquals(8, play(route, 9, 4, loop = false) { if (it < 2) Slice(0, 100) else Slice(0, 3) }.size)
    }

    @Test
    fun `the cursor is always where the sound is, whatever the markers do`() {
        val random = Random(1)
        repeat(50) {
            val slices = List(40) { random.nextInt(0, 500).let { start -> Slice(start, start + random.nextInt(1, 300)) } }
            val route = Route(slices[0].start, slices[0])
            checkCursor(route, play(route, 40, 64) { slices[it] })
        }
    }
}
