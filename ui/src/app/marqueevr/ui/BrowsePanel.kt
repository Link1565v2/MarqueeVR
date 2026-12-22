package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.marqueevr.AppModel
import app.marqueevr.BrowseState
import app.marqueevr.Route
import app.marqueevr.SoundDevices
import app.marqueevr.party.RoomMode
import app.marqueevr.stormamp.StormAmpLink
import app.marqueevr.stormamp.StormAmpState
import app.marqueevr.party.Together
import app.marqueevr.cinema.Environment
import app.marqueevr.plex.MediaItem

@Composable
fun BrowsePanel(
    model: AppModel,
    environments: List<Environment> = Environment.entries,
    together: Together? = null,
    sound: SoundDevices? = null,
    /** Typing on the menu's own keys (a headset), not the device's keyboard. */
    keyboard: Boolean = false,
    /** StormAmp, the music player, on the big screen (where the platform can show it). */
    stormAmp: StormAmpLink? = null,
) {
  val state by model.browse.collectAsState()
  FollowMenuColour(model)
  // The menu colour or sound page, over whatever page was open; going anywhere closes it.
  var side by remember { mutableStateOf<SidePage?>(null) }
  LaunchedEffect(state.route) { side = null }
  Box(Modifier.fillMaxSize().clip(PanelShape).background(Palette.Background)) {
    when (val route = state.route) {
      is Route.SignIn -> SignIn(route, model)
      is Route.PickServer -> PickServer(route, model)
      else ->
          CompositionLocalProvider(LocalPointerKeyboard provides keyboard) {
          Row(Modifier.fillMaxSize()) {
            Sidebar(state, model, environments, together != null, sound != null, stormAmp, side, { side = null }) {
              side = if (side == it) null else it
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
              if (side == SidePage.Colours) MenuColourPage(model) { side = null }
              else if (side == SidePage.Sound && sound != null) SoundPage(sound)
              else if (side == SidePage.Libraries) LibrariesPage(state, model)
              else if (side == SidePage.StormAmp && stormAmp != null) StormAmpPage(stormAmp)
              else when (route) {
                is Route.Together -> if (together != null) TogetherPage(together)
                is Route.Library -> LibraryGrid(route, state, model)
                is Route.Search -> Search(state, model)
                is Route.Detail -> Detail(state, model)
                else -> Home(state, model)
              }
              Status(state, Modifier.align(Alignment.BottomCenter))
              together?.let { InviteBanner(it, Modifier.align(Alignment.TopCenter).padding(16.dp)) }
            }
            if (keyboard && side == null) TypingKeys(state, model, together)
            if (keyboard && side == SidePage.StormAmp && stormAmp != null) {
              val link by stormAmp.state.collectAsState()
              if (link.step == StormAmpState.Step.Found) VrKeyboard(stormAmp::type) { stormAmp.erase() }
            }
            }
          }
          }
    }
  }
}

/** The menu's own keys under the pages that take typing: Search, and joining a room by its code or address. */
@Composable
private fun TypingKeys(state: BrowseState, model: AppModel, together: Together?) {
  val room = together?.state?.collectAsState()?.value
  when {
    state.route is Route.Search ->
        VrKeyboard({ model.search(model.browse.value.query + it) }) { model.search(model.browse.value.query.dropLast(1)) }
    state.route is Route.Together && together != null && room?.mode == RoomMode.Off ->
        VrKeyboard({ together.type(it) }) { together.erase() }
  }
}

/** Pages of the app's own, opened from the sidebar over the Plex pages. */
internal enum class SidePage { Sound, Colours, Libraries, StormAmp }

// ---- Signing in ----

@Composable
private fun SignIn(route: Route.SignIn, model: AppModel) = Centered {
  Label("Link your Plex account", size = 34, weight = FontWeight.SemiBold)
  Spacer(Modifier.height(16.dp))
  val code = route.code
  val error = route.error
  when {
    error != null -> {
      Label(error, color = Palette.Alert, lines = 3)
      Spacer(Modifier.height(20.dp))
      Pill("Try again", selected = true) { model.signIn() }
    }
    code == null -> CircularProgressIndicator()
    else -> {
      Label("On your phone or computer, go to plex.tv/link and enter:", color = Palette.Muted)
      Spacer(Modifier.height(24.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        code.uppercase().forEach { letter ->
          Box(
              Modifier.size(92.dp, 116.dp).clip(CardShape).background(Palette.Raised2),
              contentAlignment = Alignment.Center,
          ) {
            Label("$letter", size = 60, weight = FontWeight.Bold, color = Palette.Bulb)
          }
        }
      }
      Spacer(Modifier.height(24.dp))
      Label("This screen continues by itself once the code is entered.", color = Palette.Muted)
    }
  }
}

@Composable
private fun PickServer(route: Route.PickServer, model: AppModel) = Centered {
  Label(
      if (route.busy) "Connecting to your Plex server" else "Choose a Plex server",
      size = 34,
      weight = FontWeight.SemiBold,
  )
  Spacer(Modifier.height(20.dp))
  val error = route.error
  if (error != null) {
    Label(error, Modifier.widthIn(max = 620.dp), color = Palette.Alert, lines = 3)
    Spacer(Modifier.height(20.dp))
  }
  if (route.busy) CircularProgressIndicator()
  else {
    route.servers.forEach { server ->
      Pill(server.name, Modifier.padding(vertical = 6.dp).widthIn(min = 320.dp)) {
        model.connect(server)
      }
    }
    Spacer(Modifier.height(20.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Pill("Look again") { model.pickServer() }
      Pill("Sign out") { model.signOut() }
    }
  }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
  Column(
      Modifier.fillMaxSize().padding(32.dp),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    content()
  }
}

// ---- Navigation ----

@Composable
private fun Sidebar(
    state: BrowseState,
    model: AppModel,
    environments: List<Environment>,
    together: Boolean,
    sound: Boolean,
    stormAmp: StormAmpLink?,
    side: SidePage?,
    onLeave: () -> Unit,
    onSide: (SidePage) -> Unit,
) {
  val colours = side != null
  Column(
      Modifier.width(236.dp).fillMaxHeight().background(Palette.Raised).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Label(
        "Marquee",
        Modifier.padding(start = 12.dp, top = 8.dp, bottom = 16.dp),
        size = 26,
        weight = FontWeight.Bold,
        color = Palette.Bulb,
    )
    val route = state.route
    SidebarRow("Home", Icons.Default.Home, route is Route.Home && !colours) { onLeave(); model.openHome() }
    SidebarRow("Search", Icons.Default.Search, route is Route.Search && !colours) { onLeave(); model.openSearch() }
    if (together) {
      SidebarRow("Watch together", Icons.Default.Groups, route is Route.Together && !colours) {
        onLeave()
        model.openTogether()
      }
    }
    // Two half rows when there's a Sound page, leaving the libraries room.
    if (sound) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SidebarHalf("Sound", Icons.Default.Headphones, side == SidePage.Sound, Modifier.weight(1f)) {
          onSide(SidePage.Sound)
        }
        SidebarHalf("Colour", Icons.Default.Palette, side == SidePage.Colours, Modifier.weight(1f)) {
          onSide(SidePage.Colours)
        }
      }
    } else {
      SidebarRow("Menu colour", Icons.Default.Palette, side == SidePage.Colours) { onSide(SidePage.Colours) }
    }
    if (stormAmp != null) {
      SidebarRow("StormAmp", Icons.Default.LibraryMusic, side == SidePage.StormAmp) {
        if (side != SidePage.StormAmp) onSide(SidePage.StormAmp)
        stormAmp.open()
      }
    }
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      state.sections.forEach { section ->
        SidebarRow(
            section.title,
            libraryIcon(section.type),
            (route as? Route.Library)?.section == section && !colours,
        ) {
          onLeave()
          model.openLibrary(section)
        }
      }
    }
    PlacePicker(model, environments)
    Label(
        state.serverName,
        Modifier.padding(start = 12.dp, top = 8.dp),
        size = 14,
        color = Palette.Muted,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      SidebarLink("Change", 6) { model.pickServer() }
      SidebarLink("Libraries", 6, side == SidePage.Libraries) { onSide(SidePage.Libraries) }
      SidebarLink("Sign out", 6) { model.signOut() }
    }
  }
}

@Composable
private fun SidebarRow(text: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
  val color = if (selected) Palette.Bulb else Palette.Text
  Row(
      Modifier.fillMaxWidth()
          .clip(CardShape)
          .background(if (selected) Palette.Raised2 else Color.Transparent)
          .clickable(onClick = onClick)
          .heightIn(min = 48.dp)
          .padding(horizontal = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Icon(icon, null, Modifier.size(22.dp), tint = color)
    Label(text, size = 17, color = color, weight = FontWeight.Medium)
  }
}

/** Half a sidebar row: a smaller icon and label, for two side by side. */
@Composable
private fun SidebarHalf(text: String, icon: ImageVector, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val color = if (selected) Palette.Bulb else Palette.Text
  Row(
      modifier
          .clip(CardShape)
          .background(if (selected) Palette.Raised2 else Color.Transparent)
          .clickable(onClick = onClick)
          .heightIn(min = 48.dp)
          .padding(horizontal = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Icon(icon, null, Modifier.size(20.dp), tint = color)
    Label(text, size = 16, color = color, weight = FontWeight.Medium)
  }
}

/** Switches the surroundings, including the see-through view of the real room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlacePicker(model: AppModel, environments: List<Environment>) {
  val cinema by model.cinema.collectAsState()
  Label("Place", Modifier.padding(start = 12.dp, top = 8.dp), size = 14, color = Palette.Muted)
  FlowRow(
      Modifier.padding(top = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
      maxItemsInEachRow = 2,
  ) {
    environments.forEach { environment ->
      val selected = environment == cinema.environment
      Box(
          Modifier.weight(1f)
              .clip(CardShape)
              .background(if (selected) Palette.Bulb else Palette.Raised2)
              .clickable { model.setCinema(cinema.copy(environment = environment)) }
              .heightIn(min = 38.dp),
          contentAlignment = Alignment.Center,
      ) {
        Label(
            environment.label,
            size = 15,
            color = if (selected) Palette.OnBulb else Palette.Text,
            weight = FontWeight.Medium,
        )
      }
    }
  }
}

@Composable
private fun SidebarLink(text: String, padding: Int = 12, selected: Boolean = false, onClick: () -> Unit) {
  Box(
      Modifier.clip(CardShape)
          .background(if (selected) Palette.Raised2 else Color.Transparent)
          .clickable(onClick = onClick)
          .heightIn(min = 44.dp)
          .padding(horizontal = padding.dp),
      contentAlignment = Alignment.Center,
  ) {
    Label(text, size = 14, color = if (selected) Palette.Bulb else Palette.Text)
  }
}

@Composable
private fun Status(state: BrowseState, modifier: Modifier) {
  val error = state.error
  if (error == null && !state.loading && !state.grid.loading) return
  Box(
      modifier.padding(16.dp).clip(CircleShape).background(Palette.Raised2).padding(16.dp, 10.dp),
  ) {
    if (error != null) Label(error, color = Palette.Alert)
    else CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
  }
}

// ---- Lists ----

@Composable
private fun Home(state: BrowseState, model: AppModel) {
  if (state.hubs.isEmpty()) {
    if (!state.loading) Empty("Nothing here yet. Add films or shows to your Plex library.")
    return
  }
  LazyColumn(
      Modifier.fillMaxSize(),
      contentPadding = PaddingValues(vertical = 24.dp),
      verticalArrangement = Arrangement.spacedBy(24.dp),
  ) {
    items(state.hubs) { hub ->
      Column {
        Label(
            hub.title,
            Modifier.padding(start = 28.dp, bottom = 12.dp),
            size = 22,
            weight = FontWeight.SemiBold,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          items(hub.metadata) { PosterCard(it, model, Modifier.width(150.dp)) }
        }
      }
    }
  }
}

private val sorts =
    listOf("titleSort:asc" to "A to Z", "addedAt:desc" to "Newest added", "year:desc" to "Release year")

@Composable
private fun LibraryGrid(route: Route.Library, state: BrowseState, model: AppModel) {
  val grid = state.grid
  Column(Modifier.fillMaxSize()) {
    Row(
        Modifier.fillMaxWidth().padding(28.dp, 20.dp, 28.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Label(
          route.section.title,
          Modifier.weight(1f),
          size = 28,
          weight = FontWeight.SemiBold,
      )
      sorts.forEach { (key, label) ->
        Pill(label, selected = grid.sort == key) { model.setSort(key) }
      }
    }
    if (grid.items.isEmpty() && !grid.loading && grid.total == 0 && !state.loading) {
      Empty(
          if (route.section.type == "photo") "No videos in this photo library. Photos themselves can't be shown here yet."
          else "Nothing in this library yet."
      )
    } else PosterGrid(grid.items, model) { model.loadMore() }
  }
}

@Composable
private fun PosterGrid(items: List<MediaItem>, model: AppModel, onNearEnd: () -> Unit = {}) {
  LazyVerticalGrid(
      GridCells.Adaptive(150.dp),
      Modifier.fillMaxSize(),
      contentPadding = PaddingValues(28.dp, 8.dp, 28.dp, 28.dp),
      horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalArrangement = Arrangement.spacedBy(18.dp),
  ) {
    itemsIndexed(items) { index, item ->
      if (index >= items.size - 12) LaunchedEffect(items.size) { onNearEnd() }
      PosterCard(item, model, Modifier.fillMaxWidth())
    }
  }
}

@Composable
private fun PosterCard(item: MediaItem, model: AppModel, modifier: Modifier) {
  Column(modifier.clip(CardShape).clickable { model.openItem(item) }) {
    Box(
        Modifier.fillMaxWidth()
            .aspectRatio(2f / 3f)
            .clip(CardShape)
            .background(Palette.Raised2),
    ) {
      Picture(item.poster, 320, 480, model, Modifier.fillMaxSize())
      if (item.isWatched) {
        Icon(
            Icons.Default.Check,
            "Watched",
            Modifier.align(Alignment.TopEnd)
                .padding(8.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(Palette.Bulb)
                .padding(3.dp),
            tint = Palette.OnBulb,
        )
      }
      if (item.progress > 0f) Progress(item.progress, Modifier.align(Alignment.BottomStart))
    }
    Label(item.headline, Modifier.padding(6.dp, 8.dp, 6.dp, 0.dp), weight = FontWeight.Medium)
    Label(item.subline, Modifier.padding(6.dp, 0.dp, 6.dp, 8.dp), size = 14, color = Palette.Muted)
  }
}

@Composable
private fun Progress(fraction: Float, modifier: Modifier) {
  Box(modifier.fillMaxWidth().height(5.dp).background(Color(0xAA000000))) {
    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Palette.Bulb))
  }
}

@Composable
private fun Picture(path: String?, width: Int, height: Int, model: AppModel, modifier: Modifier) {
  val server = model.server ?: return
  if (path != null) LocalPoster.current(server.imageUrl(path, width, height), modifier)
}

@Composable
private fun Search(state: BrowseState, model: AppModel) {
  Column(Modifier.fillMaxSize()) {
    OutlinedTextField(
        value = state.query,
        onValueChange = model::search,
        modifier = Modifier.fillMaxWidth().padding(28.dp, 24.dp, 28.dp, 12.dp),
        placeholder = { Text("Search films and shows", fontSize = 20.sp) },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        textStyle = TextStyle(fontSize = 20.sp, color = Palette.Text),
        singleLine = true,
        readOnly = LocalPointerKeyboard.current,
        shape = CircleShape,
    )
    if (state.results.isEmpty() && state.query.isNotBlank() && !state.loading) {
      Empty("No films or shows match “${state.query}”.")
    } else PosterGrid(state.results, model)
  }
}

@Composable
private fun Empty(text: String) {
  Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.Center) {
    Label(text, size = 18, color = Palette.Muted, lines = 2)
  }
}

// ---- One film, show or season ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Detail(state: BrowseState, model: AppModel) {
  val item = state.detail ?: return
  LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(28.dp, 20.dp)) {
    item {
      RoundButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", size = 48.dp) { model.back() }
      Spacer(Modifier.height(8.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Box(
            Modifier.size(230.dp, 345.dp).clip(CardShape).background(Palette.Raised2),
        ) {
          Picture(item.poster, 460, 690, model, Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f)) {
          Label(item.headline, size = 34, weight = FontWeight.Bold, lines = 2)
          val facts =
              listOfNotNull(
                  item.subline.takeIf { it.isNotEmpty() },
                  item.duration.takeIf { it > 0 && item.isPlayable }?.let(::runtime),
                  item.contentRating,
                  item.media.firstOrNull()?.videoResolution?.let(::resolution),
                  (item.rating ?: item.audienceRating)?.let { "★ $it" },
              )
          Label(facts.joinToString("   "), Modifier.padding(top = 6.dp), color = Palette.Muted)
          Spacer(Modifier.height(18.dp))
          FlowRow(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            if (item.isPlayable) {
              val resumable = item.viewOffset > 0
              Pill(
                  if (resumable) "Resume at ${clock(item.viewOffset)}" else "Play",
                  icon = Icons.Default.PlayArrow,
                  selected = true,
              ) {
                model.play(item)
              }
              if (resumable) {
                Pill("Start over", icon = Icons.Default.Replay) {
                  model.play(item, fromStart = true)
                }
              }
            }
            Pill(if (item.isWatched) "Mark unwatched" else "Mark watched", icon = Icons.Default.Check) {
              model.setWatched(item, !item.isWatched)
            }
          }
          Spacer(Modifier.height(18.dp))
          Label(item.summary, size = 17, lines = 9, color = Palette.Text)
        }
      }
      Spacer(Modifier.height(24.dp))
    }
    if (item.type == "show") {
      item {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          state.children.forEach { PosterCard(it, model, Modifier.width(150.dp)) }
        }
      }
    } else items(state.children) { EpisodeRow(it, model) }
  }
}

@Composable
private fun EpisodeRow(item: MediaItem, model: AppModel) {
  Row(
      Modifier.fillMaxWidth()
          .clip(CardShape)
          .clickable { model.openItem(item) }
          .padding(8.dp),
      horizontalArrangement = Arrangement.spacedBy(18.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(192.dp, 108.dp).clip(CardShape).background(Palette.Raised2)) {
      Picture(item.thumb, 384, 216, model, Modifier.fillMaxSize())
      if (item.progress > 0f) Progress(item.progress, Modifier.align(Alignment.BottomStart))
    }
    Column(Modifier.weight(1f)) {
      Label(
          listOfNotNull(item.index?.toString(), item.title).joinToString(". "),
          size = 18,
          weight = FontWeight.Medium,
      )
      Label(
          runtime(item.duration) + if (item.isWatched) "   Watched" else "",
          size = 14,
          color = Palette.Muted,
      )
      Label(item.summary, size = 15, lines = 2, color = Palette.Muted)
    }
    RoundButton(Icons.Default.PlayArrow, "Play ${item.title}", primary = true) { model.play(item) }
  }
}

private fun resolution(value: String) =
    when (value) {
      "4k" -> "4K"
      "sd" -> "SD"
      else -> "${value}p"
    }
