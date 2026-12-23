package app.marqueevr.desktop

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Gold = Color(0xFFF2C14E)
private val Muted = Color(0xFFB8AA98)

/** What the mouse and keys do, for watching without a headset. F1 shows and hides it. */
@Composable
fun MouseHints() {
  Column(
      Modifier.fillMaxSize()
          .background(Color(0xFF1A1410), RoundedCornerShape(22.dp))
          .padding(horizontal = 26.dp, vertical = 20.dp),
      verticalArrangement = Arrangement.spacedBy(7.dp),
  ) {
    Text("Mouse and keyboard", color = Gold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Hint("Click", "Menus, buttons and seats (click a seat to mark it, again to sit there)")
    Hint("Right-drag", "Look around (or W A S D, or the arrow keys)")
    Hint("T  or  P", "Pick up a tomato or popcorn, then click to throw it where you point")
    Hint("Middle-click", "Show or hide the player bar")
    Hint("Right-click  Esc", "Hide the jump line, then the player bar, or go back")
    Hint("Space  J  L", "Play or pause, skip back or ahead")
    Hint("Middle-drag", "Move a floating screen; the wheel resizes it (or scrolls a menu)")
    Hint("M", "Mute or unmute your microphone in a room")
    Hint("F", "Just the film, full screen; F again for the cinema")
    Hint("F11  Home  F5", "Full screen; look ahead; look for a VR headset")
    Text("F1 shows or hides this card", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
  }
}

@Composable
private fun Hint(keys: String, what: String) {
  Row {
    Text(keys, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(140.dp))
    Text(what, color = Muted, fontSize = 15.sp)
  }
}
