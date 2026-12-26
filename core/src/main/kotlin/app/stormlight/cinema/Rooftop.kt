package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private val FESTOON = V3(1f, 0.66f, 0.36f)
private val STREET = V3(1f, 0.56f, 0.28f)
private val HAZE = V3(1f, 0.55f, 0.42f)
private const val TURN = 2 * PI.toFloat()

/** A terrace high above a city at night, with the screen on steel legs and the skyline behind it. */
object Rooftop : Venue(4.6f, -0.25f, 11f, 5.4f, menuLift = 0.12f) {
  /** Half the width of the roof, and of the timber decks on it. */
  private const val HALF = 9.5f
  private const val DECK = 6.4f
  private const val BACK = -23f
  private const val PARAPET = 1.05f
  /** The edge of the roof behind the screen, with room for its legs to be braced. */
  private const val FRONT = 2.9f

  private enum class Kind(val armrest: V3) {
    /** A steamer chair with its leg rest out, and broad wooden arms. */
    Lounger(V3(0.37f, 0.622f, 0.02f)),
    /** With a small table on each side. */
    Beanbag(V3(0.56f, 0.45f, 0.06f)),
    Deckchair(V3(0.35f, 0.622f, 0.02f)),
    /** Room beside the viewer, on the seat. */
    Sofa(V3(0.3f, 0.485f, 0.06f)),
  }

  private class Row(val z: Float, val y: Float, val kind: Kind, val across: List<Float>)

  private fun mirrored(vararg x: Float) = listOf(0f) + x.toList() + x.map { -it }

  private val rows =
      listOf(
          Row(-7.6f, 0f, Kind.Lounger, mirrored(1.45f, 2.9f, 4.35f)),
          Row(-10.3f, 0.35f, Kind.Beanbag, mirrored(1.35f, 2.7f, 4.05f)),
          Row(-12.95f, 0.7f, Kind.Deckchair, mirrored(1.05f, 2.1f, 3.15f, 4.2f)),
          Row(-15.6f, 1.05f, Kind.Sofa, mirrored(0.72f, 2.34f, 3.06f, 4.7f)),
      )

  private class Place(val at: V3, val kind: Kind)

  private val places =
      rows.flatMap { row -> row.across.map { Place(V3(it, row.y, row.z + bend(it)), row.kind) } }

  /** The ends of the rows come forward a little. */
  private fun bend(x: Float) = x * x * 0.012f

  override val chairs = places.map { it.at }
  override val presets by lazy { listOf(0, 2, 3).map { r -> places.indexOfFirst { it.at.x == 0f && it.at.z == rows[r].z } } }

  /** Furniture faces the way the viewer does. A sofa's seats all face straight ahead. */
  override fun chairYaw(index: Int): Float {
    val place = places.getOrNull(index) ?: return 0f
    return if (place.kind == Kind.Sofa) 0f else facing(place.at) * PI.toFloat() / 180
  }

  override fun armrestAt(index: Int) = places.getOrNull(index)?.kind?.armrest ?: armrest

  override fun build(viewer: Int?): Scene {
    val lamps = ArrayList<Lamp>()
    return MeshBuilder()
        .apply {
          seats()
          decks(lamps)
          roof()
          front(lamps)
          parapet()
          planters()
          festoon(lamps)
          stairs(lamps)
          tank(V3(5.6f, 0f, -20.6f))
          machines()
          speakers()
          city(lamps)
        }
        .scene(lamps, V3(0.09f, 0.11f, 0.19f))
  }

  // ---- The terrace ----

  /** Timber platforms, each a step up from the one in front. */
  private fun MeshBuilder.decks(lamps: MutableList<Lamp>) {
    val up = V3(0f, 90f, 0f)
    for ((i, row) in rows.withIndex()) {
      if (i == 0) continue
      val front = row.z + EDGE
      val back = if (i == rows.lastIndex) row.z - 1.5f else rows[i + 1].z + EDGE
      openness = { if (abs(it.x) < 5f && it.z < row.z + 0.6f) 0.7f else 0.95f }
      wall(V3(-DECK, row.y, front), V3(2 * DECK, 0f, 0f), V3(0f, 0f, back - front), Surface.Deck, up, 0.8f)
      val under = if (i == 1) 0f else rows[i - 1].y
      openness = { 0.35f + 0.6f * ease(under, row.y, it.y) }
      wall(V3(-DECK, under, front), V3(2 * DECK, 0f, 0f), V3(0f, row.y - under, 0f), Surface.Wood, V3(0f, 1f, 90f), 0.8f)
      for (side in floatArrayOf(-1f, 1f)) {
        openness = { 0.3f + 0.6f * ease(0f, row.y, it.y) }
        wall(
            V3(side * DECK, 0f, front), V3(0f, 0f, back - front), V3(0f, row.y, 0f), Surface.Wood,
            V3(side * 90f, 0f, front), 0.8f)
        // Half a step up, with a soft light over it.
        openness = { 0.8f }
        val x = side * 5.7f
        pillow(V3(x, under + 0.0875f, front + 0.17f), V3(0.5f, 0.0875f, 0.17f), 0.02f, Surface.Deck, 1)
        lamps += Lamp(V3(x, row.y + 0.25f, front + 0.5f), FESTOON * 0.7f, 0.5f)
      }
    }
    // The back of the last platform.
    val last = rows.last()
    openness = { 0.3f + 0.6f * ease(0f, last.y, it.y) }
    wall(
        V3(-DECK, 0f, last.z - 1.5f), V3(2 * DECK, 0f, 0f), V3(0f, last.y, 0f), Surface.Wood,
        V3(0f, 0f, -90f), 0.8f)
  }

  /** The flat roof: only what the platforms leave open. */
  private fun MeshBuilder.roof() {
    val up = V3(0f, 90f, 0f)
    val front = rows[1].z + EDGE
    val rear = rows.last().z - 1.5f
    openness = { 0.55f + 0.4f * ease(0f, 1.2f, HALF - abs(it.x)) * ease(0f, 1f, FRONT - it.z) }
    // The front row stands on timber too, laid flat on the roof.
    wall(V3(-DECK, 0f, -5.4f), V3(2 * DECK, 0f, 0f), V3(0f, 0f, front + 5.4f), Surface.Deck, up, 0.8f)
    wall(V3(-DECK, 0f, FRONT), V3(2 * DECK, 0f, 0f), V3(0f, 0f, -5.4f - FRONT), Surface.Concrete, up, 0.8f)
    for (side in floatArrayOf(-1f, 1f)) {
      wall(
          V3(side * DECK, 0f, FRONT), V3(side * (HALF - DECK), 0f, 0f), V3(0f, 0f, rear - FRONT),
          Surface.Concrete, up, 1f)
    }
    wall(V3(-HALF, 0f, rear), V3(2 * HALF, 0f, 0f), V3(0f, 0f, BACK - rear), Surface.Concrete, up, 1f)
  }

  /** Low planting along the edge behind the screen, whose legs are part of its surround. */
  private fun MeshBuilder.front(lamps: MutableList<Lamp>) {
    for (i in -4..4) planter(V3(i * 2f, 0f, FRONT - 0.5f), 0.88f, 0.32f, 0.42f, i + 20, shrubs = 3, tall = 0.3f)
    for (side in floatArrayOf(-1f, 1f)) lamps += Lamp(V3(side * 8.4f, 0.8f, FRONT - 1.3f), FESTOON * 0.6f, 1.1f)
  }

  /** The wall round the roof's edge. The coping's edge keeps the city below out of sight of it. */
  private fun MeshBuilder.parapet() {
    openness = { 0.45f + 0.5f * ease(0f, 0.8f, it.y) }
    val middle = (FRONT + BACK) / 2
    val half = (FRONT - BACK) / 2
    for (side in floatArrayOf(-1f, 1f)) {
      wall(
          V3(side * HALF, 0f, FRONT), V3(0f, 0f, BACK - FRONT), V3(0f, PARAPET, 0f), Surface.Brick,
          V3(0f, 0.5f, middle), 0.9f)
      pillow(
          V3(side * (HALF + 0.12f), PARAPET + 0.05f, middle), V3(0.2f, 0.06f, half), 0.025f, Surface.Concrete, 1,
          Triple(0, 0, 18))
    }
    for ((z, out) in listOf(BACK to -0.12f, FRONT to 0.12f)) {
      wall(V3(-HALF, 0f, z), V3(2 * HALF, 0f, 0f), V3(0f, PARAPET, 0f), Surface.Brick, V3(0f, 0.5f, middle), 0.9f)
      pillow(
          V3(0f, PARAPET + 0.05f, z + out), V3(HALF + 0.32f, 0.06f, 0.2f), 0.025f, Surface.Concrete, 1,
          Triple(14, 0, 0))
    }
  }

  private fun MeshBuilder.planters() {
    for (side in floatArrayOf(-1f, 1f)) for (i in 0 until 6) {
      val z = -3.6f - i * 2.9f
      planter(V3(side * 8.75f, 0f, z), 0.38f, 0.95f, 0.5f, i * 2 + if (side > 0) 1 else 0, 3, tall = 0.42f)
    }
  }

  /** A timber box [x] by [z] (half sizes) with clipped shrubs in a row along its longer side. */
  private fun MeshBuilder.planter(at: V3, x: Float, z: Float, high: Float, seed: Int, shrubs: Int, tall: Float) {
    openness = { 0.5f + 0.45f * ease(0f, high, it.y) }
    pillow(at + V3(0f, high / 2, 0f), V3(x, high / 2, z), 0.02f, Surface.Wood, 1)
    val random = Random(seed)
    val along = max(x, z)
    for (i in 0 until shrubs) {
      val t = ((i + 0.5f) / shrubs * 2 - 1) * along * 0.92f
      val middle = at + if (x > z) V3(t, high + tall * 0.25f, 0f) else V3(0f, high + tall * 0.25f, t)
      val size = V3(if (x > z) along / shrubs * 1.15f else x * 0.95f, tall * (0.8f + 0.4f * random.nextFloat()), if (x > z) z * 0.95f else along / shrubs * 1.15f)
      val phase = random.nextFloat() * 6f
      openness = { 0.35f + 0.6f * ease(high, high + tall, it.y) }
      sheet(11, 6, Surface.Leaf, around = middle) { u, v ->
        val a = u * TURN
        val b = v * PI.toFloat()
        val bump = 1 + 0.12f * sin(3 * a + phase) * sin(3 * b)
        middle + V3(cos(a) * sin(b) * size.x, cos(b) * size.y, sin(a) * sin(b) * size.z) * bump
      }
    }
  }

  /** Strings of bulbs over the seats, high enough that nobody looks through them at the picture. */
  private fun MeshBuilder.festoon(lamps: MutableList<Lamp>) {
    openness = { 1f }
    val top = 5.7f
    val posts = listOf(V3(-8.2f, 0f, -11.6f), V3(8.2f, 0f, -14f), V3(-8.2f, 0f, -16.4f), V3(8.2f, 0f, -18.8f))
    val twins = posts.map { V3(-it.x, 0f, it.z) }
    for (post in posts + twins) {
      tube(4, 0.055f, Surface.SeatFrame, 7) { post + V3(0f, top * it, 0f) }
      lathe(post, listOf(0.2f to 0f, 0.2f to 0.05f, 0.05f to 0.08f), Surface.SeatFrame, 10)
    }
    fun string(from: V3, to: V3, bulbs: Int, sag: Float) {
      fun wire(t: Float) = from + (to - from) * t + V3(0f, top - 0.08f - 4 * t * (1 - t) * sag, 0f)
      tube(12, 0.02f, Surface.Rubber, 4, path = ::wire)
      for (i in 1..bulbs) {
        val at = wire(i / (bulbs + 1f)) - V3(0f, 0.12f, 0f)
        ball(at, V3(0.065f, 0.08f, 0.065f), Surface.WarmLight, 6, 0.8f)
      }
      for (t in floatArrayOf(0.2f, 0.5f, 0.8f)) lamps += Lamp(wire(t) - V3(0f, 0.3f, 0f), FESTOON * 0.8f, 2.5f)
    }
    for ((a, b) in posts.zipWithNext()) string(a, b, 13, 0.7f)
    for (list in listOf(posts, twins)) for (i in 0..1) string(list[i], list[i + 2].let { V3(list[i].x, 0f, it.z) }, 5, 0.35f)
  }

  /** The way up: a brick stair house with a lamp over its door. */
  private fun MeshBuilder.stairs(lamps: MutableList<Lamp>) {
    val left = -8.4f
    val right = -4.6f
    val front = -19.4f
    val high = 2.9f
    val out = V3(-6.5f, 1.5f, 60f)
    openness = { 0.4f + 0.6f * ease(0f, 1f, it.y) }
    // Built round the doorway, so that nothing lies behind the door.
    val doorLeft = -7.0f
    val doorRight = -6.0f
    val doorTop = 2.1f
    wall(V3(left, 0f, front), V3(doorLeft - left, 0f, 0f), V3(0f, high, 0f), Surface.Brick, out, 0.7f)
    wall(V3(doorRight, 0f, front), V3(right - doorRight, 0f, 0f), V3(0f, high, 0f), Surface.Brick, out, 0.7f)
    wall(V3(doorLeft, doorTop, front), V3(1f, 0f, 0f), V3(0f, high - doorTop, 0f), Surface.Brick, out, 0.7f)
    pillow(V3(-6.5f, doorTop / 2, front - 0.05f), V3(0.5f, doorTop / 2, 0.04f), 0.02f, Surface.PaintBlue, 1, Triple(3, 5, 0))
    ball(V3(-6.13f, 1.0f, front + 0.03f), V3(0.035f, 0.035f, 0.035f), Surface.Metal, 5)
    for (x in floatArrayOf(left, right)) {
      wall(
          V3(x, 0f, front), V3(0f, 0f, BACK + 0.4f - front), V3(0f, high, 0f), Surface.Brick,
          V3(if (x == left) -60f else 60f, 1f, front), 0.7f)
    }
    wall(V3(left, 0f, BACK + 0.4f), V3(right - left, 0f, 0f), V3(0f, high, 0f), Surface.Brick, V3(-6.5f, 1f, -60f), 1f)
    pillow(
        V3(-6.5f, high + 0.08f, (front + BACK + 0.4f) / 2),
        V3((right - left) / 2 + 0.15f, 0.09f, (front - BACK - 0.4f) / 2 + 0.15f), 0.03f, Surface.Concrete, 1)
    openness = { 1f }
    val lamp = V3(-6.5f, 2.38f, front + 0.12f)
    ball(lamp, V3(0.13f, 0.09f, 0.08f), Surface.WarmLight, 6, 0.8f)
    lamps += Lamp(lamp + V3(0f, -0.1f, 0.35f), FESTOON * 1.6f, 0.9f)
  }

  /** An old timber water tank on steel legs. */
  private fun MeshBuilder.tank(at: V3) {
    val low = 2.5f
    val high = 2.4f
    openness = { 0.6f + 0.4f * ease(0f, 3f, it.y) }
    for (a in 0..3) {
      val out = V3(cos(a * TURN / 4 + TURN / 8), 0f, sin(a * TURN / 4 + TURN / 8))
      tube(4, 0.07f, Surface.SeatFrame, 6) { at + out * (1.35f - 0.15f * it) + V3(0f, low * it, 0f) }
      val next = V3(-out.z, 0f, out.x)
      tube(4, 0.035f, Surface.SeatFrame, 4) { at + (out * (1 - it) + next * it) * 1.28f + V3(0f, 0.5f + 1.6f * it, 0f) }
    }
    openness = { 0.7f + 0.3f * ease(low, low + 1f, it.y) }
    pillow(at + V3(0f, low, 0f), V3(1.35f, 0.08f, 1.35f), 0.02f, Surface.Wood, 1)
    val foot = at + V3(0f, low + 0.08f, 0f)
    sheet(24, 5, Surface.Wood, around = foot + V3(0f, high / 2, 0f)) { u, v ->
      val a = u * TURN
      foot + V3(cos(a) * (1.3f - 0.05f * v), high * v, sin(a) * (1.3f - 0.05f * v))
    }
    for (y in floatArrayOf(0.35f, 1.2f, 2.05f)) {
      val r = 1.31f - 0.02f * y
      lathe(foot, listOf(r to y - 0.05f, r + 0.04f to y - 0.03f, r + 0.04f to y + 0.03f, r to y + 0.05f), Surface.SeatFrame, 24)
    }
    lathe(foot + V3(0f, high, 0f), listOf(1.45f to -0.03f, 1.45f to 0.03f, 0.05f to 0.75f), Surface.Acoustic, 24)
  }

  /** A loudspeaker on each side of the picture. */
  private fun MeshBuilder.speakers() {
    for (side in floatArrayOf(-1f, 1f)) {
      val at = V3(side * 8.6f, 0f, -2.1f)
      openness = { 0.6f + 0.4f * ease(0f, 1f, it.y) }
      tube(4, 0.04f, Surface.SeatFrame, 6) { at + V3(0f, 1.5f * it, 0f) }
      lathe(at, listOf(0.32f to 0f, 0.32f to 0.04f, 0.04f to 0.07f), Surface.SeatFrame, 14)
      pillow(at + V3(0f, 1.95f, 0f), V3(0.24f, 0.46f, 0.22f), 0.03f, Surface.SeatFrame, 1)
      for ((y, size) in listOf(1.78f to 0.17f, 2.2f to 0.1f)) {
        ball(at + V3(0f, y, -0.215f), V3(size, size, 0.03f), Surface.Rubber, 7)
      }
    }
  }

  /** Vents and air conditioners, along the back. */
  private fun MeshBuilder.machines() {
    openness = { 0.45f + 0.5f * ease(0f, 1f, it.y) }
    for ((x, z, size) in listOf(Triple(-1.6f, -20.6f, 1f), Triple(-0.5f, -21.6f, 0.75f), Triple(1.0f, -20.3f, 0.85f))) {
      lathe(
          V3(x, 0f, z),
          listOf(0.17f to 0f, 0.17f to 0.75f, 0.33f to 0.8f, 0.31f to 0.93f, 0.15f to 1.05f, 0f to 1.08f)
              .map { it.first * size to it.second * size },
          Surface.Canvas, 14)
    }
    for (x in floatArrayOf(2.6f, -3.4f)) {
      val at = V3(x, 0.55f, -21.9f)
      pillow(at, V3(0.6f, 0.45f, 0.4f), 0.04f, Surface.Canvas, 1)
      // The fan's opening is a dark, raised ring's worth of cowl on top.
      lathe(at + V3(0f, 0.45f, 0f), listOf(0.34f to 0f, 0.31f to 0.1f), Surface.SeatFrame, 16)
      lathe(at + V3(0f, 0.45f, 0f), listOf(0.31f to 0.1f, 0f to 0.08f), Surface.Mask, 16)
    }
  }

  // ---- Seats ----

  private fun MeshBuilder.seats() {
    val colours = listOf(Surface.Teal, Surface.Rust, Surface.Linen)
    val loungers = listOf(Surface.Linen, Surface.Teal).associateWith(::lounger)
    val beanbags = colours.associateWith(::beanbag)
    val deckchairs = listOf(Surface.Teal, Surface.Rust).associateWith(::deckchair)
    val table = table()
    for ((i, place) in places.withIndex()) {
      val at = place.at
      val step = Math.round(at.x / 1.05f) + 12
      when (place.kind) {
        Kind.Lounger -> add(loungers.getValue(if (step % 2 == 0) Surface.Linen else Surface.Teal), at, chairYaw(i))
        Kind.Beanbag -> add(beanbags.getValue(colours[step % 3]), at, chairYaw(i))
        Kind.Deckchair -> add(deckchairs.getValue(if (step % 2 == 0) Surface.Teal else Surface.Rust), at, chairYaw(i))
        Kind.Sofa -> {} // Below: several seats share one.
      }
    }
    val beans = places.filter { it.kind == Kind.Beanbag }.map { it.at }
    val pitch = 1.35f
    for (i in -4..3) {
      val x = (i + 0.5f) * pitch
      add(table, V3(x, beans[0].y, rows[1].z + 0.06f + bend(x)))
    }
    val sofas = rows[3]
    add(sofa(3, Surface.Linen), V3(0f, sofas.y, sofas.z))
    for (side in floatArrayOf(-1f, 1f)) {
      add(sofa(2, Surface.Linen), V3(side * 2.7f, sofas.y, sofas.z + bend(2.7f)))
      add(sofa(1, Surface.Teal), V3(side * 4.7f, sofas.y, sofas.z + bend(4.7f)))
    }
  }

  private fun MeshBuilder.box(at: V3, half: V3, surface: Surface) = pillow(at, half, 0f, surface, 0)

  private fun lounger(fabric: Surface) =
      MeshBuilder().apply {
        openness = { 0.35f + 0.65f * ease(0.05f, 0.6f, it.y) }
        pillow(V3(0f, 0.41f, 0.02f), V3(0.27f, 0.06f, 0.29f), 0.05f, fabric, 2)
        pillow(V3(0f, 0.75f, -0.31f), V3(0.27f, 0.34f, 0.055f), 0.05f, fabric, 2, Triple(0, 2, 0)) {
          it - V3(0f, 0f, (it.y - 0.42f) * 0.38f)
        }
        pillow(V3(0f, 0.97f, -0.42f), V3(0.2f, 0.075f, 0.05f), 0.048f, Surface.Rust, 2)
        pillow(V3(0f, 0.39f, 0.76f), V3(0.27f, 0.055f, 0.42f), 0.05f, fabric, 2, Triple(0, 0, 2)) {
          it - V3(0f, 0.1f * ease(0.4f, 1.2f, it.z), 0f)
        }
        for (side in floatArrayOf(-1f, 1f)) {
          pillow(V3(side * 0.37f, 0.6f, 0f), V3(0.075f, 0.02f, 0.3f), 0.018f, Surface.Wood, 1)
          box(V3(side * 0.37f, 0.29f, 0.2f), V3(0.025f, 0.29f, 0.025f), Surface.Wood)
          box(V3(side * 0.37f, 0.29f, -0.24f), V3(0.025f, 0.29f, 0.025f), Surface.Wood)
          box(V3(side * 0.31f, 0.3f, 0.36f), V3(0.022f, 0.035f, 0.78f), Surface.Wood)
          box(V3(side * 0.31f, 0.14f, 1.02f), V3(0.024f, 0.14f, 0.024f), Surface.Wood)
        }
      }

  /** A folding wooden chair with a striped canvas sling. */
  private fun deckchair(stripe: Surface) =
      MeshBuilder().apply {
        openness = { 0.4f + 0.6f * ease(0.05f, 0.7f, it.y) }
        fun sling(t: Float): V3 {
          // From the front bar, down under the sitter, and up to the top of the back.
          val a = V3(0f, 0.43f, 0.3f)
          val b = V3(0f, 0.33f, -0.26f)
          val c = V3(0f, 1.05f, -0.5f)
          return a * ((1 - t) * (1 - t)) + b * (2 * t * (1 - t)) + c * (t * t)
        }
        for (i in 0 until 5) {
          val from = -0.25f + i * 0.1f
          sheet(1, 9, if (i % 2 == 0) stripe else Surface.Linen, facing = V3(0f, 3f, 3f)) { u, v ->
            sling(v) + V3(from + 0.1f * u, 0f, 0f)
          }
        }
        for (z in listOf(sling(0f), sling(1f))) pillow(z, V3(0.29f, 0.02f, 0.02f), 0.018f, Surface.Wood, 1)
        for (side in floatArrayOf(-1f, 1f)) {
          val x = side * 0.29f
          tube(4, 0.02f, Surface.Wood, 4) { V3(x, 0.02f + 1.05f * it, 0.12f - 0.63f * it) }
          tube(4, 0.02f, Surface.Wood, 4) { V3(x, 0.02f + 0.41f * it, -0.42f + 0.72f * it) }
          pillow(V3(side * 0.35f, 0.6f, -0.02f), V3(0.065f, 0.02f, 0.28f), 0.018f, Surface.Wood, 1)
          box(V3(side * 0.35f, 0.29f, 0.2f), V3(0.02f, 0.29f, 0.02f), Surface.Wood)
        }
      }

  private fun beanbag(fabric: Surface) =
      MeshBuilder().apply {
        openness = { 0.35f + 0.65f * ease(0f, 0.5f, it.y) }
        val middle = V3(0f, 0.3f, -0.1f)
        // Slumped: a hollow to sit in, and a fat back behind it.
        sheet(20, 12, fabric, around = middle) { u, v ->
          val a = u * TURN
          val b = v * PI.toFloat()
          val r = sin(b).coerceAtLeast(0f)
          val x = cos(a) * r * (0.44f + 0.015f * sin(6 * a))
          val z = sin(a) * r * 0.5f - 0.1f
          val back = ease(0.02f, 0.42f, -z)
          V3(x, (cos(b) * 0.5f + 0.5f) * (0.43f + 0.52f * back) + 0.05f * x * x, z - 0.12f * back * cos(b))
        }
      }

  private fun table() =
      MeshBuilder().apply {
        openness = { 0.4f + 0.6f * ease(0f, 0.4f, it.y) }
        lathe(V3(0f, 0f, 0f), listOf(0f to 0.41f, 0.24f to 0.41f, 0.25f to 0.43f, 0.24f to 0.448f, 0f to 0.448f), Surface.Wood, 16)
        lathe(V3(0f, 0f, 0f), listOf(0.15f to 0f, 0.13f to 0.03f, 0.03f to 0.05f, 0.03f to 0.41f), Surface.SeatFrame, 10)
      }

  /** A sofa for [seats], its middle at the origin. */
  private fun sofa(seats: Int, fabric: Surface) =
      MeshBuilder().apply {
        openness = { 0.3f + 0.7f * ease(0.05f, 0.7f, it.y) }
        val pitch = 0.72f
        val half = seats * pitch / 2 + 0.12f
        pillow(V3(0f, 0.2f, -0.02f), V3(half, 0.12f, 0.4f), 0.03f, fabric, 1, Triple(seats, 0, 0))
        pillow(V3(0f, 0.56f, -0.46f), V3(half, 0.36f, 0.09f), 0.07f, fabric, 2, Triple(seats * 2, 0, 0))
        for (i in 0 until seats) {
          val x = (i - (seats - 1) / 2f) * pitch
          // The end cushions reach the arms.
          val low = if (i == 0) -half else x - pitch / 2
          val high = if (i == seats - 1) half else x + pitch / 2
          pillow(
              V3((low + high) / 2, 0.4f, 0.05f), V3((high - low) / 2 - 0.006f, 0.085f, 0.37f), 0.05f, fabric, 2)
          pillow(V3(x, 0.7f, -0.33f), V3(pitch / 2 - 0.03f, 0.22f, 0.085f), 0.08f, fabric, 2, Triple(1, 1, 0)) {
            it - V3(0f, 0f, (it.y - 0.5f) * 0.18f)
          }
        }
        for (side in floatArrayOf(-1f, 1f)) {
          pillow(V3(side * (half + 0.09f), 0.34f, -0.05f), V3(0.09f, 0.3f, 0.45f), 0.07f, fabric, 2)
          if (seats > 1) {
            pillow(V3(side * (half - 0.1f), 0.66f, -0.17f), V3(0.17f, 0.15f, 0.05f), 0.048f, Surface.Rust, 2) {
              it - V3(0f, 0f, (it.y - 0.5f) * 0.4f)
            }
          }
          for (z in floatArrayOf(-0.4f, 0.32f)) box(V3(side * half, 0.04f, z), V3(0.03f, 0.04f, 0.03f), Surface.Wood)
        }
      }

  // ---- The city ----

  /**
   * Blocks at three distances, with fewer and dimmer windows towards the screen. Windows are large
   * and grow with distance: tiny far-off lights would glitter as a headset moves. No walls that face
   * away are built, as nobody can see them.
   */
  private fun MeshBuilder.city(lamps: MutableList<Lamp>) {
    val random = Random(21)
    class Ring(
        val count: Int, val radius: Float, val size: ClosedFloatingPointRange<Float>,
        val top: ClosedFloatingPointRange<Float>, val window: V3, val gap: Float, val foot: Float, val haze: Float,
    )
    fun ClosedFloatingPointRange<Float>.pick() = start + (endInclusive - start) * random.nextFloat()
    val rings =
        listOf(
            Ring(11, 45f, 12f..16f, -9f..5f, V3(1.6f, 1.7f, 0.2f), 1.3f, -14f, 0.42f),
            Ring(17, 84f, 14f..20f, 2f..30f, V3(2.2f, 2.1f, 0.3f), 1.7f, -10f, 0.52f),
            Ring(24, 136f, 17f..25f, 10f..62f, V3(3.4f, 3.1f, 0.45f), 2.6f, -3f, 0.8f),
        )
    for ((r, ring) in rings.withIndex()) for (i in 0 until ring.count) {
      val angle = (i + 0.5f * (r % 2) + 0.24f * random.nextFloat()) / ring.count * TURN
      val x = sin(angle) * ring.radius
      val z = cos(angle) * ring.radius - 10f
      // 1 straight past the screen, 0 to the sides and behind.
      val ahead = ease(0.4f, 0.8f, cos(angle))
      block(
          x, z, ring.size.pick(), ring.size.pick(),
          ring.top.pick() * (1 - 0.5f * ahead), ring.window, ring.gap, ring.foot, ring.haze,
          lit = 0.5f * (1 - 0.86f * ahead), dark = r < 2, random)
    }
    // A mast on one of the towers behind, with a red lamp for aircraft.
    val mast = V3(88f, 20f, -78f)
    openness = { 0.7f }
    pillow(mast, V3(8f, 30f, 8f), 0.4f, Surface.Acoustic, 1)
    tube(4, 0.5f, Surface.SeatFrame, 6) { mast + V3(0f, 30f + 16f * it, 0f) }
    openness = { 1f }
    ball(mast + V3(0f, 46.5f, 0f), V3(0.9f, 0.9f, 0.9f), Surface.RedLight, 6, 0.8f)
    // The moon, to the left.
    ball(V3(-132f, 78f, 12f), V3(3.6f, 3.6f, 3.6f), Surface.PlateWhite, 12, 0.32f)

    // Street light from far below, and the glow it leaves in the air.
    for (i in 0 until 8) {
      val a = (i + 0.5f) / 8 * TURN
      lamps += Lamp(V3(sin(a) * 62f, -26f, cos(a) * 62f - 10f), STREET * 0.9f, 20f)
    }
    for (i in 0 until 12) {
      val a = i / 12f * TURN
      lamps += Lamp(V3(sin(a) * 140f, -14f, cos(a) * 140f), HAZE, 21f)
    }
    // It fades out into the colour of the sky above.
    openness = { 0.03f + 0.97f * (1 - ease(-10f, 74f, it.y)).pow(1.6f) }
    sheet(36, 10, Surface.Canvas, facing = V3(0f, 0f, 0f)) { u, v ->
      val a = u * TURN
      V3(sin(a) * 175f, -40f + 118f * v, cos(a) * 175f)
    }
    openness = { 0.8f }
    sheet(32, 2, Surface.Ground, facing = V3(0f, 900f, 0f)) { u, v ->
      val a = u * TURN
      val radius = 64f + 112f * v
      V3(sin(a) * radius, -34f, cos(a) * radius)
    }
  }

  /**
   * One building. Each floor is a strip of wall in front of a strip of window and dark glass, set back a
   * little and just overlapping, so no gaps show and nothing lies flat against anything else. With
   * [dark], windows without a light are built too.
   */
  private fun MeshBuilder.block(
      x: Float, z: Float, wide: Float, deep: Float, top: Float,
      window: V3, gap: Float, foot: Float, haze: Float, lit: Float, dark: Boolean, random: Random,
  ) {
    val floor = window.y + gap
    val set = window.z
    val lap = set * 0.5f
    val high = foot + max(1, ((top - foot - 1f) / floor).toInt()) * floor + 1f
    val wall = WALLS[random.nextInt(WALLS.size)]
    // Brighter towards the street.
    openness = { haze * (1 - 0.5f * ease(-20f, 25f, it.y)) }
    fun face(corner: V3, across: V3, long: Float, out: V3) {
      val facing = corner + out * 500f
      fun strip(from: Float, to: Float, low: Float, high: Float, back: Float, surface: Surface, glow: Float = 0f) =
          sheet(1, 1, surface, facing = facing, glow = glow) { u, v ->
            corner + across * (from + (to - from) * u) - out * back + V3(0f, low + (high - low) * v, 0f)
          }
      strip(0f, long, -34f, foot + gap / 2, 0f, wall)
      val columns = max(1, ((long - gap) / (window.x + gap)).toInt())
      val pitch = long / columns
      val floors = ((high - foot - 1f) / floor + 0.5f).toInt()
      for (f in 0 until floors) {
        val low = foot + f * floor + gap / 2
        val up = low + window.y
        var done = 0f
        for (c in 0 until columns) {
          val on = random.nextFloat() < lit
          if (!on && !dark) continue
          val from = c * pitch + (pitch - window.x) / 2
          strip(done, from, low - lap, up + lap, set, wall)
          val kind = random.nextFloat()
          val bright = 0.6f + 0.4f * random.nextFloat()
          when {
            !on -> strip(from, from + window.x, low - lap, up + lap, set, Surface.SeatBlue)
            kind < 0.5f -> strip(from, from + window.x, low - lap, up + lap, set, Surface.WarmLight, 0.26f * bright)
            kind < 0.85f -> strip(from, from + window.x, low - lap, up + lap, set, Surface.Popcorn, 0.3f * bright)
            else -> strip(from, from + window.x, low - lap, up + lap, set, Surface.Canvas, 0.7f * bright)
          }
          done = from + window.x
        }
        strip(done, long, low - lap, up + lap, set, wall)
        strip(0f, long, up, if (f == floors - 1) high else up + gap, 0f, wall)
      }
    }
    val left = x - wide / 2
    val right = x + wide / 2
    val near = z - deep / 2
    val far = z + deep / 2
    val reach = HALF
    if (near > FRONT) face(V3(left, 0f, near), V3(1f, 0f, 0f), wide, V3(0f, 0f, -1f))
    if (far < BACK) face(V3(left, 0f, far), V3(1f, 0f, 0f), wide, V3(0f, 0f, 1f))
    if (left > reach) face(V3(left, 0f, near), V3(0f, 0f, 1f), deep, V3(-1f, 0f, 0f))
    if (right < -reach) face(V3(right, 0f, near), V3(0f, 0f, 1f), deep, V3(1f, 0f, 0f))
    if (high > 4f) {
      // Half of the towers step in at the top.
      if (random.nextFloat() < 0.5f) {
        val tall = 1.5f + 4f * random.nextFloat()
        box(V3(x, high + tall - 0.3f, z), V3(wide * 0.3f, tall, deep * 0.3f), wall)
      }
      return
    }
    // Low enough to look down on.
    openness = { 0.6f }
    wall(V3(left, high - 0.4f, near), V3(wide, 0f, 0f), V3(0f, 0f, deep), Surface.Concrete, V3(0f, 900f, 0f), 6f)
    val hut = V3(x + (random.nextFloat() - 0.5f) * wide * 0.5f, high + 0.8f, z + (random.nextFloat() - 0.5f) * deep * 0.5f)
    pillow(hut, V3(1.8f, 1.3f, 1.5f), 0.05f, Surface.Acoustic, 1)
  }

  private val WALLS = listOf(Surface.Acoustic, Surface.Trim, Surface.Ground, Surface.Suede, Surface.Wall)

  /** From a chair to the edge of its platform. */
  private const val EDGE = 1.25f
}
