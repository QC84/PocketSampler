package io.github.qc84.pocketsampler

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import java.io.BufferedOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

const val TAG = "PocketSampler" // in logcat

/** Where the files go: what was caught, and what was cut from it. Other apps, and a computer over USB, see them there. */
val RAW = "${Environment.DIRECTORY_MUSIC}/PocketSampler/Raw"
val SLICED = "${Environment.DIRECTORY_MUSIC}/PocketSampler/Sliced"

private const val MAX_NAME_BYTES = 200 // Android allows 255; this leaves room for "-2.flac"

fun defaultName(time: LocalDateTime): String =
    "catch-${time.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}"

/** The recording and the position: "catch-20261223-201500-1m13s", like in scarve. */
fun sampleName(recording: String, seconds: Int): String =
    "$recording-${seconds / 60}m${(seconds % 60).toString().padStart(2, '0')}s"

/** Like [saveSound], but a problem is an answer too. */
fun save(
    resolver: ContentResolver, sound: Sound, rate: Int, folder: String, name: String,
    tags: Map<String, String> = emptyMap(),
): Save = try {
    saveSound(resolver, sound, rate, folder, name, tags)
} catch (e: Exception) {
    Log.e(TAG, "Can't save in $folder", e)
    Save.Failed(if (diskFull(e)) Save.Reason.NO_SPACE else Save.Reason.OTHER)
}

/**
 * Write [sound] as a new file in [folder]. [name] is a [safeName].
 *
 * Android hides the file until it is complete ("pending"), and gives it another
 * name if this one is taken: nothing is ever overwritten.
 */
private fun saveSound(
    resolver: ContentResolver, sound: Sound, rate: Int, folder: String, name: String, tags: Map<String, String>,
): Save.Done {
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val file = resolver.insert(collection, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.flac")
        put(MediaStore.MediaColumns.MIME_TYPE, "audio/flac")
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: throw IOException("Android gave no place for the file")
    val begun = SystemClock.elapsedRealtime()
    try {
        val stream = resolver.openOutputStream(file) ?: throw IOException("can't open $file")
        BufferedOutputStream(stream).use { Flac.write(sound, rate, tags, it) }
        val written = SystemClock.elapsedRealtime()
        resolver.update(file, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val done = SystemClock.elapsedRealtime()
        Log.i(TAG, "Saved ${sound.size / rate} s of sound: written in ${written - begun} ms, shown in ${done - written} ms")
    } catch (e: Exception) {
        // Never leave half a file. The sound is still in memory.
        runCatching { resolver.delete(file, null, null) }
        throw e
    }
    // The file is there now: whatever happens to its name, it is saved.
    fun currentName() = runCatching { nameOf(resolver, file) }.getOrNull()
    var given = currentName() ?: name
    // Taken: Android wrote "kick (1)". We prefer "kick-2". If it can't be done, the file is still fine.
    if (given.startsWith("$name (")) {
        given = runCatching { renameFile(resolver, file, name, folder) }.getOrNull() ?: currentName() ?: given
    }
    return Save.Done(file, given)
}

fun diskFull(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.any { it is NoSpace || (it is ErrnoException && it.errno == OsConstants.ENOSPC) }

/** It was deleted, or moved, by another app. */
class FileGone : IOException("the file is gone")

/**
 * Give [file] the name that was typed, or that name with "-2", "-3"... if it is taken.
 * Returns the name it has now.
 */
fun renameFile(resolver: ContentResolver, file: Uri, wanted: String, folder: String = RAW): String {
    val before = nameOf(resolver, file) ?: throw FileGone()
    val base = safeName(wanted)
    if (base.isEmpty()) return before
    var refusal: Exception? = null
    for (number in 1..99) {
        val name = if (number == 1) base else "$base-$number"
        if (name == before) return before
        if (taken(resolver, name, folder)) continue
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

/** A file that can be opened for cutting. [tags] are only read for the samples. */
data class Capture(
    val file: Uri, val name: String, val seconds: Int, val saved: Long, val tags: List<String> = emptyList(),
)

/** The tags that are really in the file. */
fun tagsOf(resolver: ContentResolver, file: Uri): List<String> = try {
    resolver.openInputStream(file)?.buffered()?.use { splitTags(flacTags(it)["GENRE"]) }.orEmpty()
} catch (e: Exception) { // damaged, or deleted meanwhile: it is still in the list
    Log.w(TAG, "Can't read the tags of $file", e)
    emptyList()
}

/**
 * What is in [folder], [RAW] or [SLICED], the newest first. Android only shows us the files that this
 * installation of the app made: the others must be opened with Android's file picker.
 */
fun captures(resolver: ContentResolver, folder: String): List<Capture> {
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val columns = arrayOf(
        MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.DATE_ADDED,
    )
    val found = mutableListOf<Capture>()
    resolver.query(
        collection, columns, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("$folder/"),
        "${MediaStore.MediaColumns.DATE_ADDED} DESC",
    )?.use {
        while (it.moveToNext()) {
            val file = ContentUris.withAppendedId(collection, it.getLong(0))
            found += Capture(
                file,
                it.getString(1).removeSuffix(".flac"),
                (it.getLong(2) / 1000).toInt(),
                it.getLong(3) * 1000,
                if (folder == SLICED) tagsOf(resolver, file) else emptyList(),
            )
        }
    }
    return found
}

/** Without ".flac". */
fun nameOf(resolver: ContentResolver, file: Uri): String? =
    resolver.query(file, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.removeSuffix(".flac")

private fun taken(resolver: ContentResolver, name: String, folder: String): Boolean {
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val where = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
    return resolver.query(
        collection, arrayOf(MediaStore.MediaColumns._ID), where, arrayOf("$folder/", "$name.flac"), null,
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
