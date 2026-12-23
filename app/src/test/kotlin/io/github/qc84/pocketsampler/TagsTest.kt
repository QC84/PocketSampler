package io.github.qc84.pocketsampler

import org.junit.Assert.assertEquals
import org.junit.Test

class TagsTest {
    @Test
    fun `a space ends a tag, and each is kept once`() {
        assertEquals(listOf("lo-fi", "drums", "été"), typedTags("  Lo-fi drums\tÉté DRUMS "))
        assertEquals(listOf("ab"), typedTags("a;b,"))
        assertEquals(emptyList<String>(), typedTags(" ,; "))
    }

    @Test
    fun `the most used tags are suggested first`() {
        val known = mapOf("drone" to 1, "drums" to 3, "lofi" to 5, "dry" to 3)
        assertEquals(listOf("lofi", "drums", "dry", "drone"), suggestTags(known, "", emptyList()))
        assertEquals(listOf("drums", "drone"), suggestTags(known, "Dr", listOf("dry")))
        assertEquals(emptyList<String>(), suggestTags(known, "lofi", emptyList())) // already typed
        assertEquals(6, suggestTags((1..20).associate { "t$it" to 1 }, "", emptyList()).size)
    }
}
