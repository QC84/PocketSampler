package io.github.qc84.pocketsampler

import android.content.Context
import androidx.core.content.edit

private const val SUGGESTED = 6

/** What was typed, where a space ends a tag, like in scarve: "Lo-fi drums" -> "lo-fi", "drums". */
fun typedTags(text: String): List<String> =
    withoutSeparators(text).lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct()

/** How the tags are written in a sample, as its genre, like in scarve. */
fun joinTags(tags: List<String>) = tags.joinToString("; ")

/** The opposite of [joinTags]. */
fun splitTags(genre: String?): List<String> = genre.orEmpty().split(';').map(String::trim).filter { it.isNotEmpty() }

/** Commas and semicolons separate the tags in a file: never inside one. */
fun withoutSeparators(text: String) = text.replace(Regex("[,;]"), "")

/** The tags used before that start with [typed], the most used first. */
fun suggestTags(known: Map<String, Int>, typed: String, chosen: List<String>): List<String> {
    val start = withoutSeparators(typed).trim().lowercase()
    return known.entries
        .filter { (tag, _) -> tag.startsWith(start) && tag != start && tag !in chosen }
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(SUGGESTED).map { it.key }
}

/**
 * How many times each tag was used, only to suggest them. What counts is the tags written
 * in the samples: Android hides those of an earlier installation, so we can't count them there.
 */
class KnownTags(context: Context) {
    private val counts = context.getSharedPreferences("tags", Context.MODE_PRIVATE)

    fun all(): Map<String, Int> = counts.all.mapValues { it.value as? Int ?: 0 }

    fun add(tags: List<String>) = counts.edit {
        for (tag in tags) putInt(tag, counts.getInt(tag, 0) + 1)
    }
}
