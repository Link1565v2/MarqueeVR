package app.stormlight.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stormlight.scene.SceneBoard
import kotlin.coroutines.CoroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val Gold = Color(0xFFF2C14E)
private val Muted = Color(0xFFB8AA98)

/**
 * The controls card, made afresh for each size of window: as large as fits comfortably, and in the
 * window's own pixels, so its text is sharp. [wrap] puts the app's theme round it.
 */
class HintsCard(
    private val scope: CoroutineScope,
    private val context: CoroutineContext,
    private val wrap: @Composable (@Composable () -> Unit) -> Unit,
) {
  private var asked: IntSize? = null
  private var shown: Pair<IntSize, SceneBoard>? = null
  @Volatile private var made: Pair<IntSize, UiPanel>? = null

  /** The card for a window this size, or null for the moment it takes to make. For the graphics thread. */
  fun fitting(width: Int, height: Int): SceneBoard? {
    val window = IntSize(width, height)
    if (asked != window) {
      asked = window
      scope.launch { made = window to make(window) }
    }
    val newest = made
    if (newest != null && newest.second !== shown?.second?.panel) {
      shown?.second?.let { old ->
        old.picture.delete()
        scope.launch { (old.panel as UiPanel).close() }
      }
      shown = newest.first to SceneBoard(newest.second)
    }
    return shown?.takeIf { it.first == window }?.second
  }

  private fun make(window: IntSize): UiPanel {
    val room =
        IntSize(
            (window.width * 0.94f).toInt().coerceAtLeast(1),
            // Nearly all of a small window's height, less of a large one's.
            min(window.height * 0.95f, max(window.height * 0.8f, 540f)).toInt().coerceAtLeast(1),
        )
    // A small window's card has its lines closer together, to keep the text larger.
    var gap = 9.dp
    var fitted = fit(room, gap)
    if (fitted.first < LEGIBLE) {
      gap = 2.dp
      fitted = fit(room, gap)
    }
    val (scale, size) = fitted
    // Odd or even as the window is, so that in the middle of it the card's pixels fall on the window's.
    val width = size.width + (window.width - size.width).mod(2)
    val height = size.height + (window.height - size.height).mod(2)
    return UiPanel(width, height, Density(scale), context) { wrap { MouseHints(Modifier.fillMaxSize(), gap) } }
        .also {
          it.visible = true
          it.tick() // Nothing on it changes, so it is drawn this once.
        }
  }

  /** The card's scale and size in pixels: every entry on one line, unless its text would be too small to read. */
  private fun fit(room: IntSize, gap: Dp): Pair<Float, IntSize> {
    val natural = measure(1f, 3000, gap)
    val oneLine = min(room.width / natural.width.toFloat(), room.height / natural.height.toFloat()) * 0.98f
    var scale = LEGIBLE
    while (scale > oneLine) {
      val size = measure(scale, room.width, gap)
      if (size.height <= room.height) return scale to size
      scale -= 0.04f
    }
    return oneLine to measure(oneLine, room.width, gap)
  }

  private fun measure(scale: Float, width: Int, gap: Dp): IntSize {
    var size = IntSize(1, 1)
    val scene =
        ImageComposeScene(width, 3000, Density(scale), context) {
          wrap { MouseHints(Modifier.onSizeChanged { size = it }, gap) }
        }
    scene.render().close()
    scene.close()
    return size
  }

  private companion object {
    /** The scale at which the entries' text is about 13 pixels. Below it, long entries wrap instead. */
    const val LEGIBLE = 0.78f
  }
}

/** What the mouse and keys do, one to a line, [gap] apart. F1 shows and hides it. */
@Composable
fun MouseHints(modifier: Modifier, gap: Dp) {
  Column(
      modifier
          .background(Color(0xFF1A1410), RoundedCornerShape(24.dp))
          .padding(horizontal = 32.dp, vertical = 26.dp),
      verticalArrangement = Arrangement.spacedBy(gap),
  ) {
    Text("Mouse and keyboard", color = Gold, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Hint("Click", "Menus, buttons and seats (click a seat to mark it, again to sit there)")
    Hint("Right-drag", "Look around (or W A S D, or the arrow keys)")
    Hint("T", "Pick up a tomato, then click to throw it where you point")
    Hint("P", "Pick up popcorn, then click to throw it where you point")
    Hint("Middle-click", "Show or hide the player bar")
    Hint("Esc", "Show or hide the player bar, or go back in the menus")
    Hint("Right-click", "Hide the jump line, then the player bar")
    Hint("Space", "Play or pause (photos: the slideshow)")
    Hint("J", "Skip back 10 seconds, or to the photo before")
    Hint("L", "Skip ahead 30 seconds, or to the next photo")
    Hint("Drag the bar", "Under the menu or the player bar: move it (Home puts it back)")
    Hint("Middle-drag", "Move the menu, the player bar or a floating screen; Home puts them back")
    Hint("Wheel", "Resize a floating screen, or scroll a menu")
    Hint("M", "Mute or unmute your microphone in a room")
    Hint("F", "Just the film (or a song's visualiser), full screen; F again for the cinema")
    Hint("F11", "Full screen")
    Hint("Home", "Look straight ahead again")
    Hint("F5", "Look for a VR headset")
    Text("F1 shows or hides this card", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
  }
}

@Composable
private fun Hint(keys: String, what: String) {
  Row {
    Text(keys, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(170.dp))
    Text(what, color = Muted, fontSize = 17.sp)
  }
}
