package app.stormlight.scene

/** What a pointer does to a panel. */
enum class PointerKind { Enter, Exit, Move, Press, Release, Scroll }

/** What a panel in the scene shows: a Compose screen or a web page. */
interface Surface {
  val width: Int
  val height: Int
  var visible: Boolean

  /** Passes the newest picture to the graphics card (the graphics thread). */
  fun upload(picture: Picture)

  /** [u] and [v] run from 0 to 1, starting at the top left. */
  fun pointer(type: PointerKind, u: Float, v: Float, pressed: Boolean, scroll: Float = 0f)
}

/**
 * A layer of the headset's own that shows the film behind the scene, filled straight from the player.
 * Called on the graphics thread.
 */
interface FilmLayer {
  /**
   * Shows the film at [place], [width] by [height], taking its newest picture when [fresh]. False when
   * the layer can't: the scene then shows the film itself.
   */
  fun show(place: app.stormlight.cinema.ScreenPlacement, width: Int, height: Int, fresh: Boolean): Boolean

  /** Draws the same picture, small, into [framebuffer], stored as it is: the light it throws on the room. */
  fun small(framebuffer: Int, width: Int, height: Int)
}

/** Where the film's pictures come from. Called on the graphics thread. */
interface VideoSource {
  fun hasNewFrame(): Boolean

  /** Draws the newest picture into [framebuffer], [width] by [height], stored as it is (not made linear). */
  fun render(framebuffer: Int, width: Int, height: Int, format: Int)
}
