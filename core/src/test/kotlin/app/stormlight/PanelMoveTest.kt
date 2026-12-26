package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.PanelMove
import app.stormlight.cinema.V3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelMoveTest {
  private val saved = HashMap<String, String?>()
  private val eye = V3(1f, 1.2f, -3f)
  private val offset = V3(0f, -0.05f, 1.75f)

  private fun mover() = PanelMove({ saved[it] }, { key, value -> saved[key] = value })

  private fun way(from: V3, to: V3) = (to - from).let { it * (1 / it.length()) }

  private fun PanelMove.menu(yaw: Float = 0f) = pose(0, eye, CinemaLayout.turn(offset, yaw, 0f), yaw, 0f)

  @Test
  fun `the bar is under its panel and never on it`() {
    val pose = mover().menu()
    val bar = PanelMove.bar(pose, 1.95f, 1.22f)
    assertNotNull(PanelMove.hit(bar, eye, way(eye, bar.centre)))
    assertNull(PanelMove.hit(bar, eye, way(eye, pose.centre + V3(0f, -0.60f, 0f))))
    assertNull(PanelMove.hit(bar, eye, way(eye, pose.centre + V3(0.8f, -0.68f, 0f))))
    assertNull(PanelMove.hit(bar, eye, way(bar.centre, eye)))
  }

  @Test
  fun `a held bar stays under the pointer of a hand beside the viewer`() {
    for (facing in listOf(0f, 40f, -170f)) {
      val move = mover()
      val hand = eye + V3(0.25f, -0.4f, 0.3f)
      val start = PanelMove.bar(move.menu(facing), 1.95f, 1.22f).centre
      move.take(0, eye, start, hand, way(hand, start))
      val goal = eye + CinemaLayout.turn(start - eye, 50f, 0f) + V3(0f, 0.4f, 0f)
      repeat(200) { move.drag(eye, hand, way(hand, goal), 0f, 1 / 72f) }
      val pose = move.menu(facing)
      val bar = PanelMove.bar(pose, 1.95f, 1.22f)
      assertNotNull("facing $facing", PanelMove.hit(bar, hand, way(hand, goal)))
      // As far away as before, and still facing the viewer.
      assertEquals(offset.length(), (pose.centre - eye).length(), 0.001f)
      val normal = CinemaLayout.turn(V3(0f, 0f, 1f), pose.yaw, -pose.tilt)
      assertTrue(normal.dot(way(eye, pose.centre)) > 0.995f)
    }
  }

  @Test
  fun `its place is kept, and reset puts it back`() {
    val move = mover()
    val start = PanelMove.bar(move.menu(), 1.95f, 1.22f).centre
    move.take(0, eye, start, eye, way(eye, start))
    repeat(100) { move.drag(eye, eye, way(eye, start + V3(1f, 0.5f, 0f)), 0.002f, 1 / 72f) }
    move.release()
    val left = move.menu().centre
    assertTrue((left - (eye + offset)).length() > 0.5f)
    assertTrue((left - eye).length() > offset.length() * 1.15f)
    assertEquals(0f, (mover().menu().centre - left).length(), 0.001f)
    // The player bar didn't move with it.
    assertEquals(0f, (move.pose(1, eye, offset, 0f, 22f).centre - (eye + offset)).length(), 0f)
    move.reset()
    assertEquals(0f, (mover().menu().centre - (eye + offset)).length(), 0.001f)
  }

  @Test
  fun `it can't be pushed out of reach`() {
    val move = mover()
    val start = PanelMove.bar(move.menu(), 1.95f, 1.22f).centre
    move.take(0, eye, start, eye, way(eye, start))
    repeat(500) { move.drag(eye, eye, V3(0f, 1f, 0f), 0.1f, 1 / 72f) }
    val at = move.menu().centre - eye
    assertTrue(at.length() <= offset.length() * 3.01f)
    assertTrue(at.z > 0.2f)
  }
}
