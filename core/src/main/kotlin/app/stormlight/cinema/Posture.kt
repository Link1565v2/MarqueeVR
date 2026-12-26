package app.stormlight.cinema

import kotlin.math.abs

/** Notices when a viewer has really got up or sat down, from how far their head is above where it was measured. */
class Posture {
  private var since: Long? = null
  private var way = 0

  /**
   * [up]: how far the head is from where it was, in metres. True once it has stayed well away for a moment, so
   * a stretch, a jump or picking something up doesn't count. [now] is in milliseconds.
   */
  fun changed(up: Float, now: Long): Boolean {
    val heading = if (abs(up) < MOVED) 0 else if (up > 0) 1 else -1
    if (heading == 0 || heading != way) since = now.takeIf { heading != 0 }
    way = heading
    val start = since ?: return false
    if (now - start < if (heading > 0) UP_AFTER else DOWN_AFTER) return false
    reset()
    return true
  }

  fun reset() {
    since = null
    way = 0
  }

  private companion object {
    const val MOVED = 0.28f
    const val UP_AFTER = 900L
    /** Longer, since people crouch for a while. */
    const val DOWN_AFTER = 2_500L
  }
}
