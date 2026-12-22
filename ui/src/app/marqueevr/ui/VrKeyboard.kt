package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * True where text is typed on [VrKeyboard] (in a headset, which has no keyboard of its own to use): the menu's text
 * boxes are then read-only, so the system keyboard doesn't open over this one.
 */
val LocalPointerKeyboard = compositionLocalOf { false }

/** Keys to point at with a controller or mouse, typing with [onType] and deleting with [onErase]. */
@Composable
fun VrKeyboard(onType: (String) -> Unit, onErase: () -> Unit) {
  Column(
      Modifier.fillMaxWidth().background(Palette.Raised).padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    for (row in listOf("1234567890", "qwertyuiop", "asdfghjkl'", "zxcvbnm-")) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (letter in row) Key("$letter") { onType("$letter") }
        if (row.startsWith("z")) {
          Key(".", 1f) { onType(".") }
          Key(":", 1f) { onType(":") }
          Key("space", 2f) { onType(" ") }
          Key("delete", 1.5f) { onErase() }
        }
      }
    }
  }
}

@Composable
private fun RowScope.Key(label: String, weight: Float = 1f, onClick: () -> Unit) {
  Box(
      Modifier.weight(weight)
          .height(52.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(Palette.Raised2)
          .clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    Label(label, size = 20)
  }
}
