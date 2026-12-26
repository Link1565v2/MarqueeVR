package app.stormlight

import app.stormlight.cinema.AvatarModels
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Club
import app.stormlight.cinema.Collider
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Mesh3
import app.stormlight.cinema.Posture
import app.stormlight.cinema.ScreenMemory
import app.stormlight.cinema.Seat
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.Surface
import app.stormlight.cinema.V3
import app.stormlight.cinema.Venue
import app.stormlight.cinema.scenery
import app.stormlight.cinema.surround
import app.stormlight.cinema.wrap
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The music club, where people stand. */
class ClubTest {
  private val place = CinemaSettings(Environment.Club)

  private companion object {
    val scene by lazy { scenery(Environment.Club)!! }
    val solid by lazy { Collider(scene.mesh) }
  }

  /** The first thing from [from] to [to], in steps the collider takes. */
  private fun hit(from: V3, to: V3, solid: Collider = Companion.solid): V3? {
    val steps = ((to - from).length() / 2f).toInt() + 1
    for (i in 0 until steps) {
      val a = from + (to - from) * (i / steps.toFloat())
      val b = from + (to - from) * ((i + 1) / steps.toFloat())
      solid.hit(a, b)?.let { return it.point }
    }
    return null
  }

  @Test
  fun onlyTheClubIsForStanding() {
    for (environment in Environment.entries) {
      val venue = Venue.of(environment) ?: continue
      assertEquals("$environment", environment == Environment.Club, venue.standing)
      assertEquals("$environment", if (environment == Environment.Club) 1.62f else 1.2f, venue.eyeHeight, 0f)
    }
    assertEquals(1.2f, CinemaLayout.eyeHeight(CinemaSettings(Environment.Void)), 0f)
  }

  /** On the sofa or standing up, the eyes end up where a standing person's are; nobody becomes a giant. */
  @Test
  fun everyoneStandsAtAHumanHeight() {
    for (head in listOf(0.7f, 1.1f, 1.25f, 1.5f, 1.62f, 1.75f, 1.95f)) {
      val eyes = head + CinemaLayout.standingLift(place, head)
      assertEquals(maxOf(1.62f, head), eyes, 0.001f)
      assertEquals(0f, CinemaLayout.standingLift(CinemaSettings(Environment.Lounge), head), 0f)
    }
  }

  @Test
  fun gettingUpIsNoticedOnce() {
    val posture = Posture()
    // A stretch, a bend and a shuffle don't count.
    for (t in 0L..600L step 20) assertFalse(posture.changed(0.4f, t))
    for (t in 620L..5_000L step 20) assertFalse(posture.changed(0.1f, t))
    for (t in 5_020L..7_000L step 20) assertFalse(posture.changed(-0.6f, t))
    for (t in 7_020L..8_000L step 20) assertFalse(posture.changed(0f, t))
    // Getting up does, and then sitting down again.
    assertEquals(1, (8_020L..8_940L step 20).count { posture.changed(0.45f, it) })
    assertFalse(posture.changed(0f, 9_000L))
    assertEquals(1, (9_020L..11_540L step 20).count { posture.changed(-0.45f, it) })
  }

  @Test
  fun spotsAreApartAndHaveFloorUnderThem() {
    for ((i, spot) in Club.chairs.withIndex()) {
      for (other in Club.chairs.drop(i + 1)) assertTrue((spot - other).length() > 1.1f)
      val floor = hit(spot + V3(0f, 0.4f, 0f), spot - V3(0f, 0.3f, 0f))
      assertEquals("spot $i", spot.y, floor!!.y, 0.02f)
      // Room for a body from the knees up, whichever way it turns.
      for (y in listOf(0.5f, 1.2f, 1.62f)) for (side in listOf(V3(0.2f, 0f, 0f), V3(0f, 0f, 0.2f))) {
        val middle = spot + V3(0f, y, 0f)
        assertNull("spot $i at $y", hit(middle - side, middle + side))
      }
    }
  }

  /** From every spot, at every size, shape and curve, sitting low or standing tall. */
  @Test
  fun everySpotSeesTheWholePicture() {
    for ((i, spot) in Club.chairs.withIndex()) for (scale in listOf(1f, 1.1f)) for (curve in listOf(0f, 1f)) {
      for (aspect in listOf(1.33f, 1.78f, 2.39f)) {
        val screen = CinemaLayout.screen(place.copy(screenScale = scale, curve = curve), aspect)
        val fitted = Collider(surround(Environment.Club, screen, scene))
        for (tall in listOf(1.5f, 1.62f, 1.85f)) for (u in listOf(0.01f, 0.5f, 0.99f)) for (v in listOf(0.01f, 0.5f, 0.99f)) {
          val eye = spot + V3(0f, tall, 0f)
          // A strongly curved screen's near side hides itself from far off to the side, as any curve does.
          if (curve > 0f && abs(spot.x) > 3f) continue
          val to = screen.wrap((u - 0.5f) * screen.width, screen.y + (v - 0.5f) * screen.height, 0.03f)
          val seen = hit(eye, to) ?: hit(eye, to, fitted)
          assertNull("spot $i (${spot.x}, ${spot.z}) size $scale curve $curve $aspect at $u $v: ${seen?.run { "$x $y $z" }}", seen)
        }
      }
    }
  }

  /** The bowl and the tub stand on something, within reach, and clear of the player bar. */
  @Test
  fun snacksStandOnSomething() {
    for (i in Club.chairs.indices) {
      val (basket, tub) = Snacks.tray(place.copy(chair = i))!!
      for (item in listOf(basket, tub)) {
        for (edge in listOf(V3(0f, 0f, 0f), V3(0.055f, 0f, 0f), V3(-0.055f, 0f, 0f), V3(0f, 0f, 0.055f), V3(0f, 0f, -0.055f))) {
          val under = hit(item.at + edge + V3(0f, 0.05f, 0f), item.at + edge - V3(0f, 0.05f, 0f))
          assertTrue("spot $i", under != null && abs(under.y - item.at.y) < 0.025f)
        }
        val eye = Club.chairs[i] + V3(0f, 1.62f, 0f)
        assertTrue("spot $i", (item.at - eye).length() < 1f)
      }
      assertTrue("spot $i", (basket.at - tub.at).length() > 0.4f)
    }
    // Nor in a neighbour's.
    val all = Club.chairs.indices.flatMap { i -> Snacks.tray(place.copy(chair = i))!!.toList().map { i to it.at } }
    for ((i, a) in all) for ((j, b) in all) if (i < j) assertTrue("$i and $j", (a - b).length() > 0.2f)
  }

  @Test
  fun aSpotIsPickedByPointingAtItsFloor() {
    val eye = CinemaLayout.floor(place) + V3(0f, 1.62f, 0f)
    for ((i, spot) in Club.chairs.withIndex()) {
      if (i == CinemaLayout.chair(place)) continue
      assertEquals("spot $i", i, CinemaLayout.chairAt(place, eye, (spot - eye).normalized()))
    }
    val landing = CinemaLayout.landing(place, 0)!!
    assertTrue(landing.y - Club.chairs[0].y < 0.05f)
  }

  @Test
  fun namesFrontMiddleAndBackForWhatTheyAre() {
    val z = Seat.entries.map { Club.seat(it).z }
    assertEquals(z.sortedDescending(), z)
    assertEquals(listOf("Barrier", "Floor", "Mixing desk"), Club.seatNames)
    assertEquals(0f, CinemaLayout.facing(place), 0.001f)
  }

  @Test
  fun keepsItsOwnScreenAndSpot() {
    val memory = ScreenMemory(null)
    val club = place.copy(screenScale = 0.8f, chair = 11)
    val away = memory.change(club, club.copy(environment = Environment.Lounge))
    assertEquals(1f, away.screenScale, 0f)
    val back = ScreenMemory("$memory").change(away, away.copy(environment = Environment.Club))
    assertEquals(club, back)
  }

  /** Two surfaces that face the same way a hair apart flicker on the Quest, even when one is hidden. */
  @Test
  fun nothingLiesJustOverSomethingElse() {
    val mesh = scene.mesh
    fun at(from: FloatArray, i: Int) = mesh.indices[i].let { V3(from[it * 3], from[it * 3 + 1], from[it * 3 + 2]) }
    class Face(val t: Int, val a: V3, val b: V3, val c: V3, val way: V3)
    val faces = (mesh.indices.indices step 3).mapNotNull { t ->
      val (a, b, c) = List(3) { at(mesh.positions, t + it) }
      val n = (b - a).cross(c - a)
      val facing = at(mesh.normals, t) + at(mesh.normals, t + 1) + at(mesh.normals, t + 2)
      if (n.length() < 0.002f) null // A bar, a rim or a knob, which sits in what it is fixed to.
      else Face(t, a, b, c, n.normalized().let { if (it.dot(facing) < 0) it * -1f else it })
    }
    fun cell(v: Float) = kotlin.math.floor(v / 0.5f).toInt()
    val cells = HashMap<Triple<Int, Int, Int>, ArrayList<Face>>()
    for (f in faces) {
      val xs = listOf(f.a.x, f.b.x, f.c.x); val ys = listOf(f.a.y, f.b.y, f.c.y); val zs = listOf(f.a.z, f.b.z, f.c.z)
      for (x in cell(xs.min() - 0.02f)..cell(xs.max() + 0.02f)) for (y in cell(ys.min() - 0.02f)..cell(ys.max() + 0.02f))
          for (z in cell(zs.min() - 0.02f)..cell(zs.max() + 0.02f)) cells.getOrPut(Triple(x, y, z)) { ArrayList() } += f
    }
    val found = java.util.TreeSet<String>()
    for (f in faces) {
      val p = (f.a + f.b + f.c) * (1 / 3f)
      for (o in cells[Triple(cell(p.x), cell(p.y), cell(p.z))].orEmpty()) {
        if (o === f || o.way.dot(f.way) < 0.98f) continue
        val apart = (p - o.a).dot(o.way)
        if (abs(apart) !in 0.0004f..0.012f) continue
        val q = p - o.way * apart
        fun side(a: V3, b: V3) = (b - a).cross(q - a).dot(o.way)
        val (s, t, u) = Triple(side(o.a, o.b), side(o.b, o.c), side(o.c, o.a))
        if (!((s > 0 && t > 0 && u > 0) || (s < 0 && t < 0 && u < 0))) continue
        fun name(face: Face) = Surface.entries[mesh.uvs[mesh.indices[face.t] * 2].toInt()]
        // (Where bars of one colour are joined, neither can show through the other.)
        if (name(f) != name(o)) found += "${name(f)} over ${name(o)} near %.1f %.1f %.1f".format(p.x, p.y, p.z)
      }
    }
    assertTrue(found.joinToString("\n"), found.isEmpty())
  }

  /** Held to what a Quest 2 already draws at a steady 72 frames a second. */
  @Test
  fun isNoHeavierThanTheOtherPlaces() {
    fun count(mesh: Mesh3) = mesh.indices.size / 3
    val club = count(scene.mesh)
    val others = Environment.entries.filter { it.hasSeats && it != Environment.Club }.associateWith { place ->
      count(scenery(place, Venue.of(place)!!.chairOf(Seat.Middle))!!.mesh) to count(scenery(place)!!.mesh)
    }
    println("Club: $club triangles in ${scene.mesh.blocks(3f).size} blocks; others from the middle and in full: $others")
    assertTrue("$club", club < others.values.maxOf { it.first })
  }

  @Test
  fun friendsStandOnTheFloor() {
    val legs = AvatarModels.legs
    val low = (1 until legs.positions.size step 3).minOf { legs.positions[it] }
    assertEquals(-AvatarModels.LEGS, low, 0.03f)
    assertTrue(1.62f - AvatarModels.HIPS - AvatarModels.LEGS in -0.05f..0.05f)
  }

  /** A normal of the wrong length lights its surface wrongly. */
  @Test
  fun normalsAreOneLong() {
    val mesh = scene.mesh
    val wrong = java.util.TreeSet<String>()
    for (i in 0 until mesh.vertexCount) {
      val n = V3(mesh.normals[i * 3], mesh.normals[i * 3 + 1], mesh.normals[i * 3 + 2])
      if (abs(n.length() - 1f) > 0.004f)
          wrong += "${Surface.entries[mesh.uvs[i * 2].toInt()]} %.1f %.1f %.1f".format(mesh.positions[i * 3], mesh.positions[i * 3 + 1], mesh.positions[i * 3 + 2])
    }
    assertTrue(wrong.take(40).joinToString("\n"), wrong.isEmpty())
  }

  /** Tables, the counter and the desk all come up to a standing person's waist, where the controls hang. */
  @Test
  fun nothingCoversTheControlsFromAnySpot() {
    val covered = ArrayList<String>()
    for (spot in Club.chairs.indices) {
      val settings = CinemaSettings(Environment.Club, chair = spot)
      val eye = CinemaLayout.floor(settings) + V3(0f, CinemaLayout.eyeHeight(settings), 0f)
      for (u in listOf(-1f, 0f, 1f)) for (v in listOf(-1f, 0f, 1f)) {
        val menu = V3(u * 0.975f, CinemaLayout.menuHeight(settings) + v * 0.61f, 1.75f)
        val controls = V3(u * 0.4f, -0.36f + v * 0.23f, 0.66f + v * 0.093f)
        for ((name, at) in listOf("menu" to menu, "controls" to controls)) {
          hit(eye, eye + CinemaLayout.turn(settings, at))?.let { covered += "spot $spot $name at $u $v: $it" }
        }
      }
    }
    assertTrue(covered.joinToString("\n"), covered.isEmpty())
  }
}
