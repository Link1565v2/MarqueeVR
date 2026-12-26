package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val COOL = V3(0.80f, 0.88f, 1f)
private val BLUE = V3(0.16f, 0.42f, 1f)

/** A dark hall built around a curved screen that fills the viewer's whole field of view. */
object Giant :
    Hall(
        screenY = 9.1f,
        maxWidth = 26f,
        maxHeight = 16f,
        halfWidth = 14.6f,
        carpet = Surface.Acoustic,
        arms = Surface.SeatFrame,
        fabric = Surface.SeatBlue,
        seatsTo = 11.2f,
        rowCount = 11,
        firstRow = -9.5f,
        rise = 0.62f,
        viewerRows = listOf(2, 5, 9),
        maxRadius = 32f,
    ) {
  private const val HEIGHT = 18.6f
  private const val BAYS = 6

  override fun build(viewer: Int?): Scene {
    val lamps = ArrayList<Lamp>()
    return MeshBuilder()
        .apply {
          rows(viewer)
          shell()
          for (side in floatArrayOf(-1f, 1f)) side(side, lamps)
          ceiling(lamps)
          footlights(lamps)
        }
        .scene(lamps, COOL * 0.13f)
  }

  private fun MeshBuilder.shell() {
    val middle = V3(0f, 6f, back / 2)
    openness = { 1f }
    wall(
        V3(-halfWidth, 0f, 0f), V3(2 * halfWidth, 0f, 0f), V3(0f, HEIGHT, 0f), Surface.Mask, middle,
        1.2f,
    )
    wall(
        V3(-halfWidth, 0f, back), V3(2 * halfWidth, 0f, 0f), V3(0f, HEIGHT, 0f), Surface.Acoustic,
        middle, 0.9f,
    )
    wall(
        V3(-halfWidth, HEIGHT, 0f), V3(2 * halfWidth, 0f, 0f), V3(0f, 0f, back), Surface.Mask,
        middle, 0.9f,
    )
    for (side in floatArrayOf(-1f, 1f)) {
      openness = { 0.35f + 0.65f * ease(0f, 1.5f, it.y - floorAt(it.z)) }
      wall(
          V3(side * halfWidth, 0f, 0f), V3(0f, 0f, back), V3(0f, HEIGHT, 0f), Surface.Mask, middle,
          0.7f,
      )
    }
  }

  /** Tall padded panels with a strip of blue light in every gap. */
  private fun MeshBuilder.side(side: Float, lamps: MutableList<Lamp>) {
    val start = -3.6f
    val bay = (start - back - 0.3f) / BAYS
    for (i in 0 until BAYS) {
      val z = start - bay * (i + 0.5f)
      val low = floorAt(z - bay / 2) + 0.35f
      openness = { 0.45f + 0.55f * ease(0f, 1.6f, it.y - floorAt(it.z)) }
      val tiers = 3
      val tall = (HEIGHT - 0.9f - low) / tiers
      for (tier in 0 until tiers) {
        // Each panel leans in a little at the top, like shingles.
        val middle = V3(side * (halfWidth - 0.2f), low + tall * (tier + 0.5f), z)
        pillow(
            middle, V3(0.13f, tall / 2 - 0.05f, bay / 2 - 0.16f), 0.1f, Surface.Acoustic, 2,
            Triple(0, 6, 4),
        ) {
          V3(it.x - side * 0.22f * ((it.y - middle.y) / tall + 0.5f), it.y, it.z)
        }
      }
      if (i == 0) continue
      val gap = z + bay / 2
      val foot = floorAt(gap) + 0.5f
      openness = { 1f }
      tube(10, 0.028f, Surface.BlueLight, 6, glow = 0.8f) {
        V3(side * (halfWidth - 0.1f), foot + (HEIGHT - 1.2f - foot) * it, gap)
      }
      for (k in 0..3) {
        val y = foot + (HEIGHT - 1.2f - foot) * (k + 0.5f) / 4
        lamps += Lamp(V3(side * (halfWidth - 0.75f), y, gap), BLUE * 0.8f, 1.1f)
      }
    }
  }

  /** Dark beams that follow the curve of the screen, with small downlights between them. */
  private fun MeshBuilder.ceiling(lamps: MutableList<Lamp>) {
    for (i in 0..5) {
      val z = -3.4f - i * 3.3f
      openness = { 1f }
      pillow(
          V3(0f, HEIGHT - 0.3f, z), V3(halfWidth - 0.5f, 0.26f, 0.42f), 0.12f, Surface.Acoustic, 2,
          Triple(20, 0, 0),
      ) {
        V3(it.x, it.y, it.z - it.x * it.x / 64f)
      }
      for (j in -3..3) {
        val x = j * 3.6f
        val at = V3(x, HEIGHT - 0.585f, z - x * x / 64f)
        lathe(at, listOf(0f to 0f, 0.11f to 0f), Surface.WarmLight, 12, 0.8f)
        lathe(at, listOf(0.11f to 0.01f, 0.13f to -0.012f, 0.15f to 0.03f), Surface.Metal, 12)
      }
      for (x in floatArrayOf(-7.5f, 0f, 7.5f)) {
        lamps += Lamp(V3(x, HEIGHT - 3.5f, z), COOL * 0.55f, 5.5f)
      }
    }
  }

  /** A low black kerb under the screen, washed in blue from behind. */
  private fun MeshBuilder.footlights(lamps: MutableList<Lamp>) {
    openness = { 1f }
    val line: (Float) -> Float = { -3.1f - 1.2f * (1 - cos(it * PI.toFloat() / 2)) }
    sheet(48, 6, Surface.SeatFrame, facing = V3(0f, 3f, -30f)) { u, v ->
      val x = u * 2 - 1
      val angle = v * PI.toFloat() / 2
      V3(x * (halfWidth - 0.1f), 0.45f * sin(angle), line(x) + 0.3f * (1 - cos(angle)))
    }
    tube(48, 0.025f, Surface.BlueLight, 6, glow = 0.7f) {
      val x = it * 2 - 1
      V3(x * (halfWidth - 0.1f), 0.05f, line(x) - 0.05f)
    }
    for (i in -3..3) lamps += Lamp(V3(i * 4f, 0.35f, -5.1f), BLUE * 0.7f, 1.1f)
  }
}
