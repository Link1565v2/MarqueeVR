package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Collider
import app.stormlight.cinema.Environment
import app.stormlight.cinema.LivingRoom
import app.stormlight.cinema.Mesh3
import app.stormlight.cinema.ScreenMemory
import app.stormlight.cinema.Seat
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.Surface
import app.stormlight.cinema.V3
import app.stormlight.cinema.scenery
import app.stormlight.cinema.surround
import app.stormlight.cinema.wrap
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivingRoomTest {
  private val scene by lazy { scenery(Environment.LivingRoom)!! }
  private val here = CinemaSettings(Environment.LivingRoom)
  private val shapes = listOf(1.33f, 16f / 9, 1.85f, 2.39f)

  private fun corner(mesh: Mesh3, i: Int) =
      mesh.indices[i].let { V3(mesh.positions[it * 3], mesh.positions[it * 3 + 1], mesh.positions[it * 3 + 2]) }

  /** How far along from [from] to [to] the first surface is, from 0 to 1, or null. */
  private fun firstAlong(mesh: Mesh3, from: V3, to: V3): Float? {
    val way = to - from
    var best: Float? = null
    for (t in mesh.indices.indices step 3) {
      val a = corner(mesh, t)
      val ab = corner(mesh, t + 1) - a
      val ac = corner(mesh, t + 2) - a
      val p = way.cross(ac)
      val det = ab.dot(p)
      if (abs(det) < 1e-9f) continue
      val s = from - a
      val u = s.dot(p) / det
      val q = s.cross(ab)
      val v = way.dot(q) / det
      val along = ac.dot(q) / det
      if (u >= 0 && v >= 0 && u + v <= 1 && along in 0f..1f && along < (best ?: 2f)) best = along
    }
    return best
  }

  @Test
  fun theTelevisionIsAHundredInches() {
    val screen = CinemaLayout.screen(here, 16f / 9)
    assertEquals(100f, hypot(screen.width, screen.height) / 0.0254f, 0.1f)
    val couch = CinemaLayout.floor(here)
    assertTrue("${screen.z - couch.z} m away", screen.z - couch.z in 3f..3.5f)
    assertEquals(1.2f, screen.y, 0.1f)
  }

  /** Whatever is on, the set around it stays 16:9, and the picture is always inside it. */
  @Test
  fun everyPictureFitsTheSameFrame() {
    for (scale in listOf(0.4f, 1f, 1.1f)) {
      val sizes = shapes.map { shape ->
        val mesh = surround(Environment.LivingRoom, CinemaLayout.screen(here.copy(screenScale = scale), shape), scene, film = true)
        val across = (0 until mesh.vertexCount).maxOf { mesh.positions[it * 3] }
        val up = (0 until mesh.vertexCount).maxOf { mesh.positions[it * 3 + 1] } - CinemaLayout.screen(here, 1.78f).y
        assertTrue("$shape", mesh.vertexCount < 3000)
        across to up
      }
      for ((across, up) in sizes) {
        assertEquals("size $scale", 1.1069f * scale, across, 0.02f)
        assertEquals("size $scale", 0.6226f * scale, up, 0.02f)
      }
    }
  }

  /** Black bars fill the set beside the picture, and nothing of them is behind it. */
  @Test
  fun barsFillTheRestOfTheScreen() {
    for (shape in shapes) for (curve in listOf(0f, 0.6f)) {
      val screen = CinemaLayout.screen(here.copy(curve = curve), shape)
      val set = surround(Environment.LivingRoom, screen, scene, film = true)
      for (u in listOf(-0.98f, -0.4f, 0f, 0.7f, 0.98f)) for (v in listOf(-0.98f, -0.3f, 0.5f, 0.98f)) {
        val x = u * 1.1069f
        val y = v * 0.6226f
        val picture = abs(x) < screen.width / 2 - 0.01f && abs(y) < screen.height / 2 - 0.01f
        val edge = !picture && abs(x) < screen.width / 2 + 0.01f && abs(y) < screen.height / 2 + 0.01f
        if (edge) continue
        val hit = firstAlong(set, screen.wrap(x, screen.y + y, 0.2f), screen.wrap(x, screen.y + y, -0.12f))
        if (picture) assertNull("$shape at $u $v", hit) else assertNotNull("$shape at $u $v", hit)
      }
    }
  }

  /** The whole picture shows from every seat, at the largest size too, over the heads of those in front. */
  @Test
  fun everySeatSeesTheWholePicture() {
    val heads = LivingRoom.chairs.map { it + V3(0f, 1.15f, 0f) }
    for (chair in LivingRoom.chairs.indices) for (scale in listOf(1f, CinemaLayout.MAX_SCALE)) {
      val settings = here.copy(chair = chair, screenScale = scale)
      val eye = heads[chair]
      val screen = CinemaLayout.screen(settings, 16f / 9)
      for (u in listOf(-0.49f, 0f, 0.49f)) for (v in listOf(-0.49f, 0.49f)) {
        val at = screen.wrap(u * screen.width, screen.y + v * screen.height, 0.03f)
        assertNull("chair $chair at $u $v", firstAlong(scene.mesh, eye, at))
        val way = (at - eye).normalized()
        for ((other, head) in heads.withIndex()) {
          val along = (head - eye).dot(way)
          if (other == chair || along <= 0f || chair >= 6) continue
          assertTrue("chair $other's head hides it from $chair", (eye + way * along - head).length() > 0.12f)
        }
      }
    }
  }

  @Test
  fun everyoneFacesTheTelevision() {
    val screen = CinemaLayout.screen(here, 16f / 9)
    for (chair in LivingRoom.chairs.indices) {
      val settings = here.copy(chair = chair)
      val way = CinemaLayout.direction(settings)
      val to = V3(screen.x, 0f, screen.z) - CinemaLayout.floor(settings).let { V3(it.x, 0f, it.z) }
      assertEquals("chair $chair", 1f, way.dot(to.normalized()), 0.001f)
    }
  }

  /** The bowl and the tub stand on something beside every seat, and never in a neighbour's. */
  @Test
  fun snacksStandOnSomething() {
    val trays = LivingRoom.chairs.indices.map { Snacks.tray(here.copy(chair = it))!! }
    for ((chair, tray) in trays.withIndex()) for ((name, at) in listOf("bowl" to tray.first.at, "tub" to tray.second.at)) {
      val along = firstAlong(scene.mesh, at + V3(0f, 0.3f, 0f), at - V3(0f, 0.2f, 0f))
      val gap = along?.let { it * 0.5f - 0.3f }
      assertTrue("chair $chair: the $name is $gap m over what is below it", gap != null && gap in -0.015f..0.02f)
    }
    val all = trays.flatMapIndexed { chair, tray -> listOf(chair to tray.first.at, chair to tray.second.at) }
    for ((a, at) in all) for ((b, other) in all) {
      if (a < b) assertTrue("chairs $a and $b share a spot", (at - other).length() > 0.19f)
    }
  }

  /** What is thrown at the window stops at its glass, which isn't drawn. */
  @Test
  fun theWindowHasGlass() {
    val from = V3(-3f, 1.3f, -2f)
    val to = V3(-4.5f, 1.3f, -2f)
    assertNull(firstAlong(scene.mesh, from, to))
    val hit = Collider(scene).hit(from, to)
    assertNotNull(hit)
    assertEquals(-3.65f, hit!!.point.x, 0.01f)
    assertTrue(hit.normal.x > 0.99f)
  }

  /** Everyone a room can hold (eight) gets a seat. */
  @Test
  fun aFullRoomFits() = assertTrue(LivingRoom.chairs.size >= 8)

  @Test
  fun itsScreenIsItsOwn() {
    val memory = ScreenMemory(null)
    val small = here.copy(screenScale = 0.6f, chair = 4)
    val lounge = memory.change(small, small.copy(environment = Environment.Lounge))
    assertEquals(1f, lounge.screenScale, 0f)
    assertEquals(small, ScreenMemory("$memory").change(lounge, lounge.copy(environment = Environment.LivingRoom)))
  }

  /** Its own names for the three seats, one for each. */
  @Test
  fun seatsAreCalledWhatTheyAre() {
    assertEquals(Seat.entries.size, LivingRoom.seatNames.size)
    assertEquals(3, LivingRoom.seatNames.toSet().size)
  }

  /** A headset has to draw it: no heavier than the Lounge. */
  @Test
  fun noHeavierThanTheLounge() {
    val lounge = scenery(Environment.Lounge)!!.mesh.indices.size / 3
    val own = scene.mesh.indices.size / 3
    println("Living room $own triangles, Lounge $lounge")
    assertTrue("$own against $lounge", own <= lounge)
  }

  /** Two surfaces in one plane, or almost, flicker in a headset. Checked for the large ones that show from a seat. */
  @Test
  fun noLargeSurfacesLieCloseTogether() {
    class Flat(val at: V3, val normal: V3, val surface: Surface)
    val mesh = scene.mesh
    val large = (mesh.indices.indices step 3).mapNotNull { t ->
      val a = corner(mesh, t)
      val cross = (corner(mesh, t + 1) - a).cross(corner(mesh, t + 2) - a)
      if (cross.length() < 0.03f || a.x < -3.8f) return@mapNotNull null
      val n = mesh.indices[t] * 3
      val out = V3(mesh.normals[n], mesh.normals[n + 1], mesh.normals[n + 2])
      val flat = cross.normalized().let { if (it.dot(out) < 0) it * -1f else it }
      Flat((a + corner(mesh, t + 1) + corner(mesh, t + 2)) * (1 / 3f), flat, Surface.entries[mesh.uvs[n / 3 * 2].toInt()])
    }
    val close = sortedSetOf<String>()
    // Only two that face the same way, one just behind the other: sides that touch are both hidden.
    for ((i, one) in large.withIndex()) for ((j, two) in large.withIndex()) {
      if (i == j || one.normal.dot(two.normal) < 0.98f) continue
      val way = two.at - one.at
      if (way.length() > 0.3f || abs(way.dot(one.normal)) > 0.012f) continue
      // Neighbours in one sheet share edges; one behind another is crossed on the way straight in.
      val from = one.at + one.normal * 0.02f
      val along = firstAlong(mesh, one.at - one.normal * 0.0005f, one.at - one.normal * 0.012f) ?: continue
      val shows = LivingRoom.chairs.any { floor ->
        val eye = floor + V3(0f, 1.2f, 0f)
        (firstAlong(mesh, eye, one.at + (eye - one.at).normalized() * 0.002f) ?: 1f) > 0.9999f
      }
      if (shows) close += "${one.surface} at %.1f %.1f %.1f: another %.0f mm behind".format(from.x, from.y, from.z, along * 11.5f)
      break
    }
    assertTrue(close.joinToString("\n"), close.isEmpty())
  }
}
