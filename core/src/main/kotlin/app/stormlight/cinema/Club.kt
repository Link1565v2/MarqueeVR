package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

private const val TURN = 2 * PI.toFloat()

/** Stage light colours. */
private val PINK = V3(1f, 0.16f, 0.5f)
private val BLUE = V3(0.14f, 0.4f, 1f)
private val AMBER = V3(1f, 0.6f, 0.24f)
private val VIOLET = V3(0.5f, 0.26f, 1f)
private val GREEN = V3(0.12f, 0.85f, 0.4f)

/**
 * A small live music club: a stage under coloured lights with the screen as its backdrop, a bar down
 * one side and the mixing desk at the back. Everyone stands: at the barrier, on the floor, at a high
 * table, at the bar or behind the desk.
 */
object Club : Venue(2.5f, -0.3f, 5.2f, 2.65f, menuLift = 0.3f) {
  private const val HALF = 5.6f
  private const val HEIGHT = 4.4f
  private const val BACK = -12.6f
  private const val STAGE = 0.75f
  private const val STAGE_FRONT = -2.6f
  /** Behind the screen the wall is black, and nothing on the stage stands further in than this. */
  private const val BACKDROP = 3.15f

  private const val BARRIER = -3.55f
  private const val RAIL = -5.7f
  private const val LEDGE = 1f
  private const val TABLE = 0.98f
  private const val COUNTER = 1.08f
  private const val COUNTER_X = 4.25f
  private const val RISER = 0.25f
  private const val DESK = -10.75f

  private enum class Kind { Barrier, Floor, Table, Bar, Desk }

  private class Spot(val at: V3, val kind: Kind)

  private val spots =
      listOf(-1.8f, -0.6f, 0.6f, 1.8f).map { Spot(V3(it, 0f, BARRIER - 0.5f), Kind.Barrier) } +
          listOf(-2.4f, -1.2f, 0f, 1.2f, 2.4f).map { Spot(V3(it, 0f, RAIL - 0.5f), Kind.Floor) } +
          listOf(V3(-1.3f, 0f, -8.1f), V3(1.3f, 0f, -8.1f), V3(-4.2f, 0f, -6.4f), V3(-4.2f, 0f, -8.3f))
              .map { Spot(it, Kind.Table) } +
          listOf(-5.9f, -7.3f, -8.7f).map { Spot(V3(COUNTER_X - 0.7f, 0f, it), Kind.Bar) } +
          listOf(-0.6f, 0.6f).map { Spot(V3(it, RISER, DESK - 0.65f), Kind.Desk) }

  override val standing = true
  override val chairs = spots.map { it.at }
  override val presets = listOf(1, 6, 17)
  override val seatNames = listOf("Barrier", "Floor", "Mixing desk")

  /** A spot is picked by pointing at the floor there, or at where someone would stand. */
  override val chairHeight = 0.5f
  override val pointLow = 0f
  override val haloLift = 1.4f
  override val landingHeight = 0.03f
  override val landingRadius = 0.3f

  /** On the ledge, table, counter or desk in front of each spot. The bar is to the right of its spots. */
  override fun chairYaw(index: Int) = if (spots.getOrNull(index)?.kind == Kind.Bar) PI.toFloat() / 2 else 0f

  override fun armrestAt(index: Int) =
      when (spots.getOrNull(index)?.kind) {
        Kind.Table -> V3(0.48f, TABLE, 0.5f)
        Kind.Bar -> V3(0.27f, COUNTER, 0.62f)
        Kind.Desk -> V3(0.48f, 0.96f, 0.33f)
        else -> V3(0.48f, LEDGE, 0.5f)
      }

  override fun build(viewer: Int?): Scene {
    val lamps = ArrayList<Lamp>()
    return MeshBuilder()
        .apply {
          shell()
          stage()
          band()
          rig(lamps)
          crowd()
          bar(lamps)
          desk(lamps)
          signs(lamps)
        }
        .scene(lamps, V3(0.09f, 0.07f, 0.13f))
  }

  // ---- The room ----

  private fun MeshBuilder.shell() {
    val inside = V3(0f, 1.6f, BACK / 2)
    openness = { (0.45f + 0.55f * ease(0f, 0.9f, HALF - abs(it.x))) * (0.5f + 0.5f * ease(0f, 0.8f, it.z - BACK)) }
    wall(
        V3(-HALF, 0f, STAGE_FRONT), V3(2 * HALF, 0f, 0f), V3(0f, 0f, BACK - STAGE_FRONT),
        Surface.Concrete, V3(0f, 50f, 0f), 0.3f,
    )
    openness = { 0.45f + 0.55f * ease(0f, 0.8f, it.y) * (1 - 0.5f * ease(HEIGHT - 0.7f, HEIGHT, it.y)) }
    // Posters are let into the bricks rather than laid over them, so there is only ever one surface.
    papered(V3(-HALF, 0f, BACK), V3(0f, 0f, 1f), -BACK, inside, listOf(1.1f to 0, 2.15f to 1, 3.2f to 2, 8.6f to 3))
    papered(V3(HALF, 0f, 0f), V3(0f, 0f, -1f), -BACK, inside, listOf(10.6f to 6))
    papered(V3(HALF, 0f, BACK), V3(-1f, 0f, 0f), 2 * HALF, inside, listOf(0.4f to 4, 2.65f to 5, 8.3f to 6, 9.5f to 1))
    // The stage wall: bricks either side of the black behind the screen.
    openness = { 0.4f + 0.6f * ease(STAGE, STAGE + 0.7f, it.y) }
    for (side in floatArrayOf(-1f, 1f)) {
      wall(
          V3(side * BACKDROP, STAGE, 0f), V3(side * (HALF - BACKDROP), 0f, 0f), V3(0f, HEIGHT - STAGE, 0f),
          Surface.Brick, inside, 0.35f,
      )
    }
    wall(
        V3(-BACKDROP, STAGE, 0f), V3(2 * BACKDROP, 0f, 0f), V3(0f, HEIGHT - STAGE, 0f),
        Surface.Mask, inside, 0.7f,
    )
    // A black ceiling with joists and a duct.
    openness = { 0.7f }
    wall(V3(-HALF, HEIGHT, 0f), V3(2 * HALF, 0f, 0f), V3(0f, 0f, BACK), Surface.Acoustic, inside, 0.7f)
    for (i in 0..5) {
      pillow(
          V3(0f, HEIGHT - 0.08f, -1.5f - i * 2.1f), V3(HALF, 0.09f, 0.06f), 0.015f, Surface.Trim, 1, Triple(14, 0, 0))
    }
    tube(16, 0.2f, Surface.Suede, 14) { V3(-4.85f, HEIGHT - 0.42f, -0.4f + (BACK + 0.6f) * it) }
    for (i in 0..5) {
      val z = -1.2f - i * 2.1f
      tube(1, 0.215f, Surface.SeatFrame, 14) { V3(-4.85f, HEIGHT - 0.42f, z - 0.05f * it) }
    }
    // The way out, at the back.
    openness = { 0.8f }
    pillow(V3(3.75f, 1.05f, BACK + 0.04f), V3(0.5f, 1.05f, 0.05f), 0.02f, Surface.Trim, 1, Triple(2, 5, 0))
    tube(2, 0.022f, Surface.SeatFrame, 8) { V3(3.4f + 0.7f * it, 1.05f, BACK + 0.14f) }
    pillow(V3(3.75f, 2.42f, BACK + 0.07f), V3(0.36f, 0.14f, 0.05f), 0.02f, Surface.Rubber, 1)
    mosaic(
        V3(4.02f, 2.33f, BACK + 0.135f), V3(-0.036f, 0f, 0f), V3(0f, 0.036f, 0f),
        words("EXIT"), mapOf('#' to Surface.GreenLight, '.' to Surface.Rubber), V3(0f, 2f, 0f), glow = 0.8f,
    )
  }

  /** A brick wall from [corner] along [way], with posters let into it: how far along each starts, and which. */
  private fun MeshBuilder.papered(corner: V3, way: V3, length: Float, inside: V3, posters: List<Pair<Float, Int>>) {
    val up = V3(0f, 1f, 0f)
    val low = 1.25f
    val high = low + Poster.HEIGHT
    fun part(from: Float, to: Float, bottom: Float, top: Float) =
        wall(corner + way * from + up * bottom, way * (to - from), up * (top - bottom), Surface.Brick, inside, 0.35f)
    val cuts = (listOf(0f, length) + posters.flatMap { listOf(it.first, it.first + Poster.WIDTH) }).sorted()
    for ((from, to) in cuts.zipWithNext()) {
      part(from, to, 0f, low)
      part(from, to, high, HEIGHT)
      val poster = posters.find { it.first == from }
      if (poster == null) {
        part(from, to, low, high)
        continue
      }
      val (rows, paints) = Poster.all[poster.second]
      val start = corner + way * from + up * low
      mosaic(start, way * Poster.CELL, up * Poster.CELL, rows, paints, inside)
      // Black tape round the edge, which covers the join.
      val out = (inside - start).let { V3(if (way.x == 0f) it.x else 0f, 0f, if (way.x == 0f) 0f else it.z) }.normalized()
      fun tape(a: V3, b: V3) = tube(1, 0.014f, Surface.Rubber, 6) { a + (b - a) * it + out * 0.002f }
      val right = way * Poster.WIDTH
      val top = up * Poster.HEIGHT
      tape(start, start + right)
      tape(start + top, start + top + right)
      tape(start, start + top)
      tape(start + right, start + right + top)
    }
  }

  // ---- The stage ----

  private fun MeshBuilder.stage() {
    openness = { 0.55f + 0.45f * ease(0f, 0.7f, -it.z) }
    wall(
        V3(-HALF, STAGE, 0f), V3(2 * HALF, 0f, 0f), V3(0f, 0f, STAGE_FRONT + 0.02f),
        Surface.Deck, V3(0f, 50f, 0f), 0.22f,
    )
    openness = { 0.35f + 0.65f * ease(0f, STAGE, it.y) }
    wall(
        V3(-HALF, 0f, STAGE_FRONT), V3(2 * HALF, 0f, 0f), V3(0f, STAGE - 0.06f, 0f),
        Surface.Trim, V3(0f, 0.4f, -9f), 0.35f,
    )
    pillow(
        V3(0f, STAGE - 0.03f, STAGE_FRONT - 0.02f), V3(HALF, 0.035f, 0.04f), 0.02f, Surface.SeatFrame, 2,
        Triple(24, 0, 0),
    )
    tube(24, 0.014f, Surface.VioletLight, 6, glow = 0.7f) {
      V3((it * 2 - 1) * (HALF - 0.1f), STAGE - 0.1f, STAGE_FRONT - 0.03f)
    }
    // Monitor wedges, facing the band, low enough to stay under the picture.
    for (x in floatArrayOf(-1.7f, 0f, 1.7f)) wedge(V3(x, STAGE, -2.2f))
    // Leads across the boards.
    openness = { 0.8f }
    fun lead(from: V3, to: V3, wave: Float) =
        tube(18, 0.013f, Surface.Rubber, 5) {
          from + (to - from) * it + V3(0f, STAGE + 0.012f, 0f) + V3(sin(it * 7f) * wave, 0f, cos(it * 5f) * wave * 0.5f)
        }
    lead(V3(3.7f, 0f, -0.9f), V3(1.9f, 0f, -2.0f), 0.16f)
    lead(V3(4.3f, 0f, -0.9f), V3(3.6f, 0f, -1.9f), 0.12f)
    lead(V3(-3.7f, 0f, -2.0f), V3(-1.9f, 0f, -1.9f), 0.14f)
    lead(V3(-1.5f, 0f, -2.0f), V3(1.5f, 0f, -1.7f), 0.1f)
  }

  private fun MeshBuilder.wedge(at: V3) {
    openness = { 0.5f + 0.5f * ease(0f, 0.25f, it.y - STAGE) }
    // Tipped back: the side towards the crowd is the taller one.
    pillow(at + V3(0f, 0.13f, 0f), V3(0.33f, 0.13f, 0.2f), 0.03f, Surface.Trim, 2) {
      val back = ((it.z - at.z) / 0.2f + 1) / 2
      V3(it.x, at.y + (it.y - at.y) * (1f - 0.55f * back), it.z)
    }
  }

  private fun MeshBuilder.band() {
    // Right: a wall of amps with guitars in front. Left: the drums.
    val cab = cab(0.38f, 0.38f, 0.19f)
    for (x in floatArrayOf(3.72f, 4.56f)) {
      add(cab, V3(x, STAGE, -0.42f))
      add(cab, V3(x, STAGE + 0.77f, -0.42f))
    }
    add(head(Surface.PaintRed), V3(3.72f, STAGE + 1.54f, -0.42f))
    add(head(Surface.PaintCream), V3(4.56f, STAGE + 1.54f, -0.42f))
    add(guitar(Surface.PaintRed, Surface.PaintCream, ::curvy), V3(3.75f, STAGE, -1.35f), yaw = 0.25f)
    add(guitar(Surface.PaintPurple, Surface.Rubber, ::spiky), V3(4.5f, STAGE, -1.4f), yaw = 0.35f)
    add(guitar(Surface.PaintBlue, Surface.PaintCream, ::curvy), V3(-5.1f, STAGE, -0.5f), yaw = -0.5f)
    add(drums(), V3(-4.15f, STAGE, -1.05f), yaw = -0.35f)
    mic(V3(3.75f, STAGE, -2.2f), -0.3f)
    mic(V3(-3.75f, STAGE, -2.25f), 0.3f)
    // Speaker towers either side.
    val sub = cab(0.5f, 0.42f, 0.36f)
    val top = cab(0.42f, 0.34f, 0.3f)
    for (side in floatArrayOf(-1f, 1f)) {
      val x = side * 4.75f
      add(sub, V3(x, 0f, STAGE_FRONT - 0.5f), yaw = -side * 0.12f)
      add(sub, V3(x, 0.86f, STAGE_FRONT - 0.5f), yaw = -side * 0.12f)
      add(top, V3(x, 1.72f, STAGE_FRONT - 0.5f), yaw = -side * 0.16f)
      add(top, V3(x, 2.42f, STAGE_FRONT - 0.5f), yaw = -side * 0.2f)
    }
    // Cases by the left wall, covered in stickers.
    crate(V3(-4.95f, 0f, -4.7f), 0.5f, 0.62f, 0.4f, Surface.SeatBlue, 0)
    crate(V3(-5.0f, 0.62f, -4.7f), 0.42f, 0.5f, 0.36f, Surface.Trim, 1)
  }

  /** A speaker cabinet standing on y = 0, its cloth towards the crowd inside a raised edge. */
  private fun cab(x: Float, y: Float, z: Float) =
      MeshBuilder().apply {
        openness = { 0.55f + 0.45f * ease(0f, 0.3f, it.y) }
        pillow(V3(0f, y, 0.01f), V3(x - 0.02f, y - 0.02f, z - 0.04f), 0.01f, Surface.Suede, 1, Triple(2, 2, 0))
        for (side in floatArrayOf(-1f, 1f)) {
          pillow(V3(side * (x - 0.025f), y, 0f), V3(0.03f, y, z), 0.02f, Surface.Trim, 2, Triple(0, 2, 0))
          pillow(V3(0f, y + side * (y - 0.025f), 0f), V3(x, 0.03f, z), 0.02f, Surface.Trim, 2, Triple(2, 0, 0))
        }
        // The cones show as soft swellings in the cloth.
        for (cx in floatArrayOf(-0.46f, 0.46f)) for (cy in floatArrayOf(-0.46f, 0.46f)) {
          val r = min(x, y) * 0.4f
          ball(V3(cx * x, y + cy * y, 0.05f - z), V3(r, r, 0.03f), Surface.Rubber, 7)
        }
      }

  private fun head(paint: Surface) =
      MeshBuilder().apply {
        openness = { 1f }
        pillow(V3(0f, 0.13f, 0f), V3(0.36f, 0.125f, 0.14f), 0.035f, paint, 3, Triple(3, 0, 0))
        pillow(V3(0f, 0.1f, -0.13f), V3(0.31f, 0.045f, 0.025f), 0.012f, Surface.Rubber, 1)
        for (i in 0 until 6) ball(V3(-0.24f + i * 0.08f, 0.1f, -0.158f), V3(0.02f, 0.02f, 0.02f), Surface.Popcorn, 5)
        ball(V3(0.26f, 0.1f, -0.158f), V3(0.016f, 0.016f, 0.012f), Surface.RedLight, 5, glow = 1f)
        tube(8, 0.014f, Surface.Rubber, 6) { V3(-0.1f + 0.2f * it, 0.25f + 0.05f * sin(it * PI.toFloat()), 0f) }
      }

  /** How far a guitar's edge is from its middle at angle [a]: two rounded halves with a waist and horns. */
  private fun curvy(a: Float): Float {
    val low = if (sin(a) < 0) 0.045f * abs(sin(a)) else 0f
    return 0.135f + 0.075f * abs(sin(a)).pow(1.5f) + 0.05f * abs(sin(2 * a)).pow(2f) + low
  }

  private fun spiky(a: Float): Float = 0.1f + 0.2f * abs(sin(2 * a)).pow(3f) + if (sin(a) < 0) 0.03f else 0f

  /** A guitar leaning on its stand, facing the crowd. It has no strings: so thin, they would only glitter. */
  private fun guitar(paint: Surface, plate: Surface, shape: (Float) -> Float) =
      MeshBuilder().apply {
        openness = { 1f }
        val middle = V3(0f, 0.42f, 0f)
        val lean: (V3) -> V3 = { V3(it.x, it.y, it.z + it.y * 0.2f) }
        fun edge(u: Float, v: Float, z: Float): V3 {
          val r = shape(u * TURN) * v
          return lean(middle + V3(cos(u * TURN) * r, sin(u * TURN) * r, z))
        }
        for (face in floatArrayOf(-1f, 1f)) {
          val out = V3(0f, 0.4f, face * 99)
          sheet(48, 1, if (face < 0) plate else paint, facing = out) { u, v -> edge(u, v * 0.52f, face * 0.024f) }
          sheet(48, 2, paint, facing = out) { u, v ->
            val r = 0.52f + 0.48f * v
            edge(u, r, face * (0.024f - 0.008f * v * v))
          }
        }
        sheet(48, 1, paint, around = lean(middle)) { u, v -> edge(u, 1f, -0.016f + 0.032f * v) }
        for (y in floatArrayOf(-0.03f, 0.05f)) {
          pillow(middle + V3(0f, y, -0.03f), V3(0.042f, 0.014f, 0.01f), 0.006f, Surface.Rubber, 1, warp = lean)
        }
        pillow(middle + V3(0f, -0.1f, -0.03f), V3(0.045f, 0.012f, 0.01f), 0.006f, Surface.Popcorn, 1, warp = lean)
        pillow(V3(0f, 0.82f, -0.032f), V3(0.024f, 0.32f, 0.014f), 0.01f, Surface.Wood, 2, Triple(0, 4, 0), warp = lean)
        pillow(V3(0f, 1.21f, -0.03f), V3(0.05f, 0.085f, 0.013f), 0.012f, paint, 2, warp = lean)
        for (side in floatArrayOf(-1f, 1f)) for (i in 0..2) {
          ball(lean(V3(side * 0.06f, 1.16f + i * 0.05f, -0.03f)), V3(0.016f, 0.013f, 0.012f), Surface.Popcorn, 4)
        }
        // The stand: a yoke under the body and three legs.
        tube(2, 0.014f, Surface.Rubber, 6) { V3(0f, 0.62f * it, 0.14f) }
        tube(2, 0.014f, Surface.Rubber, 6) { V3(-0.13f + 0.26f * it, 0.17f, -0.01f) }
        tube(1, 0.014f, Surface.Rubber, 6) { V3(0f, 0.17f, -0.01f + 0.15f * it) }
        for (a in floatArrayOf(-0.9f, 0.9f, PI.toFloat())) {
          tube(1, 0.014f, Surface.Rubber, 6) {
            V3(0f, 0.2f, 0.14f) + V3(sin(a) * 0.24f, -0.19f, -cos(a) * 0.22f) * it
          }
        }
      }

  /** The kit, its bass drum facing the crowd. */
  private fun drums() =
      MeshBuilder().apply {
        openness = { 0.6f + 0.4f * ease(0f, 0.4f, it.y) }
        drum(V3(0f, 0.3f, -0.2f), V3(0f, 0f, -1f), 0.29f, 0.42f, Surface.PaintRed, badge = true)
        drum(V3(-0.2f, 0.74f, -0.12f), V3(0.05f, 0.95f, 0.3f), 0.15f, 0.2f, Surface.PaintRed)
        drum(V3(0.2f, 0.74f, -0.12f), V3(-0.05f, 0.95f, 0.3f), 0.16f, 0.22f, Surface.PaintRed)
        drum(V3(0.56f, 0.42f, 0.2f), V3(0f, 1f, 0.05f), 0.2f, 0.36f, Surface.PaintRed)
        drum(V3(-0.5f, 0.58f, 0.15f), V3(0f, 1f, 0.08f), 0.17f, 0.13f, Surface.PaintCream)
        fun stand(x: Float, z: Float, top: Float) {
          tube(1, 0.014f, Surface.Rubber, 6) { V3(x, top * it, z) }
          for (a in 0..2) {
            tube(1, 0.013f, Surface.Rubber, 5) {
              V3(x, 0.26f * (1 - it), z) + V3(sin(a * TURN / 3), 0f, cos(a * TURN / 3)) * (0.24f * it)
            }
          }
        }
        fun cymbal(x: Float, y: Float, z: Float, r: Float, tip: Float) {
          stand(x, z, y)
          val (right, over) = across(V3(tip, 0.94f, -0.26f).normalized())
          val up = V3(tip, 0.94f, -0.26f).normalized()
          sheet(28, 3, Surface.Popcorn, facing = V3(x, 30f, z)) { u, v ->
            V3(x, y, z) + (right * cos(u * TURN) + over * sin(u * TURN)) * (r * v) + up * (0.035f * (1 - v))
          }
          ball(V3(x, y + 0.04f, z), V3(0.02f, 0.02f, 0.02f), Surface.Rubber, 4)
        }
        cymbal(-0.62f, 1.18f, -0.15f, 0.23f, -0.2f)
        cymbal(0.62f, 1.24f, -0.1f, 0.26f, 0.2f)
        cymbal(-0.78f, 0.86f, 0.2f, 0.17f, 0f)
        stand(-0.5f, 0.15f, 0.54f)
        for (a in 0..2) tube(1, 0.013f, Surface.Rubber, 5) {
          val way = V3(sin(a * 2f + 0.4f), 0f, cos(a * 2f + 0.4f)) * 0.216f
          V3(0.56f, 0.4f * (1 - it), 0.2f) + way
        }
        // The drummer's stool.
        lathe(V3(0f, 0f, 0.62f), listOf(0f to 0.52f, 0.17f to 0.51f, 0.18f to 0.47f, 0.15f to 0.43f, 0f to 0.43f), Surface.Leather, 18)
        stand(0f, 0.62f, 0.44f)
      }

  /** Two directions across [axis]. */
  private fun across(axis: V3): Pair<V3, V3> {
    val right = axis.cross(if (abs(axis.y) > 0.8f) V3(0f, 0f, 1f) else V3(0f, 1f, 0f)).normalized()
    return right to axis.cross(right).normalized()
  }

  /** A drum around [middle], struck on the side [axis] points to. [badge]: a star on that skin. */
  private fun MeshBuilder.drum(
      middle: V3, axis: V3, radius: Float, depth: Float, shell: Surface, badge: Boolean = false,
  ) {
    val way = axis.normalized()
    val (right, over) = across(way)
    fun at(u: Float, r: Float, along: Float) =
        middle + (right * cos(u * TURN) + over * sin(u * TURN)) * r + way * along
    sheet(30, 1, shell, around = middle) { u, v -> at(u, radius, (v - 0.5f) * depth) }
    val front = depth / 2 - 0.006f
    if (badge) {
      // Rings that meet edge to edge, never one over another.
      fun star(u: Float) = radius * (0.36f + 0.24f * (1 - 2 * abs(((u * 5 + 0.25f) % 1f + 1f) % 1f - 0.5f)).pow(1.4f))
      sheet(60, 1, Surface.Rust, facing = middle + way * 99f) { u, v -> at(u, star(u) * v, front) }
      sheet(60, 1, Surface.Linen, facing = middle + way * 99f) { u, v -> at(u, star(u) + (radius * 0.8f - star(u)) * v, front) }
      sheet(60, 1, Surface.Teal, facing = middle + way * 99f) { u, v -> at(u, radius * (0.8f + 0.18f * v), front) }
    } else {
      sheet(24, 1, Surface.Linen, facing = middle + way * 99f) { u, v -> at(u, radius * 0.98f * v, front) }
    }
    for (end in floatArrayOf(-1f, 1f)) tube(30, 0.013f, Surface.Popcorn, 6) { at(it, radius, end * depth / 2) }
  }

  /** A microphone on a stand with a boom, [turn]ed towards the middle. */
  private fun MeshBuilder.mic(at: V3, turn: Float) {
    openness = { 1f }
    lathe(at, listOf(0.15f to 0f, 0.15f to 0.02f, 0.02f to 0.04f), Surface.Rubber, 18)
    tube(2, 0.013f, Surface.SeatFrame, 7) { at + V3(0f, 1.32f * it, 0f) }
    val top = at + V3(0f, 1.3f, 0f)
    val way = V3(sin(turn), 0.55f, cos(turn)).normalized()
    tube(2, 0.012f, Surface.SeatFrame, 7) { top + way * (-0.12f + 0.34f * it) }
    val end = top + way * 0.22f
    tube(2, 0.02f, Surface.Rubber, 8) { end + V3(0f, 0.03f, 0f) + way * (0.13f * it) }
    ball(end + V3(0f, 0.03f, 0f) + way * 0.15f, V3(0.034f, 0.034f, 0.034f), Surface.Concrete, 7)
  }

  /** A case on its feet at [at], [x] by [y] by [z] (half, whole, half), its front covered in stickers. */
  private fun MeshBuilder.crate(at: V3, x: Float, y: Float, z: Float, paint: Surface, art: Int) {
    openness = { 0.5f + 0.5f * ease(0f, 0.4f, it.y) }
    val middle = at + V3(0f, y / 2, 0f)
    // The stickers face the room: this side is the one towards +X.
    for (side in floatArrayOf(-1f, 1f)) {
      wall(
          at + V3(-x, 0f, side * z), V3(2 * x, 0f, 0f), V3(0f, y, 0f), paint, middle + V3(0f, 0f, side * 9), 0.5f)
    }
    wall(at + V3(-x, 0f, -z), V3(0f, 0f, 2 * z), V3(0f, y, 0f), paint, middle + V3(-9f, 0f, 0f), 0.5f)
    wall(at + V3(-x, y, -z), V3(2 * x, 0f, 0f), V3(0f, 0f, 2 * z), paint, middle + V3(0f, 9f, 0f), 0.3f)
    val rows = Poster.stickers[art]
    mosaic(
        at + V3(x, 0f, -z), V3(0f, 0f, 2 * z / rows[0].length), V3(0f, y / rows.size, 0f), rows,
        Poster.stickerPaints + ('.' to paint), middle + V3(9f, 0f, 0f),
    )
    for (sx in floatArrayOf(-1f, 1f)) for (sz in floatArrayOf(-1f, 1f)) {
      tube(1, 0.016f, Surface.Concrete, 6) { at + V3(sx * x, y * it, sz * z) }
      for (h in floatArrayOf(0f, y)) ball(at + V3(sx * x, h, sz * z), V3(0.032f, 0.032f, 0.032f), Surface.Concrete, 5)
    }
    for (h in floatArrayOf(0.004f, y)) for (s in floatArrayOf(-1f, 1f)) {
      tube(1, 0.016f, Surface.Concrete, 6) { at + V3((it * 2 - 1) * x, h, s * z) }
      tube(1, 0.016f, Surface.Concrete, 6) { at + V3(s * x, h, (it * 2 - 1) * z) }
    }
  }

  // ---- The lights ----

  private fun MeshBuilder.rig(lamps: MutableList<Lamp>) {
    openness = { 1f }
    truss(-2.95f, 5.2f)
    truss(-6.9f, 4.4f)
    // Over the stage: every can has the colour of the pool it makes on the boards.
    val row =
        listOf(
            Triple(-4.6f, Surface.VioletLight, VIOLET), Triple(-3.6f, Surface.BlueLight, BLUE),
            Triple(-2.5f, Surface.VioletLight, VIOLET), Triple(-1.25f, Surface.WarmLight, AMBER),
            Triple(1.25f, Surface.WarmLight, AMBER), Triple(2.5f, Surface.RedLight, PINK),
            Triple(3.6f, Surface.RedLight, PINK), Triple(4.6f, Surface.WarmLight, AMBER),
        )
    for ((x, lens, colour) in row) {
      can(V3(x, 3.98f, -2.95f), V3(-x * 0.03f, -0.75f, 0.6f), lens)
      lamps += Lamp(V3(x * 0.97f, STAGE + 1.05f, -1.45f), colour * 1.5f, 0.75f)
    }
    // On the brick either side of the screen: cool behind the drums, hot behind the amps.
    lamps += Lamp(V3(-4.3f, 2.9f, -0.75f), BLUE * 2.6f, 0.95f)
    lamps += Lamp(V3(-5.1f, 1.3f, -0.6f), VIOLET * 1.6f, 0.6f)
    lamps += Lamp(V3(4.3f, 3.1f, -0.75f), PINK * 2.4f, 0.95f)
    lamps += Lamp(V3(5.2f, 1.5f, -0.9f), AMBER * 1.3f, 0.6f)
    // Washing the crowd from the second truss.
    for ((x, lens, colour) in
        listOf(
            Triple(-3.4f, Surface.VioletLight, VIOLET), Triple(-1.1f, Surface.RedLight, PINK),
            Triple(1.1f, Surface.BlueLight, BLUE), Triple(3.4f, Surface.VioletLight, VIOLET),
        )) {
      can(V3(x, 3.98f, -6.9f), V3(0.05f * x, -0.8f, 0.5f), lens)
      lamps += Lamp(V3(x, 1.7f, -5.9f), colour * 0.75f, 1.1f)
    }
    // A dim warm wash, so the back of the room can be made out.
    for (z in floatArrayOf(-4.6f, -8f, -11.4f)) lamps += Lamp(V3(0f, 3.5f, z), AMBER * 0.4f, 1.7f)
  }

  /** A lighting truss across the room at [z], [half] metres to each side. Matt, so it doesn't glitter. */
  private fun MeshBuilder.truss(z: Float, half: Float) {
    val y = 4.12f
    val size = 0.13f
    for (dy in floatArrayOf(-size, size)) for (dz in floatArrayOf(-size, size)) {
      tube(10, 0.024f, Surface.Suede, 7) { V3((it * 2 - 1) * half, y + dy, z + dz) }
    }
    val bays = (half * 2 / 0.42f).toInt()
    val wide = half * 2 / bays
    for (i in 0 until bays) {
      val up = if (i % 2 == 0) 1f else -1f
      val x = -half + i * wide
      for (dz in floatArrayOf(-size, size)) {
        tube(1, 0.014f, Surface.Suede, 5) { V3(x + wide * it, y + size * up * (1 - 2 * it), z + dz) }
      }
    }
    for (side in floatArrayOf(-1f, 1f)) {
      tube(1, 0.016f, Surface.Rubber, 5) { V3(side * half * 0.7f, y + (HEIGHT - y) * it, z) }
    }
  }

  /** A lamp in a can hanging at [at], pointing along [aim]. */
  private fun MeshBuilder.can(at: V3, aim: V3, lens: Surface) {
    val way = aim.normalized()
    val middle = at + V3(0f, -0.07f, 0f)
    tube(1, 0.075f, Surface.Trim, 14) { middle + way * (-0.1f + 0.22f * it) }
    ball(middle - way * 0.1f, V3(0.074f, 0.074f, 0.074f), Surface.Trim, 7)
    // The glass is a dome on the can's rim: a ball inside it would lie right under the metal.
    val (right, over) = across(way)
    val rim = middle + way * 0.12f
    sheet(14, 4, lens, facing = rim + way * 99f, glow = 1.1f) { u, v ->
      rim + (right * cos(u * TURN) + over * sin(u * TURN)) * (0.075f * v) + way * (0.045f * (1 - v * v))
    }
    tube(1, 0.013f, Surface.Rubber, 5) { at + V3(0f, 0.05f - 0.08f * it, 0f) }
  }

  // ---- Where people stand ----

  private fun MeshBuilder.crowd() {
    ledge(BARRIER, 3f, solid = true)
    ledge(RAIL, 3.05f, solid = false)
    for (spot in spots) if (spot.kind == Kind.Table) table(spot.at + V3(0f, 0f, 0.52f))
    val stool = stool()
    for ((x, z) in listOf(-3.3f to -6.0f, -5.05f to -8.0f, COUNTER_X - 0.62f to -6.6f, COUNTER_X - 0.62f to -8.0f, COUNTER_X - 0.62f to -9.4f)) {
      add(stool, V3(x, 0f, z))
    }
  }

  /** A crowd barrier at [z] with a ledge for drinks: closed at the stage, open rails further back. */
  private fun MeshBuilder.ledge(z: Float, half: Float, solid: Boolean) {
    openness = { 0.45f + 0.55f * ease(0f, 0.8f, it.y) }
    pillow(
        V3(0f, LEDGE - 0.025f, z), V3(half, 0.025f, 0.15f), 0.018f, Surface.SeatFrame, 2, Triple(20, 0, 1))
    val posts = 5
    for (i in 0..posts) {
      val x = (i * 2f / posts - 1) * (half - 0.05f)
      tube(1, 0.026f, Surface.Suede, 8) { V3(x, (LEDGE - 0.04f) * it, z) }
      tube(1, 0.022f, Surface.Suede, 6) { V3(x, 0.03f + 0.72f * it, z + 0.5f * (1 - it)) }
      pillow(V3(x, 0.02f, z + 0.18f), V3(0.045f, 0.02f, 0.36f), 0.012f, Surface.Rubber, 1)
    }
    if (solid) {
      // One sheet, with the club's name let into it, a word between each pair of posts.
      val bay = 28
      val cell = 2 * (half - 0.05f) / posts / bay
      val rows = List(3) { words(listOf("LOOSE", "WIRE", "LIVE")[it]) }.let { all ->
        all[0].indices.map { r -> all.joinToString("") { it[r].padStart((bay + it[r].length) / 2, '.').padEnd(bay, '.') } }
      }
      val wide = rows[0].length * cell / 2
      val low = 0.42f
      val high = low + rows.size * cell
      val end = half - 0.08f
      fun panel(x0: Float, x1: Float, y0: Float, y1: Float) =
          wall(V3(x0, y0, z), V3(x1 - x0, 0f, 0f), V3(0f, y1 - y0, 0f), Surface.Trim, V3(0f, 0.6f, z - 9f), 0.3f)
      for ((x0, x1) in listOf(-end to -wide, -wide to wide, wide to end)) {
        panel(x0, x1, 0.12f, low)
        panel(x0, x1, high, 0.9f)
        if (x0 != -wide) panel(x0, x1, low, high)
      }
      mosaic(
          V3(-wide, low, z), V3(cell, 0f, 0f), V3(0f, cell, 0f), rows,
          mapOf('#' to Surface.Linen, '.' to Surface.Trim), V3(0f, 0.6f, z - 9f))
    } else {
      for (y in floatArrayOf(0.35f, 0.66f)) {
        tube(12, 0.02f, Surface.Suede, 7) { V3((it * 2 - 1) * (half - 0.05f), y, z) }
      }
    }
  }

  private fun MeshBuilder.table(at: V3) {
    openness = { 0.45f + 0.55f * ease(0f, 0.8f, it.y) }
    pillow(at + V3(0f, TABLE - 0.02f, 0f), V3(0.68f, 0.02f, 0.22f), 0.018f, Surface.Wood, 3, Triple(6, 0, 1))
    for (side in floatArrayOf(-1f, 1f)) {
      tube(1, 0.028f, Surface.Rubber, 10) { at + V3(side * 0.42f, (TABLE - 0.03f) * it, 0f) }
      pillow(at + V3(side * 0.42f, 0.015f, 0f), V3(0.05f, 0.015f, 0.22f), 0.012f, Surface.Rubber, 1)
    }
  }

  private fun stool() =
      MeshBuilder().apply {
        openness = { 0.5f + 0.5f * ease(0f, 0.7f, it.y) }
        lathe(V3(0f, 0f, 0f), listOf(0f to 0.77f, 0.15f to 0.765f, 0.175f to 0.74f, 0.165f to 0.7f, 0f to 0.7f), Surface.Curtain, 20)
        for (i in 0..3) {
          val way = V3(cos(i * TURN / 4 + 0.78f), 0f, sin(i * TURN / 4 + 0.78f))
          tube(1, 0.014f, Surface.Rubber, 6) { way * (0.21f - 0.1f * it) + V3(0f, 0.7f * it, 0f) }
        }
        tube(20, 0.011f, Surface.Rubber, 5) { V3(cos(it * TURN) * 0.175f, 0.25f, sin(it * TURN) * 0.175f) }
      }

  // ---- The bar ----

  private fun MeshBuilder.bar(lamps: MutableList<Lamp>) {
    val near = -5.1f
    val far = -9.9f
    val middle = (near + far) / 2
    val half = (near - far) / 2
    openness = { 0.45f + 0.55f * ease(0f, 0.9f, it.y) }
    pillow(
        V3(COUNTER_X, COUNTER - 0.03f, middle), V3(0.32f, 0.03f, half), 0.026f, Surface.Wood, 3, Triple(1, 0, 16))
    pillow(
        V3(COUNTER_X + 0.05f, (COUNTER - 0.06f) / 2, middle), V3(0.22f, (COUNTER - 0.06f) / 2, half - 0.06f), 0.02f,
        Surface.Teal, 1, Triple(0, 3, 16))
    for (i in 0..8) {
      val z = near - 0.12f - i * (2 * half - 0.24f) / 8
      pillow(V3(COUNTER_X - 0.18f, 0.5f, z), V3(0.02f, 0.47f, 0.035f), 0.012f, Surface.Wood, 1, Triple(0, 3, 0))
    }
    tube(16, 0.022f, Surface.Popcorn, 8) { V3(COUNTER_X - 0.3f, 0.2f, near - 0.1f + (far - near + 0.2f) * it) }
    tube(16, 0.012f, Surface.WarmLight, 6, glow = 0.8f) {
      V3(COUNTER_X - 0.2f, COUNTER - 0.075f, near - 0.05f + (far - near + 0.1f) * it)
    }
    // Taps, past the last spot.
    for (i in 0..2) {
      val at = V3(COUNTER_X + 0.05f, COUNTER, far + 0.35f + i * 0.17f)
      tube(1, 0.024f, Surface.Popcorn, 9) { at + V3(0f, 0.25f * it, 0f) }
      tube(1, 0.016f, Surface.Popcorn, 7) { at + V3(0.12f * it, 0.22f, 0f) }
      pillow(
          at + V3(0f, 0.36f, 0f), V3(0.026f, 0.1f, 0.026f), 0.02f,
          listOf(Surface.PaintRed, Surface.PaintBlue, Surface.Leaf)[i], 2)
    }
    // Shelves of bottles against the wall, lit from under each one.
    openness = { 0.9f }
    val glass = listOf(Surface.Leaf, Surface.Rust, Surface.Teal, Surface.Popcorn, Surface.Tomato, Surface.PaintPurple)
    val bottles = glass.map(::bottle)
    for ((s, y) in listOf(1.25f, 1.7f, 2.15f).withIndex()) {
      pillow(V3(HALF - 0.17f, y - 0.02f, middle), V3(0.16f, 0.02f, half - 0.3f), 0.01f, Surface.Wood, 1, Triple(0, 0, 14))
      tube(14, 0.01f, Surface.WarmLight, 6, glow = 0.9f) {
        V3(HALF - 0.32f, y - 0.05f, near - 0.35f + (far - near + 0.7f) * it)
      }
      for (i in 0 until 15) {
        val pick = (i * 7 + s * 5) % 11
        if (pick == 3) continue
        add(bottles[(i * 5 + s * 3 + i / 4) % bottles.size], V3(HALF - 0.17f - 0.02f * (pick % 3), y, near - 0.5f - i * 0.275f))
      }
    }
    pillow(
        V3(HALF - 0.24f, 0.48f, middle), V3(0.23f, 0.48f, half - 0.3f), 0.02f, Surface.Trim, 1, Triple(0, 2, 12))
    for (z in floatArrayOf(-5.9f, -7.5f, -9.1f)) {
      lamps += Lamp(V3(HALF - 0.75f, 1.75f, z), AMBER * 1.5f, 0.75f)
      // Shades hang over the counter.
      val at = V3(COUNTER_X + 0.05f, 2.72f, z - 0.1f)
      tube(1, 0.009f, Surface.Rubber, 5) { at + V3(0f, 0.2f + (HEIGHT - 2.92f) * it, 0f) }
      lathe(at, listOf(0.17f to 0f, 0.13f to 0.1f, 0.05f to 0.19f, 0f to 0.21f), Surface.Tomato, 20)
      ball(at + V3(0f, 0.045f, 0f), V3(0.055f, 0.055f, 0.055f), Surface.WarmLight, 7, glow = 1f)
      lamps += Lamp(at - V3(0f, 0.35f, 0f), AMBER * 1.5f, 0.6f)
    }
  }

  private fun bottle(paint: Surface) =
      MeshBuilder().apply {
        openness = { 1f }
        lathe(
            V3(0f, 0f, 0f), listOf(0.042f to 0f, 0.042f to 0.17f, 0.016f to 0.23f, 0.016f to 0.29f), paint, 10)
        lathe(V3(0f, 0.29f, 0f), listOf(0.018f to 0f, 0.018f to 0.025f, 0f to 0.025f), Surface.Rubber, 8)
      }

  // ---- The mixing desk ----

  private fun MeshBuilder.desk(lamps: MutableList<Lamp>) {
    openness = { 0.6f + 0.4f * ease(0f, 0.5f, it.y) }
    val front = DESK + 0.75f
    wall(V3(-2f, RISER, BACK), V3(4f, 0f, 0f), V3(0f, 0f, front - BACK), Surface.Carpet, V3(0f, 50f, 0f), 0.3f)
    wall(V3(-2f, 0f, front), V3(4f, 0f, 0f), V3(0f, RISER, 0f), Surface.Trim, V3(0f, 0.1f, 9f), 0.4f)
    for (side in floatArrayOf(-1f, 1f)) {
      wall(
          V3(side * 2f, 0f, BACK), V3(0f, 0f, front - BACK), V3(0f, RISER, 0f), Surface.Trim,
          V3(side * 99, 0.1f, DESK), 0.4f)
    }
    // An armrest along the near side, then the controls sloping up to a hood.
    val base = V3(0f, RISER, DESK)
    openness = { 0.75f + 0.25f * ease(0.6f, 1.1f, it.y) }
    pillow(base + V3(0f, 0.92f, -0.31f), V3(1.3f, 0.04f, 0.11f), 0.03f, Surface.Leather, 3, Triple(8, 0, 0))
    pillow(base + V3(0f, 0.86f, 0.08f), V3(1.3f, 0.08f, 0.3f), 0.02f, Surface.Trim, 2, Triple(8, 0, 2)) {
      it + V3(0f, max(0f, it.z - base.z + 0.22f) * 0.16f, 0f)
    }
    pillow(base + V3(0f, 1.05f, 0.44f), V3(1.3f, 0.18f, 0.06f), 0.03f, Surface.Trim, 2, Triple(8, 0, 0))
    for (side in floatArrayOf(-1f, 1f)) {
      pillow(base + V3(side * 1.33f, 0.52f, 0.05f), V3(0.045f, 0.54f, 0.46f), 0.03f, Surface.Wood, 2, Triple(0, 2, 2))
    }
    fun top(z: Float) = 0.94f + max(0f, z + 0.22f) * 0.16f
    // Few and chunky: a real desk's hundreds of tiny knobs would only shimmer.
    val caps = listOf(Surface.PaintRed, Surface.Popcorn, Surface.PaintBlue, Surface.PlateWhite)
    for (i in 0 until 16) {
      val x = -1.17f + i * 0.156f
      for (r in 0..2) {
        val z = 0.08f + r * 0.1f
        ball(base + V3(x, top(z) + 0.008f, z), V3(0.02f, 0.022f, 0.02f), caps[(i / 4 + r) % 4], 5)
      }
      val slide = -0.13f + 0.1f * abs(sin(i * 1.9f))
      pillow(base + V3(x, top(slide) + 0.012f, slide), V3(0.02f, 0.014f, 0.028f), 0.008f, Surface.PlateWhite, 1)
      val loud = 1 + (i * 5 % 4)
      for (k in 0 until loud) {
        pillow(
            base + V3(x, 1.07f + k * 0.042f, 0.374f), V3(0.03f, 0.014f, 0.018f), 0.006f,
            if (k == 3) Surface.RedLight else Surface.GreenLight, 1, glow = 0.45f)
      }
    }
    // A little lamp on a bent neck at each end.
    for (side in floatArrayOf(-1f, 1f)) {
      val at = base + V3(side * 1.18f, 1.22f, 0.44f)
      tube(8, 0.009f, Surface.Rubber, 6) { at + V3(-side * 0.08f * it, 0.2f * sin(it * 2.2f), -0.22f * it) }
      ball(at + V3(-side * 0.08f, 0.15f, -0.23f), V3(0.028f, 0.022f, 0.028f), Surface.WarmLight, 6, glow = 0.9f)
      lamps += Lamp(at + V3(-side * 0.1f, 0.12f, -0.26f), AMBER * 1.2f, 0.3f)
    }
    // Racks beside it.
    for (side in floatArrayOf(-1f, 1f)) {
      val at = V3(side * 1.7f, RISER, DESK - 0.2f)
      pillow(at + V3(0f, 0.55f, 0f), V3(0.24f, 0.55f, 0.28f), 0.02f, Surface.Trim, 2, Triple(0, 3, 0))
      for (k in 0..4) {
        val y = 0.2f + k * 0.18f
        pillow(at + V3(0f, y, -0.285f), V3(0.2f, 0.07f, 0.012f), 0.01f, Surface.SeatFrame, 1)
        ball(at + V3(0.14f, y, -0.3f), V3(0.014f, 0.014f, 0.01f), if (k % 2 == 0) Surface.GreenLight else Surface.WarmLight, 5, 0.9f)
      }
    }
    lamps += Lamp(V3(0f, 2.4f, DESK - 0.4f), GREEN * 0.35f, 0.9f)
  }

  // ---- Signs ----

  private fun MeshBuilder.signs(lamps: MutableList<Lamp>) {
    openness = { 1f }
    // Over the left wall's posters and over the bar.
    neon("LOOSE WIRE", V3(-HALF + 0.09f, 2.72f, -9.35f), V3(0f, 0f, 1f), 0.6f, Surface.RedLight)
    bolt(V3(-HALF + 0.09f, 2.62f, -4.6f), V3(0f, 0f, 1f), 0.8f, Surface.WarmLight)
    for (z in floatArrayOf(-8.6f, -7f, -5.4f)) lamps += Lamp(V3(-HALF + 0.55f, 3f, z), PINK * 1.4f, 0.6f)
    neon("NO REQUESTS", V3(HALF - 0.09f, 3.28f, -5.55f), V3(0f, 0f, -1f), 0.46f, Surface.BlueLight)
    for (z in floatArrayOf(-6.4f, -8.3f)) lamps += Lamp(V3(HALF - 0.5f, 3.1f, z), BLUE * 1.1f, 0.55f)
  }

  /** Glass tubing that spells [text], from [at] along [way], [size] high. */
  private fun MeshBuilder.neon(text: String, at: V3, way: V3, size: Float, colour: Surface) {
    var x = 0f
    for (letter in text) {
      if (letter == ' ') {
        x += 0.5f * size
        continue
      }
      for (stroke in Strokes.of(letter)) line(stroke.map { (u, v) -> at + way * (x + u * size) + V3(0f, v * size, 0f) }, colour)
      x += (if (letter == 'I') 0.28f else if (letter == 'W') 0.92f else 0.76f) * size
    }
  }

  private fun MeshBuilder.bolt(at: V3, way: V3, size: Float, colour: Surface) =
      line(
          listOf(0.42f to 1f, 0.1f to 0.45f, 0.34f to 0.45f, 0.2f to 0f, 0.62f to 0.6f, 0.38f to 0.6f, 0.6f to 1f, 0.42f to 1f)
              .map { (u, v) -> at + way * (u * size) + V3(0f, v * size, 0f) },
          colour)

  private fun MeshBuilder.line(points: List<V3>, colour: Surface) {
    // (A piece each: one tube bent sharply at a corner would be pinched flat there.)
    for ((from, to) in points.zipWithNext()) tube(1, 0.02f, colour, 7, glow = 1.2f) { from + (to - from) * it }
    for (bend in points.subList(1, points.size - 1)) ball(bend, V3(0.02f, 0.02f, 0.02f), colour, 4, glow = 1.2f)
    for (end in listOf(points.first(), points.last())) ball(end, V3(0.02f, 0.02f, 0.02f), Surface.Rubber, 4)
  }

  /**
   * A picture made of squares that meet edge to edge: [rows] from the top down, each letter one of
   * [paints], from [corner] at the bottom left, one square [across] and one [up].
   */
  private fun MeshBuilder.mosaic(
      corner: V3, across: V3, up: V3, rows: List<String>, paints: Map<Char, Surface>, facing: V3, glow: Float = 0f,
  ) {
    for ((r, row) in rows.withIndex()) for ((c, letter) in row.withIndex()) {
      val paint = paints.getValue(letter)
      val at = corner + across * c.toFloat() + up * (rows.size - 1f - r)
      sheet(1, 1, paint, facing, glow = if (letter == '.') 0f else glow) { u, v -> at + across * u + up * v }
    }
  }

  private fun words(text: String) = PixelFont.rows(text).map { it.replace(' ', '.') }.let { rows ->
    listOf(".".repeat(rows[0].length)) + rows + ".".repeat(rows[0].length)
  }

  private fun min(a: Float, b: Float) = kotlin.math.min(a, b)
}

/** Letters as strokes of glass tube, 1 high. */
private object Strokes {
  private val round = (0..12).map { i -> 0.3f + 0.28f * cos(i * TURN / 12) to 0.5f + 0.5f * sin(i * TURN / 12) }

  fun of(letter: Char): List<List<Pair<Float, Float>>> =
      when (letter) {
        'L' -> listOf(listOf(0.05f to 1f, 0.05f to 0f, 0.55f to 0f))
        'O' -> listOf(round)
        'Q' -> listOf(round, listOf(0.36f to 0.25f, 0.62f to -0.06f))
        'S' -> listOf(
            listOf(
                0.55f to 0.85f, 0.42f to 0.98f, 0.2f to 0.98f, 0.06f to 0.85f, 0.06f to 0.67f, 0.18f to 0.55f,
                0.42f to 0.46f, 0.55f to 0.33f, 0.55f to 0.15f, 0.42f to 0.02f, 0.18f to 0.02f, 0.04f to 0.15f))
        'E' -> listOf(listOf(0.55f to 1f, 0.05f to 1f, 0.05f to 0f, 0.55f to 0f), listOf(0.05f to 0.52f, 0.45f to 0.52f))
        'W' -> listOf(listOf(0f to 1f, 0.2f to 0f, 0.38f to 0.7f, 0.56f to 0f, 0.76f to 1f))
        'I' -> listOf(listOf(0.08f to 1f, 0.08f to 0f))
        'R' -> listOf(
            listOf(0.05f to 0f, 0.05f to 1f, 0.38f to 1f, 0.53f to 0.88f, 0.53f to 0.64f, 0.38f to 0.5f, 0.05f to 0.5f),
            listOf(0.3f to 0.5f, 0.56f to 0f))
        'N' -> listOf(listOf(0.05f to 0f, 0.05f to 1f, 0.55f to 0f, 0.55f to 1f))
        'U' -> listOf(listOf(0.05f to 1f, 0.05f to 0.2f, 0.18f to 0.02f, 0.42f to 0.02f, 0.55f to 0.2f, 0.55f to 1f))
        'T' -> listOf(listOf(0f to 1f, 0.6f to 1f), listOf(0.3f to 1f, 0.3f to 0f))
        else -> emptyList()
      }
}

/** Letters three squares wide and five high. */
private object PixelFont {
  private val letters =
      mapOf(
          'A' to "### # # ### # # # #", 'B' to "##  # # ##  # # ## ", 'C' to "### #   #   #   ###",
          'D' to "##  # # # # # # ## ", 'E' to "### #   ##  #   ###", 'F' to "### #   ##  #   #  ",
          'G' to "### #   # # # # ###", 'H' to "# # # # ### # # # #", 'I' to "###  #   #   #  ###",
          'K' to "# # # # ##  # # # #", 'L' to "#   #   #   #   ###", 'M' to "# # ### ### # # # #",
          'N' to "### # # # # # # # #", 'O' to "### # # # # # # ###", 'P' to "### # # ### #   #  ",
          'R' to "##  # # ##  # # # #", 'S' to "### #   ###   # ###", 'T' to "###  #   #   #   # ",
          'U' to "# # # # # # # # ###", 'V' to "# # # # # # # #  # ", 'X' to "# # # #  #  # # # #",
          'Y' to "# # # #  #   #   # ",
      )

  /** W needs more room, or it looks like an H. */
  private val WIDE = listOf("#   #", "#   #", "# # #", "# # #", " # # ")

  /** Five rows of '#' and spaces. */
  fun rows(text: String): List<String> =
      List(5) { row ->
        text.map { if (it == 'W') WIDE[row] else letters.getValue(it).padEnd(19).substring(row * 4, row * 4 + 3) }.joinToString(" ")
      }
}

/** Posters for bands that don't exist, as squares of colour. */
private object Poster {
  const val CELL = 0.026f
  private const val COLUMNS = 27
  private const val ROWS = 35
  const val WIDTH = CELL * COLUMNS
  const val HEIGHT = CELL * ROWS

  private fun art(first: String, second: String, picture: (x: Float, y: Float) -> Char): List<String> {
    val grid = Array(ROWS) { r -> CharArray(COLUMNS) { c -> picture(c - 13f, r - 20f) } }
    fun write(text: String, top: Int) {
      val rows = PixelFont.rows(text)
      val left = (COLUMNS - rows[0].length) / 2
      for (r in -1..5) for (c in 0 until COLUMNS) grid[top + r][c] = 'k'
      for (r in 0 until 5) for ((c, dot) in rows[r].withIndex()) if (dot == '#') grid[top + r][left + c] = 'w'
    }
    write(first, 1)
    write(second, 7)
    // Small print that can't be read, and corners scuffed down to the paper.
    for (c in 3 until COLUMNS - 3) {
      if (c * 7 % 5 != 0) grid[ROWS - 3][c] = 'k'
      if (c in 7..19 && c * 3 % 4 != 0) grid[ROWS - 5][c] = 'k'
    }
    for ((r, c) in listOf(ROWS - 1 to 0, ROWS - 1 to 1, ROWS - 2 to 0, 0 to COLUMNS - 1, 14 to 26, 15 to 26, 15 to 25)) grid[r][c] = 'p'
    return grid.map { String(it) }
  }

  private fun paints(a: Surface, b: Surface, c: Surface) =
      mapOf('a' to a, 'b' to b, 'c' to c, 'k' to Surface.Rubber, 'w' to Surface.PlateWhite, 'p' to Surface.Linen)

  private fun rays(x: Float, y: Float): Boolean = sin(kotlin.math.atan2(y, x) * 8) > 0

  val all: List<Pair<List<String>, Map<Char, Surface>>> by lazy {
    listOf(
        art("VOLT", "GOATS") { x, y ->
          // A goat's head with lightning for horns.
          val face = abs(x) < 4.5f - max(0f, y - 1) * 0.4f && y in -2f..8f
          val horn = y in -7f..-1f && abs(abs(x) - (4f + (if (y < -4) 2f else 0f) - (y + 4) * 0.3f)) < 1.2f
          val eye = abs(abs(x) - 2f) < 0.8f && y == 1f
          if (eye) 'k' else if (face) 'w' else if (horn) 'c' else if (rays(x, y)) 'a' else 'b'
        } to paints(Surface.Teal, Surface.SeatBlue, Surface.Popcorn),
        art("TIN", "COMET") { x, y ->
          val head = hypot(x + 4, y - 3) < 4.2f
          val tail = x > -4 && abs((y - 3) + (x + 4) * 0.62f) < 3.4f - (x + 4) * 0.12f
          if (head) 'c' else if (tail) (if ((x + y).toInt() % 3 == 0) 'c' else 'b') else if ((x * 5 + y * 11).toInt() % 17 == 0) 'w' else 'a'
        } to paints(Surface.SeatBlue, Surface.Rust, Surface.Popcorn),
        art("GRAVEL", "CHOIR") { x, y ->
          // Mouths wide open.
          val row = kotlin.math.floor((y + 8) / 8f)
          val cx = ((x + 13.5f) % 9f) - 4.5f
          val cy = (y + 8) - row * 8f - 4f
          val d = hypot(cx * 1.1f, cy)
          if (d < 1.9f) 'k' else if (d < 3.4f) 'c' else if (row.toInt() % 2 == 0) 'a' else 'b'
        } to paints(Surface.Leaf, Surface.Teal, Surface.Tomato),
        art("BIG", "TOASTER") { x, y ->
          val box = abs(x) < 8 && y in 0f..8f
          val bread = abs(abs(x) - 3.5f) < 2.6f && y in -5f..-1f
          val slot = abs(x) < 7 && y == 0f
          if (slot) 'k' else if (box) 'w' else if (bread) 'c' else if (rays(x, y)) 'a' else 'b'
        } to paints(Surface.Tomato, Surface.Rust, Surface.Popcorn),
        art("SOCK", "RIOT") { x, y ->
          val leg = x in -4f..2f && y in -6f..5f
          val foot = x in -4f..8f && y in 3f..8f
          val band = leg && y.toInt() in listOf(-5, -3)
          if (band) 'c' else if (leg || foot) 'w' else if ((x + y + 40).toInt() / 3 % 2 == 0) 'a' else 'b'
        } to paints(Surface.PaintPurple, Surface.Curtain, Surface.Tomato),
        art("NINE", "BINS") { x, y ->
          val cx = ((x + 13.5f) % 9f) - 4.5f
          val cy = ((y + 9.5f) % 6f)
          if (abs(cx) < 2.6f && cy in 1f..1.9f) 'k' else if (abs(cx) < 2.1f && cy in 2f..5f) 'c' else if (y < 0) 'a' else 'b'
        } to paints(Surface.Popcorn, Surface.Rust, Surface.Teal),
        art("OPEN", "MIC") { x, y ->
          val ball = hypot(x, y + 2) < 4.6f
          val stem = abs(x) < 2.4f - y * 0.08f && y in 2f..10f
          if (ball) (if ((x + y).toInt() % 2 == 0) 'k' else 'w') else if (stem) 'k' else if (rays(x, y)) 'a' else 'b'
        } to paints(Surface.Popcorn, Surface.Rust, Surface.Teal),
    )
  }

  val stickerPaints =
      mapOf(
          'r' to Surface.Tomato, 'y' to Surface.Popcorn, 'w' to Surface.PlateWhite, 'k' to Surface.Rubber,
          't' to Surface.Teal, 'o' to Surface.Rust,
      )

  /** The fronts of the cases. */
  val stickers =
      listOf(
          listOf(
              "................",
              "..yyyyy...rrrr..",
              ".yykykyy..rwwr..",
              ".yyyyyyy..rwwr..",
              ".ykyyyky..rrrr..",
              ".yykkkyy........",
              "..yyyyy..ttttt..",
              ".........tkkkt..",
              "..wwwww..ttttt..",
              "..wkwkw.........",
              "..wwwww...oo....",
              "...........oo...",
              ),
          listOf(
              "................",
              "....y.....www...",
              "...yy....wrrrw..",
              "..yyyy...wrwrw..",
              "....yy...wrrrw..",
              "....y.....www...",
              "................",
              "..tttttttt......",
              "..twtwtwtt..oo..",
              "..tttttttt..oo..",
              "................",
          ),
      )
}
