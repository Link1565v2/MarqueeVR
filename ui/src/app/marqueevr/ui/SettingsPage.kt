package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.marqueevr.AppModel
import app.marqueevr.BrowseState

/**
 * The app's own settings, kept off the front of the menu so that stays about what there is to watch: sound,
 * the menu's colour, which libraries show, and the Plex server and sign-in.
 */
@Composable
internal fun SettingsPage(state: BrowseState, model: AppModel, sound: Boolean, onOpen: (SidePage) -> Unit) {
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Label("Settings", Modifier.padding(bottom = 8.dp), size = 30, weight = FontWeight.Bold)
    if (sound) {
      SettingRow("Sound", "Speaker and microphone", Icons.Default.Headphones) { onOpen(SidePage.Sound) }
    }
    SettingRow("Menu colour", "The colour of these menus", Icons.Default.Palette) { onOpen(SidePage.Colours) }
    SettingRow("Libraries", "Choose which libraries show in the menu", Icons.Default.VideoLibrary) {
      onOpen(SidePage.Libraries)
    }
    SettingRow("Player bar", "When it puts itself away during a film", Icons.Default.Timer) { onOpen(SidePage.PlayerBar) }
    // A phone or tablet has no controllers.
    if (!LocalCompact.current) {
      SettingRow("Controller buttons", "Choose what each button does", Icons.Default.SportsEsports) { onOpen(SidePage.Buttons) }
    }
    Label("Plex", Modifier.padding(start = 4.dp, top = 16.dp), size = 14, color = Palette.Muted)
    SettingRow("Change server", "Now on ${state.serverName}", Icons.Default.Dns) { model.pickServer() }
    SettingRow("Sign out", "Unlink this device from your Plex account", Icons.AutoMirrored.Filled.Logout) {
      model.signOut()
    }
  }
}

@Composable
private fun SettingRow(title: String, about: String, icon: ImageVector, onClick: () -> Unit) {
  Row(
      Modifier.widthIn(max = 620.dp)
          .fillMaxWidth()
          .clip(CardShape)
          .background(Palette.Raised)
          .clickable(onClick = onClick)
          .heightIn(min = 64.dp)
          .padding(horizontal = 16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Icon(icon, null, Modifier.size(26.dp), tint = Palette.Bulb)
    Column(Modifier.weight(1f)) {
      Label(title, size = 18, weight = FontWeight.Medium)
      Label(about, size = 14, color = Palette.Muted)
    }
  }
}
