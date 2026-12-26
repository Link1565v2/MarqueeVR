package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Mesh3
import app.stormlight.cinema.Rooftop
import app.stormlight.cinema.ScreenMemory
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.V3
import app.stormlight.cinema.Venue
import app.stormlight.cinema.scenery
import app.stormlight.cinema.wrap
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RooftopTest {
  private val mesh by lazy { scenery(Environment.Rooftop)!!.mesh }

  /** How far along from [from] to [to] the first surface is, from 0 to 1, or null. */
  private fun firstAlong(from: V3, to: V3): Float? {
    val way = to - from
    fun corner(i: Int) = mesh.indices[i].let { V3(mesh.positions[it * 3], mesh.positions[it * 3 + 1], mesh.positions[it * 3 + 2]) }
    var best: Float? = null
    for (t in mesh.indices.indices step 3) {
      val a = corner(t)
      val ab = corner(t + 1) - a
      val ac = corner(t + 2) - a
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

  /** A room sends a place as its number, and apps of different ages have to agree on those. */
  @Test
  fun placesKeepTheirNumbers() {
    val sent = listOf("Theatre", "Palace", "Giant", "Lounge", "DriveIn", "Starlight", "Void", "Room", "Rooftop", "LivingRoom", "Club")
    assertEquals(sent, Environment.entries.map { it.name })
    assertEquals(Environment.entries.toSet(), Environment.menu.toSet())
    assertTrue(Environment.menu.indexOf(Environment.Rooftop) < Environment.menu.indexOf(Environment.Starlight))
  }

  /** The whole picture shows from every chair, at the largest size, and not only from the three presets. */
  @Test
  fun everyChairSeesTheWholePicture() {
    for (chair in Rooftop.chairs.indices) for (aspect in listOf(1.33f, 1.78f, 2.39f)) {
      val settings = CinemaSettings(Environment.Rooftop, chair = chair, screenScale = CinemaLayout.MAX_SCALE)
      val eye = CinemaLayout.floor(settings) + V3(0f, 1.15f, 0f)
      val screen = CinemaLayout.screen(settings, aspect)
      for (u in listOf(-0.49f, 0f, 0.49f)) for (v in listOf(-0.49f, 0.49f)) {
        val at = screen.wrap(u * screen.width, screen.y + v * screen.height, 0.02f)
        assertEquals("chair $chair, shape $aspect, at $u $v", null, firstAlong(eye, at))
      }
    }
  }

  /** The bowl and the tub stand on something beside every chair: an arm, a table or the sofa. */
  @Test
  fun snacksStandOnSomething() {
    for (chair in Rooftop.chairs.indices) {
      val (bowl, tub) = Snacks.tray(CinemaSettings(Environment.Rooftop, chair = chair))!!
      for ((name, at) in listOf("bowl" to bowl.at, "tub" to tub.at)) {
        val along = firstAlong(at + V3(0f, 0.3f, 0f), at - V3(0f, 0.2f, 0f))
        val gap = along?.let { it * 0.5f - 0.3f }
        assertTrue("chair $chair: the $name is $gap m over what is below it", gap != null && gap in -0.012f..0.025f)
      }
    }
  }

  /** In a room, someone sits in every chair without it sticking through them. */
  @Test
  fun thereIsRoomForAPersonInEveryChair() {
    for ((chair, floor) in Rooftop.chairs.withIndex()) for (i in 0 until mesh.vertexCount) {
      val p = V3(mesh.positions[i * 3], mesh.positions[i * 3 + 1], mesh.positions[i * 3 + 2]) - floor
      val back = p.z + 0.06f // A body hangs a little behind the eyes.
      val inside = p.y in 0.64f..1.35f && p.x * p.x + back * back < 0.16f * 0.16f
      assertTrue("chair $chair: something at ${p.x} ${p.y} ${p.z}", !inside)
    }
  }

  @Test
  fun itRemembersItsOwnScreen() {
    val memory = ScreenMemory(null)
    val roof = CinemaSettings(Environment.Rooftop, screenScale = 0.7f, chair = 12)
    val drive = memory.change(roof, roof.copy(environment = Environment.DriveIn))
    assertEquals(CinemaSettings().screenScale, drive.screenScale)
    val back = ScreenMemory("$memory").change(drive, drive.copy(environment = Environment.Rooftop))
    assertEquals(roof, back)
  }

  /** The Drive-in is as heavy as an outdoor place may be on a Quest 2. */
  @Test
  fun itIsLighterThanTheDriveIn() {
    fun Mesh3.parts() = blocks(6f).size
    val seat = CinemaLayout.modelSeat(CinemaSettings(Environment.DriveIn))
    val drive = scenery(Environment.DriveIn, seat)!!.mesh
    println("Rooftop: ${mesh.indices.size / 3} triangles, ${mesh.vertexCount} corners, ${mesh.parts()} parts")
    println("Drive-in: ${drive.indices.size / 3} triangles, ${drive.vertexCount} corners, ${drive.parts()} parts")
    assertTrue(mesh.indices.size <= drive.indices.size)
    assertTrue(mesh.vertexCount <= drive.vertexCount)
    assertTrue(mesh.parts() <= drive.parts())
    assertEquals(Rooftop, Venue.of(Environment.Rooftop))
  }
}
