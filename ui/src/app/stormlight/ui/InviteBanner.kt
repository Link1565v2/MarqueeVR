package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.party.OpenRoom
import app.stormlight.party.Together

/** An invitation from a friend, shown wherever the viewer is: one press joins. */
@Composable
fun InviteBanner(together: Together, modifier: Modifier = Modifier) {
  val state by together.state.collectAsState()
  val invite = state.invite ?: return
  if (LocalNarrow.current) {
    // A phone held upright: the words, then the two buttons under them.
    Column(
        modifier.fillMaxWidth().clip(PanelShape).background(Palette.Background).border(2.dp, Palette.Bulb, PanelShape).padding(16.dp, 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Label("${invite.host.ifBlank { "A friend" }} invited you to watch together", size = 18, weight = FontWeight.SemiBold, lines = 2)
      Label(roomLine(invite), color = Palette.Muted, size = 15, lines = 2)
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Join", selected = true) { together.acceptInvite() }
        Pill("Not now") { together.dismissInvite() }
      }
    }
    return
  }
  Row(
      modifier
          .fillMaxWidth()
          .clip(PanelShape)
          .background(Palette.Background)
          .border(2.dp, Palette.Bulb, PanelShape)
          .padding(20.dp, 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Icon(Icons.Default.Groups, null, Modifier.size(40.dp), tint = Palette.Bulb)
    Column(Modifier.weight(1f)) {
      Label("${invite.host.ifBlank { "A friend" }} invited you to watch together", size = 20, weight = FontWeight.SemiBold, lines = 2)
      Label(roomLine(invite), color = Palette.Muted, size = 16, lines = 2)
    }
    Pill("Join", selected = true) { together.acceptInvite() }
    Pill("Not now") { together.dismissInvite() }
  }
}

/** "Iron Man 3 · 3 in the room", or "Choosing a film · 1 in the room". */
fun roomLine(room: OpenRoom): String =
    "${room.title.ifBlank { "Choosing a film" }}  ·  ${room.people} in the room"
