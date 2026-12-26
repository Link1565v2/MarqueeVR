package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private val LAMPLIGHT = V3(1f, 0.70f, 0.42f)
private const val TURN = 2 * PI.toFloat()

/**
 * An ordinary, roomy living room in the evening: a couch with a chaise and two armchairs round a
 * 100-inch television, a garden behind the big window, and the dining table and kitchen beyond.
 */
object LivingRoom :
    Venue(1.22f, -0.17f, TV_WIDTH, TV_WIDTH * 9 / 16, menuLift = 0.2f) {
  private const val LEFT = -3.6f
  /** Where the wall beside the television ends, and the room opens to the dining table. */
  private const val RIGHT = 3.7f
  private const val CORNER = -1.4f
  private const val FAR = 7.4f
  private const val BACK = -7.9f
  private const val HEIGHT = 2.7f

  private const val WINDOW_NEAR = -1.2f
  private const val WINDOW_FAR = -4.4f
  private const val WINDOW_TOP = 2.32f

  /** Where the cupboards along the back begin. They reach into the wall, well clear of its face. */
  private const val KITCHEN = 0.05f

  private const val COUCH_Z = -3.35f
  private const val PLACE = 0.86f
  private const val COUNTER = 0.92f

  /** The rug, which the floorboards stop at rather than run under. */
  private const val RUG_X = 2.05f
  private const val RUG_NEAR = -1.05f
  private const val RUG_FAR = -3.2f

  private const val ARMCHAIR = 4
  private const val STOOL = 6

  /** Four places on the couch, the first with its legs up on the chaise; two armchairs; three stools. */
  override val chairs =
      listOf(
          V3(-2 * PLACE, 0f, COUCH_Z), V3(-PLACE, 0f, COUCH_Z), V3(0f, 0f, COUCH_Z), V3(PLACE, 0f, COUCH_Z),
          V3(2f, 0f, -2.6f), V3(3.2f, 0f, -3.25f),
          // Whoever sits on a stool sits higher.
          V3(-0.5f, 0.2f, -5.45f), V3(0.45f, 0.2f, -5.45f), V3(1.4f, 0.2f, -5.45f),
      )

  override val presets = listOf(ARMCHAIR, 2, STOOL + 1)
  override val seatNames = listOf("Armchair", "Couch", "Kitchen stool")
  override val chairReach = 0.42f
  override val landingHeight = 0.53f

  /** Everyone here looks straight at the television, as the couch and chairs are set out for it. */
  override fun facing(floor: V3): Float = atan2(-floor.x, screenZ - floor.z) * 180 / PI.toFloat()

  override fun chairYaw(index: Int): Float =
      if (index in ARMCHAIR until STOOL) facing(chairs[index]) * PI.toFloat() / 180 else 0f

  /** The bowl and tub stand on the couch beside the viewer, on an armchair's arms, or on the counter. */
  override val armrest = V3(0.31f, 0.472f, 0.14f)

  override fun armrestAt(index: Int): V3 =
      when {
        index >= STOOL -> V3(0.34f, COUNTER + 0.003f - 0.2f, -0.53f)
        index >= ARMCHAIR -> V3(0.42f, 0.603f, 0.06f)
        else -> armrest
      }

  override fun build(viewer: Int?): Scene {
    val lamps = ArrayList<Lamp>()
    val mesh = MeshBuilder()
    with(mesh) {
      floor()
      walls()
      window()
      garden(lamps)
      televisionWall(lamps)
      seats()
      tables()
      floorLamp(V3(-2.85f, 0f, -3.75f), lamps)
      dining(lamps)
      kitchen(lamps)
      hall()
    }
    // What the lamps throw on the ceiling comes back down softly.
    for (z in floatArrayOf(-1.8f, -4.6f)) lamps += Lamp(V3(0f, 2.3f, z), LAMPLIGHT * 0.3f, 1.8f)
    // The last of the daylight.
    lamps += Lamp(V3(LEFT + 0.3f, 1.5f, (WINDOW_NEAR + WINDOW_FAR) / 2), V3(0.25f, 0.4f, 0.8f) * 0.5f, 1.2f)
    val ambient = LAMPLIGHT * 0.13f
    return Scene(mesh.build(lamps, ambient), lamps, ambient, unseen = pane())
  }

  /** The glass of the window, which only thrown things notice. */
  private fun pane(): Mesh3 =
      MeshBuilder()
          .apply {
            wall(
                V3(LEFT - 0.05f, 0f, WINDOW_NEAR), V3(0f, 0f, WINDOW_FAR - WINDOW_NEAR), V3(0f, WINDOW_TOP, 0f),
                Surface.Glass, V3(0f, 1f, -2f), 4f,
            )
          }
          .build(emptyList(), V3(0f, 0f, 0f))

  // ---- The room itself ----

  /** Dark under and beside the furniture: [half] around ([x], [z]), fading over [soft]. */
  private class Shade(val x: Float, val z: Float, val halfX: Float, val halfZ: Float, val dark: Float, val soft: Float = 0.3f)

  private val shades =
      listOf(
          Shade(-0.43f, COUCH_Z, 1.9f, 0.4f, 0.75f),
          Shade(-2 * PLACE, -2.6f, 0.4f, 0.45f, 0.75f),
          Shade(0.05f, -2.0f, 0.7f, 0.25f, 0.45f),
          Shade(2f, -2.6f, 0.32f, 0.32f, 0.65f), Shade(3.2f, -3.25f, 0.32f, 0.32f, 0.65f),
          Shade(0f, -0.25f, 1.7f, 0.25f, 0.6f), Shade(2.85f, -0.17f, 0.5f, 0.17f, 0.6f),
          Shade(5.5f, -3.9f, 0.75f, 0.4f, 0.4f, 0.5f),
          Shade(0.45f, -6.25f, 1.55f, 0.3f, 0.6f), Shade(3.1f, -7.6f, 3.1f, 0.3f, 0.6f),
      )

  private fun shaded(p: V3): Float {
    var light = 1f
    for (s in shades) {
      val x = max(0f, abs(p.x - s.x) - s.halfX)
      val z = max(0f, abs(p.z - s.z) - s.halfZ)
      light = min(light, 1 - s.dark * (1 - ease(0f, s.soft, max(x, z))))
    }
    return light
  }

  /** Corners are darker, at the floor and at the ceiling. */
  private val corners: (V3) -> Float = {
    (0.62f + 0.38f * ease(0f, 0.7f, it.y)) * (0.72f + 0.28f * ease(0f, 0.5f, HEIGHT - it.y))
  }

  private fun MeshBuilder.floor() {
    val random = Random(8)
    val width = 0.19f
    val count = ((FAR - LEFT) / width).toInt()
    fun board(x: Float, near: Float, far: Float) {
      // Every board is cut from a slightly different tree.
      val tone = 0.74f + 0.26f * random.nextFloat()
      openness = { tone * shaded(it) }
      sheet(1, max(1, ((near - far) / 0.28f).toInt()), Surface.Oak, facing = V3(x, 50f, near)) { u, v ->
        V3(x + width * u, 0f, near + (far - near) * v)
      }
    }
    for (i in 0..count) {
      val x = LEFT + i * width
      val front = if (x > RIGHT - 0.05f) CORNER else 0f
      if (x + width / 2 > -RUG_X && x + width / 2 < RUG_X) {
        board(x, front, RUG_NEAR)
        board(x, RUG_FAR, BACK)
      } else board(x, front, BACK)
    }
    // Its edges are where the boards were cut, to the nearest board.
    val left = LEFT + width * (1..count).first { LEFT + (it + 0.5f) * width > -RUG_X }
    val right = LEFT + width * (1..count).first { LEFT + (it + 0.5f) * width >= RUG_X }
    openness = ::shaded
    fun rug(x0: Float, x1: Float, z0: Float, z1: Float, surface: Surface, columns: Int, rows: Int) =
        sheet(columns, rows, surface, facing = V3(0f, 50f, z0)) { u, v ->
          val x = x0 + (x1 - x0) * u
          val z = z0 + (z1 - z0) * v
          val edge = min(min(x - left, right - x), min(RUG_NEAR - z, z - RUG_FAR))
          V3(x, 0.016f * ease(-0.01f, 0.05f, edge), z)
        }
    val band = 0.16f
    rug(left + band, right - band, RUG_NEAR - band, RUG_FAR + band, Surface.Rug, 18, 10)
    rug(left, right, RUG_NEAR, RUG_NEAR - band, Surface.Linen, 20, 3)
    rug(left, right, RUG_FAR + band, RUG_FAR, Surface.Linen, 20, 3)
    rug(left, left + band, RUG_NEAR - band, RUG_FAR + band, Surface.Linen, 3, 10)
    rug(right - band, right, RUG_NEAR - band, RUG_FAR + band, Surface.Linen, 3, 10)
  }

  /** A painted wall from [from] to [to] along the floor, with a skirting board, seen from [inside]. */
  private fun MeshBuilder.painted(from: V3, to: V3, inside: V3, bottom: Float = 0f, top: Float = HEIGHT, skirting: Boolean = true) {
    openness = corners
    val low = if (skirting && bottom == 0f) SKIRTING else bottom
    wall(from + V3(0f, low, 0f), to - from, V3(0f, top - low, 0f), Surface.Paint, inside, 0.4f)
    if (bottom > 0f || !skirting) return
    val along = (to - from).normalized()
    var out = V3(along.z, 0f, -along.x)
    if (out.dot(inside - from) < 0) out = out * -1f
    openness = { 0.8f }
    // Its face and its rounded top; the wall starts where it ends.
    sheet(max(1, ((to - from).length() / 0.6f).toInt()), 5, Surface.Paint, facing = inside) { u, v ->
      val y = min(v / 0.8f, 1f)
      from + (to - from) * u + out * (0.018f * (1 - ease(0.85f, 1f, v))) + V3(0f, SKIRTING * y, 0f)
    }
  }

  private fun MeshBuilder.walls() {
    val middle = V3(0f, 1.2f, -3.5f)
    painted(V3(LEFT, 0f, 0f), V3(RIGHT, 0f, 0f), middle)
    painted(V3(LEFT, 0f, 0f), V3(LEFT, 0f, WINDOW_NEAR), middle)
    painted(V3(LEFT, 0f, WINDOW_FAR), V3(LEFT, 0f, BACK), middle)
    painted(V3(LEFT, 0f, WINDOW_NEAR), V3(LEFT, 0f, WINDOW_FAR), middle, WINDOW_TOP)
    painted(V3(RIGHT, 0f, 0f), V3(RIGHT, 0f, CORNER), middle)
    painted(V3(RIGHT, 0f, CORNER), V3(FAR, 0f, CORNER), middle)
    painted(V3(FAR, 0f, CORNER), V3(FAR, 0f, BACK), middle)
    painted(V3(LEFT, 0f, BACK), V3(KITCHEN, 0f, BACK), middle)
    painted(V3(KITCHEN, 0f, BACK), V3(FAR, 0f, BACK), middle, skirting = false)
    openness = { 0.72f + 0.28f * ease(0f, 0.8f, min(min(it.x - LEFT, -it.z), it.z - BACK)) }
    wall(
        V3(LEFT, HEIGHT, 0f), V3(RIGHT - LEFT, 0f, 0f), V3(0f, 0f, BACK),
        Surface.Paint, middle, 0.45f,
    )
    wall(
        V3(RIGHT, HEIGHT, CORNER), V3(FAR - RIGHT, 0f, 0f), V3(0f, 0f, BACK - CORNER),
        Surface.Paint, middle, 0.45f,
    )
  }

  /** Tall sliding doors to the garden, with linen curtains drawn back to either side. */
  private fun MeshBuilder.window() {
    openness = { 0.9f }
    val long = WINDOW_NEAR - WINDOW_FAR
    val middle = (WINDOW_NEAR + WINDOW_FAR) / 2
    for (y in floatArrayOf(0.035f, WINDOW_TOP - 0.035f)) {
      pillow(V3(LEFT - 0.05f, y, middle), V3(0.05f, 0.035f, long / 2), 0.01f, Surface.Trim, 1)
    }
    for (i in 0..2) {
      val z = WINDOW_NEAR - 0.035f - (long - 0.07f) * i / 2
      pillow(V3(LEFT - 0.05f, WINDOW_TOP / 2, z), V3(0.045f, WINDOW_TOP / 2 - 0.07f, 0.035f), 0.01f, Surface.Trim, 1)
    }
    // The rail, thick enough to be a pole and not a line.
    tube(2, 0.018f, Surface.Trim, 8) { V3(LEFT + 0.12f, 2.5f, WINDOW_NEAR + 0.62f - (long + 1.24f) * it) }
    drape(WINDOW_NEAR + 0.6f, WINDOW_NEAR - 0.12f)
    drape(WINDOW_FAR + 0.12f, WINDOW_FAR - 0.6f)
  }

  private fun MeshBuilder.drape(from: Float, to: Float) {
    openness = { 0.75f + 0.25f * ease(0f, 0.5f, it.y) }
    val folds = 6
    sheet(folds * 7, 7, Surface.Linen, facing = V3(30f, 1f, (from + to) / 2)) { u, v ->
      val wave = u * folds * TURN
      val depth = 0.03f + 0.03f * (1 - v)
      V3(LEFT + 0.12f + depth * (sin(wave) + 0.25f * sin(wave * 2 + 1f)), 0.02f + 2.46f * v, from + (to - from) * u)
    }
  }

  // ---- Outside ----

  /** The garden at nightfall: a deck, a lawn, a hedge and trees against the last light. */
  private fun MeshBuilder.garden(lamps: MutableList<Lamp>) {
    val inside = V3(0f, 40f, -2.8f)
    openness = { 1f }
    for (i in 0 until 14) {
      val x = LEFT - 0.1f - i * 0.15f
      val tone = 0.7f + 0.3f * ((i * 7 % 10) / 10f)
      openness = { tone }
      wall(V3(x, -0.06f, 3f), V3(-0.142f, 0f, 0f), V3(0f, 0f, -13f), Surface.Wood, inside, 1f)
    }
    openness = { 1f }
    sheet(18, 14, Surface.Grass, facing = inside) { u, v ->
      V3(LEFT - 2.2f - 13.5f * u, -0.14f + 0.06f * sin(u * 9 + v * 7), 12f - 32f * v)
    }
    // A clipped hedge along the end, lumpy as they are.
    openness = { 0.35f + 0.65f * ease(0f, 1.6f, it.y) }
    sheet(60, 8, Surface.Leaf, facing = V3(0f, 3f, -3f)) { u, v ->
      val z = 13f - 34f * u
      val round = v * PI.toFloat() * 0.6f
      val bump = 0.12f * sin(z * 2.3f) + 0.08f * sin(z * 5.1f + v * 4)
      V3(LEFT - 11.2f - 0.8f * (1 - cos(round)) + bump, -0.2f + (1.75f + bump) * sin(min(round, PI.toFloat() / 2)), z)
    }
    openness = { 0.4f + 0.6f * ease(0.5f, 4f, it.y) }
    for (tree in
        listOf(V3(-15.5f, 4.5f, 0.95f), V3(-18f, -0.6f, 1.15f), V3(-14.5f, -6.4f, 0.8f), V3(-17.5f, -11f, 1.1f), V3(-10f, -9.5f, 0.55f), V3(-17f, 10f, 1.05f))) {
      val (x, z, size) = listOf(tree.x, tree.y, tree.z)
      tube(3, 0.13f * size, Surface.Wood, 6) { V3(x + 0.1f * sin(it * 3), 2.4f * size * it - 0.2f, z) }
      for ((at, r) in listOf(V3(0f, 3.5f, 0.1f) to 0.95f, V3(0.4f, 2.7f, 0.95f) to 0.85f, V3(0.2f, 2.8f, -0.95f) to 0.9f, V3(-0.3f, 2.4f, 0.1f) to 1f, V3(0.3f, 3.2f, -0.55f) to 0.8f)) {
        val centre = V3(x, 0f, z) + at * size
        sheet(14, 8, Surface.Leaf, around = centre) { u, v ->
          val a = u * TURN
          val b = v * PI.toFloat()
          val bump = 1 + 0.1f * sin(5 * a + r * 9) * sin(4 * b) + 0.06f * sin(9 * a) * sin(7 * b)
          centre + V3(cos(a) * sin(b), cos(b), sin(a) * sin(b)) * (r * size * bump)
        }
      }
    }
    // The sky, palest just over the hedge.
    openness = { 1f }
    for (i in 0 until 16) {
      fun at(k: Int) = -0.5f + 15f * (k / 16f).pow(1.5f)
      val glow = 0.62f - 0.03f * i
      sheet(16, 1, Surface.Dusk, facing = V3(0f, 1f, -3f), glow = glow) { u, v ->
        val a = (u - 0.5f) * 2.9f
        V3(-2f - 21f * cos(a), at(i) + (at(i + 1) - at(i)) * v, -2.8f - 25f * sin(a))
      }
    }
    // Low lights beside the lawn.
    for (z in floatArrayOf(-0.6f, -5.6f)) {
      val at = V3(-7.6f, -0.12f, z)
      lathe(at, listOf(0.05f to 0f, 0.05f to 0.42f), Surface.Trim, 10)
      lathe(at, listOf(0.055f to 0.42f, 0.055f to 0.52f), Surface.WarmLight, 10, 0.8f)
      lathe(at, listOf(0.075f to 0.52f, 0.07f to 0.55f, 0f to 0.56f), Surface.Trim, 10)
      lamps += Lamp(at + V3(0f, 0.75f, 0f), LAMPLIGHT * 1.6f, 0.9f)
    }
  }

  // ---- Around the television ----

  private fun MeshBuilder.televisionWall(lamps: MutableList<Lamp>) {
    // One long, low cabinet on legs.
    openness = { 0.55f + 0.45f * ease(0.1f, 0.4f, it.y) }
    for (i in -1..1) {
      pillow(V3(i * 1.16f, 0.28f, -0.29f), V3(0.575f, 0.16f, 0.23f), 0.012f, Surface.Oak, 2, Triple(4, 0, 0))
      pillow(V3(i * 1.16f, 0.28f, -0.53f), V3(0.2f, 0.014f, 0.012f), 0.01f, Surface.Trim, 1)
    }
    for (x in floatArrayOf(-1.55f, 0f, 1.55f)) for (z in floatArrayOf(-0.14f, -0.44f)) {
      lathe(V3(x, 0f, z), listOf(0.016f to 0f, 0.024f to 0.125f), Surface.Trim, 8)
    }
    openness = { 1f }
    pillow(V3(0f, 0.475f, -0.3f), V3(0.52f, 0.032f, 0.055f), 0.03f, Surface.Acoustic, 3)
    vase(
        V3(-1.5f, 0.44f, -0.3f), listOf(0.05f to 0f, 0.085f to 0.09f, 0.05f to 0.2f, 0.035f to 0.26f, 0.045f to 0.29f),
        Surface.SeatBlue, 18,
    )
    pillow(V3(-1.24f, 0.463f, -0.3f), V3(0.13f, 0.02f, 0.095f), 0.006f, Surface.WallPanel, 1)
    lampOn(V3(1.52f, 0.44f, -0.3f), 0.8f, lamps)
    // A tall plant in the corner, on the garden's side.
    plant(V3(-2.75f, 0f, -0.62f), 1.55f, 17)
    shelves(V3(2.85f, 0f, 0f))
    // A picture on the short wall, and one round the corner.
    picture(V3(RIGHT, 1.55f, -0.85f), V3(0f, 0f, 0.36f), 0.48f, V3(-1f, 0f, 0f), 1)
  }

  /** A lamp with a drum shade, standing on something. */
  private fun MeshBuilder.lampOn(at: V3, size: Float, lamps: MutableList<Lamp>) {
    openness = { 1f }
    vase(at, listOf(0.07f to 0f, 0.09f to 0.07f, 0.05f to 0.18f, 0.018f to 0.26f).map { it.first * size to it.second * size }, Surface.Plaster, 16)
    shade(at + V3(0f, 0.25f * size, 0f), 0.15f * size, 0.2f * size)
    lamps += Lamp(at + V3(0f, 0.5f * size, -0.05f), LAMPLIGHT * 1.1f, 0.65f)
  }

  /** Lit linen. Open below and above, where the light gets out. */
  private fun MeshBuilder.shade(at: V3, radius: Float, height: Float) {
    sheet(20, 4, Surface.WarmLight, around = at + V3(0f, height / 2, 0f), glow = 0.42f) { u, v ->
      val r = radius * (1 - 0.14f * v)
      at + V3(cos(u * TURN) * r, height * v, sin(u * TURN) * r)
    }
    ball(at + V3(0f, height * 0.45f, 0f), V3(1f, 1f, 1f) * (radius * 0.3f), Surface.WarmLight, 6, 1f)
  }

  private fun MeshBuilder.floorLamp(at: V3, lamps: MutableList<Lamp>) {
    openness = { 1f }
    lathe(at, listOf(0.15f to 0f, 0.15f to 0.02f, 0.02f to 0.03f, 0.014f to 0.05f, 0.014f to 1.42f), Surface.Trim, 18)
    shade(at + V3(0f, 1.36f, 0f), 0.23f, 0.3f)
    lamps += Lamp(at + V3(0f, 1.62f, 0f), LAMPLIGHT * 2.1f, 1.05f)
  }

  private fun MeshBuilder.plant(base: V3, tall: Float, leaves: Int) {
    openness = { 0.6f + 0.4f * ease(0f, 0.6f, it.y) }
    lathe(
        base, listOf(0.15f to 0f, 0.19f to 0.03f, 0.21f to 0.34f, 0.19f to 0.35f, 0.18f to 0.31f, 0f to 0.3f),
        Surface.Plaster, 20,
    )
    for (i in 0 until leaves) {
      val angle = i * 2.39996f
      val out = V3(cos(angle), 0f, sin(angle))
      val across = V3(-sin(angle), 0f, cos(angle))
      val up = tall * (0.45f + 0.55f * ((i * 7 % leaves) / leaves.toFloat()))
      val reach = 0.16f + 0.2f * (1 - up / tall)
      val tip = base + V3(0f, 0.3f, 0f) + out * reach + V3(0f, up - 0.3f, 0f)
      // A stem, and a broad leaf that hangs off the end of it.
      tube(4, 0.009f, Surface.Leaf, 5) { t -> base + V3(0f, 0.3f, 0f) + out * (reach * t * t) + V3(0f, (up - 0.3f) * t, 0f) }
      val long = 0.34f * (0.75f + 0.25f * (i % 3))
      sheet(4, 7, Surface.Leaf, facing = tip + V3(0f, 9f, 0f)) { u, v ->
        val half = 0.115f * sin((0.03f + 0.95f * v).coerceIn(0f, 1f) * PI.toFloat()).pow(0.7f)
        val side = u * 2 - 1
        tip + out * (long * (v - 0.12f)) + across * (side * half) +
            V3(0f, 0.06f * sin(v * 2.4f) - 0.2f * v * v + 0.03f * abs(side), 0f)
      }
    }
  }

  /** A bookcase against the wall behind [at], with room between the books. */
  private fun MeshBuilder.shelves(at: V3) {
    val half = 0.5f
    val deep = 0.15f
    val top = 2.02f
    openness = { 0.75f }
    for (side in floatArrayOf(-1f, 1f)) {
      pillow(at + V3(side * half, top / 2, -deep), V3(0.016f, top / 2, deep), 0.006f, Surface.Oak, 1, Triple(0, 5, 0))
    }
    val levels = floatArrayOf(0.1f, 0.5f, 0.88f, 1.26f, 1.63f, top - 0.016f)
    for (y in levels) pillow(at + V3(0f, y, -deep), V3(half - 0.016f, 0.016f, deep), 0.006f, Surface.Oak, 1, Triple(3, 0, 0))
    val covers =
        listOf(
            Surface.WallPanel, Surface.SeatBlue, Surface.Linen, Surface.Acoustic, Surface.Seat, Surface.Plaster,
            Surface.Suede, Surface.Teal, Surface.Rust, Surface.Canvas,
        )
    val random = Random(21)
    for (level in 0 until levels.size - 1) {
      val y = levels[level] + 0.016f
      var x = -half + 0.03f
      val end = if (level % 2 == 0) half - 0.36f else half - 0.05f
      if (level % 2 == 1) x += 0.3f
      openness = { 0.45f + 0.4f * ease(0f, 0.25f, it.y - y) }
      while (x < end) {
        // Fairly thick ones: narrow spines would shimmer.
        val thick = 0.026f + 0.026f * random.nextFloat()
        val tall = 0.2f + 0.085f * random.nextFloat()
        val depth = 0.095f + 0.015f * random.nextFloat()
        pillow(at + V3(x + thick / 2, y + tall / 2, -deep - 0.03f), V3(thick / 2 - 0.0015f, tall / 2, depth), 0.005f, covers[random.nextInt(covers.size)], 1)
        x += thick
      }
      val spot = at + V3(if (level % 2 == 0) half - 0.18f else -half + 0.17f, y, -deep - 0.02f)
      openness = { 0.8f }
      when (level) {
        0 -> pillow(spot + V3(0f, 0.12f, 0f), V3(0.14f, 0.12f, 0.12f), 0.03f, Surface.Linen, 2)
        1 -> ball(spot + V3(0f, 0.095f, 0f), V3(0.095f, 0.095f, 0.095f), Surface.SeatBlue, 9)
        2 -> vase(spot, listOf(0.045f to 0f, 0.085f to 0.08f, 0.06f to 0.17f, 0.03f to 0.21f, 0.04f to 0.24f), Surface.Plaster, 16)
        3 -> smallPlant(spot)
        else -> vase(spot, listOf(0.05f to 0f, 0.06f to 0.05f, 0.1f to 0.1f, 0.105f to 0.12f), Surface.Linen, 16)
      }
    }
  }

  private fun MeshBuilder.smallPlant(at: V3) {
    lathe(at, listOf(0.05f to 0f, 0.065f to 0.1f, 0.055f to 0.1f, 0f to 0.09f), Surface.Plaster, 14)
    for (i in 0 until 9) {
      val a = i * 2.39996f
      val out = V3(cos(a), 0f, sin(a))
      val across = V3(-sin(a), 0f, cos(a))
      val reach = 0.07f + 0.05f * (i % 3) / 2f
      sheet(2, 5, Surface.Leaf, facing = at + V3(0f, 9f, 0f)) { u, v ->
        val half = 0.022f * sin((0.08f + 0.9f * v).coerceIn(0f, 1f) * PI.toFloat())
        at + out * (reach * v) + across * ((u * 2 - 1) * half) + V3(0f, 0.09f + 0.13f * v - 0.1f * v * v, 0f)
      }
    }
  }

  /**
   * A framed picture on a wall: its middle at [at], [half] along the wall to its edge, [tall] to its
   * top. The paint is part of the front of the frame, with nothing pale close behind it.
   */
  private fun MeshBuilder.picture(at: V3, half: V3, tall: Float, out: V3, kind: Int) {
    openness = { 0.95f }
    val wide = half.length()
    val along = half.normalized()
    val rim = 0.03f
    for (side in floatArrayOf(-1f, 1f)) {
      val high = V3(abs(half.x), rim / 2, abs(half.z)) + V3(abs(out.x), 0f, abs(out.z)) * 0.04f
      pillow(at + V3(0f, side * (tall + rim / 2), 0f), high, 0.006f, Surface.Trim, 1)
      val post = V3(abs(along.x), 0f, abs(along.z)) * (rim / 2) + V3(0f, tall + rim, 0f) + V3(abs(out.x), 0f, abs(out.z)) * 0.04f
      pillow(at + along * (side * (wide + rim / 2)), post, 0.006f, Surface.Trim, 1)
    }
    // Hills under a sky, painted in broad flat bands that meet but never overlap.
    val bands =
        when (kind) {
          0 -> listOf(Surface.Rug, Surface.Linen, Surface.SeatBlue, Surface.Acoustic)
          1 -> listOf(Surface.Rug, Surface.Rust, Surface.WallPanel, Surface.Acoustic)
          else -> listOf(Surface.Linen, Surface.Rug, Surface.Teal, Surface.SeatBlue)
        }
    fun edge(k: Int, u: Float): Float =
        when (k) {
          0 -> 1f
          bands.size -> -1f
          else -> 0.75f - k * 0.45f + (0.16f + 0.04f * k) * sin(u * (3f + k) + k * 1.7f + kind)
        }
    for ((k, surface) in bands.withIndex()) {
      sheet(16, 2, surface, facing = at + out * 50f) { u, v ->
        val low = edge(k + 1, u)
        at + along * ((u * 2 - 1) * wide) + V3(0f, tall * (low + (edge(k, u) - low) * v), 0f) + out * 0.03f
      }
    }
  }

  // ---- Where people sit ----

  private fun MeshBuilder.seats() {
    couch()
    val chair = armchair()
    for (i in ARMCHAIR until STOOL) add(chair, chairs[i], chairYaw(i))
    val stool = stool()
    for (i in STOOL until chairs.size) add(stool, V3(chairs[i].x, 0f, chairs[i].z))
  }

  private fun MeshBuilder.couch() {
    val cloth = Surface.Flannel
    openness = { 0.35f + 0.65f * ease(0.05f, 0.6f, it.y) }
    val left = -2.5f * PLACE
    val right = 1.5f * PLACE
    val middle = (left + right) / 2
    val wide = (right - left) / 2
    // The base, then a padded back all along it.
    pillow(V3(middle, 0.2f, COUCH_Z + 0.02f), V3(wide, 0.1f, 0.46f), 0.04f, cloth, 2, Triple(8, 0, 0))
    pillow(V3(left + PLACE / 2, 0.2f, COUCH_Z + 0.82f), V3(PLACE / 2, 0.1f, 0.4f), 0.04f, cloth, 2, Triple(1, 0, 2))
    pillow(V3(middle, 0.45f, COUCH_Z - 0.51f), V3(wide + 0.02f, 0.35f, 0.09f), 0.07f, cloth, 3, Triple(10, 2, 0))
    for (side in listOf(left - 0.1f, right + 0.1f)) {
      pillow(V3(side, 0.36f, COUCH_Z - 0.06f), V3(0.11f, 0.26f, 0.54f), 0.08f, cloth, 4, Triple(0, 1, 4))
    }
    for (i in 0..3) {
      val x = left + PLACE * (i + 0.5f)
      val long = i == 0
      val z = if (long) COUCH_Z + 0.42f else COUCH_Z + 0.06f
      val deep = if (long) 0.8f else 0.44f
      pillow(V3(x, 0.375f, z), V3(PLACE / 2 - 0.004f, 0.085f, deep), 0.06f, cloth, 4, Triple(4, 0, if (long) 6 else 4)) {
        val bulge = (1 - ((it.x - x) / 0.43f).pow(2)) * (1 - ((it.z - z) / deep).pow(2))
        if (it.y > 0.38f) it + V3(0f, 0.014f * bulge, 0f) else it
      }
      // Loose back cushions, leaning.
      pillow(V3(x, 0.66f, COUCH_Z - 0.34f), V3(PLACE / 2 - 0.012f, 0.21f, 0.1f), 0.09f, cloth, 4, Triple(4, 2, 0)) {
        val swell = (1 - ((it.x - x) / 0.42f).pow(2)) * (1 - ((it.y - 0.66f) / 0.22f).pow(2))
        V3(it.x, it.y, it.z - (it.y - 0.46f) * 0.22f + if (it.z > COUCH_Z - 0.34f) 0.035f * swell else 0f)
      }
    }
    for (x in floatArrayOf(left + 0.1f, middle, right - 0.1f)) for (z in floatArrayOf(-0.38f, 0.4f)) {
      lathe(V3(x, 0f, COUCH_Z + z), listOf(0.02f to 0f, 0.028f to 0.12f), Surface.Oak, 8)
    }
    lathe(V3(left + 0.1f, 0f, COUCH_Z + 1.12f), listOf(0.02f to 0f, 0.028f to 0.12f), Surface.Oak, 8)
    // Cushions thrown in the corners.
    val scatter = cushion(Surface.Rust)
    add(scatter, V3(left + 0.17f, 0.62f, COUCH_Z - 0.12f), 0.75f)
    add(scatter, V3(right - 0.16f, 0.62f, COUCH_Z - 0.12f), -0.7f)
  }

  /** Square and plump, leaning back a little. */
  private fun cushion(surface: Surface) =
      MeshBuilder().apply {
        openness = { 0.8f }
        sheet(14, 14, surface, facing = V3(0f, 2f, 50f)) { u, v -> cushionAt(u, v, 1f) }
        sheet(14, 14, surface, facing = V3(0f, 2f, -50f)) { u, v -> cushionAt(u, v, -1f) }
      }

  private fun cushionAt(u: Float, v: Float, side: Float): V3 {
    val a = u * 2 - 1
    val b = v * 2 - 1
    val puff = ((1 - a * a) * (1 - b * b)).coerceAtLeast(0f).pow(0.45f)
    // The sides draw in between the corners.
    val x = 0.2f * a * (1 - 0.09f * (1 - b * b))
    val y = 0.2f * b * (1 - 0.09f * (1 - a * a))
    return V3(x, y, side * 0.075f * puff - y * 0.35f)
  }

  /** Low, round-backed and turned to the television. */
  private fun armchair() =
      MeshBuilder().apply {
        openness = { 0.35f + 0.65f * ease(0.05f, 0.6f, it.y) }
        val cloth = Surface.Teal
        pillow(V3(0f, 0.24f, 0f), V3(0.34f, 0.08f, 0.38f), 0.05f, cloth, 2)
        pillow(V3(0f, 0.375f, 0.05f), V3(0.31f, 0.085f, 0.36f), 0.07f, cloth, 4, Triple(3, 0, 3)) {
          val bulge = (1 - (it.x / 0.32f).pow(2)) * (1 - ((it.z - 0.05f) / 0.37f).pow(2))
          if (it.y > 0.38f) it + V3(0f, 0.02f * bulge, 0f) else it
        }
        pillow(V3(0f, 0.6f, -0.37f), V3(0.36f, 0.32f, 0.075f), 0.07f, cloth, 4, Triple(6, 3, 0)) {
          V3(it.x, it.y, it.z - (it.y - 0.4f) * 0.24f + 0.55f * it.x * it.x)
        }
        for (side in floatArrayOf(-1f, 1f)) {
          pillow(V3(side * 0.42f, 0.4f, 0f), V3(0.1f, 0.2f, 0.4f), 0.075f, cloth, 4, Triple(0, 1, 3))
          for (z in floatArrayOf(-0.3f, 0.3f)) {
            tube(1, 0.018f, Surface.Oak, 8) { V3(side * (0.33f + 0.05f * (1 - it)), 0.19f * it, z * (1.12f - 0.12f * it)) }
          }
        }
      }

  private fun stool() =
      MeshBuilder().apply {
        openness = { 0.5f + 0.5f * ease(0f, 0.6f, it.y) }
        lathe(V3(0f, 0f, 0f), listOf(0f to 0.62f, 0.17f to 0.62f, 0.19f to 0.64f, 0.185f to 0.68f, 0.15f to 0.7f, 0f to 0.695f), Surface.Leather, 22)
        for (i in 0 until 4) {
          val a = (i + 0.5f) * TURN / 4
          tube(1, 0.016f, Surface.Oak, 7) { V3(cos(a), 0f, sin(a)) * (0.22f - 0.08f * it) + V3(0f, 0.625f * it, 0f) }
        }
        tube(20, 0.012f, Surface.Trim, 6) { V3(cos(it * TURN) * 0.195f, 0.24f, sin(it * TURN) * 0.195f) }
      }

  private fun MeshBuilder.tables() {
    // The coffee table, with what ends up on one.
    val at = V3(0.05f, 0f, -2.0f)
    openness = { 0.55f + 0.45f * ease(0.1f, 0.38f, it.y) }
    pillow(at + V3(0f, 0.365f, 0f), V3(0.72f, 0.02f, 0.31f), 0.018f, Surface.Oak, 3, Triple(6, 0, 2))
    pillow(at + V3(0f, 0.15f, 0f), V3(0.62f, 0.012f, 0.24f), 0.01f, Surface.Oak, 1, Triple(3, 0, 1))
    for (x in floatArrayOf(-0.62f, 0.62f)) for (z in floatArrayOf(-0.23f, 0.23f)) {
      lathe(at + V3(x, 0.01f, z), listOf(0.02f to 0f, 0.024f to 0.34f), Surface.Oak, 8)
    }
    openness = { 0.95f }
    pillow(at + V3(-0.36f, 0.402f, 0.02f), V3(0.15f, 0.016f, 0.11f), 0.005f, Surface.SeatBlue, 1)
    pillow(at + V3(-0.35f, 0.433f, 0.01f), V3(0.125f, 0.014f, 0.095f), 0.005f, Surface.Linen, 1)
    mug(at + V3(0.1f, 0.386f, -0.14f))
    // The remote.
    pillow(at + V3(0.33f, 0.396f, -0.1f), V3(0.024f, 0.009f, 0.085f), 0.008f, Surface.Rubber, 2)
    lathe(
        at + V3(0.38f, 0.386f, 0.13f), listOf(0f to 0.012f, 0.05f to 0.012f, 0.05f to 0f, 0.06f to 0f, 0.125f to 0.06f, 0.115f to 0.062f, 0.05f to 0.02f, 0f to 0.016f),
        Surface.Plaster, 20,
    )
    // A little round table between the armchairs.
    val side = V3(2.95f, 0f, -2.3f)
    openness = { 0.6f + 0.4f * ease(0f, 0.5f, it.y) }
    lathe(side, listOf(0f to 0.47f, 0.2f to 0.47f, 0.21f to 0.48f, 0.21f to 0.495f, 0.2f to 0.505f, 0f to 0.505f), Surface.Oak, 22)
    lathe(side, listOf(0.13f to 0f, 0.13f to 0.015f, 0.02f to 0.03f, 0.02f to 0.47f), Surface.Trim, 16)
    openness = { 0.95f }
    mug(side + V3(-0.06f, 0.506f, 0.06f))
    pillow(side + V3(0.05f, 0.519f, -0.05f), V3(0.075f, 0.012f, 0.1f), 0.005f, Surface.WallPanel, 1)
  }

  private fun MeshBuilder.mug(at: V3) {
    lathe(at, listOf(0.034f to 0f, 0.04f to 0.01f, 0.041f to 0.09f, 0.036f to 0.09f, 0.034f to 0.07f, 0f to 0.07f), Surface.Plaster, 14)
    tube(8, 0.006f, Surface.Plaster, 5) {
      val a = (it - 0.5f) * PI.toFloat()
      at + V3(0.04f + 0.026f * cos(a), 0.05f + 0.027f * sin(a), 0f)
    }
  }

  // ---- Beyond ----

  /** The dining table, under its own lamp. */
  private fun MeshBuilder.dining(lamps: MutableList<Lamp>) {
    val at = V3(5.5f, 0f, -3.9f)
    openness = { 0.55f + 0.45f * ease(0.2f, 0.74f, it.y) }
    pillow(at + V3(0f, 0.735f, 0f), V3(0.85f, 0.02f, 0.45f), 0.015f, Surface.Oak, 2, Triple(5, 0, 2))
    for (x in floatArrayOf(-0.76f, 0.76f)) for (z in floatArrayOf(-0.36f, 0.36f)) {
      lathe(at + V3(x, 0f, z), listOf(0.022f to 0f, 0.032f to 0.72f), Surface.Oak, 8)
    }
    val chair =
        MeshBuilder().apply {
          openness = { 0.5f + 0.5f * ease(0f, 0.6f, it.y) }
          pillow(V3(0f, 0.45f, 0f), V3(0.21f, 0.022f, 0.2f), 0.02f, Surface.Acoustic, 2)
          pillow(V3(0f, 0.72f, -0.2f), V3(0.2f, 0.11f, 0.014f), 0.012f, Surface.Oak, 2, Triple(4, 0, 0)) {
            V3(it.x, it.y, it.z - (it.y - 0.45f) * 0.15f + 0.8f * it.x * it.x)
          }
          for (x in floatArrayOf(-0.18f, 0.18f)) {
            tube(1, 0.014f, Surface.Oak, 6) { V3(x, 0.44f * it, 0.17f) }
            tube(3, 0.014f, Surface.Oak, 6) { V3(x, 0.8f * it, -0.18f - max(0f, it * 0.8f - 0.45f) * 0.12f) }
          }
        }
    for (x in floatArrayOf(-0.42f, 0.42f)) {
      add(chair, at + V3(x, 0f, -0.55f), 0f)
      add(chair, at + V3(x, 0f, 0.55f), PI.toFloat())
    }
    openness = { 1f }
    // Fruit in a bowl.
    lathe(at + V3(0f, 0.756f, 0f), listOf(0.06f to 0f, 0.15f to 0.07f, 0.14f to 0.072f, 0f to 0.02f), Surface.Plaster, 20)
    for (i in 0 until 5) {
      val a = i * TURN / 5
      val r = 0.037f
      ball(at + V3(cos(a) * 0.066f, 0.82f, sin(a) * 0.066f), V3(r, r, r), if (i % 2 == 0) Surface.Seat else Surface.Leaf, 6)
    }
    pendant(at + V3(0f, 1.55f, 0f), 0.24f, lamps, 1.9f)
    picture(V3(5.55f, 1.55f, CORNER), V3(0.75f, 0f, 0f), 0.45f, V3(0f, 0f, -1f), 0)
    picture(V3(FAR, 1.55f, -3.9f), V3(0f, 0f, 0.6f), 0.42f, V3(-1f, 0f, 0f), 2)
  }

  private fun MeshBuilder.pendant(at: V3, radius: Float, lamps: MutableList<Lamp>, bright: Float) {
    openness = { 1f }
    val tall = radius * 0.75f
    lathe(at, listOf(radius to 0f, radius * 0.86f to tall * 0.45f, radius * 0.4f to tall * 0.9f, 0.025f to tall), Surface.Trim, 22)
    ball(at + V3(0f, tall * 0.3f, 0f), V3(1f, 1f, 1f) * (radius * 0.34f), Surface.WarmLight, 7, 1f)
    tube(1, 0.011f, Surface.Trim, 6) { at + V3(0f, tall + (HEIGHT - at.y - tall) * it, 0f) }
    lamps += Lamp(at - V3(0f, 0.08f, 0f), LAMPLIGHT * bright, 0.8f)
  }

  /** The kitchen along the back, and the counter with the stools. */
  private fun MeshBuilder.kitchen(lamps: MutableList<Lamp>) {
    val front = Surface.Canvas
    val counter = V3(0.45f, 0f, -6.28f)
    openness = { 0.5f + 0.5f * ease(0f, 0.8f, it.y) }
    pillow(counter + V3(0f, 0.44f, -0.03f), V3(1.52f, 0.44f, 0.3f), 0.015f, front, 1, Triple(9, 3, 0))
    pillow(counter + V3(0f, COUNTER - 0.02f, 0.03f), V3(1.62f, 0.022f, 0.43f), 0.014f, Surface.Oak, 2, Triple(10, 0, 2))
    for (x in floatArrayOf(-0.75f, 0.75f)) pendant(counter + V3(x, 1.72f, 0f), 0.15f, lamps, 1.1f)

    openness = { 0.55f + 0.45f * ease(0f, 0.8f, it.y) }
    for (i in 0 until 9) {
      val x = 0.35f + 0.6f * i
      pillow(V3(x, 0.48f, BACK + 0.27f), V3(0.297f, 0.4f, 0.33f), 0.012f, front, 1, Triple(0, 2, 0))
      if (i in 1..7) pillow(V3(x, 1.86f, BACK + 0.14f), V3(0.297f, 0.36f, 0.2f), 0.012f, front, 1, Triple(0, 1, 0))
    }
    pillow(V3(2.75f, 0.9f, BACK + 0.285f), V3(2.72f, 0.02f, 0.345f), 0.012f, Surface.Trim, 1, Triple(12, 0, 1))
    // A lit strip under the cupboards.
    openness = { 1f }
    pillow(V3(2.75f, 1.485f, BACK + 0.22f), V3(1.9f, 0.012f, 0.03f), 0.01f, Surface.WarmLight, 1, glow = 0.8f)
    for (x in floatArrayOf(1.3f, 2.75f, 4.2f)) lamps += Lamp(V3(x, 1.4f, BACK + 0.3f), LAMPLIGHT * 1.2f, 0.42f)
    // The fridge, in the corner.
    openness = { 0.6f + 0.4f * ease(0f, 0.8f, it.y) }
    pillow(V3(6.4f, 0.6f, BACK + 0.32f), V3(0.45f, 0.56f, 0.37f), 0.03f, Surface.Suede, 2, Triple(2, 2, 0))
    pillow(V3(6.4f, 1.53f, BACK + 0.32f), V3(0.45f, 0.36f, 0.37f), 0.03f, Surface.Suede, 2, Triple(2, 1, 0))
    // A few things on the worktop.
    openness = { 0.9f }
    vase(V3(1.0f, 0.922f, BACK + 0.25f), listOf(0.07f to 0f, 0.09f to 0.06f, 0.09f to 0.14f, 0.05f to 0.2f, 0.03f to 0.23f), Surface.SeatBlue, 16)
    pillow(V3(1.5f, 1.09f, BACK + 0.06f), V3(0.13f, 0.17f, 0.012f), 0.01f, Surface.Oak, 1)
    smallPlant(V3(4.6f, 0.922f, BACK + 0.25f))
  }

  /** The wall behind the couch, to the left of the kitchen: a door, and a console under pictures. */
  private fun MeshBuilder.hall() {
    openness = corners
    val x = -1.75f
    pillow(V3(x, 1.02f, BACK - 0.01f), V3(0.445f, 1.02f, 0.05f), 0.01f, Surface.Canvas, 1, Triple(2, 4, 0))
    for (side in floatArrayOf(-1f, 1f)) {
      pillow(V3(x + side * 0.47f, 1.06f, BACK - 0.005f), V3(0.045f, 1.06f, 0.06f), 0.01f, Surface.Oak, 1, Triple(0, 4, 0))
    }
    pillow(V3(x, 2.165f, BACK - 0.005f), V3(0.515f, 0.045f, 0.06f), 0.01f, Surface.Oak, 1, Triple(2, 0, 0))
    pillow(V3(x + 0.33f, 1.0f, BACK + 0.075f), V3(0.055f, 0.012f, 0.012f), 0.01f, Surface.Trim, 1)
    // The console and what's on it.
    val at = V3(LEFT + 0.21f, 0f, -6.1f)
    openness = { 0.6f + 0.4f * ease(0f, 0.7f, it.y) }
    pillow(at + V3(0f, 0.6f, 0f), V3(0.18f, 0.16f, 0.6f), 0.012f, Surface.Oak, 1, Triple(0, 0, 3))
    for (z in floatArrayOf(-0.52f, 0.52f)) for (dx in floatArrayOf(-0.13f, 0.13f)) {
      lathe(at + V3(dx, 0f, z), listOf(0.016f to 0f, 0.022f to 0.45f), Surface.Trim, 8)
    }
    openness = { 0.95f }
    smallPlant(at + V3(0f, 0.761f, 0.38f))
    pillow(at + V3(0f, 0.785f, -0.3f), V3(0.11f, 0.022f, 0.15f), 0.006f, Surface.SeatBlue, 1)
    picture(V3(LEFT, 1.6f, -5.75f), V3(0f, 0f, 0.27f), 0.35f, V3(1f, 0f, 0f), 2)
    picture(V3(LEFT, 1.6f, -6.5f), V3(0f, 0f, 0.27f), 0.35f, V3(1f, 0f, 0f), 1)
    plant(V3(-3.05f, 0f, -7.35f), 1.25f, 11)
  }

  private const val SKIRTING = 0.1f
}

/** The width of a 100-inch 16:9 picture, in metres. */
internal const val TV_WIDTH = 2.2138f

/**
 * The television round the picture at [place]. Its own shape is always 16:9, just big enough for the
 * picture, so a wide film has black bars above and below it, inside the frame, and an old one beside
 * it. A bigger or smaller picture is a bigger or smaller television, and a curved one bends with it.
 * [film]: something is showing. Otherwise the screen is off, and dark.
 */
internal fun MeshBuilder.television(place: ScreenPlacement, film: Boolean) {
  val halfWidth = max(place.width, place.height * 16 / 9) / 2
  val halfHeight = halfWidth * 9 / 16
  val pieces = if (place.radius == null) 6 else 32
  val warp: (V3) -> V3 = { place.wrap(it.x, it.y, it.z) }
  val facing = V3(place.x, place.y, place.z - 100f)
  // Covers the very edge of the picture, for a clean one.
  val lap = place.width * 0.002f
  fun flat(x0: Float, x1: Float, y0: Float, y1: Float, forward: Float, columns: Int) =
      sheet(columns, 1, Surface.GlossBlack, facing = facing) { u, v ->
        place.wrap(x0 + (x1 - x0) * u, place.y + y0 + (y1 - y0) * v, forward)
      }
  // Lit by nothing, so the bars stay black beside a bright picture.
  openness = { 0.06f }
  val w = place.width / 2
  val h = place.height / 2
  if (!film) flat(-w, w, -h, h, 0f, pieces)
  // Bars are only ever in front of the picture's edge, never behind the picture.
  for (side in floatArrayOf(-1f, 1f)) {
    if (halfHeight - h > lap) flat(-halfWidth, halfWidth, side * (h - lap), side * halfHeight, BAR, pieces)
    if (halfWidth - w > lap) flat(side * (w - lap), side * halfWidth, -halfHeight, halfHeight, BAR, if (place.radius == null) 1 else 6)
  }
  openness = { 0.8f }
  val rim = 0.015f
  for (side in floatArrayOf(-1f, 1f)) {
    pillow(
        V3(0f, place.y + side * (halfHeight + rim / 2 - lap), -0.012f), V3(halfWidth + rim - lap, rim / 2, 0.026f),
        0.006f, Surface.Mask, 2, Triple(pieces, 0, 0), warp = warp,
    )
    pillow(
        V3(side * (halfWidth + rim / 2 - lap), place.y, -0.012f), V3(rim / 2, halfHeight, 0.026f),
        0.006f, Surface.Mask, 2, Triple(0, 6, 0), warp = warp,
    )
  }
}

private const val BAR = 0.006f
