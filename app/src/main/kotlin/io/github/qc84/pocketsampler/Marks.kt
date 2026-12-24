package io.github.qc84.pocketsampler

import kotlin.math.abs

enum class Marker { START, END }

/**
 * The Start and End markers. All positions are in frames. End is the first frame
 * that is *not* in the slice, so its length is simply end - start.
 * A [locked] marker doesn't move until it is unlocked.
 */
data class Marks(
    val length: Int, val start: Int = 0, val end: Int = length, val selected: Marker = Marker.START,
    val locked: Set<Marker> = emptySet(),
) {
    /** Where the selected marker is. */
    val position: Int get() = if (selected == Marker.START) start else end

    fun select(marker: Marker) = copy(selected = marker)

    /** Lock it, or unlock it. */
    fun turnLock(marker: Marker) = copy(locked = if (marker in locked) locked - marker else locked + marker)

    /** Move the selected marker. Start always stays before End. */
    fun moveTo(position: Int): Marks =
        if (selected in locked) {
            this
        } else if (selected == Marker.START) {
            copy(start = position.coerceIn(0, end - 1))
        } else {
            copy(end = position.coerceIn(start + 1, length))
        }

    /** The marker that a finger at [position] wants, if one is at most [reach] frames away. */
    fun near(position: Double, reach: Double): Marker? {
        val toStart = abs(position - start)
        val toEnd = abs(position - end)
        if (minOf(toStart, toEnd) > reach) return null
        // When they are at the same place, the side of the finger decides.
        return if (toStart < toEnd || (toStart == toEnd && position < start)) Marker.START else Marker.END
    }
}

private const val MIN_SPAN = 64.0 // the deepest zoom shows this many frames

// Where a marker may be on the screen while the buttons move it, from 0 (left edge)
// to 1 (right edge). What matters is the sound after Start and before End.
private val START_ZONE = 0.1..1 / 3.0
private val END_ZONE = 2 / 3.0..0.9

/** The part of the recording that is on the screen: [span] frames, from [left] on. */
data class View(val length: Int, val left: Double = 0.0, val span: Double = length.toDouble()) {
    /** Where a position is on the screen: 0 is the left edge, 1 the right one. */
    fun share(position: Double) = (position - left) / span

    /** The opposite of [share]. */
    fun at(share: Double) = left + share * span

    private fun place(left: Double) = copy(left = left.coerceIn(0.0, length - span))

    fun scroll(frames: Double) = place(left + frames)

    /** Show [factor] times less, keeping [around] at the same place on the screen. */
    fun zoom(factor: Double, around: Double): View {
        val smallest = minOf(MIN_SPAN, length.toDouble())
        val new = (span / factor).coerceIn(smallest, length.toDouble())
        return copy(span = new, left = 0.0).place(around - share(around) * new)
    }

    /** How far outside its zone a marker is, as a share of the screen. */
    fun misplaced(marks: Marks): Double {
        val zone = zone(marks.selected)
        val share = share(marks.position.toDouble())
        return maxOf(0.0, zone.start - share, share - zone.endInclusive)
    }

    /** Scroll just enough to have the selected marker in its zone, widened by [slack]. */
    fun follow(marks: Marks, slack: Double = 0.0): View {
        val zone = zone(marks.selected)
        val share = share(marks.position.toDouble()).coerceIn(zone.start - slack, zone.endInclusive + slack)
        return place(marks.position - share * span)
    }

    /** Go to the selected marker if it is out of sight. */
    fun show(marks: Marks): View = if (share(marks.position.toDouble()) in 0.0..1.0) this else follow(marks)

    private fun zone(marker: Marker) = if (marker == Marker.START) START_ZONE else END_ZONE
}

/**
 * A finger that moves the selected marker. The marker follows it inside its zone.
 * At the edge of the zone the marker stays there, and the sound slides under it instead.
 *
 * A marker that was taken outside its zone doesn't jump into it: it only can't go further out.
 */
class Drag(marks: Marks, view: View) {
    var marks = marks
        private set
    var view = view
        private set
    private var place = marks.position.toDouble() // between two frames, or slow moves would be lost
    private var slack = view.misplaced(marks)

    /** [share]: how far the finger went, as a share of the screen. */
    fun move(share: Double) {
        place += share * view.span
        marks = marks.moveTo(Math.round(place).toInt())
        // Blocked by the other marker, or by the end: going back works at once.
        if (abs(place - marks.position) > 1) place = marks.position.toDouble()
        view = view.follow(marks, slack)
        slack = minOf(slack, view.misplaced(marks))
    }
}
