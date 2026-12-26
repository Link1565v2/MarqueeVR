package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.V3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HandleTest {
  private val eye = V3(0f, 1.2f, 0f)

  private fun aimAt(point: V3) = (point - eye).normalized()

  @Test
  fun barSitsUnderFloatingScreensOnly() {
    for (place in Environment.values()) {
      val settings = CinemaSettings(environment = place)
      val screen = CinemaLayout.screen(settings, 16f / 9f)
      val handle = CinemaLayout.handle(settings, screen)
      if (!place.isFree) {
        assertNull(handle)
        continue
      }
      assertNotNull(handle)
      handle!!
      // Below the screen's bottom edge, and pointed at it's on the bar.
      assert(handle.centre.y < screen.y - screen.height / 2) { "$place bar is under the screen" }
      assertEquals(2, CinemaLayout.handleAim(handle, screen, eye, aimAt(handle.centre)))
      assertEquals(1, CinemaLayout.handleAim(handle, screen, eye, aimAt(V3(screen.x, screen.y, screen.z))))
      assertEquals(0, CinemaLayout.handleAim(handle, screen, eye, V3(0f, 0f, -1f)))
      // Turned away to the side.
      val turned = settings.copy(yaw = 60f, pitch = 10f)
      val off = CinemaLayout.screen(turned, 16f / 9f)
      val bar = CinemaLayout.handle(turned, off)!!
      assertEquals(2, CinemaLayout.handleAim(bar, off, eye, aimAt(bar.centre)))
      assertEquals(0, CinemaLayout.handleAim(bar, off, eye, aimAt(handle.centre)))
    }
  }
}
