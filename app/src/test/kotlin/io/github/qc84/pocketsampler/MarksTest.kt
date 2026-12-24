package io.github.qc84.pocketsampler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {
    @Test
    fun `Start always stays before End`() {
        val marks = Marks(1000, 200, 600)
        assertEquals(599, marks.moveTo(5000).start)
        assertEquals(0, marks.moveTo(-5).start)
        val end = marks.select(Marker.END)
        assertEquals(201, end.moveTo(0).end)
        assertEquals(1000, end.moveTo(5000).end)
        assertEquals(1, Marks(1).moveTo(1).end)
    }

    @Test
    fun `a finger takes the nearest marker, if it is near enough`() {
        val marks = Marks(1000, 200, 600)
        assertEquals(Marker.START, marks.near(210.0, 30.0))
        assertEquals(Marker.END, marks.near(580.0, 30.0))
        assertNull(marks.near(400.0, 30.0))
    }

    @Test
    fun `markers that touch can be taken apart from both sides`() {
        val marks = Marks(1_000_000, 500, 501)
        assertEquals(Marker.START, marks.near(100.0, 1000.0))
        assertEquals(Marker.END, marks.near(900.0, 1000.0))
    }

    @Test
    fun `a locked marker stays where it is, and the other one still moves`() {
        val marks = Marks(1000, 200, 600).turnLock(Marker.START)
        assertEquals(200, marks.moveTo(300).start)
        assertEquals(500, marks.select(Marker.END).moveTo(500).end)
        assertEquals(201, marks.select(Marker.END).moveTo(0).end)
        assertEquals(300, marks.turnLock(Marker.START).moveTo(300).start)
    }

    @Test
    fun `zooming keeps the place under the fingers, and has limits`() {
        val view = View(1_000_000)
        val closer = view.zoom(4.0, 300_000.0)
        assertEquals(250_000.0, closer.span, 1e-6)
        assertEquals(0.3, closer.share(300_000.0), 1e-9)
        assertEquals(64.0, view.zoom(1e9, 300_000.0).span, 1e-6)
        assertEquals(view, closer.zoom(1e9, 5.0).zoom(1e-9, 5.0))
        assertEquals(10.0, View(10).zoom(5.0, 3.0).span, 1e-9) // shorter than the deepest zoom
    }

    @Test
    fun `the view never leaves the recording`() {
        val view = View(1000).zoom(4.0, 500.0)
        assertEquals(0.0, view.scroll(-1e6).left, 1e-9)
        assertEquals(750.0, view.scroll(1e6).left, 1e-9)
    }

    @Test
    fun `the view goes to a marker out of sight, and shows the sound that matters`() {
        val view = View(100_000).zoom(100.0, 0.0)
        val start = Marks(100_000, 50_000, 60_000)
        assertTrue(view.show(start).share(50_000.0) in 0.1..0.34)
        assertTrue(view.show(start.select(Marker.END)).share(60_000.0) in 0.66..0.9)
        val seen = view.scroll(49_500.0)
        assertEquals(seen, seen.show(start))
    }

    @Test
    fun `under a finger, Start stops at a third of the screen and the sound slides`() {
        val drag = Drag(Marks(100_000, 50_200, 60_000), View(100_000, 50_000.0, 1000.0))
        drag.move(0.1)
        assertEquals(50_300, drag.marks.start)
        assertEquals(50_000.0, drag.view.left, 1e-6)
        drag.move(0.5)
        assertEquals(50_800, drag.marks.start) // as fast as the finger
        assertEquals(1 / 3.0, drag.view.share(50_800.0), 1e-6)
        drag.move(-0.1) // back: the marker leaves the edge at once
        assertEquals(1 / 3.0 - 0.1, drag.view.share(50_700.0), 1e-6)
    }

    @Test
    fun `under a finger, End stays in the last third`() {
        val drag = Drag(Marks(100_000, 50_200, 50_800, Marker.END), View(100_000, 50_000.0, 1000.0))
        drag.move(-0.4)
        assertEquals(50_400, drag.marks.end)
        assertEquals(2 / 3.0, drag.view.share(50_400.0), 1e-6)
    }

    @Test
    fun `a marker taken outside its zone doesn't jump, but goes no further`() {
        val drag = Drag(Marks(100_000, 50_600, 60_000), View(100_000, 50_000.0, 1000.0))
        drag.move(0.0)
        assertEquals(50_000.0, drag.view.left, 1e-6)
        drag.move(-0.1)
        assertEquals(0.5, drag.view.share(50_500.0), 1e-6)
        drag.move(0.2)
        assertEquals(0.5, drag.view.share(50_700.0), 1e-6)
    }

    @Test
    fun `fully zoomed out, and at the ends, a marker can go anywhere`() {
        val drag = Drag(Marks(1000), View(1000))
        drag.move(0.9)
        assertEquals(900, drag.marks.start)
        drag.move(5.0)
        assertEquals(999, drag.marks.start)
        drag.move(-0.1) // no dead travel after being blocked
        assertEquals(899, drag.marks.start)
        assertEquals(View(1000), drag.view)
    }

    @Test
    fun `positions and names`() {
        assertEquals("1:12.500", preciseClock(3_480_000, 48_000))
        assertEquals("0:00.000", preciseClock(0, 44_100))
        assertEquals("catch-1-1m13s", sampleName("catch-1", 73))
    }
}
