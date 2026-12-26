package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * True where text is typed on [VrKeyboard] (in a headset, which has no keyboard of its own to use): the menu's text
 * boxes are then read-only, so the system keyboard doesn't open over this one.
 */
val LocalPointerKeyboard = compositionLocalOf { false }

/**
 * Keys to point at with a controller or mouse, typing with [onType] and deleting with [onErase]. Shift stays on
 * until pressed again. There is an Enter key only where [onEnter] is given (a page's search box, say).
 */
@Composable
fun VrKeyboard(onType: (String) -> Unit, onEnter: (() -> Unit)? = null, onErase: () -> Unit) {
  var shift by remember { mutableStateOf(false) }
  // Signs for passwords, in place of the letters until pressed again. Rows as long as the letters' own.
  var signs by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().background(Palette.Raised).padding(8.dp)) {
    // Every row adds up to the same 14 widths, so a letter is as big in one row as in the next.
    val keys: @Composable RowScope.(String) -> Unit = { row ->
      for (letter in row) {
        val key = if (shift) "${letter.uppercaseChar()}" else "$letter"
        Key(key) { onType(key) }
      }
    }
    // The slash, at sign, colon and underscore are for web addresses and sign-in names.
    Row { keys("1234567890/@:-") }
    Row {
      Spacer(Modifier.weight(0.5f))
      keys(if (signs) "!#\$%^&*()+=" else "qwertyuiop_")
      Key("delete", 2.5f) { onErase() }
    }
    Row {
      Spacer(Modifier.weight(1f))
      keys(if (signs) "[]{}<>;\"?\\|" else "asdfghjkl',")
      if (onEnter != null) Key("enter", 2f) { onEnter() } else Spacer(Modifier.weight(2f))
    }
    Row {
      Key("shift", 1.5f, lit = shift) { shift = !shift }
      keys(if (signs) "~`€£§°¿¡" else "zxcvbnm.")
      Key("#+=", 1.5f, lit = signs) { signs = !signs }
      Key("space", 3f) { onType(" ") }
    }
  }
}

@Composable
private fun RowScope.Key(label: String, weight: Float = 1f, lit: Boolean = false, onClick: () -> Unit) {
  Box(
      Modifier.weight(weight)
          .padding(4.dp) // Here rather than between the keys, so that wide ones don't change the others.
          .height(52.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(if (lit) Palette.Bulb else Palette.Raised2)
          .clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    Label(label, size = 20, color = if (lit) Palette.OnBulb else Palette.Text)
  }
}
