package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MusicVideo
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.party.Together
import app.stormlight.stormamp.Music
import app.stormlight.stormamp.Visualiser
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The player bar for a song of StormAmp's, where a film has its own ([ControlsPanel] shows this one while a song
 * is on and no film is). StormAmp's visualiser menu opens above it, as a film's sheets do. [onFull]: on a PC's
 * monitor, just the visualiser filling the window. The rest is as for [ControlsPanel].
 */
@Composable
internal fun MusicBar(
    music: Music,
    model: AppModel,
    together: Together?,
    onSheet: (Boolean) -> Unit,
    onFilled: (Float) -> Unit,
    onFull: (() -> Unit)?,
    onHide: () -> Unit,
) {
  val state by music.state.collectAsState()
  val now = state.now ?: return
  val track = now.track
  val open = state.vizMenuOpen
  LaunchedEffect(open) { onSheet(open) }
  // While the slider is held, it shows where it is held, not where the song is.
  var held by remember { mutableStateOf<Float?>(null) }
  BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
    val whole = constraints.maxHeight.coerceAtLeast(1)
    Column(
        Modifier.fillMaxWidth().onSizeChanged { onFilled(it.height / whole.toFloat()) },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      together?.let { InviteBanner(it) }
      if (open) VizMenuPage(state, music, onFull, Modifier.weight(1f, fill = false).fillMaxWidth().clip(PanelShape))
      Column(Modifier.fillMaxWidth().clip(PanelShape).background(Palette.Background).padding(20.dp, 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Art((track.albumKey ?: now.book?.let { "abs-" + it.id })?.let { music.site?.cover(it, 120) }, Modifier.size(52.dp))
          Column(Modifier.weight(1f)) {
            Label(track.title, size = 20, weight = FontWeight.SemiBold)
            val error = now.error
            if (error != null) Label(error, size = 15, color = Palette.Alert, lines = 2)
            else Label(listOf(track.artist, now.from).filter { it.isNotBlank() }.distinct().joinToString(" · "), size = 15, color = Palette.Muted)
          }
          if (now.error != null) Pill("Try again", selected = true) { music.toggle() }
          Pill("Menu", icon = Icons.Default.Menu) {
            music.vizMenuClose()
            model.showMenu(true)
          }
          Pill("Stop", icon = Icons.Default.Stop) { music.stop() }
          RoundButton(Icons.Default.Close, "Hide the player bar", size = 48.dp) { onHide() }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          val length = now.durationMs.toFloat().coerceAtLeast(1f)
          val shown = (held ?: now.positionMs.toFloat()).coerceIn(0f, length)
          Label(clock(shown.toLong()), Modifier.width(76.dp), size = 15)
          Slider(
              value = shown,
              onValueChange = { held = it },
              onValueChangeFinished = {
                held?.let { music.seekTo(it.toLong()) }
                held = null
              },
              valueRange = 0f..length,
              modifier = Modifier.weight(1f).height(44.dp),
              colors = sliderColors(),
          )
          Label("-${clock((length - shown).toLong())}", Modifier.padding(start = 14.dp), size = 15)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          // What the big screen shows with the song: StormAmp's visualiser menu, opened above the bar.
          val visualiser = state.visualiser
          Pill(
              if (visualiser == Visualiser.StormAmp) state.vizName ?: visualiser.label else visualiser.label,
              selected = open, icon = Icons.Default.GraphicEq) {
            music.vizMenu()
          }
          if (visualiser == Visualiser.StormAmp) {
            RoundButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous visualiser", size = 44.dp) { music.vizPrevious() }
            RoundButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next visualiser", size = 44.dp) { music.vizNext() }
          }
          Spacer(Modifier.weight(1f))
          RoundButton(Icons.Default.SkipPrevious, "Previous") { music.previous() }
          if (now.buffering && now.error == null) {
            CircularProgressIndicator(Modifier.padding(horizontal = 8.dp).size(64.dp))
          } else {
            RoundButton(
                if (now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (now.playing) "Pause" else "Play",
                Modifier.padding(horizontal = 8.dp), size = 64.dp, primary = true) {
              music.toggle()
            }
          }
          RoundButton(Icons.Default.SkipNext, "Next", enabled = now.hasNext) { music.next() }
          Spacer(Modifier.weight(1f))
          if (now.video != null) Pill("Video", icon = Icons.Default.MusicVideo) { music.watchVideo() }
          if (onFull != null) Pill("Full screen (F)", icon = Icons.Default.Fullscreen) { onFull() }
        }
      }
    }
  }
}

/**
 * Along the top of the menu while a film or a song carries on behind it: what is on, and the way back to its
 * small player bar. [inMusic]: StormAmp's own pages are open, which have the song along their bottom already.
 */
@Composable
internal fun NowStrip(model: AppModel, music: Music?, inMusic: Boolean) {
  // Only the parts shown here: the film's time moves twice a second.
  val film by remember(model) { model.playing.map { it?.let { p -> Triple(p.item.headline, p.playing, p.isPhoto) } }.distinctUntilChanged() }
      .collectAsState(null)
  val song = music?.state?.collectAsState()?.value?.now
  val guest by model.roomGuest.collectAsState()
  val watched = film
  val title = watched?.first ?: song?.takeUnless { inMusic }?.let { listOf(it.track.title, it.track.artist).filter(String::isNotBlank).joinToString(" · ") } ?: return
  val playing = watched?.second ?: (song?.playing == true)
  Row(
      Modifier.fillMaxWidth().background(Palette.Raised).padding(20.dp, 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Label(if (watched != null && !watched.third || watched == null) "Playing" else "Showing", size = 14, color = Palette.Muted)
    Label(title, Modifier.weight(1f), weight = FontWeight.Medium)
    if (watched?.third != true && !(watched != null && guest)) {
      RoundButton(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", size = 44.dp) {
        if (watched != null) model.togglePlaying() else music?.toggle()
      }
    }
    Pill("Stop", icon = Icons.Default.Stop) { if (watched != null) model.closePlayer() else music?.stop() }
    Pill("Small player", selected = true) { model.showMenu(false) }
  }
}
