package app.stormlight.cinema

/**
 * Which seat a pointer marks, and when a click jumps to it. The mark rests after a while so it
 * doesn't follow the pointer through a film: the next click brings it back, and one after that jumps.
 * All times are in milliseconds.
 *
 * A bare hand clicks by letting go of a pinch, and moves as it closes and opens. So a quick pinch
 * counts for the seat that was marked when it began, and one that is held shows the mark at once and
 * jumps to whatever is marked when it is let go.
 */
class SeatPick {
  /** The seat that is marked now. */
  @Volatile var marked: Int? = null
    private set

  private var until = 0L
  private var bare = false
  private var seen: Int? = null
  private var seenAt = 0L
  private var pressedAt: Long? = null
  private var pressedOn: Int? = null
  private var wasShowing = false
  private var fresh = false

  /** Whether seats can be marked now, and so whether a pointer line should show. */
  fun showing(now: Long) = now < until

  /** A bare hand began to pinch. [same]: it is the hand that was pointing already. */
  fun press(now: Long, same: Boolean) {
    bare = true
    wasShowing = showing(now)
    pressedAt = now
    pressedOn = if (wasShowing && same) marked ?: lately(now) else null
    fresh = true
    until = now + BARE_SHOW
  }

  /** The pointer is on [chair], or none. Returns the seat to jump to when a click picks one. */
  fun aim(chair: Int?, clicked: Boolean, now: Long): Int? {
    val pressed = pressedAt
    if (clicked) pressedAt = null
    if (clicked && pressed == null) bare = false
    val show = if (bare) BARE_SHOW else SHOW
    if (!showing(now)) {
      marked = null
      if (!clicked) return null
      // Brought back: marked, ready for the next click to jump.
      until = now + show
      marked = chair
      seen = chair
      seenAt = now
      return null
    }
    if (clicked || (chair != null && chair != marked)) until = now + show
    if (fresh) {
      fresh = false
      if (pressedOn == null) pressedOn = chair
    }
    if (chair != null) {
      seen = chair
      seenAt = now
    }
    marked = chair
    if (!clicked) return null
    val quick = pressed != null && now - pressed < QUICK
    if (quick && !wasShowing) return null // It only brought the mark back.
    val picked = (if (quick) pressedOn else null) ?: chair ?: lately(now)
    if (picked != null) {
      marked = null
      seen = null
    }
    return picked
  }

  /** The pointer is on something else, a menu say. */
  fun away() {
    marked = null
    seen = null
  }

  /** Puts the mark away until the next click. True if it showed. */
  fun hide(now: Long): Boolean {
    val showed = marked != null && showing(now)
    until = 0L
    away()
    return showed
  }

  /** The seat marked a moment ago: a click just off its edge still means it. */
  private fun lately(now: Long) = seen?.takeIf { now - seenAt <= GRACE }

  private companion object {
    const val SHOW = 4_000L
    /** As long as a bare hand's pointer line shows. */
    const val BARE_SHOW = 8_000L
    const val QUICK = 450L
    const val GRACE = 300L
  }
}
