package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.PlexClearing

/** Incognito, and clearing what was watched: on this device, and Continue Watching on the Plex server. */
@Composable
internal fun HistoryPage(model: AppModel, signedOut: Boolean, serverName: String) {
  val incognito by model.incognito.collectAsState()
  val plex by model.plexClearing.collectAsState()
  var cleared by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { model.forgetClearing() }
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Label("History and incognito", size = 30, weight = FontWeight.Bold)
    SettingRow(
        "Incognito",
        if (incognito) "On: what you watch isn't remembered" else "Off: your place in each video is remembered",
        if (incognito) Icons.Default.VisibilityOff else Icons.Default.Visibility,
        state = if (incognito) "On" else "Off",
    ) {
      model.setIncognito(!incognito)
    }
    Label(
        "While it's on, StormLight keeps no place in your videos and tells Plex and StormAmp nothing about what you " +
            "watch or hear. It stays on until you switch it off. A video opened with it on stays private until you close it. " +
            "People in a room with you still see what plays, and a server's owner can still see that it is in use.",
        Modifier.widthIn(max = 620.dp).padding(bottom = 8.dp), size = 15, color = Palette.Muted, lines = 8)
    Clearing(
        "History on this device",
        "Forgets your place in your own files, what they're marked as watched, your last search and saved posters. " +
            "Your files, sign-ins and saved servers stay.",
        "Clear this device's history",
        done = "Cleared.".takeIf { cleared },
    ) {
      model.clearHistory()
      cleared = true
    }
    if (!signedOut) {
      Clearing(
          "Continue Watching on Plex",
          "Empties that row on $serverName for your account, in all your Plex apps. What's marked as watched on Plex stays marked.",
          "Clear Continue Watching",
          done =
              when (val now = plex) {
                is PlexClearing.Done -> if (now.count == 0) "There was nothing in it." else "Cleared."
                is PlexClearing.Busy -> "Clearing..."
                else -> null
              },
          failed = (plex as? PlexClearing.Failed)?.message,
      ) {
        model.clearContinueWatching()
      }
    }
  }
}

/** Something that can't be undone, so it is asked twice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Clearing(title: String, about: String, button: String, done: String?, failed: String? = null, onClear: () -> Unit) {
  var asking by remember { mutableStateOf(false) }
  Column(
      Modifier.widthIn(max = 620.dp).fillMaxWidth().clip(CardShape).background(Palette.Raised).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Label(title, size = 18, weight = FontWeight.Medium)
    Label(about, size = 14, color = Palette.Muted, lines = 5)
    if (failed != null) Label(failed, size = 15, color = Palette.Alert, lines = 3)
    if (done != null) Label(done, size = 16, color = Palette.Bulb)
    else if (!asking) Pill(button) { asking = true }
    else {
      Label("This can't be undone.", size = 15)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Yes, clear it", selected = true) {
          asking = false
          onClear()
        }
        Pill("Keep it") { asking = false }
      }
    }
  }
}
