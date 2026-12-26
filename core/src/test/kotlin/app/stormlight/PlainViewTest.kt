package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.PlainView
import app.stormlight.cinema.Projection
import app.stormlight.cinema.VideoFormat
import app.stormlight.plex.MediaItem
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainViewTest {
  private val settings = PlainView.settings(CinemaSettings(environment = Environment.Palace, curve = 0.6f, subtitleScale = 1.5f))

  private fun view(filmShape: Float, windowShape: Float) =
      checkNotNull(PlainView.of(CinemaLayout.screen(settings, filmShape), 0f, windowShape))

  @Test
  fun `the plain picture is a flat screen straight ahead in the void`() {
    assertEquals(Environment.Void, settings.environment)
    assertEquals(1.5f, settings.subtitleScale)
    val screen = CinemaLayout.screen(settings, 16f / 9f)
    assertNull(screen.radius)
    assertEquals(0f, screen.yaw)
    assertEquals(0f, screen.pitch)
  }

  @Test
  fun `a film the window's shape fills it from corner to corner`() {
    val screen = CinemaLayout.screen(settings, 16f / 9f)
    val view = view(16f / 9f, 16f / 9f)
    for ((u, v) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) {
      val way = view.direction(u, v)
      val reach = (screen.z - view.eye.z) / way.z
      assertEquals(screen.x + (u - 0.5f) * screen.width, view.eye.x + way.x * reach, 1e-3f)
      assertEquals(screen.y + (0.5f - v) * screen.height, view.eye.y + way.y * reach, 1e-3f)
    }
  }

  @Test
  fun `a wider or a taller film gets black bars rather than being cut`() {
    for ((film, window) in listOf(2.39f to 16f / 9f, 4f / 3f to 16f / 9f, 16f / 9f to 9f / 16f)) {
      val screen = CinemaLayout.screen(settings, film)
      val view = view(film, window)
      val away = screen.z - view.eye.z
      val seenHeight = 2 * view.tan * away
      val seenWidth = seenHeight * window
      assertTrue(seenWidth >= screen.width - 1e-3f && seenHeight >= screen.height - 1e-3f)
      // One of the two fits exactly.
      assertTrue(abs(seenWidth - screen.width) < 1e-3f || abs(seenHeight - screen.height) < 1e-3f)
    }
  }

  @Test
  fun `the player bar sits inside the view along the bottom`() {
    for (window in listOf(16f / 9f, 4f / 3f, 9f / 16f, 21f / 9f)) {
      val view = view(16f / 9f, window)
      val bar = view.bottomPanel(1056f / 653f)
      assertEquals(1056f / 653f, bar.width / bar.height, 1e-3f)
      val halfHeight = view.tan * (bar.centre.z - view.eye.z)
      assertTrue(bar.width <= 2 * halfHeight * window + 1e-4f)
      assertTrue(bar.centre.y + bar.height / 2 <= view.eye.y + halfHeight + 1e-4f)
      assertTrue(bar.centre.y - bar.height / 2 >= view.eye.y - halfHeight - 1e-4f)
      assertTrue(bar.centre.y < view.eye.y || bar.height > halfHeight)
    }
  }

  @Test
  fun `only a flat film that is playing shows plainly`() {
    val item = MediaItem()
    assertFalse(PlainView.shows(true, null))
    // Still loading: no plan yet.
    assertFalse(PlainView.shows(true, PlayingState(item = item)))
    assertNull(PlainView.of(CinemaLayout.screen(settings, 16f / 9f), 0f, 0f))
    assertNotNull(PlainView.of(CinemaLayout.screen(settings, 16f / 9f), 0f, 1f))
    assertEquals(Projection.Flat, VideoFormat().projection)
  }
}
