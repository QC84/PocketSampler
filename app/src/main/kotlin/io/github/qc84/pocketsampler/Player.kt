package io.github.qc84.pocketsampler

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Plays a slice, from [origin] to [end], then again from [start] if [loop].
 *
 * The recording is already unpacked, so there is nothing to compute: what is played
 * is exactly what would be saved. Create, use and [stop] it from the main thread.
 */
class Player(
    private val recording: Recording,
    private val start: Int,
    private val end: Int,
    private val origin: Int,
    @Volatile var loop: Boolean, // may change while it plays
) {
    /** The sound is over, or broke: then [failed] is true. */
    @Volatile var finished = false
        private set
    @Volatile var failed = false
        private set

    @Volatile private var stopping = false
    @Volatile private var total = Long.MAX_VALUE // how many frames there are to hear, once we know
    private val track = AudioTrack.Builder()
        .setAudioAttributes(ATTRIBUTES)
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_24BIT_PACKED)
                .setSampleRate(recording.rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
        )
        .setBufferSizeInBytes(maxOf(recording.rate / 4 * FRAME_BYTES, smallest())) // 1/4 s: no gap if the phone is busy
        .build()
    private val feeder: Thread

    init {
        track.play() // it starts when its buffer is full
        feeder = thread(name = "play") { feed() }
    }

    private fun smallest() = AudioTrack.getMinBufferSize(
        recording.rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_24BIT_PACKED,
    )

    /** Cut the sound at once. */
    fun stop() {
        stopping = true
        track.pause()
        track.flush()
        feeder.join()
        track.release()
    }

    private val timestamp = AudioTimestamp()
    private var furthest = 0L

    /** How many frames came out of the speaker. */
    private fun heard(): Long {
        val now = if (track.getTimestamp(timestamp)) {
            timestamp.framePosition + (System.nanoTime() - timestamp.nanoTime) * recording.rate / 1_000_000_000
        } else {
            0 // nothing yet
        }
        furthest = maxOf(furthest, now) // the cursor never goes back
        return furthest
    }

    /** The frame that is heard now. */
    val position: Int
        get() {
            val heard = heard()
            val firstRound = end - origin
            if (heard < firstRound) return origin + heard.toInt()
            return if (heard < total) start + ((heard - firstRound) % (end - start)).toInt() else end
        }

    private fun feed() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val bytes = ByteArray(CHUNK * FRAME_BYTES)
        try {
            var next = origin
            var given = 0L
            while (!stopping) {
                // Fill the chunk, going round as often as needed: a loop may be tiny.
                var held = 0
                while (held < CHUNK) {
                    if (next == end) {
                        if (!loop) break
                        next = start
                    }
                    val count = minOf(CHUNK - held, end - next)
                    val size = count * FRAME_BYTES
                    if (recording.readBytes(next, bytes, held * FRAME_BYTES, size) < size) {
                        throw IOException("the sound is gone")
                    }
                    held += count
                    next += count
                }
                give(bytes, held)
                given += held
                if (held < CHUNK) break
            }
            finish(given)
        } catch (e: IOException) {
            Log.e(TAG, "Can't play", e)
            failed = true
        } finally {
            finished = true
        }
    }

    private fun give(bytes: ByteArray, frames: Int) {
        var at = 0
        while (at < frames * FRAME_BYTES && !stopping) {
            val more = track.write(bytes, at, frames * FRAME_BYTES - at, AudioTrack.WRITE_NON_BLOCKING)
            if (more < 0) throw IOException("Android refused the sound: error $more")
            if (more == 0) Thread.sleep(WAIT_MS) else at += more
        }
    }

    /** Silence pushes out what is still in the buffer. Then wait until it was heard. */
    private fun finish(given: Long) {
        total = given
        val padding = track.bufferSizeInFrames
        val silence = ByteArray(CHUNK * FRAME_BYTES)
        for (i in 0..padding / CHUNK) give(silence, CHUNK)
        // If the sound system is stuck, don't wait forever.
        val deadline = System.nanoTime() + 1_000_000_000L * padding / recording.rate + 1_000_000_000L
        while (!stopping && System.nanoTime() < deadline && played() < given) Thread.sleep(WAIT_MS)
    }

    /** Android's count starts again from 0 after 32 bits: over 24 hours. */
    private fun played() = track.playbackHeadPosition.toUInt().toLong()

    companion object {
        private const val CHUNK = 1024 // frames given to Android at a time
        private const val WAIT_MS = 5L

        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}
