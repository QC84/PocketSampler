package io.github.qc84.pocketsampler

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import java.io.BufferedOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

const val TAG = "PocketSampler" // in logcat

/** Where the files go. Other apps, and a computer over USB, can see them there. */
val FOLDER = "${Environment.DIRECTORY_MUSIC}/PocketSampler/Raw"

private const val MAX_NAME_BYTES = 200 // Android allows 255; this leaves room for "-2.flac"

fun defaultName(time: LocalDateTime): String =
    "catch-${time.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}"

/**
 * Write [sound] as a new file.
 *
 * Android hides the file until it is complete ("pending"), and gives it another
 * name if this one is taken: nothing is ever overwritten.
 */
fun saveCatch(resolver: ContentResolver, sound: Snapshot, rate: Int, name: String): Save.Done {
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val file = resolver.insert(collection, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.flac")
        put(MediaStore.MediaColumns.MIME_TYPE, "audio/flac")
        put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: throw IOException("Android gave no place for the file")
    val begun = SystemClock.elapsedRealtime()
    try {
        val stream = resolver.openOutputStream(file) ?: throw IOException("can't open $file")
        BufferedOutputStream(stream).use { Flac.write(sound, rate, emptyMap(), it) }
        val written = SystemClock.elapsedRealtime()
        resolver.update(file, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val done = SystemClock.elapsedRealtime()
        Log.i(TAG, "Saved ${sound.size / rate} s of sound: written in ${written - begun} ms, shown in ${done - written} ms")
    } catch (e: Exception) {
        // Never leave half a file. The sound is still in memory.
        runCatching { resolver.delete(file, null, null) }
        throw e
    }
    return Save.Done(file, nameOf(resolver, file) ?: name)
}

/**
 * Give [file] the name that was typed, or that name with "-2", "-3"... if it is taken.
 * Returns the name it has now.
 */
fun renameFile(resolver: ContentResolver, file: Uri, wanted: String): String {
    val before = nameOf(resolver, file) ?: throw IOException("$file is gone")
    val base = safeName(wanted)
    if (base.isEmpty()) return before
    var refusal: Exception? = null
    for (number in 1..99) {
        val name = if (number == 1) base else "$base-$number"
        if (name == before) return before
        if (taken(resolver, name)) continue
        try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.flac") }
            if (resolver.update(file, values, null, null) != 1) continue
        } catch (e: RuntimeException) {
            refusal = e
            continue
        }
        // Taken by a file we can't see, for example one saved before the app was
        // reinstalled: Android then writes "kick (1)". Go on, to get "kick-2".
        val now = nameOf(resolver, file) ?: name
        if (!now.startsWith("$name (")) return now
    }
    throw IOException("Android refused every name", refusal)
}

/** Without ".flac". */
private fun nameOf(resolver: ContentResolver, file: Uri): String? =
    resolver.query(file, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.removeSuffix(".flac")

private fun taken(resolver: ContentResolver, name: String): Boolean {
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val where = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
    return resolver.query(
        collection, arrayOf(MediaStore.MediaColumns._ID), where, arrayOf("$FOLDER/", "$name.flac"), null,
    )?.use { it.count > 0 } ?: false
}

/** For a file: "dusty break" -> "dusty-break", like scarve. May be empty. */
fun safeName(text: String): String {
    val name = text.trim().replace(Regex("\\.(flac|wav)$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("[\\x00-\\x1f\\x7f/\\\\:*?\"<>|\\s]+"), "-")
        .trim('-', '.', ' ')
    // Too long: cut it, but never in the middle of a character like "é".
    var end = name.length
    while (name.substring(0, end).toByteArray().size > MAX_NAME_BYTES) end = name.offsetByCodePoints(end, -1)
    return name.substring(0, end)
}
