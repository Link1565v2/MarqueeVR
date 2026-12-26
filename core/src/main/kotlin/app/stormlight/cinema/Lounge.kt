package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private val AMBER = V3(1f, 0.68f, 0.38f)
private val VIOLET = V3(0.5f, 0.34f, 1f)
private const val TURN = 2 * PI.toFloat()

/** A private screening room: leather recliners, timber walls and tiny lights in the ceiling. */
object Lounge : Venue(1.66f, -0.22f, 5.5f, 2.5f, menuLift = 0.17f) {
  private const val HALF = 3.7f
  private const val HEIGHT = 3.3f
  private const val BACK = -9.6f
  private val rows = listOf(V3(0f, 0f, -3.6f), V3(0f, 0.3f, -5.7f), V3(0f, 0.6f, -7.8f))

  private val across = floatArrayOf(-1.3f, 0f, 1.3f)

  override val chairs = rows.flatMap { row -> across.map { row + V3(it, 0f, abs(it) * 0.12f) } }
  override val presets = listOf(1, 4, 7)
  override val chairReach = 0.45f
  /** On top of the recliner's cushion, which stands taller than a cinema seat. */
  override val landingHeight = 0.64f
  override val armrest = V3(0.47f, 0.645f, 0.05f)

  override fun chairYaw(index: Int) = chairs.getOrNull(index)?.let { -it.x * 0.09f } ?: 0f

  override fun build(viewer: Int?): Scene {
    val lamps = ArrayList<Lamp>()
    return MeshBuilder()
        .apply {
          floor()
          for (side in floatArrayOf(-1f, 1f)) sideWall(side, lamps)
          ceiling(lamps)
          front(lamps)
          seats()
          openness = { 1f }
          wall(
              V3(-HALF, 0f, BACK), V3(2 * HALF, 0f, 0f), V3(0f, HEIGHT, 0f),
              Surface.WallPanel, V3(0f, 1f, 0f), 0.4f,
          )
        }
        .scene(lamps, AMBER * 0.14f)
  }

  private fun MeshBuilder.floor() {
    openness = { 0.55f + 0.45f * ease(0.9f, 2.4f, abs(it.x)) }
    for ((i, row) in rows.withIndex()) {
      val front = if (i == 0) 0f else row.z + 1.05f
      val back = if (i == rows.lastIndex) BACK else rows[i + 1].z + 1.05f
      wall(
          V3(-HALF, row.y, front), V3(2 * HALF, 0f, 0f), V3(0f, 0f, back - front),
          Surface.Carpet, V3(0f, 50f, 0f), 0.25f,
      )
      if (i == 0) continue
      sheet(24, 5, Surface.Carpet, facing = V3(0f, row.y, 40f)) { u, v ->
        val round = max(0f, v * 1.25f - 0.25f) * PI.toFloat() / 2
        val y = if (v < 0.2f) row.y - 0.3f else row.y - 0.05f + 0.05f * sin(round)
        V3((u * 2 - 1) * HALF, y, front + 0.05f * cos(round))
      }
      tube(2, 0.012f, Surface.WarmLight, 6, glow = 0.7f) {
        V3((it * 2 - 1) * HALF, row.y - 0.06f, front + 0.055f)
      }
    }
  }

  private fun MeshBuilder.sideWall(side: Float, lamps: MutableList<Lamp>) {
    val inside = V3(0f, 1.5f, BACK / 2)
    openness = { 0.5f + 0.5f * ease(0f, 0.8f, it.y) }
    wall(
        V3(side * HALF, 0f, 0f), V3(0f, 0f, BACK), V3(0f, HEIGHT, 0f),
        Surface.Mask, inside, 0.4f,
    )
    // Rounded timber battens with a padded section between them.
    var z = -0.4f
    while (z > BACK + 0.1f) {
      val padded = z < -2.2f && (-z - 2.2f) % 2.1f < 1.2f
      if (!padded) {
        sheet(6, 12, Surface.Wood, around = V3(side * HALF, HEIGHT / 2, z)) { u, v ->
          val angle = u * PI.toFloat()
          V3(side * (HALF - 0.055f * sin(angle)), HEIGHT * v, z + 0.04f * cos(angle))
        }
      }
      z -= 0.1f
    }
    for (i in 0..3) {
      val middle = -2.2f - 0.6f - i * 2.1f
      if (middle < BACK + 0.6f) break
      pillow(
          V3(side * (HALF - 0.02f), HEIGHT / 2 + 0.1f, middle),
          V3(0.07f, 1.35f, 0.6f), 0.06f, Surface.WallPanel, 3, Triple(0, 10, 6),
      )
      val lamp = V3(side * (HALF - 0.16f), 1.95f, middle)
      ball(lamp, V3(0.07f, 0.16f, 0.07f), Surface.WarmLight, 8, 0.75f)
      lathe(
          lamp - V3(0f, 0.2f, 0f), listOf(0.02f to 0f, 0.05f to 0.02f, 0.06f to 0.07f),
          Surface.Gold, 12,
      )
      lamps += Lamp(lamp + V3(-side * 0.2f, 0.1f, 0f), AMBER * 1.5f, 0.6f)
    }
    for (i in 0..5) {
      lamps += Lamp(V3(side * (HALF - 0.5f), HEIGHT - 0.3f, BACK * (i + 0.5f) / 6), VIOLET * 0.8f, 0.7f)
    }
  }

  private fun MeshBuilder.ceiling(lamps: MutableList<Lamp>) {
    val below = V3(0f, 1f, BACK / 2)
    openness = { 1f }
    wall(
        V3(-HALF, HEIGHT, 0f), V3(2 * HALF, 0f, 0f), V3(0f, 0f, BACK),
        Surface.Ceiling, below, 0.3f,
    )
    // A lowered panel with light spilling out around its edge.
    pillow(
        V3(0f, HEIGHT - 0.17f, BACK / 2), V3(HALF - 0.75f, 0.06f, -BACK / 2 - 0.8f), 0.055f,
        Surface.Mask, 3, Triple(6, 0, 10),
    )
    val x = HALF - 0.82f
    val near = -0.87f
    val far = BACK + 0.87f
    for (edge in
        listOf(
            V3(-x, 0f, near) to V3(-x, 0f, far),
            V3(x, 0f, near) to V3(x, 0f, far),
            V3(-x, 0f, near) to V3(x, 0f, near),
            V3(-x, 0f, far) to V3(x, 0f, far),
        )) {
      tube(2, 0.018f, Surface.VioletLight, 6, glow = 0.9f) {
        edge.first + (edge.second - edge.first) * it + V3(0f, HEIGHT - 0.09f, 0f)
      }
    }
    val random = Random(3)
    repeat(260) {
      val at =
          V3((random.nextFloat() * 2 - 1) * (x - 0.15f), HEIGHT - 0.234f, near + (far - near) * random.nextFloat())
      val size = 0.004f + 0.006f * random.nextFloat()
      lathe(at, listOf(0f to 0f, size to 0f), Surface.WarmLight, 5, 0.5f + random.nextFloat())
    }
    for (z in floatArrayOf(-2.5f, -5f, -7.5f)) lamps += Lamp(V3(0f, 2.7f, z), AMBER * 0.3f, 1.6f)
  }

  private fun MeshBuilder.front(lamps: MutableList<Lamp>) {
    openness = { 1f }
    wall(
        V3(-HALF, 0f, 0f), V3(2 * HALF, 0f, 0f), V3(0f, HEIGHT, 0f),
        Surface.Wall, V3(0f, 1f, -5f), 0.5f,
    )
    // A hidden glow above and below the picture.
    for (y in floatArrayOf(0.34f, 2.98f)) {
      lamps += Lamp(V3(-1.5f, y, -0.6f), VIOLET * 0.7f, 0.8f)
      lamps += Lamp(V3(1.5f, y, -0.6f), VIOLET * 0.7f, 0.8f)
    }
    for (side in floatArrayOf(-1f, 1f)) {
      val x = side * 3.2f
      pillow(V3(x, 0.72f, -0.36f), V3(0.17f, 0.7f, 0.2f), 0.05f, Surface.Wood, 4, Triple(0, 5, 0))
      for ((y, size) in listOf(0.45f to 0.12f, 0.8f to 0.12f, 1.14f to 0.055f)) {
        ball(V3(x, y, -0.56f), V3(size, size, 0.025f), Surface.Rubber, 8)
        tube(24, 0.01f, Surface.Metal, 6) {
          V3(x + size * cos(it * TURN), y + size * sin(it * TURN), -0.565f)
        }
      }
      plant(V3(side * 3.15f, 0f, -1.35f))
    }
    // A low cabinet.
    pillow(V3(0f, 0.16f, -0.35f), V3(2.4f, 0.13f, 0.22f), 0.045f, Surface.Wood, 4, Triple(14, 0, 0))
  }

  private fun MeshBuilder.plant(base: V3) {
    openness = { 0.6f + 0.4f * ease(0f, 0.7f, it.y) }
    lathe(
        base,
        listOf(0.13f to 0f, 0.17f to 0.03f, 0.2f to 0.3f, 0.19f to 0.34f, 0.16f to 0.33f, 0f to 0.31f),
        Surface.Plaster, 20,
    )
    for (i in 0 until 15) {
      val angle = i * 2.39996f
      val out = V3(cos(angle), 0f, sin(angle))
      val across = V3(-sin(angle), 0f, cos(angle))
      val reach = 0.22f + 0.24f * ((i * 7 % 15) / 15f)
      val height = 1.25f - reach * 1.1f
      // Long leaves that arch over.
      sheet(2, 9, Surface.Leaf, facing = base + V3(0f, 9f, 0f)) { u, v ->
        val width = 0.045f * sin((0.08f + 0.92f * v) * PI.toFloat()).coerceAtLeast(0f).pow(0.7f)
        val side = u * 2 - 1
        base +
            out * (reach * v.coerceAtLeast(0f).pow(1.7f)) +
            across * (side * width) +
            V3(0f, 0.3f + height * (v - 0.35f * v * v * v) + 0.012f * abs(side), 0f)
      }
    }
  }

  private fun MeshBuilder.seats() {
    val fine = recliner(4, 4)
    val snack = snack()
    for (at in chairs) add(fine, at, yaw = -at.x * 0.09f)
    for (row in rows) add(snack, row + V3(0.65f, 0.62f, 0.12f))
  }

  private fun recliner(smooth: Int, inner: Int) =
      MeshBuilder().apply {
        openness = { 0.3f + 0.7f * ease(0.05f, 0.75f, it.y) }
        val leather = Surface.Leather
        pillow(V3(0f, 0.2f, -0.05f), V3(0.5f, 0.15f, 0.42f), 0.07f, leather, smooth)
        pillow(
            V3(0f, 0.42f, 0.06f), V3(0.36f, 0.11f, 0.4f), 0.1f, leather, smooth,
            Triple(inner, 0, inner),
        ) {
          val bulge = (1 - (it.x / 0.37f).pow(2)) * (1 - ((it.z - 0.06f) / 0.42f).pow(2))
          if (it.y > 0.42f) it + V3(0f, 0.04f * bulge, 0f) else it
        }
        val lean: (V3) -> V3 = { V3(it.x, it.y, it.z - (it.y - 0.45f) * 0.2f + 0.35f * it.x * it.x) }
        pillow(
            V3(0f, 0.6f, -0.36f), V3(0.35f, 0.17f, 0.12f), 0.11f, leather, smooth,
            Triple(inner, 1, 0), warp = lean,
        )
        pillow(
            V3(0f, 0.86f, -0.35f), V3(0.33f, 0.14f, 0.13f), 0.12f, leather, smooth,
            Triple(inner, 1, 0), warp = lean,
        )
        pillow(
            V3(0f, 0.55f, -0.49f), V3(0.42f, 0.4f, 0.06f), 0.058f, leather, smooth,
            Triple(inner, 2, 0), warp = lean,
        )
        // The footrest is out.
        pillow(
            V3(0f, 0.4f, 0.62f), V3(0.33f, 0.055f, 0.16f), 0.05f, leather, smooth,
            Triple(inner, 0, 1),
        )
        for (side in floatArrayOf(-1f, 1f)) {
          pillow(
              V3(side * 0.47f, 0.44f, 0.0f), V3(0.11f, 0.19f, 0.43f), 0.105f, leather, smooth,
              Triple(0, 1, 3),
          ) {
            it + V3(0f, 0.025f * cos(it.z * 4), 0f)
          }
          cupHolder(V3(side * 0.47f, 0.6f, 0.26f))
        }
      }

  /** A cup holder let into a padded swelling of the armrest, with a metal rim and dark inside. */
  private fun MeshBuilder.cupHolder(at: V3) {
    val around = openness
    lathe(at, listOf(0.098f to 0f, 0.088f to 0.03f, 0.066f to 0.051f), Surface.Leather, 28)
    openness = { 1f }
    lathe(at, listOf(0.066f to 0.051f, 0.064f to 0.055f, 0.053f to 0.055f), Surface.Metal, 28)
    openness = { 0.1f }
    lathe(at, listOf(0.053f to 0.055f, 0.051f to 0.049f, 0f to 0.0485f), Surface.Rubber, 28)
    openness = around
  }

  /** A tub of popcorn, for the table between seats. */
  private fun snack() =
      MeshBuilder().apply {
        val random = Random(5)
        openness = { 1f }
        lathe(V3(0f, 0f, 0f), listOf(0f to 0f, 0.055f to 0f, 0.08f to 0.17f), Surface.PaintRed, 20)
        lathe(V3(0f, 0.168f, 0f), listOf(0.082f to 0f, 0.084f to 0.008f), Surface.PaintCream, 20)
        ball(V3(0f, 0.172f, 0f), V3(0.074f, 0.026f, 0.074f), Surface.Popcorn, 6)
        repeat(70) {
          val angle = random.nextFloat() * TURN
          val radius = 0.072f * random.nextFloat().pow(0.5f)
          val at =
              V3(cos(angle) * radius, 0.175f + 0.03f * (1 - radius / 0.072f) + 0.01f * random.nextFloat(), sin(angle) * radius)
          ball(at, V3(0.014f, 0.012f, 0.014f), Surface.Popcorn, 4)
        }
      }
}
