package app.stormlight

import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.PanelMove
import app.stormlight.scene.Board
import app.stormlight.scene.HandInput
import app.stormlight.scene.PanelBars
import app.stormlight.scene.Ray
import org.joml.Vector3f
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelBarsTest {
  private val eye = Vector3f(0f, 1.2f, 0f)
  private val from = Vector3f(0.2f, 0.9f, 0.3f)
  private val usual = Board(Vector3f(0f, 1.15f, 1.75f), 1.95f, 1.22f)
  private val bars = PanelBars(PanelMove({ null }, { _, _ -> }))
  private val hands = listOf(HandInput(0), HandInput(1))
  private val hand = hands[1]
  private var menu: Board? = null

  /** One frame: the hand points at [at] with [buttons] held. */
  private fun frame(at: Vector3f, buttons: Int, locked: Boolean = false) {
    menu = bars.place(0, usual, eye)
    bars.place(1, null, eye)
    hand.ray = Ray(Vector3f(from), Vector3f(at).sub(from).normalize())
    hand.hold(buttons, PadMap())
    bars.hands(hands, 1 / 72f, locked)
  }

  private fun bar() = bars.shown.single().first.centre.let { Vector3f(it.x, it.y, it.z) }

  private fun drags(button: Int) {
    frame(eye, 0)
    val start = bar()
    frame(start, button)
    assertSame(hand, bars.hand)
    // Nothing else in the app sees the press.
    assertFalse(hand.select || hand.selectPressed || hand.grip)
    val goal = Vector3f(0.9f, 1f, 1.4f)
    repeat(100) { frame(goal, button) }
    frame(goal, 0)
    assertNull(bars.hand)
    assertTrue("moved to ${menu!!.centre}", menu!!.centre.x > 0.7f)
    assertEquals(usual.centre.distance(eye), menu!!.centre.distance(eye), 0.001f)
  }

  @Test fun `the trigger drags it`() = drags(PadButton.Trigger.bit)

  @Test fun `the grip drags it`() = drags(PadButton.Grip.bit)

  @Test
  fun `a pinch drags it, but not with the hands locked`() {
    hand.bare = true
    frame(eye, 0)
    frame(bar(), PadButton.Trigger.bit, locked = true)
    assertNull(bars.hand)
    frame(bar(), 0)
    drags(PadButton.Trigger.bit)
  }

  @Test
  fun `a press that starts elsewhere doesn't take hold of it`() {
    frame(usual.centre, PadButton.Trigger.bit)
    assertTrue(hand.select)
    frame(bar(), PadButton.Trigger.bit)
    assertNull(bars.hand)
    assertTrue(hand.select)
  }
}
