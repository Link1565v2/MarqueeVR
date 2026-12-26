package app.stormlight.scene

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.joml.Vector3f

/** A bare hand's shape made from its joints, for headsets that have no model of a hand themselves. */
object HandShape {
  const val JOINTS = 26

  /** Which joints are joined up, in OpenXR's order: 1 is the wrist, then the thumb and each finger. */
  private val BONES =
      listOf(1 to 2, 2 to 3, 3 to 4, 4 to 5) +
          listOf(6, 11, 16, 21).flatMap { first -> listOf(1 to first) + (first until first + 4).map { it to it + 1 } } +
          listOf(7 to 12, 12 to 17, 17 to 22, 6 to 11, 11 to 16, 16 to 21, 2 to 7) +
          listOf(26 to 27, 28 to 29, 30 to 31)

  /** More joints halfway between those of neighbouring fingers, so the palm has no grooves. */
  private val BETWEEN = listOf(6 to 11, 7 to 12, 11 to 16, 12 to 17, 16 to 21, 17 to 22)
  private const val SIDES = 8
  private const val RINGS = 4

  /**
   * Triangles, each corner a position and a texture position whose second part is 0 where the
   * surface faces up and 1 where it faces down, and whose first part is 1 along the outline that a
   * viewer at [eye] sees.
   */
  fun mesh(real: FloatArray, eye: Vector3f): FloatArray {
    val joints = real.copyOf((JOINTS + BETWEEN.size) * 4)
    BETWEEN.forEachIndexed { k, (a, b) ->
      for (n in 0..3) joints[(JOINTS + k) * 4 + n] = (real[a * 4 + n] + real[b * 4 + n]) / 2
    }
    val out = FloatArray((BONES.size * SIDES * 6 + (JOINTS - 1) * SIDES * RINGS * 6) * 5)
    var i = 0
    fun put(centre: Vector3f, normal: Vector3f, radius: Float) {
      out[i++] = centre.x + normal.x * radius
      out[i++] = centre.y + normal.y * radius
      out[i++] = centre.z + normal.z * radius
      val look = Vector3f(eye).sub(centre).normalize()
      out[i++] = 1 - kotlin.math.abs(look.dot(normal)).coerceAtMost(1f)
      out[i++] = 0.5f - 0.5f * normal.y
    }
    fun at(j: Int) = Vector3f(joints[j * 4], joints[j * 4 + 1], joints[j * 4 + 2])
    fun radius(j: Int) = joints[j * 4 + 3].coerceIn(0.004f, 0.025f)
    fun angle(step: Int) = step * 2 * PI.toFloat() / SIDES
    for ((a, b) in BONES) {
      val from = at(a)
      val to = at(b)
      val way = Vector3f(to).sub(from)
      if (way.length() < 1e-4f) way.set(0f, 0f, 1f)
      val side = Vector3f(way).cross(0f, 1f, 0f)
      if (side.length() < 1e-5f) side.set(1f, 0f, 0f)
      side.normalize()
      val up = Vector3f(side).cross(way).normalize()
      fun out(step: Int) = Vector3f().fma(cos(angle(step)), side).fma(sin(angle(step)), up)
      for (step in 0 until SIDES) {
        val n0 = out(step)
        val n1 = out(step + 1)
        put(from, n0, radius(a)); put(from, n1, radius(a)); put(to, n1, radius(b))
        put(from, n0, radius(a)); put(to, n1, radius(b)); put(to, n0, radius(b))
      }
    }
    // A ball at each joint rounds off the bends and the fingertips.
    fun ball(ring: Int, step: Int): Vector3f {
      val height = ring * PI.toFloat() / RINGS
      return Vector3f(sin(height) * cos(angle(step)), cos(height), sin(height) * sin(angle(step)))
    }
    for (j in 1 until JOINTS) {
      val centre = at(j)
      val r = radius(j)
      for (ring in 0 until RINGS) for (step in 0 until SIDES) {
        val a = ball(ring, step)
        val b = ball(ring, step + 1)
        val c = ball(ring + 1, step + 1)
        val d = ball(ring + 1, step)
        put(centre, a, r); put(centre, b, r); put(centre, c, r)
        put(centre, a, r); put(centre, c, r); put(centre, d, r)
      }
    }
    return out
  }
}
