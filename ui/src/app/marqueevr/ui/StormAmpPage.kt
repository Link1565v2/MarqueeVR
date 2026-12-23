package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.marqueevr.stormamp.StormAmpLink
import app.marqueevr.stormamp.StormAmpState
import app.marqueevr.stormamp.StormAmpState.Step

/**
 * StormAmp, the music player, on the big screen: the StormAmps this device is signed in to (each to show or
 * disconnect), finding others, and asking once before signing in to each.
 */
@Composable
internal fun StormAmpPage(link: StormAmpLink) {
  val state by link.state.collectAsState()
  LaunchedEffect(Unit) { link.refresh() }
  val wide = Modifier.widthIn(max = 680.dp)
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Label("StormAmp", size = 30, weight = FontWeight.Bold)
    if (state.connections.isEmpty() && state.step == Step.Idle) {
      Label("Your music and StormAmp's visualisers on the big screen.", wide, color = Palette.Muted, lines = 2)
    }
    state.connections.forEach { Connected(it, state.showing == it.address, link) }
    when (state.step) {
      Step.Idle ->
          Pill(if (state.connections.isEmpty()) "Find StormAmp" else "Find Another StormAmp", selected = state.connections.isEmpty()) {
            link.find()
          }
      Step.Finding ->
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CircularProgressIndicator()
            Label("Looking for StormAmp on your home network…", color = Palette.Muted)
          }
      Step.Found -> Found(state, link, wide)
      Step.Asking, Step.Connecting -> Asking(state, link, wide)
    }
  }
}

/** One StormAmp this device is signed in to. */
@Composable
private fun Connected(c: StormAmpState.Connected, showing: Boolean, link: StormAmpLink) {
  Row(
      Modifier.widthIn(max = 680.dp).fillMaxWidth().clip(CardShape).background(Palette.Raised).padding(16.dp, 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Column(Modifier.weight(1f)) {
      Label(c.address, size = 18, weight = FontWeight.Medium)
      Label(
          when (c.samePlex) {
            true -> "Connected · plays from the Plex server you have open"
            false -> "Connected · plays from another Plex server"
            null -> "Connected"
          },
          size = 14,
          color = Palette.Muted,
      )
    }
    Pill(if (showing) "On Screen" else "Show", selected = true) { link.show(c.address) }
    Pill("Disconnect") { link.disconnect(c.address) }
  }
}

/** What the look found: StormAmps to connect to, or none, and an address to type. */
@Composable
private fun Found(state: StormAmpState, link: StormAmpLink, wide: Modifier) {
  when {
    state.found.isNotEmpty() -> {
      Label(if (state.found.size == 1) "Found this StormAmp:" else "Found ${state.found.size} StormAmps:", wide, color = Palette.Muted)
      state.found.forEach { address ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Label(address, size = 18)
          Pill("Connect…", selected = true) { link.choose(address) }
        }
      }
    }
    state.connections.isNotEmpty() ->
        Label("No other StormAmp was found on your home network.", wide, color = Palette.Muted)
    else ->
        Label("StormAmp wasn't found on your home network. Is it running? You can also type its address.", wide,
            color = Palette.Muted, lines = 3)
  }
  state.error?.let { Label(it, wide, color = Palette.Alert, lines = 3) }
  Label("Or type an address (a friend's StormAmp needs its https address)", wide, size = 15, color = Palette.Muted, lines = 2)
  Label(state.typed.ifEmpty { "e.g. 192.168.1.10 or music.example.com" }, wide, size = 20,
      color = if (state.typed.isEmpty()) Palette.Muted else Palette.Text)
  Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Pill("Try This Address", selected = state.typed.isNotBlank()) { link.tryTyped() }
    Pill("Look Again") { link.find() }
  }
}

/** The one question before the Plex sign-in goes to a StormAmp. */
@Composable
private fun Asking(state: StormAmpState, link: StormAmpLink, wide: Modifier) {
  val who = state.account?.let { "as $it" } ?: "with your Plex account"
  Label("Connect to StormAmp at ${state.address} $who?", wide, size = 22, weight = FontWeight.SemiBold, lines = 3)
  // Where a look around the network found it, when that isn't the address itself.
  state.via?.let { Label("Found at $it on this network.", wide, size = 15, color = Palette.Muted, lines = 2) }
  Label(
      "StormLight will sign you in to StormAmp with your Plex sign-in, once, so you don't have to sign in again. " +
          "StormAmp checks your Plex account the same way it does when you sign in there, and doesn't keep your " +
          "Plex sign-in. You can disconnect here, and StormAmp's owner can too, under Services › Marquee VR.",
      wide,
      color = Palette.Muted,
      lines = 6,
  )
  state.error?.let { Label(it, wide, color = Palette.Alert, lines = 3) }
  Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    if (state.step == Step.Connecting) CircularProgressIndicator()
    else {
      Pill("Connect", selected = true) { link.connect() }
      Pill("Not now") { link.notNow() }
    }
  }
}

/**
 * The strip under StormAmp's page on PC: back to StormLight, and the keys while one of the page's text boxes is in
 * use. The rest of its panel is left clear.
 */
@Composable
fun StormAmpBar(
    address: String,
    typing: Boolean,
    onBack: () -> Unit,
    onHideKeys: () -> Unit,
    onType: (String) -> Unit,
    onErase: () -> Unit,
) {
  Column(Modifier.fillMaxWidth().clip(CardShape).background(Palette.Background)) {
    Row(
        Modifier.fillMaxWidth().background(Palette.Raised).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Pill("Back to StormLight", selected = true, onClick = onBack)
      Label("StormAmp · $address", Modifier.weight(1f), size = 15, color = Palette.Muted)
      if (typing) Pill("Hide Keys", onClick = onHideKeys)
    }
    if (typing) VrKeyboard(onType, onErase = onErase)
  }
}
