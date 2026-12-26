package app.stormlight.scene

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.PanelMove
import app.stormlight.cinema.PanelPose
import app.stormlight.cinema.V3
import kotlin.math.abs
import org.joml.Vector3f

/**
 * The grab bars under the menu (0) and the player bar (1), and the controller or bare hand that
 * holds one. For the graphics thread. The Quest version has its own (CinemaStage), as it has no [Board]s.
 */
class PanelBars(val move: PanelMove) {
  private val bars = arrayOfNulls<CinemaLayout.Handle>(2)
  private val closed = BooleanArray(2)
  private var eye = V3(0f, 0f, 0f)

  /** The hand that holds a bar. */
  var hand: HandInput? = null
    private set

  /** The bar a pointer is on, which lights up. */
  var hovered: Int? = null

  /** The bars to draw, each with whether it is lit. */
  val shown: List<Pair<CinemaLayout.Handle, Boolean>>
    get() = bars.mapIndexedNotNull { i, bar -> bar?.let { it to (i == (move.held ?: hovered)) } }

  /** Moves panel [index], usually at [board], to where the viewer has put it, with its bar under it. */
  fun place(index: Int, board: Board?, eye: Vector3f): Board? {
    this.eye = eye.v3()
    val moved =
        board?.let {
          val at = move.pose(index, this.eye, it.centre.v3() - this.eye, degrees(it.yaw), degrees(it.tilt))
          Board(Vector3f(at.centre.x, at.centre.y, at.centre.z), it.width, it.height, radians(at.tilt), radians(at.yaw))
        }
    under(index, moved)
    return moved
  }

  /** Puts the bar of panel [index] under it at [board], without moving the panel; none for null. */
  fun under(index: Int, board: Board?, share: Float = 0.2f) {
    bars[index] =
        board?.let { PanelMove.bar(PanelPose(it.centre.v3(), degrees(it.yaw), degrees(it.tilt)), it.width, it.height, share) }
  }

  /** The bar a pointer is on, and how far along it. */
  fun at(ray: Ray): Pair<Int, Float>? =
      bars.indices
          .mapNotNull { i -> bars[i]?.let { PanelMove.hit(it, ray.origin.v3(), ray.direction.v3()) }?.let { i to it } }
          .minByOrNull { it.second }

  /**
   * A trigger, pinch or grip that starts on a bar holds it until let go. The hand that does so has
   * nothing else pressed, as far as the rest of the app can tell. [locked]: bare hands may not.
   * [gripped]: the panel itself that a grip takes hold of, where that is allowed too.
   */
  fun hands(input: List<HandInput>, seconds: Float, locked: Boolean = false, gripped: (Ray) -> Int? = { null }) {
    input.forEachIndexed { i, hand ->
      val ray = hand.ray
      val now = ray != null && (hand.select || hand.grip)
      val began = now && !closed[i]
      closed[i] = now
      if (hand === this.hand && !now) {
        move.release()
        this.hand = null
      }
      if (began && this.hand == null && !(hand.bare && locked)) {
        val index = at(ray!!)?.first ?: if (hand.grip) gripped(ray) else null
        val bar = index?.let { bars[it] }
        if (bar != null) {
          move.take(index, eye, bar.centre, ray.origin.v3(), ray.direction.v3())
          this.hand = hand
        }
      }
    }
    val hand = hand ?: return
    val ray = hand.ray ?: return
    // (A panel that went away while held stays where it was.)
    if (move.held?.let { bars[it] } != null) {
      val push = if (abs(hand.y) > 0.25f) hand.y * seconds * 0.9f else 0f
      move.drag(eye, ray.origin.v3(), ray.direction.v3(), push, seconds)
    }
    hand.select = false
    hand.selectPressed = false
    hand.grip = false
    hand.x = 0f
    hand.y = 0f
  }

  private fun Vector3f.v3() = V3(x, y, z)
  private fun degrees(radians: Float) = Math.toDegrees(radians.toDouble()).toFloat()
  private fun radians(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()
}
