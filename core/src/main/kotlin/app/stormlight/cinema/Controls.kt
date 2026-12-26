package app.stormlight.cinema

/** A button every VR controller has in some form, whatever the maker calls it. */
enum class PadButton(val label: String) {
  Trigger("Trigger"),
  Grip("Grip"),
  Lower("Lower button (A or X)"),
  Upper("Upper button (B or Y)"),
  Stick("Stick, pressed in");

  val bit
    get() = 1 shl ordinal
}

/** What a controller's button does. */
enum class PadAction(val label: String) {
  Select("Select"),
  Grab("Grab and hold"),
  ShowBar("Show the player bar"),
  Back("Hide or go back"),
  PlayPause("Play or pause"),
  SkipBack("Back 10 seconds"),
  SkipAhead("Forward 30 seconds"),
  Recentre("Face the screen"),
  Nothing("Nothing");

  val bit
    get() = 1 shl ordinal
}

/**
 * What each button does, for the left hand (0) and the right (1), and whether the sticks' up and
 * down are swapped between the hands. Bare hands aren't part of this: a pinch always selects.
 */
data class PadMap(
    val left: List<PadAction> = DEFAULT,
    val right: List<PadAction> = DEFAULT,
    val swapSticks: Boolean = false,
) {
  fun action(hand: Int, button: PadButton): PadAction = (if (hand == 0) left else right)[button.ordinal]

  /** True when some button does [action]. */
  fun has(action: PadAction) = action in left || action in right

  /** Whether [button] may be changed: the last one that selects may not, or nothing could be pressed. */
  fun canChange(hand: Int, button: PadButton) =
      action(hand, button) != PadAction.Select || (left + right).count { it == PadAction.Select } > 1

  fun with(hand: Int, button: PadButton, action: PadAction): PadMap {
    if (action != PadAction.Select && !canChange(hand, button)) return this
    fun List<PadAction>.set() = mapIndexed { i, old -> if (i == button.ordinal) action else old }
    return if (hand == 0) copy(left = left.set()) else copy(right = right.set())
  }

  /** The [PadAction.bit]s asked for by the buttons held in [hand], given as [PadButton.bit]s. */
  fun actions(hand: Int, held: Int): Int {
    if (held == 0) return 0
    var out = 0
    for (button in PadButton.entries) if (held and button.bit != 0) out = out or action(hand, button).bit
    return out
  }

  /** The hand whose stick up and down raises the viewer; the other one's tilts the view. */
  val risingHand
    get() = if (swapSticks) 0 else 1

  /** The buttons that do [action], in words: "trigger", or "trigger or grip". */
  fun names(action: PadAction): String {
    val found = PadButton.entries.filter { left[it.ordinal] == action || right[it.ordinal] == action }
    return if (found.isEmpty()) "no button" else found.joinToString(" or ") { it.label.substringBefore(" (").substringBefore(",").lowercase() }
  }

  override fun toString() = (left + right).joinToString(",") { it.name } + if (swapSticks) ",swap" else ""

  companion object {
    val DEFAULT = listOf(PadAction.Select, PadAction.Grab, PadAction.ShowBar, PadAction.Back, PadAction.Nothing)

    /** An earlier [toString]; the usual buttons for anything that isn't one, or that couldn't select. */
    fun parse(saved: String?): PadMap {
      val words = saved?.split(',') ?: return PadMap()
      val count = PadButton.entries.size
      val actions = words.take(count * 2).map { word -> PadAction.entries.find { it.name == word } ?: return PadMap() }
      if (actions.size != count * 2 || PadAction.Select !in actions) return PadMap()
      return PadMap(actions.take(count), actions.drop(count), words.getOrNull(count * 2) == "swap")
    }
  }
}

/** Whether the player bar puts itself away during a film, and after how many seconds with nothing pressed. */
data class BarHide(val on: Boolean = true, val seconds: Int = 6) {
  /** True once the bar has been left alone for [idleMs] and should go. */
  fun due(idleMs: Long) = on && idleMs > seconds * 1000L

  override fun toString() = "$on,$seconds"

  companion object {
    val SECONDS = 2..60

    fun parse(saved: String?): BarHide {
      val (on, seconds) = saved?.split(',')?.takeIf { it.size == 2 } ?: return BarHide()
      return BarHide(on != "false", seconds.toIntOrNull()?.coerceIn(SECONDS) ?: BarHide().seconds)
    }
  }
}
