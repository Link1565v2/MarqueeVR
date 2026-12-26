package app.stormlight.cinema

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * A modelled place and its house lights. [unseen]: surfaces that are never drawn but stop what is
 * thrown, such as window glass.
 */
class Scene(val mesh: Mesh3, val lamps: List<Lamp>, val ambient: V3, val unseen: Mesh3? = null)

/** A point [x] along the screen from its middle, at height [y], and [forward] of its surface. */
fun ScreenPlacement.wrap(x: Float, y: Float, forward: Float): V3 {
  val radius = radius ?: return V3(this.x + x, y, z - forward)
  val angle = x / radius
  val reach = radius - forward
  return V3(this.x + reach * sin(angle), y, z - radius + reach * cos(angle))
}

/**
 * The physical screen that the film is shown on: a canvas with a padded border, fitted to the
 * picture, plus whatever holds it up in this place. Cheap enough to rebuild when the size changes.
 */
fun surround(
    environment: Environment,
    place: ScreenPlacement,
    scene: Scene,
    film: Boolean = false,
): Mesh3 =
    MeshBuilder()
        .apply {
          if (environment == Environment.LivingRoom) {
            television(place, film)
            return@apply
          }
          val border =
              when (environment) {
                Environment.DriveIn -> 0.35f
                Environment.Rooftop -> 0.14f
                Environment.Lounge -> 0.06f
                Environment.Club -> 0.1f
                Environment.Starlight -> 0.012f * place.width + 0.02f
                else -> 0.2f
              }
          // Never behind a film: so close together, bits of the pale canvas could show through it.
          if (!film) canvas(place)
          frame(place, border)
          when (environment) {
            Environment.Theatre -> drapes(place, opening = 10f, bottom = 0.02f, top = 9.4f)
            Environment.Palace -> drapes(place, opening = 7.6f, bottom = 0.4f, top = 9.4f)
            Environment.Starlight -> posts(place, border)
            Environment.DriveIn -> billboard(place)
            Environment.Rooftop -> stilts(place, border)
            else -> {}
          }
        }
        .build(scene.lamps, scene.ambient)

private fun pieces(place: ScreenPlacement) = if (place.radius == null) 10 else 32

private fun MeshBuilder.canvas(place: ScreenPlacement) {
  sheet(pieces(place), 8, Surface.Canvas, facing = V3(place.x, place.y, place.z - 100f)) { u, v ->
    val y = place.y + (v - 0.5f) * place.height
    place.wrap((u - 0.5f) * place.width, y, -0.02f)
  }
}

private fun MeshBuilder.frame(place: ScreenPlacement, border: Float) {
  // The border covers the last centimetre of the picture, which gives it a clean edge.
  val thick = min(0.035f, border * 0.45f)
  val lap = min(0.01f, place.width * 0.002f)
  val warp: (V3) -> V3 = { place.wrap(it.x, it.y, it.z) }
  for (side in floatArrayOf(-1f, 1f)) {
    pillow(
        V3(0f, place.y + side * (place.height / 2 + border / 2 - lap), 0f),
        V3(place.width / 2 + border - lap, border / 2, thick),
        thick * 0.9f, Surface.Mask, 3, Triple(pieces(place), 1, 0), warp = warp,
    )
    pillow(
        V3(side * (place.width / 2 + border / 2 - lap), place.y, 0f),
        V3(border / 2, place.height / 2, thick),
        thick * 0.9f, Surface.Mask, 3, Triple(1, 10, 0), warp = warp,
    )
  }
}

/** The pale front of the billboard, around the picture but never behind it. */
private fun MeshBuilder.billboard(place: ScreenPlacement) {
  val inside =
      V3(
          min(place.wrap(place.width / 2, 0f, 0f).x + 0.03f, DriveIn.BOARD_WIDTH - 0.02f),
          min(place.height / 2 + 0.03f, DriveIn.BOARD_HEIGHT - 0.02f),
          0f,
      )
  val outside = V3(DriveIn.BOARD_WIDTH, DriveIn.BOARD_HEIGHT, 0f)
  val facing = V3(place.x, place.y, place.z - 100f)
  // Finest beside the picture, where its glow changes quickly.
  sheet(160, 12, Surface.Plaster, facing = facing) { u, v ->
    val side = u * 4
    val along = (side - floor(side)) * 2 - 1
    val (x, y) =
        when (side.toInt() % 4) {
          0 -> along to 1f
          1 -> 1f to -along
          2 -> -along to -1f
          else -> -1f to along
        }
    val half = inside + (outside - inside) * (v * v)
    V3(place.x + x * half.x, place.y + y * half.y, DriveIn.BOARD_FRONT)
  }
}

/** Stage curtains in front of the screen, drawn in until they frame the picture. */
private fun MeshBuilder.drapes(
    place: ScreenPlacement,
    opening: Float,
    bottom: Float,
    top: Float,
) {
  val side = place.wrap(place.width / 2, 0f, 0f)
  val depth = place.z - 0.28f
  // Just clear of the picture, so they never cover it from any seat. The sides of a curved screen
  // stand in front of the curtains, which then reach in behind them.
  val edge = if (side.z > depth + 0.2f) side.x + 0.05f else side.x - 0.1f
  val gap = opening - edge
  if (gap < 0.12f) return
  for (side in floatArrayOf(-1f, 1f)) {
    val folds = (gap / 0.18f).toInt().coerceAtLeast(1)
    curtain(side * edge, side * opening, bottom, { top }, depth, folds)
  }
}

/**
 * Steel legs that carry the screen, braced behind and joined under the picture. They stand behind the frame's
 * sides, never behind the picture itself.
 */
private fun MeshBuilder.stilts(place: ScreenPlacement, border: Float) {
  val low = place.y - place.height / 2 - border
  val top = place.y + place.height / 2 + border * 0.5f
  val edges =
      floatArrayOf(-1f, 1f).map { side ->
        val at = place.wrap(side * (place.width / 2 + border * 0.6f), place.y, -0.16f)
        val leg = V3(at.x + side * 0.03f, 0f, at.z)
        pillow(V3(leg.x, top / 2, leg.z), V3(0.085f, top / 2, 0.085f), 0.015f, Surface.SeatFrame, 1, Triple(0, 8, 0))
        // A splayed brace, from high on the leg down to the roof behind.
        val foot = V3(leg.x, 0f, leg.z + 1.9f)
        tube(4, 0.055f, Surface.SeatFrame, 6) { V3(leg.x, low + place.height * 0.55f, leg.z) * (1 - it) + foot * it }
        for (plate in listOf(leg, foot)) {
          pillow(plate + V3(0f, 0.03f, 0f), V3(0.24f, 0.03f, 0.24f), 0.01f, Surface.SeatFrame, 1)
        }
        leg
      }
  // Beams across, one right under the frame and one near the roof.
  val (left, right) = edges
  for (y in floatArrayOf(low - 0.12f, 0.45f)) {
    tube(4, 0.055f, Surface.SeatFrame, 6) { left + (right - left) * it + V3(0f, y, 0f) }
  }
}

private fun MeshBuilder.posts(place: ScreenPlacement, border: Float) {
  val size = border * 0.45f
  for (side in floatArrayOf(-1f, 1f)) {
    val x = side * place.width * 0.36f
    val low = place.y - place.height / 2 - border / 2
    val top = place.wrap(x, low + place.height * 0.4f, -0.06f - size)
    tube(6, size, Surface.Metal, 12) { V3(top.x, top.y * it, top.z) }
    tube(6, size * 0.7f, Surface.Metal, 10) {
      V3(top.x, top.y * 0.9f * it, top.z + (1 - it) * place.height * 0.4f)
    }
  }
}
