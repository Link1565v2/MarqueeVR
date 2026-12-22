package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.marqueevr.AppModel
import app.marqueevr.PlayingState
import app.marqueevr.VolumeBoost
import app.marqueevr.cinema.CinemaLayout
import app.marqueevr.cinema.CinemaSettings
import app.marqueevr.cinema.Environment
import app.marqueevr.cinema.Projection
import app.marqueevr.cinema.Seat
import app.marqueevr.cinema.Stereo
import app.marqueevr.playback.Quality
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private enum class Sheet {
  None,
  Cinema,
  Picture,
  Tracks,
}

/**
 * Playback bar with a settings sheet that opens above it. [environments] lists the ones this
 * headset supports. [onSheet] tells whether a settings sheet is open, which the joystick scrolls.
 * [onHide] puts the bar away until the viewer asks for it again.
 */
@Composable
fun ControlsPanel(
    model: AppModel,
    environments: List<Environment> = Environment.entries,
    onSheet: (Boolean) -> Unit = {},
    together: app.marqueevr.party.Together? = null,
    onHide: () -> Unit,
) {
  FollowMenuColour(model)
  // Only the parts that show the time are redrawn as the film plays.
  val calm =
      remember(model) { model.playing.map { it?.copy(positionMs = 0) }.distinctUntilChanged() }
  val playing by calm.collectAsState(model.playing.value)
  val state = playing ?: return
  // Starts closed for each film.
  var sheet by remember(state.item.ratingKey) { mutableStateOf(Sheet.None) }
  LaunchedEffect(sheet) { onSheet(sheet != Sheet.None) }
  Column(
      Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
  ) {
    together?.let { InviteBanner(it) }
    if (sheet != Sheet.None) {
      Column(
          Modifier.weight(1f, fill = false)
              .fillMaxWidth()
              .clip(PanelShape)
              .background(Palette.Background)
              .verticalScroll(rememberScrollState())
              .padding(24.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        when (sheet) {
          Sheet.Cinema -> CinemaSheet(model, environments)
          Sheet.Picture -> PictureSheet(state, model)
          else -> TracksSheet(state, model)
        }
      }
    }
    Transport(state, model, sheet, onHide) { sheet = if (sheet == it) Sheet.None else it }
  }
}

@Composable
private fun Transport(
    state: PlayingState,
    model: AppModel,
    sheet: Sheet,
    onHide: () -> Unit,
    onSheet: (Sheet) -> Unit,
) {
  // A guest in a room watches what the host plays, as the host plays it.
  val guest by model.roomGuest.collectAsState()
  Column(
      Modifier.fillMaxWidth()
          .clip(PanelShape)
          .background(Palette.Background)
          .padding(20.dp, 14.dp),
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Column(Modifier.weight(1f)) {
        Label(state.item.headline, size = 20, weight = FontWeight.SemiBold)
        val error = state.error
        if (error != null) Label(error, size = 15, color = Palette.Alert, lines = 2)
        else {
          val conversion = state.plan?.conversion
          Label(
              listOfNotNull(
                      state.item.subline.takeIf { it.isNotEmpty() },
                      conversion?.let { "Converting: $it" },
                  )
                  .joinToString("   "),
              size = 15,
              color = Palette.Muted,
          )
        }
      }
      if (state.error != null) Pill("Try again", selected = true) { model.retry() }
      if (!guest) SkipButton(model)
      RoundButton(Icons.Default.KeyboardArrowDown, "Hide the player bar", size = 48.dp) { onHide() }
      RoundButton(Icons.Default.Close, "Stop and go back", size = 48.dp) { model.closePlayer() }
    }

    SeekBar(model, enabled = !guest)

    Row(verticalAlignment = Alignment.CenterVertically) {
      SheetButton("Cinema", Icons.Default.Theaters, sheet == Sheet.Cinema) { onSheet(Sheet.Cinema) }
      Spacer(Modifier.weight(1f))
      if (guest) {
        Label("The host controls playback", color = Palette.Muted)
      } else {
      RoundButton(Icons.Default.Replay10, "Back 10 seconds") { model.seekBy(-10_000) }
      if (state.buffering && state.error == null) {
        CircularProgressIndicator(Modifier.padding(horizontal = 8.dp).size(64.dp))
      } else {
        RoundButton(
            if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            if (state.playing) "Pause" else "Play",
            Modifier.padding(horizontal = 8.dp),
            size = 64.dp,
            primary = true,
        ) {
          model.togglePlaying()
        }
      }
      RoundButton(Icons.Default.Forward30, "Forward 30 seconds") { model.seekBy(30_000) }
      if (state.next != null) {
        RoundButton(Icons.Default.SkipNext, "Next episode") { model.playNext() }
      }
      }
      Spacer(Modifier.weight(1f))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SheetButton("Picture", Icons.Default.AspectRatio, sheet == Sheet.Picture) {
          onSheet(Sheet.Picture)
        }
        SheetButton("Audio & subtitles", Icons.Default.Subtitles, sheet == Sheet.Tracks) {
          onSheet(Sheet.Tracks)
        }
      }
    }
    // The cinema sheet has the same settings.
    if (sheet != Sheet.Cinema && state.format.projection == Projection.Flat) ScreenSize(model)
  }
}

/** Resizes the screen right from the bar, in places where it floats freely. */
@Composable
private fun ScreenSize(model: AppModel) {
  val cinema by model.cinema.collectAsState()
  if (!cinema.environment.isFree) return
  val sizes = CinemaLayout.sizes(cinema.environment)
  val size = cinema.screenScale.coerceIn(sizes)
  Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Label("Screen size", color = Palette.Muted)
    RoundButton(Icons.Default.Remove, "Smaller screen", size = 48.dp) {
      model.setCinema(CinemaLayout.resized(cinema, -0.12f))
    }
    Slider(
        size,
        { model.setCinema(cinema.copy(screenScale = it)) },
        Modifier.weight(1f).height(44.dp),
        valueRange = sizes,
        colors = sliderColors(),
    )
    RoundButton(Icons.Default.Add, "Bigger screen", size = 48.dp) {
      model.setCinema(CinemaLayout.resized(cinema, 0.12f))
    }
    Label(percent(size), Modifier.width(56.dp))
    Pill("Reset") { model.setCinema(CinemaLayout.reset(cinema)) }
  }
}

@Composable
private fun SkipButton(model: AppModel) {
  val playing by model.playing.collectAsState()
  val marker = playing?.skippable ?: return
  Pill(if (marker.type == "intro") "Skip intro" else "Skip credits", selected = true) {
    model.skipMarker()
  }
}

@Composable
private fun SeekBar(model: AppModel, enabled: Boolean) {
  val playing by model.playing.collectAsState()
  val state = playing ?: return
  // Follow the pointer while dragging, and only seek when it's released.
  var drag by remember { mutableStateOf<Float?>(null) }
  val duration = state.durationMs.coerceAtLeast(1)
  val shown = drag?.let { (it * duration).toLong() } ?: state.positionMs
  Row(verticalAlignment = Alignment.CenterVertically) {
    Label(clock(shown), Modifier.width(76.dp), size = 15)
    Slider(
        value = shown.toFloat() / duration,
        onValueChange = { drag = it },
        onValueChangeFinished = {
          drag?.let { model.seekTo((it * duration).toLong()) }
          drag = null
        },
        modifier = Modifier.weight(1f).height(44.dp),
        enabled = enabled,
        colors = sliderColors(),
    )
    Label("-${clock(duration - shown)}", Modifier.padding(start = 14.dp), size = 15)
  }
}

@Composable
private fun SheetButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    open: Boolean,
    onClick: () -> Unit,
) = Pill(text, icon = icon, selected = open, onClick = onClick)

// ---- Sheets ----

@Composable
private fun CinemaSheet(model: AppModel, environments: List<Environment>) {
  val cinema by model.cinema.collectAsState()
  Choices("Place", environments, cinema.environment, { it.label }) {
    model.setCinema(cinema.copy(environment = it))
  }
  if (cinema.environment.hasSeats) {
    // None is picked after jumping to another chair.
    Choices("Seat", Seat.entries, cinema.seat.takeIf { cinema.chair < 0 }, { it.label }) {
      model.setCinema(cinema.copy(seat = it, chair = -1))
    }
    Label(
        "Or point at any seat and pull the trigger to sit there.",
        Modifier.padding(top = 6.dp),
        size = 15,
        color = Palette.Muted,
    )
    Choices("Tomatoes and popcorn", listOf(true, false), cinema.snacks, ::onOff) {
      model.setCinema(cinema.copy(snacks = it))
    }
    if (cinema.snacks) {
      Label(
          "Reach into the bowl or the tub beside you and hold the grip button. Let go to throw.",
          size = 15,
          color = Palette.Muted,
          lines = 2,
      )
    }
  } else {
    Setting("Distance", cinema.distance, 1.5f..15f, { "${(it * 10).toInt() / 10f} m" }) {
      model.setCinema(cinema.copy(distance = it))
    }
  }
  val sizes = CinemaLayout.sizes(cinema.environment)
  Setting("Screen size", cinema.screenScale.coerceIn(sizes), sizes, ::percent) {
    model.setCinema(cinema.copy(screenScale = it))
  }
  Setting("Screen curve", cinema.curve, 0f..1f, { if (it < 0.05f) "Flat" else percent(it) }) {
    model.setCinema(cinema.copy(curve = it))
  }
  if (cinema.environment.isFree) {
    Label(
        "Push the joystick up or down to resize the screen. To move it, hold the grip button and point.",
        size = 15,
        color = Palette.Muted,
        lines = 2,
    )
    if (cinema.yaw != 0f || cinema.pitch != 0f) {
      Pill("Put the screen back in front") { model.setCinema(cinema.copy(yaw = 0f, pitch = 0f)) }
    }
  }
  if (cinema.environment.hasScenery) {
    Choices("Screen lights the room", listOf(true, false), cinema.screenGlow, ::onOff) {
      model.setCinema(cinema.copy(screenGlow = it))
    }
  }
  Pill("Reset to defaults") {
    model.setCinema(CinemaSettings(environment = cinema.environment))
  }
}

@Composable
private fun PictureSheet(state: PlayingState, model: AppModel) {
  val options by model.options.collectAsState()
  Choices("3D format", Stereo.entries, state.format.stereo, { it.label }) {
    model.setFormat(state.format.copy(stereo = it))
  }
  Choices("Shape", Projection.entries, state.format.projection, { it.label }) {
    model.setFormat(state.format.copy(projection = it))
  }
  Choices("Quality", Quality.entries, options.quality, { it.label }) {
    model.setOptions(options.copy(quality = it))
  }
  if (state.plan?.part?.video?.isHdr == true) {
    Choices("Convert HDR on the server", listOf(true, false), options.convertHdr, ::onOff) {
      model.setOptions(options.copy(convertHdr = it))
    }
  }
}

@Composable
private fun TracksSheet(state: PlayingState, model: AppModel) {
  val plan = state.plan ?: return
  val cinema by model.cinema.collectAsState()
  if (plan.part.audio.isNotEmpty()) {
    Choices("Audio", plan.part.audio, plan.audio, { it.label }) { model.selectAudio(it.id) }
  }
  val boost by model.boost.collectAsState()
  Choices("Volume boost", VolumeBoost.entries, boost, { it.label }) { model.setBoost(it) }
  Choices("Subtitles", listOf(null) + plan.part.subtitles, plan.subtitle, { it?.label ?: "Off" }) {
    model.selectSubtitle(it?.id ?: 0)
  }
  Setting("Subtitle size", cinema.subtitleScale, 0.5f..2f, ::percent) {
    model.setCinema(cinema.copy(subtitleScale = it))
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(
    title: String,
    choices: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
  Column {
    Label(title, Modifier.padding(bottom = 8.dp), color = Palette.Muted)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      choices.forEach { choice ->
        Pill(label(choice), selected = choice == selected) {
          if (choice != selected) onSelect(choice)
        }
      }
    }
  }
}

@Composable
private fun Setting(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onChange: (Float) -> Unit,
) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Label(title, Modifier.width(130.dp), color = Palette.Muted)
    Slider(
        value,
        onChange,
        Modifier.weight(1f).height(44.dp),
        valueRange = range,
        colors = sliderColors(),
    )
    Label(format(value), Modifier.padding(start = 16.dp).width(64.dp))
  }
}

@Composable
private fun sliderColors() =
    SliderDefaults.colors(
        thumbColor = Palette.Bulb,
        activeTrackColor = Palette.Bulb,
        inactiveTrackColor = Palette.Raised2,
    )

private fun percent(value: Float) = "${(value * 100).toInt()}%"

private fun onOff(value: Boolean) = if (value) "On" else "Off"
