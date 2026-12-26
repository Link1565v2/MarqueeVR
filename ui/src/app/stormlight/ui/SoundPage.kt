package app.stormlight.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.SoundDevices
import app.stormlight.SoundState

/** Picks the speaker (for films and voices) and the microphone (for talking in a room). */
@Composable
internal fun SoundPage(sound: SoundDevices) {
  val state by sound.state.collectAsState()
  LaunchedEffect(Unit) { sound.refresh() }
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Label("Sound", size = 30, weight = FontWeight.Bold)
    Devices("Speaker or headphones", "Films and other people's voices", state.speakers, state.speaker, state.speakerNow, state) {
      sound.setSpeaker(it)
    }
    Devices("Microphone", "For talking in Watch together", state.microphones, state.microphone, state.microphoneNow, state) {
      sound.setMicrophone(it)
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Devices(
    title: String,
    use: String,
    devices: List<String>,
    picked: String?,
    now: String?,
    state: SoundState,
    onPick: (String?) -> Unit,
) {
  Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Label(title, size = 20, weight = FontWeight.Medium)
    Label(use, size = 15, color = Palette.Muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Pill("Automatic", selected = picked == null) { onPick(null) }
      devices.forEach { name -> Pill(name, selected = name == picked) { onPick(name) } }
      // One picked before but unplugged now: still picked, used again once it's back.
      if (picked != null && picked !in devices) Pill("$picked (not plugged in)", selected = true) {}
    }
    val automatic =
        if (state.headset) "Automatic uses the headset's own while it's in use, otherwise ${state.systemDefault}."
        else "Automatic uses ${state.systemDefault}, or the headset's own while one is in use."
    Label("Now: ${now ?: state.systemDefault}. $automatic", size = 15, color = Palette.Muted, lines = 3)
  }
}
