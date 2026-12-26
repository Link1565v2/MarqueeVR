package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Seat
import app.stormlight.cinema.V3
import app.stormlight.cinema.Venue
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test

class PickTest {
  /**
   * From each preset seat, every other chair can be picked by clicking somewhere on its seat or
   * the top of its back, and a click on the middle of a chair's back, where it shows, picks it.
   */
  @Test
  fun everyChairCanBePicked() {
    for (environment in Environment.entries.filter { it.hasSeats }) {
      val venue = Venue.of(environment) ?: continue
      for (seat in Seat.entries) {
        val settings = CinemaSettings(environment = environment, seat = seat)
        val own = CinemaLayout.chair(settings)
        val eye = venue.chairs[own] + V3(0f, if (venue.chairReach > 1f) 1.2f else 1.15f, 0f)
        val never = ArrayList<Int>()
        for ((i, floor) in venue.chairs.withIndex()) {
          if (i == own) continue
          val a = venue.facing(floor) * Math.PI.toFloat() / 180
          val right = V3(cos(a), 0f, -sin(a))
          val ahead = V3(sin(a), 0f, cos(a))
          val half = if (venue.chairReach > 1f) 0.5f else 0.25f
          val top = venue.chairHeight * 1.8f
          // Up the middle of the chair, from the seat to the top of the back.
          val spots = listOf(0.35f, 0.5f, 0.7f, 0.9f, 0.97f).map { floor + V3(0f, top * it, 0f) }
          // A car parked straight behind another, in line with the viewer, is out of sight.
          val flat = V3(floor.x - eye.x, 0f, floor.z - eye.z)
          val hidden =
              venue.chairs.withIndex().any { (j, c) ->
                val to = V3(c.x - eye.x, 0f, c.z - eye.z)
                j != i && j != own && to.length() < flat.length() &&
                    (to - flat.normalized() * to.dot(flat.normalized())).length() < 0.05f && c.y >= floor.y
              }
          if (hidden) continue
          if (spots.none { CinemaLayout.chairAt(settings, eye, (it - eye).normalized()) == i }) never += i
        }
        println("$environment from $seat: never pickable ${never.size} of ${venue.chairs.size - 1} $never")
        assertTrue("$environment from $seat: $never", never.isEmpty())
      }
    }
  }

  /** A far chair, once marked, stays marked while the aim wobbles about it by half a degree. */
  @Test
  fun farChairsHoldSteady() {
    for (environment in listOf(Environment.Theatre, Environment.Palace, Environment.Giant)) {
      val venue = Venue.of(environment)!!
      val settings = CinemaSettings(environment = environment, seat = Seat.Front)
      val own = CinemaLayout.chair(settings)
      val eye = venue.chairs[own] + V3(0f, 1.15f, 0f)
      var flickers = 0
      var tried = 0
      for ((i, floor) in venue.chairs.withIndex()) {
        if (i == own || (floor - eye).length() < 8f) continue
        val target = floor + V3(0f, venue.chairHeight * 1.6f, 0f)
        val way = (target - eye).normalized()
        val marked = CinemaLayout.chairAt(settings, eye, way) ?: continue
        val side = way.cross(V3(0f, 1f, 0f)).normalized()
        val up = side.cross(way).normalized()
        for (k in 0 until 16) {
          val a = k * Math.PI.toFloat() / 8
          val wobble = (way + side * (cos(a) * 0.0087f) + up * (sin(a) * 0.0087f)).normalized()
          tried++
          if (CinemaLayout.chairAt(settings, eye, wobble, marked) != marked) flickers++
        }
      }
      println("$environment: $flickers of $tried wobbles moved the mark")
      assertTrue("$environment: $flickers of $tried", flickers * 20 <= tried)
    }
  }
}
