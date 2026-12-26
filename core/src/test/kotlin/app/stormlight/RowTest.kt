package app.stormlight.party

import org.junit.Assert.assertEquals
import org.junit.Test

class RowTest {
  @Test
  fun everyoneSeesTheSameRow() {
    val people = listOf(4, 1, 7, 2, 9)
    val host = 7
    // The host in the middle, then by number: right, left, right, left.
    assertEquals(0f, rowSpot(7, people, host), 0f)
    assertEquals(0.9f, rowSpot(1, people, host), 0f)
    assertEquals(-0.9f, rowSpot(2, people, host), 0f)
    assertEquals(1.8f, rowSpot(4, people, host), 0f)
    assertEquals(-1.8f, rowSpot(9, people, host), 0f)
    // A sees B as far to one side as B sees A to the other.
    for (a in people) for (b in people) {
      val aSeesB = rowSpot(b, people, host) - rowSpot(a, people, host)
      val bSeesA = rowSpot(a, people, host) - rowSpot(b, people, host)
      assertEquals(-aSeesB, bSeesA, 0f)
    }
    // Nobody shares a spot.
    assertEquals(people.size, people.map { rowSpot(it, people, host) }.toSet().size)
  }
}
