package app.stormlight

import app.stormlight.cinema.BarHide
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.PullRound
import app.stormlight.cinema.SeatPick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlsTest {
  @Test
  fun `the usual buttons do the usual things`() {
    val pads = PadMap()
    for (hand in 0..1) {
      assertEquals(PadAction.Select.bit, pads.actions(hand, PadButton.Trigger.bit))
      assertEquals(PadAction.Back.bit or PadAction.Grab.bit, pads.actions(hand, PadButton.Upper.bit or PadButton.Grip.bit))
      assertEquals(0, pads.actions(hand, 0))
    }
    assertEquals(1, pads.risingHand)
  }

  @Test
  fun `a changed button changes one hand and survives saving`() {
    val pads = PadMap().with(0, PadButton.Stick, PadAction.PlayPause).copy(swapSticks = true)
    assertEquals(PadAction.PlayPause, pads.action(0, PadButton.Stick))
    assertEquals(PadAction.Nothing, pads.action(1, PadButton.Stick))
    assertEquals(pads, PadMap.parse("$pads"))
    assertEquals(0, PadMap.parse("$pads").risingHand)
  }

  @Test
  fun `the last button that selects can't be taken away`() {
    val one = PadMap().with(0, PadButton.Trigger, PadAction.Nothing)
    assertFalse(one.canChange(1, PadButton.Trigger))
    assertEquals(one, one.with(1, PadButton.Trigger, PadAction.Back))
    val moved = one.with(1, PadButton.Lower, PadAction.Select).with(1, PadButton.Trigger, PadAction.Back)
    assertEquals(PadAction.Back, moved.action(1, PadButton.Trigger))
    assertTrue(moved.has(PadAction.Select))
  }

  @Test
  fun `anything unreadable or without a select is the usual buttons`() {
    val none = List(10) { "Nothing" }.joinToString(",")
    for (saved in listOf(null, "", "Select", "Select,Dance", none)) assertEquals(PadMap(), PadMap.parse(saved))
  }

  @Test
  fun `a pinch pulled sideways turns the room along in steps`() {
    fun degrees(d: Double) = Math.toRadians(d).toFloat()
    val pull = PullRound(degrees(178.0))
    assertEquals(0, pull.moved(degrees(184.0))) // A tremble is still a click.
    assertFalse(pull.turning)
    assertEquals(-1, pull.moved(degrees(-174.0))) // Pulled right, past straight behind: the view goes left.
    assertTrue(pull.turning)
    assertEquals(0, pull.moved(degrees(-173.0)))
    assertEquals(-1, pull.moved(degrees(-169.0)))
    assertEquals(1, pull.moved(degrees(-174.0)))
  }

  @Test
  fun `a pinch picks the seat it began on`() {
    val seats = SeatPick()
    assertNull(seats.aim(3, false, 0)) // At rest nothing is marked.
    assertNull(seats.marked)
    seats.press(100, same = true)
    assertNull(seats.aim(3, false, 100))
    assertEquals(3, seats.marked) // The pinch shows it,
    assertNull(seats.aim(3, true, 250)) // and a quick one does no more.
    seats.aim(3, false, 7_000) // It lasts as long as the pointer line.
    assertEquals(3, seats.marked)
    seats.press(7_100, same = true)
    seats.aim(null, false, 7_150)
    assertEquals(3, seats.aim(4, true, 7_300)) // The hand moved as it closed: still seat 3.
  }

  @Test
  fun `a pinch that is held jumps to what is marked when it is let go`() {
    val seats = SeatPick()
    seats.press(100, same = false)
    seats.aim(3, false, 110)
    seats.aim(5, false, 700)
    assertEquals(5, seats.aim(5, true, 900))
  }

  @Test
  fun `a click shows the mark and the next one jumps`() {
    val seats = SeatPick()
    assertNull(seats.aim(3, true, 0))
    assertEquals(3, seats.marked)
    seats.aim(3, false, 1_000)
    seats.aim(null, false, 1_100)
    assertEquals(3, seats.aim(null, true, 1_200)) // Just off its edge.
    seats.aim(4, false, 1_300)
    seats.aim(null, false, 1_400)
    assertNull(seats.aim(null, true, 3_000))
    seats.aim(null, false, 7_001)
    assertFalse(seats.showing(7_001))
  }

  @Test
  fun `the player bar hides when it is due`() {
    assertTrue(BarHide().on)
    assertFalse(BarHide().due(6_000))
    assertTrue(BarHide().due(6_001))
    assertFalse(BarHide(on = false).due(1_000_000))
    assertEquals(BarHide(false, 20), BarHide.parse("${BarHide(false, 20)}"))
    assertEquals(BarHide(), BarHide.parse("nonsense"))
    assertEquals(60, BarHide.parse("true,9999").seconds)
  }
}
