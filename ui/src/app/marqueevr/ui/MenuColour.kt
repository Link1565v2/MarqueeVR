package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.marqueevr.AppModel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The menus' colour: the choices, and making any colour show well on the dark panels. */
object MenuColour {
  val PlexOrange = Color(0xFFE5A00D)

  /** The colours to pick from, Plex orange first (the same set as StormAmp's, with Plex's own first). */
  val Swatches =
      listOf(
          PlexOrange to "Plex orange",
          Color(0xFFFF6B1A) to "Orange",
          Color(0xFFE5394B) to "Red",
          Color(0xFFEC4F9A) to "Pink",
          Color(0xFFA066FF) to "Purple",
          Color(0xFF4C7DFF) to "Blue",
          Color(0xFF1FB5D6) to "Cyan",
          Color(0xFF1FB58F) to "Teal",
          Color(0xFF5CB83C) to "Green",
          Color(0xFFC9B31A) to "Gold",
      )

  fun parse(hex: String): Color? {
    var t = hex.trim().removePrefix("#").lowercase()
    if (t.length == 3) t = t.map { "$it$it" }.joinToString("")
    if (t.length != 6 || t.any { it !in "0123456789abcdef" }) return null
    return Color(0xFF000000 or t.toLong(16))
  }

  fun hex(colour: Color): String =
      "#" + listOf(colour.red, colour.green, colour.blue).joinToString("") {
        (it * 255).toInt().coerceIn(0, 255).toString(16).padStart(2, '0')
      }

  fun name(colour: Color): String = Swatches.find { hex(it.first) == hex(colour) }?.second ?: "Your own: ${hex(colour)}"

  /** Hue (0 to 360), saturation and value (0 to 1). */
  fun hsv(colour: Color): Triple<Float, Float, Float> {
    val r = colour.red
    val g = colour.green
    val b = colour.blue
    val most = max(r, max(g, b))
    val d = most - min(r, min(g, b))
    var h = 0f
    if (d > 0f) {
      h = 60f * when (most) {
        r -> ((g - b) / d + 6f) % 6f
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
      }
    }
    return Triple(h, if (most > 0f) d / most else 0f, most)
  }

  private fun luminance(c: Color): Float {
    fun lin(v: Float) = if (v <= 0.03928f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    return 0.2126f * lin(c.red) + 0.7152f * lin(c.green) + 0.0722f * lin(c.blue)
  }

  private fun contrast(a: Color, b: Color): Float {
    val x = luminance(a)
    val y = luminance(b)
    return (max(x, y) + 0.05f) / (min(x, y) + 0.05f)
  }

  /** [colour], mixed with white as far as needed to stand out on the dark panels. */
  fun readable(colour: Color): Color {
    var c = colour
    var k = 0
    while (contrast(c, Palette.Raised) < 3.5f && k < 20) {
      c = Color(c.red + (1f - c.red) * 0.1f, c.green + (1f - c.green) * 0.1f, c.blue + (1f - c.blue) * 0.1f)
      k++
    }
    return c
  }

  /** Dark text on a light colour, white on a dark one: whichever reads better. */
  fun ink(on: Color): Color {
    val dark = Color(0xFF1A1400)
    return if (contrast(on, dark) >= contrast(on, Color.White)) dark else Color.White
  }
}

/**
 * Picks the menus' colour: one of the swatches, or any colour from a shade square, a hue bar or
 * its #hex. Everything takes the colour while picking; Save keeps it, Cancel puts back the old.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MenuColourPage(model: AppModel, onClose: () -> Unit) {
  val saved by model.accent.collectAsState()
  val start = remember { MenuColour.parse(saved ?: AppModel.PLEX_ORANGE) ?: MenuColour.PlexOrange }
  var pick by remember { mutableStateOf(start) }
  val first = remember { MenuColour.hsv(start) }
  var hue by remember { mutableFloatStateOf(first.first) }
  var sat by remember { mutableFloatStateOf(first.second) }
  var value by remember { mutableFloatStateOf(first.third) }
  var typed by remember { mutableStateOf(MenuColour.hex(start).drop(1)) }
  fun show(colour: Color, fromHex: Boolean = false) {
    pick = colour
    Palette.trying = colour
    if (!fromHex) typed = MenuColour.hex(colour).drop(1)
  }
  fun take(colour: Color, fromHex: Boolean = false) {
    val (h, s, v) = MenuColour.hsv(colour)
    if (s > 0f && v > 0f) hue = h // Greys and black keep the hue they had.
    if (v > 0f) sat = s
    value = v
    show(colour, fromHex)
  }
  fun fromHsv() = show(Color.hsv(hue.coerceIn(0f, 359.9f), sat, value))
  // Leaving the page any way but Save puts back the saved colour.
  DisposableEffect(Unit) { onDispose { Palette.trying = null } }

  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Label("Menu colour", size = 30, weight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Box(Modifier.size(22.dp).clip(CircleShape).background(pick))
          Label(MenuColour.name(pick), size = 18, weight = FontWeight.Medium)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          val mine = MenuColour.Swatches.none { MenuColour.hex(it.first) == MenuColour.hex(pick) }
          MenuColour.Swatches.forEach { (colour, _) -> Swatch(colour, MenuColour.hex(colour) == MenuColour.hex(pick)) { take(colour) } }
          if (mine) Swatch(pick, true) {}
        }
        Label("Your own", Modifier.padding(top = 6.dp), size = 16, color = Palette.Muted)
        ShadeSquare(hue, sat, value) { s, v ->
          sat = s
          value = v
          fromHsv()
        }
        HueBar(hue) {
          hue = it
          fromHsv()
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          OutlinedTextField(
              value = typed,
              onValueChange = { text ->
                typed = text.removePrefix("#").take(6)
                MenuColour.parse(typed)?.takeIf { typed.length == 6 }?.let { take(it, fromHex = true) }
              },
              modifier = Modifier.width(200.dp),
              leadingIcon = { Text("#", fontSize = 20.sp, color = Palette.Muted) },
              textStyle = TextStyle(fontSize = 20.sp, color = Palette.Text),
              singleLine = true,
              isError = MenuColour.parse(typed) == null,
              shape = CircleShape,
          )
          Pill("Plex orange") { take(MenuColour.PlexOrange) }
        }
      }
      Preview(Modifier.width(260.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp)) {
      Pill("Save", icon = Icons.Default.Check, selected = true) {
        model.setAccent(MenuColour.hex(pick))
        Palette.picked = pick
        Palette.trying = null
        onClose()
      }
      Pill("Cancel") {
        Palette.trying = null
        onClose()
      }
    }
  }
}

@Composable
private fun Swatch(colour: Color, on: Boolean, onClick: () -> Unit) {
  Box(
      Modifier.size(48.dp)
          .clip(CircleShape)
          .background(colour)
          .border(if (on) 3.dp else 0.dp, if (on) Palette.Text else Color.Transparent, CircleShape)
          .clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    if (on) Icon(Icons.Default.Check, null, Modifier.size(22.dp), tint = MenuColour.ink(colour))
  }
}

/** Saturation across, brightness up: drag or point and pull anywhere in it. */
@Composable
private fun ShadeSquare(hue: Float, sat: Float, value: Float, onPick: (Float, Float) -> Unit) {
  val full = Color.hsv(hue.coerceIn(0f, 359.9f), 1f, 1f)
  BoxWithConstraints(
      Modifier.fillMaxWidth()
          .height(170.dp)
          .clip(CardShape)
          .background(Brush.horizontalGradient(listOf(Color.White, full)))
          .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
          .pointerInput(Unit) {
            fun at(p: Offset, size: IntSize) =
                onPick((p.x / size.width).coerceIn(0f, 1f), 1f - (p.y / size.height).coerceIn(0f, 1f))
            awaitEachGesture {
              val down = awaitFirstDown()
              at(down.position, size)
              drag(down.id) { at(it.position, size) }
            }
          },
  ) {
    Knob(Modifier.offset(maxWidth * sat - 11.dp, maxHeight * (1f - value) - 11.dp), Color.hsv(hue.coerceIn(0f, 359.9f), sat, value))
  }
}

@Composable
private fun HueBar(hue: Float, onPick: (Float) -> Unit) {
  val rainbow = (0..6).map { Color.hsv((it * 60f).coerceAtMost(359.9f), 1f, 1f) }
  BoxWithConstraints(
      Modifier.fillMaxWidth()
          .height(36.dp)
          .clip(CircleShape)
          .background(Brush.horizontalGradient(rainbow))
          .pointerInput(Unit) {
            fun at(p: Offset) = onPick((p.x / size.width).coerceIn(0f, 1f) * 359.9f)
            awaitEachGesture {
              val down = awaitFirstDown()
              at(down.position)
              drag(down.id) { at(it.position) }
            }
          },
      contentAlignment = Alignment.CenterStart,
  ) {
    Knob(Modifier.offset(maxWidth * (hue / 360f) - 11.dp), Color.hsv(hue.coerceIn(0f, 359.9f), 1f, 1f))
  }
}

@Composable
private fun Knob(modifier: Modifier, colour: Color) {
  Box(modifier.size(22.dp).clip(CircleShape).background(Color.White).padding(3.dp).clip(CircleShape).background(colour))
}

/** A little of the menus, in the colour being tried. */
@Composable
private fun Preview(modifier: Modifier) {
  Column(
      modifier.clip(CardShape).background(Palette.Raised).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Label("Preview", size = 14, color = Palette.Muted)
    Label("Marquee", size = 22, weight = FontWeight.Bold, color = Palette.Bulb)
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(Palette.Raised2).heightIn(min = 44.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(Icons.Default.Home, null, Modifier.size(20.dp), tint = Palette.Bulb)
      Label("Home", size = 16, color = Palette.Bulb, weight = FontWeight.Medium)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      RoundButton(Icons.Default.PlayArrow, "Play", size = 48.dp, primary = true) {}
      Pill("Picked", selected = true) {}
    }
    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Palette.Raised2)) {
      Box(Modifier.fillMaxWidth(0.6f).fillMaxHeight().background(Palette.Bulb))
    }
  }
}
