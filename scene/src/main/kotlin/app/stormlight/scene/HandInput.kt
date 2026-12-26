package app.stormlight.scene

import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap
import org.joml.Vector3f

/** One controller or bare hand: where it points, what is held, and what was pressed since the last frame. */
class HandInput(private val hand: Int) {
  var ray: Ray? = null

  /** True for a hand without a controller. Its pinch is the trigger, whatever the buttons are set to. */
  var bare = false

  /** Where a bare hand's fingertips meet, which is where it picks things up. */
  var fingers: Vector3f? = null

  /** Thumb gestures of a bare hand made just now: [LEFT] and so on. */
  var swiped = 0

  /** The tip of a bare hand's index finger, where its pointer line starts. */
  val fingertip: Vector3f?
    get() = joints?.let { Vector3f(it[INDEX_TIP * 4], it[INDEX_TIP * 4 + 1], it[INDEX_TIP * 4 + 2]) }

  /** A bare hand's 26 joints in OpenXR's order, each a position and a radius, to draw it. */
  var joints: FloatArray? = null
  var select = false
  var selectPressed = false
  var back = false
  var backChanged = false
  var main = false
  var mainPressed = false
  var grip = false

  /** Everything else that was pressed, as [PadAction.bit]s. */
  var pressed = 0
  var x = 0f
  var y = 0f
  private var actions = 0

  /**
   * Takes the buttons [held] now, as [PadButton.bit]s, or null while another app has the
   * controllers: a button that only seems to be let go then isn't a press of Back.
   */
  fun hold(held: Int?, pads: PadMap) {
    val now = (if (bare) USUAL else pads).actions(hand, held ?: 0)
    pressed = now and actions.inv()
    selectPressed = pressed and PadAction.Select.bit != 0
    mainPressed = pressed and PadAction.ShowBar.bit != 0
    backChanged = held != null && (now xor actions) and PadAction.Back.bit != 0
    select = now and PadAction.Select.bit != 0
    main = now and PadAction.ShowBar.bit != 0
    back = now and PadAction.Back.bit != 0
    grip = now and PadAction.Grab.bit != 0
    actions = now
  }

  companion object {
    const val LEFT = 1
    const val RIGHT = 2
    const val FORWARD = 4
    const val BACK = 8
    const val TAP = 16
    private const val INDEX_TIP = 10
    private val USUAL = PadMap()
  }
}
