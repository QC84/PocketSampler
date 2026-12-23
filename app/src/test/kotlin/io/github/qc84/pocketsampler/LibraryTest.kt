package io.github.qc84.pocketsampler

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTest {
    @Test
    fun `a typed name becomes a file name`() {
        assertEquals("dusty-break", safeName("  dusty break "))
        assertEquals("kick", safeName("kick.flac"))
        assertEquals("kick", safeName("kick.FLAC"))
        assertEquals("basse-été", safeName("basse été"))
        assertEquals("a-b-c", safeName("a/b\\c"))
        assertEquals("etc", safeName("../../etc"))
        assertEquals("what", safeName("what?\n"))
    }

    @Test
    fun `it may be empty`() {
        for (nothing in listOf("", "   ", "...", "/", ".flac")) assertEquals("", safeName(nothing))
    }

    @Test
    fun `too long is cut between two letters`() {
        assertEquals("é".repeat(100), safeName("é".repeat(300)))
        assertEquals("🥁".repeat(50), safeName("🥁".repeat(300)))
        assertTrue(safeName("a" + "🥁".repeat(300)).toByteArray().size <= 200)
    }

    @Test
    fun `memory in percent`() {
        assertEquals("2.9", percent(bufferBytes(10), 6_000_000_000, Locale.ENGLISH))
        assertEquals("2,9", percent(bufferBytes(10), 6_000_000_000, Locale.FRENCH))
    }
}
