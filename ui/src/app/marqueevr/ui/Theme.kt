package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import app.marqueevr.AppModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Warm house-light colours, so the panels feel like part of the cinema. */
object Palette {
  val Background = Color(0xFF15110F)
  val Raised = Color(0xFF241D1A)
  val Raised2 = Color(0xFF372C27)
  val Text = Color(0xFFF6EFE6)
  val Muted = Color(0xFFB9ABA0)
  val Alert = Color(0xFFFF9A86)

  /** The picked menu colour (Plex orange unless another is saved). */
  internal var picked by mutableStateOf(MenuColour.PlexOrange)

  /** A colour being tried in the picker, shown everywhere until it's saved or cancelled. */
  internal var trying by mutableStateOf<Color?>(null)

  /** The menus' colour: buttons picked, the selected row, bars. Lightened if needed to show on the dark panels. */
  val Bulb: Color
    get() = MenuColour.readable(trying ?: picked)

  /** Text and icons on [Bulb]: dark on light colours, white on dark ones. */
  val OnBulb: Color
    get() = MenuColour.ink(Bulb)
}

/** Makes the menus take the colour saved in [model]. */
@Composable
internal fun FollowMenuColour(model: AppModel) {
  val hex by model.accent.collectAsState()
  SideEffect { Palette.picked = MenuColour.parse(hex ?: AppModel.PLEX_ORANGE) ?: MenuColour.PlexOrange }
}

/** Draws a picture from the Plex server. Each platform supplies its own loader. */
val LocalPoster =
    staticCompositionLocalOf<@Composable (url: String, modifier: Modifier) -> Unit> { { _, _ -> } }

@Composable
fun MarqueeTheme(content: @Composable () -> Unit) {
  MaterialTheme(
      colorScheme =
          darkColorScheme(
              primary = Palette.Bulb,
              onPrimary = Palette.OnBulb,
              background = Palette.Background,
              surface = Palette.Background,
              onSurface = Palette.Text,
              onBackground = Palette.Text,
              surfaceVariant = Palette.Raised,
              onSurfaceVariant = Palette.Muted,
              outline = Palette.Raised2,
              error = Palette.Alert,
          ),
      content = content,
  )
}

@Composable
fun Label(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 16,
    color: Color = Palette.Text,
    weight: FontWeight = FontWeight.Normal,
    lines: Int = 1,
) {
  Text(
      text,
      modifier,
      color = color,
      fontSize = size.sp,
      lineHeight = (size * 1.35f).sp,
      fontWeight = weight,
      maxLines = lines,
      overflow = TextOverflow.Ellipsis,
  )
}

/** Pill button. At least 48dp tall, because pointing in VR is less steady than a mouse. */
@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
  val content = if (selected) Palette.OnBulb else Palette.Text
  Row(
      modifier
          .alpha(if (enabled) 1f else 0.4f)
          .clip(CircleShape)
          .background(if (selected) Palette.Bulb else Palette.Raised2)
          .clickable(enabled = enabled, onClick = onClick)
          .heightIn(min = 48.dp)
          .padding(PaddingValues(horizontal = 20.dp, vertical = 10.dp)),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) {
      Icon(icon, null, Modifier.padding(end = 8.dp).size(22.dp), tint = content)
    }
    Label(text, color = content, weight = FontWeight.Medium)
  }
}

@Composable
fun RoundButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
  Box(
      modifier
          .alpha(if (enabled) 1f else 0.35f)
          .size(size)
          .clip(CircleShape)
          .background(if (primary) Palette.Bulb else Color.Transparent)
          .clickable(enabled = enabled, onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    Icon(
        icon,
        description,
        Modifier.size(size / 2),
        tint = if (primary) Palette.OnBulb else Palette.Text,
    )
  }
}

val PanelShape = RoundedCornerShape(28.dp)
val CardShape = RoundedCornerShape(10.dp)

/** 1:05:09 or 5:09. */
fun clock(ms: Long): String {
  val seconds = (ms / 1000).coerceAtLeast(0)
  val rest = (seconds % 60).toString().padStart(2, '0')
  val minutes = seconds / 60
  return if (minutes < 60) "$minutes:$rest"
  else "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$rest"
}

fun runtime(ms: Long): String {
  val minutes = ms / 60_000
  return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}
