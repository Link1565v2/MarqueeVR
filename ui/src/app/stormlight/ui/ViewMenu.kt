package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How a PC's window shows the app. */
/** [short] is the label under a "Full screen" heading with little room. */
enum class ViewMode(val label: String, val short: String, val key: String?, val icon: ImageVector) {
  CinemaFull("Full screen cinema", "Cinema", "F11", Icons.Default.Theaters),
  FilmFull("Full screen, just the film", "Just the film", "F", Icons.Default.Movie),
  Window("Exit full screen", "Exit full screen", null, Icons.Default.FullscreenExit),
}

/** The window's view on a PC: which [mode] it is in now, and [pick] to change it. */
class ViewSwitch(val mode: StateFlow<ViewMode>, val pick: (ViewMode) -> Unit) {
  /** Whether a menu that a click elsewhere closes is open in the main menu, or on the player bar. */
  @Volatile var menuOpen = false
  @Volatile var barOpen = false
  val open
    get() = menuOpen || barOpen

  /** Goes up at each click away from the panels, which closes the menu as in Windows. */
  val away = MutableStateFlow(0)

  fun clickedAway() {
    away.value++
  }
}

/** Where a panel and the parts of an open menu are, to tell a press on the menu from one beside it. */
internal class MenuBounds {
  var root: LayoutCoordinates? = null
  val parts = arrayOfNulls<LayoutCoordinates>(5)

  fun holds(x: Float, y: Float): Boolean {
    val all = root?.takeIf { it.isAttached } ?: return true
    return parts.any { part ->
      part != null && part.isAttached && all.localBoundingBoxOf(part).let { x in it.left..it.right && y in it.top..it.bottom }
    }
  }
}

/** A click on the bare background beside a menu, which shows nothing itself. Buttons over it keep their own clicks. */
@Composable
internal fun Modifier.clickBeside(enabled: Boolean, onClick: () -> Unit) =
    if (!enabled) this
    else clickable(androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onClick)

/** One part of an open menu: the menu itself, or the button that opens it. */
internal fun Modifier.menuPart(bounds: MenuBounds, index: Int) = onGloballyPositioned { bounds.parts[index] = it }

/**
 * On a panel's root: while [open], a press anywhere but on the menu closes it, as a click beside
 * a Windows menu does. The press still goes to whatever is under it.
 */
internal fun Modifier.closesMenu(open: Boolean, bounds: MenuBounds, onAway: () -> Unit) =
    onGloballyPositioned { bounds.root = it }
        .pointerInput(open) {
          if (!open) return@pointerInput
          awaitPointerEventScope {
            while (true) {
              val event = awaitPointerEvent(PointerEventPass.Initial)
              val at = event.changes.firstOrNull()?.position ?: continue
              if (event.type == PointerEventType.Press && !bounds.holds(at.x, at.y)) onAway()
            }
          }
        }

/** The icon for the button that opens the menu. */
internal val ViewMenuIcon = Icons.Default.Fullscreen

/**
 * The little menu of the three views, one row each with the current one ticked. [film] is false
 * where just the film can't show (a 180 or 360 degree film). [compact] fits a sidebar.
 */
@Composable
internal fun ViewOptions(view: ViewSwitch, film: Boolean = true, compact: Boolean = false, onPicked: () -> Unit = {}) {
  val now by view.mode.collectAsState()
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    ViewMode.entries.forEach { mode ->
      val enabled = film || mode != ViewMode.FilmFull
      val current = mode == now
      val color = if (current) Palette.Bulb else Palette.Text
      Row(
          Modifier.fillMaxWidth()
              .alpha(if (enabled) 1f else 0.4f)
              .clip(CardShape)
              .background(if (current) Palette.Raised2 else if (compact) Color.Transparent else Palette.Raised)
              .clickable(enabled = enabled) {
                view.pick(mode)
                onPicked()
              }
              .heightIn(min = if (compact) 40.dp else 56.dp)
              .padding(horizontal = if (compact) 10.dp else 16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp),
      ) {
        Icon(mode.icon, null, Modifier.size(if (compact) 18.dp else 24.dp), tint = color)
        Label(
            if (compact) mode.short else if (mode.key == null) mode.label else "${mode.label}  (${mode.key})",
            Modifier.weight(1f),
            size = if (compact) 14 else 18,
            color = color,
            weight = FontWeight.Medium,
        )
        if (current) Icon(Icons.Default.Check, "Showing now", Modifier.size(if (compact) 16.dp else 22.dp), tint = color)
      }
    }
  }
}
