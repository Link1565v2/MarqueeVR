package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.PhotoPlace
import app.stormlight.PhotoShow
import app.stormlight.PlayingState
import app.stormlight.VolumeBoost
import app.stormlight.cinema.BarHide
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.Projection
import app.stormlight.cinema.Seat
import app.stormlight.cinema.Venue
import app.stormlight.cinema.Stereo
import app.stormlight.playback.Quality
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private enum class Sheet {
  None,
  Cinema,
  Picture,
  Tracks,
  View,
}

/**
 * Playback bar with a settings sheet that opens above it. [environments] lists the ones this
 * headset supports. [onSheet] tells whether a settings sheet is open, which the joystick scrolls.
 * [onFilled] tells how much of the panel's height, from the bottom, the bar and its sheet take up
 * (0 to 1): the rest is see-through, and a pointer must pass through it rather than stop there.
 * [sharpFilm]: this version can show the film on a layer of its own, which can be switched off.
 * [plain]: this version has a flat screen (a monitor or a phone) and can show just the film on it.
 * [view]: on a PC's monitor, the menu of full screen cinema, full screen film and a window.
 * [cinema]: false where there is no cinema to set up (a phone, which only shows the film).
 * [onHide] puts the bar away until the viewer asks for it again.
 * [music]: StormAmp's songs, which have this bar too while one is on and no film is ([MusicBar]).
 * [menuButton]: the menu can be brought up over the film (not on a phone, where the film has the whole screen).
 */
@Composable
fun ControlsPanel(
    model: AppModel,
    environments: List<Environment> = Environment.menu,
    onSheet: (Boolean) -> Unit = {},
    together: app.stormlight.party.Together? = null,
    onFilled: (Float) -> Unit = {},
    sharpFilm: Boolean = false,
    plain: Boolean = false,
    cinema: Boolean = true,
    view: ViewSwitch? = null,
    music: app.stormlight.stormamp.Music? = null,
    menuButton: Boolean = true,
    onHide: () -> Unit,
) {
  FollowMenuColour(model)
  // Only the parts that show the time are redrawn as the film plays.
  val calm =
      remember(model) { model.playing.map { it?.copy(positionMs = 0) }.distinctUntilChanged() }
  val playing by calm.collectAsState(model.playing.value)
  if (playing == null) {
    if (music != null) MusicBar(music, model, together, onSheet, onFilled, view?.let { { it.pick(ViewMode.FilmFull) } }, onHide)
    return
  }
  val state = playing ?: return
  val photo by model.photos.place.collectAsState()
  // Starts closed for each film. (In a slideshow it stays.)
  var sheet by remember(if (state.isPhoto) "photo" else state.item.ratingKey) { mutableStateOf(Sheet.None) }
  LaunchedEffect(sheet) { onSheet(sheet != Sheet.None) }
  // An open sheet (Full screen, Cinema and the rest) closes at a click anywhere else, on the bar or off it.
  val menu = remember { MenuBounds() }
  val away = view?.away?.collectAsState()?.value
  LaunchedEffect(away) { sheet = Sheet.None }
  androidx.compose.runtime.SideEffect { view?.barOpen = sheet != Sheet.None }
  androidx.compose.runtime.DisposableEffect(view) { onDispose { view?.barOpen = false } }
  BoxWithConstraints(
      Modifier.fillMaxSize().closesMenu(view != null && sheet != Sheet.None, menu) { sheet = Sheet.None },
      contentAlignment = Alignment.BottomCenter,
  ) {
  val whole = constraints.maxHeight.coerceAtLeast(1)
  Column(
      Modifier.fillMaxWidth().onSizeChanged { onFilled(it.height / whole.toFloat()) },
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    together?.let { InviteBanner(it) }
    if (sheet != Sheet.None) {
      Column(
          Modifier.weight(1f, fill = false)
              .fillMaxWidth()
              .clip(PanelShape)
              .background(Palette.Background)
              .menuPart(menu, 0)
              .verticalScroll(rememberScrollState())
              .padding(24.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        when (sheet) {
          Sheet.Cinema -> CinemaSheet(model, environments)
          Sheet.Picture -> {
            if (state.isPhoto) {
              Choices("Slideshow: next photo after", PhotoShow.SECONDS, photo.seconds, { "$it seconds" }, model.photos::setSeconds)
            }
            PictureSheet(state, model, sharpFilm)
          }
          Sheet.View ->
              if (view != null) {
                Label("Full screen", size = 20, weight = FontWeight.SemiBold)
                ViewOptions(view, film = state.format.projection == Projection.Flat) { sheet = Sheet.None }
              }
          else -> TracksSheet(state, model)
        }
      }
    }
    Transport(state, model, sheet, plain, cinema, view, menu, menuButton, onHide) { sheet = if (sheet == it) Sheet.None else it }
  }
  }
}

@Composable
private fun Transport(
    state: PlayingState,
    model: AppModel,
    sheet: Sheet,
    plain: Boolean,
    cinema: Boolean,
    view: ViewSwitch?,
    menu: MenuBounds,
    menuButton: Boolean,
    onHide: () -> Unit,
    onSheet: (Sheet) -> Unit,
) {
  // A guest in a room watches what the host plays, as the host plays it.
  val guest by model.roomGuest.collectAsState()
  val incognito by model.incognito.collectAsState()
  val photo by model.photos.place.collectAsState()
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
              if (state.isPhoto) listOf("Incognito".takeIf { incognito }.orEmpty(), "${photo.index + 1} of ${photo.count}", state.item.summary).filter { it.isNotEmpty() }.joinToString("   ")
              else listOfNotNull(
                      "Incognito".takeIf { incognito },
                      state.item.subline.takeIf { it.isNotEmpty() },
                      conversion?.let { "Converting: $it" },
                      state.note,
                  )
                  .joinToString("   "),
              size = 15,
              color = Palette.Muted,
          )
        }
      }
      if (state.error != null) Pill("Try again", selected = true) { model.retry() }
      if (!guest) SkipButton(model)
      // A PC has the menu of all three views; a phone only switches just the film.
      if (view != null) {
        SheetButton("Full screen", ViewMenuIcon, sheet == Sheet.View, Modifier.menuPart(menu, 1)) { onSheet(Sheet.View) }
      } else if (plain && state.format.projection == Projection.Flat) {
        val on by model.plainFilm.collectAsState()
        // Labelled, with its key: as a bare icon nobody found it.
        Pill(
            if (on) "Back to the cinema (F)" else "Full screen (F)",
            icon = if (on) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
            selected = on,
        ) {
          model.setPlainFilm(!on)
        }
      }
      // The menu, over the film as it plays; Stop ends the film; the cross only puts this bar away.
      if (menuButton) Pill("Menu", icon = Icons.Default.Menu) { model.showMenu(true) }
      Pill("Stop", icon = Icons.Default.Stop) { model.closePlayer() }
      RoundButton(Icons.Default.Close, "Hide the player bar", size = 48.dp) { onHide() }
    }

    if (!state.isPhoto) SeekBar(model, enabled = !guest)

    Row(verticalAlignment = Alignment.CenterVertically) {
      if (cinema) SheetButton("Cinema", Icons.Default.Theaters, sheet == Sheet.Cinema, Modifier.menuPart(menu, 2)) { onSheet(Sheet.Cinema) }
      Spacer(Modifier.weight(1f))
      if (state.isPhoto) PhotoButtons(state, photo, model)
      else if (guest) {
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
        SheetButton("Picture", Icons.Default.AspectRatio, sheet == Sheet.Picture, Modifier.menuPart(menu, 3)) {
          onSheet(Sheet.Picture)
        }
        if (!state.isPhoto) SheetButton("Audio & subtitles", Icons.Default.Subtitles, sheet == Sheet.Tracks, Modifier.menuPart(menu, 4)) {
          onSheet(Sheet.Tracks)
        }
      }
    }
    // The cinema sheet has the same settings.
    if (cinema && sheet != Sheet.Cinema && state.format.projection == Projection.Flat) ScreenSize(model)
  }
}

/** For a photo, in place of a film's play and skip buttons. */
@Composable
private fun PhotoButtons(state: PlayingState, photo: PhotoPlace, model: AppModel) {
  RoundButton(Icons.Default.SkipPrevious, "Previous photo", enabled = photo.index > 0) { model.photos.step(-1) }
  if (state.buffering && state.error == null) {
    Box(Modifier.padding(horizontal = 8.dp).height(56.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(40.dp)) }
  } else {
    Pill(
        if (photo.slideshow) "Stop slideshow" else "Slideshow", Modifier.padding(horizontal = 8.dp),
        icon = if (photo.slideshow) Icons.Default.Pause else Icons.Default.PlayArrow, selected = photo.slideshow) {
          model.togglePlaying()
        }
  }
  RoundButton(Icons.Default.SkipNext, "Next photo", enabled = photo.index + 1 < photo.count) { model.photos.step(1) }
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
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) = Pill(text, modifier, icon = icon, selected = open, onClick = onClick)

// ---- Sheets ----

@Composable
private fun CinemaSheet(model: AppModel, environments: List<Environment>) {
  val cinema by model.cinema.collectAsState()
  val pads by model.pads.collectAsState()
  Choices("Place", environments, cinema.environment, { it.label }) {
    model.setCinema(cinema.copy(environment = it))
  }
  if (cinema.environment.hasSeats) {
    val venue = Venue.of(cinema.environment)
    val names = venue?.seatNames ?: Seat.entries.map { it.label }
    val standing = venue?.standing == true
    // None is picked after jumping to another chair.
    Choices(if (standing) "Spot" else "Seat", Seat.entries, cinema.seat.takeIf { cinema.chair < 0 }, { names[it.ordinal] }) {
      model.setCinema(cinema.copy(seat = it, chair = -1))
    }
    Label(
        if (standing) "Or point at any spot on the floor and press ${pads.names(PadAction.Select)} to stand there."
        else "Or point at any seat and press ${pads.names(PadAction.Select)} to sit there.",
        Modifier.padding(top = 6.dp),
        size = 15,
        color = Palette.Muted,
    )
    Choices("Tomatoes and popcorn", listOf(true, false), cinema.snacks, ::onOff) {
      model.setCinema(cinema.copy(snacks = it))
    }
    if (cinema.snacks) {
      Label(
          "Reach into the bowl or the tub ${if (standing) "in front of" else "beside"} you and hold ${pads.names(PadAction.Grab)}. Let go to throw.",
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
        "To move the screen, point at the bar under it, hold ${pads.names(PadAction.Grab)} and point. Push the stick up or down meanwhile to resize it.",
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
  BarHideChoices(model)
  HandLockChoice(model)
  Pill("Reset to defaults") {
    model.setCinema(CinemaSettings(environment = cinema.environment))
  }
}

@Composable
private fun PictureSheet(state: PlayingState, model: AppModel, sharpFilm: Boolean) {
  val options by model.options.collectAsState()
  Choices("3D format", Stereo.entries, state.format.stereo, { it.label }) {
    model.setFormat(state.format.copy(stereo = it))
  }
  Choices("Shape", Projection.entries, state.format.projection, { it.label }) {
    model.setFormat(state.format.copy(projection = it))
  }
  // Only a Plex server can make a smaller copy.
  if (!state.isOutside) {
    Choices("Quality", Quality.entries, options.quality, { it.label }) {
      model.setOptions(options.copy(quality = it))
    }
  }
  if (sharpFilm) {
    val sharp by model.sharpFilm.collectAsState()
    Choices("Sharper picture (switch off if the film doesn't show)", listOf(true, false), sharp, ::onOff, model::setSharpFilm)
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

/** Whether bare hands' gestures do anything. Also on the buttons page in Settings. */
@Composable
internal fun HandLockChoice(model: AppModel) {
  val locked by model.handsLocked.collectAsState()
  Choices("Hand gestures (hold a middle-finger pinch to switch)", listOf(true, false), !locked, ::onOff) {
    model.setHandsLocked(!it)
  }
}

/** Whether the player bar puts itself away, and when. Also on its own page in Settings. */
@Composable
internal fun BarHideChoices(model: AppModel) {
  val hide by model.barHide.collectAsState()
  Choices("Player bar hides by itself", listOf(true, false), hide.on, ::onOff) { model.setBarHide(hide.copy(on = it)) }
  if (hide.on) {
    val range = BarHide.SECONDS.first.toFloat()..BarHide.SECONDS.last.toFloat()
    Setting("Hides after", hide.seconds.toFloat(), range, { "${it.roundToInt()} s" }) {
      model.setBarHide(hide.copy(seconds = it.roundToInt()))
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Choices(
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
internal fun sliderColors() =
    SliderDefaults.colors(
        thumbColor = Palette.Bulb,
        activeTrackColor = Palette.Bulb,
        inactiveTrackColor = Palette.Raised2,
    )

private fun percent(value: Float) = "${(value * 100).toInt()}%"

private fun onOff(value: Boolean) = if (value) "On" else "Off"
