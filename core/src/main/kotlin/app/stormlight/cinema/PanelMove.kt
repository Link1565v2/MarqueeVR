package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.sqrt

/** Where a panel floats: its middle, and in degrees its turn to the right and how far its top leans away. */
class PanelPose(val centre: V3, val yaw: Float, val tilt: Float)

/**
 * Moving the menu (0) and the player bar (1) by the grab bar under each, as with the Quest's own
 * windows: a panel goes round the viewer with the pointer that holds its bar, always facing them, and
 * the stick pushes it away or pulls it closer. Where each was left is kept with [save], and is
 * measured from its usual place, so it holds in every cinema and seat.
 */
class PanelMove(read: (String) -> String?, private val save: (String, String?) -> Unit) {
  private class Shift(val key: String) {
    @Volatile var yaw = 0f
    @Volatile var pitch = 0f
    @Volatile var away = 1f
    /** Where the pointer wants it, which it follows gently enough to hide a tremble. */
    var goalYaw = 0f
    var goalPitch = 0f
    /** How high the panel's usual place is, seen from the viewer's eyes, in degrees. */
    var usual = 0f
  }

  private val shifts = listOf(Shift("menu_place"), Shift("bar_place"))

  init {
    for (shift in shifts) {
      val saved = read(shift.key)?.split(',')?.mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
      if (saved?.size != 3) continue
      shift.yaw = saved[0]
      shift.pitch = saved[1].coerceIn(-180f, 180f)
      shift.away = saved[2].coerceIn(NEAREST, FURTHEST)
    }
  }

  /** The panel whose bar is held, or null. */
  var held: Int? = null
    private set

  private var radius = 1f
  private var lastYaw = 0f
  private var lastPitch = 0f

  /** Panel [index], usually at [offset] from the viewer's [eye] with that [yaw] and [tilt], where it has been moved to. */
  fun pose(index: Int, eye: V3, offset: V3, yaw: Float, tilt: Float): PanelPose {
    val shift = shifts[index]
    val at = CinemaLayout.turn(offset, -yaw, 0f)
    shift.usual = atan2(at.y, at.z) / DEGREES
    if (shift.yaw == 0f && shift.pitch == 0f && shift.away == 1f) return PanelPose(eye + offset, yaw, tilt)
    val up = (shift.usual + shift.pitch).coerceIn(-STEEPEST, STEEPEST) - shift.usual
    return PanelPose(eye + CinemaLayout.turn(at * shift.away, yaw + shift.yaw, up), yaw + shift.yaw, tilt - up)
  }

  /** A pointer from [origin] along [direction] takes hold of panel [index] at [point], its bar. */
  fun take(index: Int, eye: V3, point: V3, origin: V3, direction: V3) {
    held = index
    radius = (point - eye).length().coerceAtLeast(0.1f)
    val (yaw, pitch) = aim(eye, origin, direction)
    lastYaw = yaw
    lastPitch = pitch
    shifts[index].let {
      it.goalYaw = it.yaw
      it.goalPitch = it.pitch
    }
  }

  /** The held panel follows the pointer, and goes further away for a positive [push]. */
  fun drag(eye: V3, origin: V3, direction: V3, push: Float, seconds: Float) {
    val shift = shifts[held ?: return]
    val away = (shift.away * exp(push)).coerceIn(NEAREST, FURTHEST)
    radius *= away / shift.away
    shift.away = away
    val (yaw, pitch) = aim(eye, origin, direction)
    // Straight up or down there is no left or right.
    if (pitch in -85f..85f) shift.goalYaw += wrapped(yaw - lastYaw)
    shift.goalPitch = (shift.goalPitch + pitch - lastPitch).coerceIn(-STEEPEST - shift.usual, STEEPEST - shift.usual)
    lastYaw = yaw
    lastPitch = pitch
    val ease = 1 - exp(-seconds * 25)
    shift.yaw += (shift.goalYaw - shift.yaw) * ease
    shift.pitch += (shift.goalPitch - shift.pitch) * ease
  }

  /** The bar is let go: its panel stays there. */
  fun release() {
    val shift = shifts[held ?: return]
    held = null
    shift.yaw = wrapped(shift.yaw)
    save(shift.key, "${shift.yaw},${shift.pitch},${shift.away}")
  }

  /** Puts both back in their usual places. */
  fun reset() {
    held = null
    for (shift in shifts) {
      shift.yaw = 0f
      shift.pitch = 0f
      shift.away = 1f
      save(shift.key, null)
    }
  }

  /** Which way from [eye] the pointer meets the ball round the viewer that the bar slides on, in degrees. */
  private fun aim(eye: V3, origin: V3, direction: V3): Pair<Float, Float> {
    val from = origin - eye
    val along = from.dot(direction)
    val far = sqrt((along * along - from.dot(from) + radius * radius).coerceAtLeast(0f)) - along
    val at = from + direction * far
    val length = at.length().coerceAtLeast(0.001f)
    return atan2(at.x, at.z) / DEGREES to asin((at.y / length).coerceIn(-1f, 1f)) / DEGREES
  }

  companion object {
    private const val DEGREES = PI.toFloat() / 180
    private const val STEEPEST = 75f
    private const val NEAREST = 0.4f
    private const val FURTHEST = 3f

    private fun wrapped(degrees: Float): Float = (degrees % 360f + 540f) % 360f - 180f

    /** The bar under a panel at [pose], [width] by [height] metres: as long as [share] of its width. */
    fun bar(pose: PanelPose, width: Float, height: Float, share: Float = 0.2f): CinemaLayout.Handle {
      val long = width * share
      val tall = long / CinemaLayout.HANDLE_ASPECT
      val below = CinemaLayout.turn(V3(0f, -(height / 2 + tall * 1.6f), 0f), pose.yaw, -pose.tilt)
      return CinemaLayout.Handle(pose.centre + below, long, tall, pose.yaw, -pose.tilt)
    }

    /** How far along a pointer from [origin] it meets [bar], or null. Generous, but never on the panel above. */
    fun hit(bar: CinemaLayout.Handle, origin: V3, direction: V3): Float? {
      val facing = direction.dot(CinemaLayout.turn(V3(0f, 0f, 1f), bar.yaw, bar.pitch))
      if (facing < 0.05f) return null
      val far = (bar.centre - origin).dot(CinemaLayout.turn(V3(0f, 0f, 1f), bar.yaw, bar.pitch)) / facing
      if (far <= 0f) return null
      val at = origin + direction * far - bar.centre
      val across = at.dot(CinemaLayout.turn(V3(1f, 0f, 0f), bar.yaw, bar.pitch))
      val high = at.dot(CinemaLayout.turn(V3(0f, 1f, 0f), bar.yaw, bar.pitch))
      return far.takeIf { across in -bar.width * 0.75f..bar.width * 0.75f && high in -bar.height * 3..bar.height * 1.55f }
    }
  }
}
