package io.github.qc84.pocketsampler

import android.content.ContentResolver
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Where the files go. Other apps, and a computer over USB, can see them there. */
val FOLDER = "${Environment.DIRECTORY_MUSIC}/PocketSampler"

fun defaultName(time: LocalDateTime): String =
    "catch-${time.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}"

/**
 * Write [sound] as a new file and return its name.
 *
 * Android hides the file until it is complete ("pending"), and gives it another
 * name if this one is taken: nothing is ever overwritten.
 */
fun saveCatch(resolver: ContentResolver, sound: Snapshot, rate: Int, name: String): String {
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val file = resolver.insert(collection, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.flac")
        put(MediaStore.MediaColumns.MIME_TYPE, "audio/flac")
        put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: throw IOException("Android gave no place for the file")
    try {
        val stream = resolver.openOutputStream(file) ?: throw IOException("can't open $file")
        BufferedOutputStream(stream).use { Flac.write(sound, rate, mapOf("TITLE" to name), it) }
        resolver.update(file, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        // Never leave half a file. The sound is still in memory.
        runCatching { resolver.delete(file, null, null) }
        throw e
    }
    return resolver.query(file, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "$name.flac"
}
