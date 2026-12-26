package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * A bare hand that pinches at nothing and pulls sideways takes hold of the room and turns it along,
 * in steps of [CinemaLayout.NUDGE] degrees. Give it where the hand is from the viewer's head, in
 * radians to the right, measured so that turning the view doesn't change it.
 */
class PullRound(private var from: Float) {
  /** True once the pull has turned the view, so the pinch is no longer a click. */
  var turning = false
    private set

  /** Which way the view turns now: 1 to the right, -1 to the left, 0 not yet. */
  fun moved(bearing: Float): Int {
    val pulled = atan2(sin(bearing - from), cos(bearing - from))
    if (abs(pulled) < if (turning) STEP else START) return 0
    turning = true
    from = bearing
    return if (pulled > 0) -1 else 1
  }

  private companion object {
    /** Further at first, so a pinch with a small tremble still picks a seat. */
    val START = (7 * PI / 180).toFloat()
    val STEP = (4 * PI / 180).toFloat()
  }
}
