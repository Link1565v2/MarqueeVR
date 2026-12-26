package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A model to draw at a spot: [mesh] turned by [roll] about its own forward axis, then [pitch]
 * degrees up and [yaw] degrees to the right, and scaled by [scale]. Copies with the same [name]
 * share one mesh.
 */
class Figure(
    val name: String,
    val mesh: Mesh3,
    val at: V3,
    val yaw: Float,
    val pitch: Float,
    val roll: Float = 0f,
    val scale: Float = 1f,
) {
  fun place(p: V3): V3 {
    val r = roll * PI.toFloat() / 180
    val rolled = V3(p.x * cos(r) - p.y * sin(r), p.x * sin(r) + p.y * cos(r), p.z) * scale
    return at + CinemaLayout.turn(rolled, yaw, pitch)
  }

  fun turn(n: V3): V3 {
    val r = roll * PI.toFloat() / 180
    return CinemaLayout.turn(V3(n.x * cos(r) - n.y * sin(r), n.x * sin(r) + n.y * cos(r), n.z), yaw, pitch)
  }

  /** True when drawing [other] instead would look the same. */
  fun same(other: Figure) =
      at.x == other.at.x && at.y == other.at.y && at.z == other.at.z && yaw == other.yaw &&
          pitch == other.pitch && roll == other.roll && scale == other.scale

  companion object {
    fun of(shown: Shown) =
        Figure(shown.kind.name, SnackModels.of(shown.kind), shown.at, shown.yaw, shown.pitch, shown.roll, shown.scale)

    /** All of [figures] as one mesh, for the PC, which draws them in one go. */
    fun combine(figures: List<Figure>): Mesh3 {
      val vertices = figures.sumOf { it.mesh.vertexCount }
      val positions = FloatArray(vertices * 3)
      val normals = FloatArray(vertices * 3)
      val uvs = FloatArray(vertices * 2)
      val colors = IntArray(vertices)
      val indices = IntArray(figures.sumOf { it.mesh.indices.size })
      var v = 0
      var i = 0
      for (item in figures) {
        val mesh = item.mesh
        for (k in 0 until mesh.vertexCount) {
          val p = item.place(V3(mesh.positions[k * 3], mesh.positions[k * 3 + 1], mesh.positions[k * 3 + 2]))
          val n = item.turn(V3(mesh.normals[k * 3], mesh.normals[k * 3 + 1], mesh.normals[k * 3 + 2]))
          positions[(v + k) * 3] = p.x
          positions[(v + k) * 3 + 1] = p.y
          positions[(v + k) * 3 + 2] = p.z
          normals[(v + k) * 3] = n.x
          normals[(v + k) * 3 + 1] = n.y
          normals[(v + k) * 3 + 2] = n.z
          uvs[(v + k) * 2] = mesh.uvs[k * 2]
          uvs[(v + k) * 2 + 1] = mesh.uvs[k * 2 + 1]
          colors[v + k] = mesh.colors[k]
        }
        for (index in mesh.indices) indices[i++] = index + v
        v += mesh.vertexCount
      }
      return Mesh3(positions, normals, uvs, colors, indices)
    }
  }
}

/** Simple people: a head with a visor, a body and two hands, in one of eight colours. */
object AvatarModels {
  val colours =
      listOf(
          Surface.PaintBlue, Surface.PaintRed, Surface.Leaf, Surface.Gold, Surface.PaintPurple,
          Surface.PaintCream, Surface.SeatBlue, Surface.Popcorn,
      )

  /** The colours as they look in the menu, as ARGB. */
  val swatches =
      listOf(0xFF3F6FD8, 0xFFD84040, 0xFF4CAF50, 0xFFE0B040, 0xFF9050D0, 0xFFE8DCC0, 0xFF2A8CC0, 0xFFF3E8B0)
          .map { it.toInt() }

  private val light = V3(0.9f, 0.88f, 0.85f)
  private val heads = HashMap<Int, Mesh3>()
  private val bodies = HashMap<Int, Mesh3>()
  private val hands = HashMap<Int, Mesh3>()

  /** From the hips at y = 0 down to the floor [LEGS] below, for people who stand. Faces +Z. */
  val legs: Mesh3 by lazy {
    MeshBuilder()
        .apply {
          openness = { 1f }
          pillow(V3(0f, -0.06f, 0f), V3(0.13f, 0.1f, 0.085f), 0.07f, Surface.SeatBlue, 3, glow = 0.15f)
          for (side in floatArrayOf(-1f, 1f)) {
            lathe(
                V3(side * 0.075f, -LEGS, 0f), listOf(0.05f to 0.06f, 0.055f to 0.45f, 0.072f to LEGS - 0.08f),
                Surface.SeatBlue, 12, glow = 0.15f)
            ball(V3(side * 0.08f, 0.045f - LEGS, 0.04f), V3(0.052f, 0.045f, 0.115f), Surface.PaintCream, 7, glow = 0.1f)
          }
        }
        .build(emptyList(), light)
  }

  /** How long they are, and how far under a head they begin: just inside the body. */
  const val LEGS = 1.04f
  const val HIPS = 0.58f

  private fun colour(index: Int) = colours[index.mod(colours.size)]

  /** Faces +Z, centred between the eyes. */
  fun head(colour: Int): Mesh3 = synchronized(heads) {
    heads.getOrPut(colour.mod(colours.size)) {
      MeshBuilder()
          .apply {
            openness = { 1f }
            ball(V3(0f, 0.01f, -0.03f), V3(0.09f, 0.11f, 0.1f), colour(colour), 10, glow = 0.3f)
            ball(V3(0f, 0.005f, 0.045f), V3(0.075f, 0.036f, 0.035f), Surface.Rubber, 8, glow = 0.05f)
          }
          .build(emptyList(), light)
    }
  }

  /** Shoulders at y = 0, facing +Z. */
  fun body(colour: Int): Mesh3 = synchronized(bodies) {
    bodies.getOrPut(colour.mod(colours.size)) {
      MeshBuilder()
          .apply {
            openness = { 1f }
            lathe(V3(0f, -0.42f, 0f),
                listOf(0.11f to 0f, 0.15f to 0.15f, 0.17f to 0.33f, 0.14f to 0.4f, 0.05f to 0.43f),
                colour(colour), 14, glow = 0.2f)
          }
          .build(emptyList(), light)
    }
  }

  fun hand(colour: Int): Mesh3 = synchronized(hands) {
    hands.getOrPut(colour.mod(colours.size)) {
      MeshBuilder()
          .apply {
            openness = { 1f }
            ball(V3(0f, 0f, 0f), V3(0.04f, 0.028f, 0.05f), colour(colour), 6, glow = 0.3f)
          }
          .build(emptyList(), light)
    }
  }
}
