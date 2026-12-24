package io.github.qc84.pocketsampler

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.random.Random

/**
 * Plays a slice, from [origin] to [end], then again from [start] if [loop]. [move] changes the slice.
 *
 * The recording is already unpacked, so there is nothing to compute: what is played
 * is exactly what would be saved. Create, use and [stop] it from the main thread.
 */
class Player(
    private val recording: Recording,
    start: Int,
    end: Int,
    origin: Int,
    @Volatile var loop: Boolean, // may change while it plays
) {
    /** The sound is over, or broke: then [failed] is true. */
    @Volatile var finished = false
        private set
    @Volatile var failed = false
        private set

    @Volatile private var stopping = false
    @Volatile private var slice = Slice(start, end)
    private val route = Route(origin, slice)
    private val track = newTrack(recording.rate)
    private val feeder: Thread

    init {
        track.play() // it starts when its buffer is full
        feeder = thread(name = "play") { feed() }
    }

    /** The markers moved. It is heard once the 1/4 s that the track already holds was played. */
    fun move(start: Int, end: Int) {
        slice = Slice(start, end)
    }

    /** Cut the sound at once. */
    fun stop() {
        stopping = true
        track.pause()
        track.flush()
        feeder.join()
        track.release()
    }

    private val timestamp = AudioTimestamp()
    private var asked = 0L // when Android last gave a timestamp
    private val clock = SmoothClock(recording.rate)
    private val created = System.nanoTime()

    private var noted = 0

    /** How far off Android's first answers are depends on the earphones: `adb logcat -s PocketSampler` shows it. */
    private fun note(now: Long) {
        if (noted++ >= NOTED) return
        val heard = timestamp.framePosition * 1000 / recording.rate + (now - timestamp.nanoTime) / 1_000_000
        Log.i(TAG, "Playing for ${(now - created) / 1_000_000} ms, heard $heard ms, on ${track.routedDevice?.type}")
    }

    /** How many frames came out of the speaker at the time [now], in nanoseconds. */
    private fun heard(now: Long): Long {
        if (asked == 0L || now - asked > ASK_NANOS) {
            if (track.getTimestamp(timestamp)) {
                asked = now
                note(now)
            }
        }
        if (asked == 0L) return 0 // nothing yet
        val measured = timestamp.framePosition + (now - timestamp.nanoTime) * recording.rate / 1e9
        return maxOf(0, clock.at(now, measured).toLong())
    }

    /** The frame that is heard at the time [now], that of the picture being drawn. */
    fun position(now: Long): Int = route.at(heard(now))

    private fun feed() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val bytes = ByteArray(CHUNK * FRAME_BYTES)
        try {
            var given = 0L
            while (!stopping) {
                // Fill the chunk, going round as often as needed: a loop may be tiny.
                var held = 0
                while (held < CHUNK) {
                    val count = route.take(slice, loop, CHUNK - held)
                    if (count == 0) break
                    val size = count * FRAME_BYTES
                    if (recording.readBytes(route.first, bytes, held * FRAME_BYTES, size) < size) {
                        throw IOException("the sound is gone")
                    }
                    held += count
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
        private const val NOTED = 30 // answers written in logcat: 3 seconds
        private const val ASK_NANOS = 100_000_000L // Android advises against asking for each picture

        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}

/** What is between the markers. [end] is the first frame that isn't in it. */
class Slice(val start: Int, val end: Int)

/**
 * Which frames of the recording are played, and in which order. The slice may change on the way.
 *
 * The [Player] asks what to give to Android with [take]. That is heard later, so [at]
 * remembers each change of the slice until its turn has come.
 */
class Route(origin: Int, slice: Slice) {
    /** From the frame number [from] that is heard: starts at [origin], then goes round and round in [slice]. */
    private class Stretch(val from: Long, val origin: Int, val slice: Slice) {
        fun at(heard: Long): Int {
            val done = maxOf(0L, heard - from)
            val firstRound = slice.end - origin
            if (done < firstRound) return origin + done.toInt()
            return slice.start + ((done - firstRound) % (slice.end - slice.start)).toInt()
        }
    }

    private val stretches = ArrayDeque(listOf(Stretch(0, origin, slice)))
    private var next = origin
    private var given = 0L
    private var total = Long.MAX_VALUE // how many frames there are to hear, once we know

    /** Where the frames of the last [take] begin. */
    var first = origin
        private set

    /** How many frames to play now from [first] on, at most [most]. 0 when it is over. */
    @Synchronized
    fun take(slice: Slice, loop: Boolean, most: Int): Int {
        val over = next >= slice.end
        if (over && !loop) {
            total = given
            return 0
        }
        // Past the new end, or before the new start: go to the start.
        if (over || next < slice.start) next = slice.start
        val now = stretches.last().slice
        if (slice.start != now.start || slice.end != now.end) stretches += Stretch(given, next, slice)
        first = next
        val count = minOf(most, slice.end - next)
        next += count
        given += count
        return count
    }

    /** The place in the recording when [heard] frames came out of the speaker. */
    @Synchronized
    fun at(heard: Long): Int {
        while (stretches.size > 1 && stretches[1].from <= heard) stretches.removeFirst()
        return if (heard < total) stretches.first().at(heard) else stretches.first().slice.end
    }
}

private fun newTrack(rate: Int): AudioTrack {
    val encoding = AudioFormat.ENCODING_PCM_24BIT_PACKED
    val channels = AudioFormat.CHANNEL_OUT_STEREO
    val smallest = AudioTrack.getMinBufferSize(rate, channels, encoding)
    return AudioTrack.Builder()
        .setAudioAttributes(Player.ATTRIBUTES)
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(encoding).setSampleRate(rate).setChannelMask(channels).build(),
        )
        .setBufferSizeInBytes(maxOf(rate / 4 * FRAME_BYTES, smallest)) // 1/4 s: no gap if the phone is busy
        .build()
}

/**
 * Plays a noise too quiet to be heard, until [stop]. Android turns the sound output off
 * after 3 seconds without sound, and it needs time to wake up: the start of the next sample
 * was lost. Pure silence isn't enough: Bluetooth earphones may sleep when they receive it.
 *
 * Its track is made like the [Player]'s, or Android could send it to another output.
 */
class NearSilence(rate: Int) {
    @Volatile private var stopping = false
    private val track = newTrack(rate)
    private val feeder: Thread

    init {
        track.play()
        feeder = thread(name = "near silence") {
            val noise = quietNoise(track.bufferSizeInFrames)
            while (!stopping) {
                val given = track.write(noise, 0, noise.size, AudioTrack.WRITE_NON_BLOCKING)
                if (given < 0) {
                    Log.w(TAG, "Can't keep the sound output awake: error $given")
                    break
                }
                try {
                    Thread.sleep(REFILL_MS)
                } catch (_: InterruptedException) { // by stop()
                    break
                }
            }
        }
    }

    fun stop() {
        stopping = true
        feeder.interrupt()
        feeder.join()
        track.release()
    }

    private companion object {
        const val REFILL_MS = 60L // well under the 1/4 s that the track holds
    }
}

private const val NOISE_PEAK = 4 shl 8 // 4 steps of a 16-bit sound, 78 dB under the maximum

/** In the format that the track plays. Bluetooth keeps 16 bits: less than one step would become silence. */
fun quietNoise(frames: Int): ByteArray {
    val bytes = ByteArray(frames * FRAME_BYTES)
    for (at in bytes.indices step SAMPLE_BYTES) put24Bits(Random.nextInt(-NOISE_PEAK, NOISE_PEAK + 1), bytes, at)
    return bytes
}

/**
 * Android's answers about what is heard are a few milliseconds off, now too early, now too
 * late. Zoomed in, that is a lot of pixels. So the cursor advances with time, and only
 * leans towards the answers: it never stops, nor goes back.
 *
 * With Bluetooth, the first answers can be a good part of a second too far ahead.
 */
class SmoothClock(private val rate: Int) {
    private var last = 0L
    private var place = Double.NaN // in frames

    /** Where the sound is at the time [now], in nanoseconds, when Android says it is at [measured]. */
    fun at(now: Long, measured: Double): Double {
        val elapsed = maxOf(0L, now - last) / 1e9 * rate
        last = now
        val error = measured - (place + elapsed)
        place = if (place.isNaN() || abs(error) > LOST * rate) {
            measured // the first answer, or the sound really was interrupted
        } else {
            val most = elapsed * LEAN
            place + elapsed + (error * elapsed / (CATCH_UP * rate)).coerceIn(-most, most)
        }
        return place
    }

    private companion object {
        const val LOST = 1.0 // seconds: too far to catch up smoothly
        const val CATCH_UP = 0.5 // seconds it takes, roughly, to correct an error
        const val LEAN = 0.5 // at most, how much faster or slower than the sound the cursor may go
    }
}
