package io.github.qc84.pocketsampler

import java.util.Locale

const val MB = 1024L * 1024

/** The buffer lengths to choose from, in seconds. */
val LENGTHS = listOf(5, 10, 15, 20, 30, 60)

/** The memory needed to keep this many seconds. All of it is used once the buffer is full. */
fun bufferMegabytes(seconds: Int): Long = seconds.toLong() * RATE * FRAME_BYTES / MB

/** "2.4": how much of the phone's memory this is, in percent. */
fun percent(bytes: Long, total: Long, locale: Locale = Locale.getDefault()): String =
    String.format(locale, "%.1f", 100.0 * bytes / maxOf(1, total))
