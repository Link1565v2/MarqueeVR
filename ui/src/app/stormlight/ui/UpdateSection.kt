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
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.update.UpdateState
import app.stormlight.update.UpdateStep
import app.stormlight.update.Updates

/** A strip along the bottom of the menu when there is a newer version. The menu isn't there during a film, so nor is this. */
@Composable
internal fun UpdateNotice(updates: Updates) {
  val state by updates.state.collectAsState()
  if (!state.notice) return
  val narrow = LocalNarrow.current
  val shape = Modifier.fillMaxWidth().padding(12.dp, 8.dp).clip(CardShape).background(Palette.Raised).border(1.dp, Palette.Bulb, CardShape)
  val title = "StormLight ${state.offer?.version} is out"
  if (narrow) {
    Column(shape.padding(14.dp, 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Label(title, size = 16, weight = FontWeight.SemiBold)
      Label(about(state), size = 13, color = Palette.Muted, lines = 3)
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Choices(state, updates) }
    }
  } else {
    Row(shape.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(Icons.Default.SystemUpdateAlt, null, Modifier.size(26.dp), tint = Palette.Bulb)
      Column(Modifier.weight(1f)) {
        Label(title, size = 17, weight = FontWeight.SemiBold)
        Label(about(state), size = 14, color = Palette.Muted, lines = 2)
      }
      Choices(state, updates)
    }
  }
}

@Composable
private fun Choices(state: UpdateState, updates: Updates) {
  when (state.step) {
    UpdateStep.Downloading -> Pill("Stop") { updates.stop() }
    UpdateStep.Installing -> {}
    else -> {
      Pill(if (state.step == UpdateStep.Ready) "Install now" else "Update", selected = true) { updates.update() }
      Pill("Not now") { updates.dismiss() }
    }
  }
}

private fun about(state: UpdateState): String =
    when (state.step) {
      UpdateStep.Downloading -> "Downloading: ${state.percent}%"
      UpdateStep.Installing -> "Installing. ${state.after}"
      UpdateStep.Ready -> "Downloaded. Install it when you've finished watching. ${state.after}"
      else -> state.message ?: "You have ${state.version}. ${size(state)} to download. ${state.after}"
    }

private fun size(state: UpdateState) = "${((state.offer?.size ?: 0) + 999_999) / 1_000_000} MB"

/** The Updates part of Settings: the version there is, looking for a newer one, and whether to look by itself. */
@Composable
internal fun UpdateSettings(updates: Updates) {
  val state by updates.state.collectAsState()
  Label("Updates", Modifier.padding(start = 4.dp, top = 16.dp), size = 14, color = Palette.Muted)
  if (state.test) {
    SettingRow("StormLight Test ${state.version}", "A test build: it has its own settings and doesn't update itself", Icons.Default.Science) {}
    return
  }
  val offer = state.offer
  if (offer != null) {
    when (state.step) {
      UpdateStep.Downloading ->
          SettingRow("Downloading StormLight ${offer.version}", "${state.percent}%. Press to stop", Icons.Default.SystemUpdateAlt) { updates.stop() }
      UpdateStep.Installing -> SettingRow("Installing StormLight ${offer.version}", state.after, Icons.Default.SystemUpdateAlt) {}
      UpdateStep.Ready ->
          SettingRow("Install StormLight ${offer.version} now", "Downloaded. ${state.after}", Icons.Default.SystemUpdateAlt) { updates.update() }
      else ->
          SettingRow("Update to StormLight ${offer.version}", state.message ?: "${size(state)} to download. ${state.after}", Icons.Default.SystemUpdateAlt) {
            updates.update()
          }
    }
  }
  SettingRow(
      "Check for updates",
      "You have StormLight ${state.version}. " +
          when {
            state.step == UpdateStep.Checking -> "Checking…"
            offer != null -> "${offer.version} is out."
            else -> state.message.orEmpty()
          },
      Icons.Default.Update,
  ) {
    updates.check()
  }
  SettingRow(
      "Check automatically",
      if (state.automatic) "On: asks GitHub about once a day, and installs nothing until you say so" else "Off: only when you check here",
      Icons.Default.Schedule,
      state = if (state.automatic) "On" else "Off",
  ) {
    updates.setAutomatic(!state.automatic)
  }
}
