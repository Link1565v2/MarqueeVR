package app.marqueevr.cinema

import app.marqueevr.PlayingState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Just the film, filling a window or a phone's screen, with no cinema around it. It is the same
 * scene seen another way: a flat screen in the black void, and a camera straight in front of it
 * that takes in exactly the screen. Not for headsets.
 *
 * [eye] is where the camera is; it looks along +Z. [tan] is half the view's height one metre away,
 * and [aspect] the view's width over its height.
 */
class PlainView(val eye: V3, val tan: Float, val aspect: Float) {
  /** A flat panel facing the camera: its middle, and its width and height in metres. */
  class Panel(val centre: V3, val width: Float, val height: Float)

  /** The way from the camera through a point of the view, [u] and [v] from 0 to 1 from the top left. */
  fun direction(u: Float, v: Float): V3 {
    val x = (u * 2 - 1) * tan * aspect
    val y = (1 - v * 2) * tan
    val length = sqrt(x * x + y * y + 1)
    return V3(x / length, y / length, 1 / length)
  }

  /**
   * Where a panel [shape] times as wide as it is high goes: along the bottom of the view, [away]
   * metres from the camera, at most [across] of the view's width and nearly all of its height.
   */
  fun bottomPanel(shape: Float, away: Float = 1f, across: Float = 0.8f): Panel {
    val halfHeight = tan * away
    val width = min(2 * halfHeight * aspect * across, 2 * halfHeight * 0.95f * shape)
    val height = width / shape
    return Panel(V3(eye.x, eye.y - halfHeight * 0.98f + height / 2, eye.z + away), width, height)
  }

  /** A panel [width] by [height] metres in the middle of the view, shrunk to fit if it must be. */
  fun middlePanel(width: Float, height: Float, away: Float = 1f): Panel {
    val scale = min(1f, min(2 * tan * away * aspect * 0.9f / width, 2 * tan * away * 0.9f / height))
    return Panel(V3(eye.x, eye.y, eye.z + away), width * scale, height * scale)
  }

  companion object {
    /**
     * True when the film should be shown plainly: the viewer [wanted] it, and a film on a flat
     * screen is playing. 180 and 360 degree films are looked around in, so they stay as they are.
     */
    fun shows(wanted: Boolean, playing: PlayingState?) =
        wanted && playing?.plan != null && playing.format.projection == Projection.Flat

    /** What to show the scene as instead of the viewer's own place: only their subtitle size carries over. */
    fun settings(cinema: CinemaSettings) =
        CinemaSettings(environment = Environment.Void, subtitleScale = cinema.subtitleScale)

    /**
     * The camera that fits [screen] (as placed for [settings]) into a view [aspect] times as wide
     * as it is high, with black bars where their shapes differ. [depth] is the viewer's z.
     */
    fun of(screen: ScreenPlacement, depth: Float, aspect: Float): PlainView? {
      val away = screen.z - depth
      if (!(away > 0.1f) || !(aspect > 0f) || !(screen.width > 0f) || !(screen.height > 0f)) return null
      val tan = max(screen.height / 2, screen.width / 2 / aspect) / away
      return PlainView(V3(screen.x, screen.y, depth), tan, aspect)
    }
  }
}
