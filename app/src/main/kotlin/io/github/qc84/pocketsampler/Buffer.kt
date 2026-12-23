package io.github.qc84.pocketsampler

private const val MB = 1024L * 1024

/** The memory needed to keep this many minutes. All of it is used once the buffer is full. */
fun bufferBytes(minutes: Int): Long = minutes * 60L * RATE * FRAME_BYTES

fun bufferMegabytes(minutes: Int): Long = bufferBytes(minutes) / MB

/**
 * The lengths this phone can hold, with what Android gives us at most ([memory]).
 * Never more than half of it: a save keeps the old sound while new sound comes in.
 */
fun bufferChoices(memory: Long): List<Int> =
    listOf(1, 2, 5, 10).filter { it == 1 || bufferBytes(it) <= memory / 2 }
