package io.github.qc84.pocketsampler

import kotlin.math.abs
import kotlin.math.log10

/** Same values as `scatch monitor`. */
const val FLOOR_DB = -60f // quieter than this counts as silence
const val QUIET_DB = -30f
const val SILENT_AFTER_S = 5
private const val WINDOW_S = 10 // the loudest peak of the last 10 s decides the verdict
private const val FALL_DB_PER_S = 20f // like the peak meters of a DAW

private const val MARKER_WAITS_S = 0.75f
private const val CLIP_SHOWN_S = 2

enum class Verdict { SILENT, QUIET, OK, CLIPPING }

fun toDb(peak: Float): Float = if (peak > 0) maxOf(FLOOR_DB, 20 * log10(peak)) else FLOOR_DB

/** Follows how loud the sound is. Used by the capture thread only. */
class Levels(private val rate: Int) {
    /** Left and right, in dB: up at once, then down slowly. */
    val meters = FloatArray(CHANNELS) { FLOOR_DB }

    /** The latest peak of each side: it waits a moment, then falls too. */
    val markers = FloatArray(CHANNELS) { FLOOR_DB }
    private val markerSet = LongArray(CHANNELS) // frame

    private var lastClip = -1L // frame, or -1: never

    private val peaks = FloatArray(WINDOW_S) // the loudest of each of the last seconds
    private var second = 0L
    private var frames = 0L
    private var lastLoud = 0L // frame

    val silentSeconds: Int
        get() = ((frames - lastLoud) / rate).toInt()

    /** The loudest level was reached a moment ago. */
    val clip: Boolean
        get() = lastClip >= 0 && frames - lastClip < CLIP_SHOWN_S * rate

    val verdict: Verdict
        get() {
            val peak = peaks.max()
            return when {
                silentSeconds >= SILENT_AFTER_S -> Verdict.SILENT
                peak >= 1f -> Verdict.CLIPPING
                // Nothing loud yet, but not for long enough to worry.
                toDb(peak) < QUIET_DB && frames > SILENT_AFTER_S * rate -> Verdict.QUIET
                else -> Verdict.OK
            }
        }

    fun add(sound: FloatArray, count: Int) {
        if (count == 0) return
        frames += count
        while (second < frames / rate) peaks[(++second % WINDOW_S).toInt()] = 0f
        val slot = (second % WINDOW_S).toInt()
        for (channel in 0 until CHANNELS) {
            var peak = 0f
            for (frame in 0 until count) peak = maxOf(peak, abs(sound[frame * CHANNELS + channel]))
            peaks[slot] = maxOf(peaks[slot], peak)
            if (toDb(peak) > FLOOR_DB) lastLoud = frames
            if (peak >= 1f) lastClip = frames
            val fall = FALL_DB_PER_S * count / rate
            meters[channel] = maxOf(toDb(peak), meters[channel] - fall)
            if (meters[channel] >= markers[channel]) {
                markers[channel] = meters[channel]
                markerSet[channel] = frames
            } else if (frames - markerSet[channel] > MARKER_WAITS_S * rate) {
                markers[channel] = maxOf(meters[channel], markers[channel] - fall)
            }
        }
    }
}
