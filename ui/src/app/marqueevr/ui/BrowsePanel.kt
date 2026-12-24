package app.marqueevr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.marqueevr.AppModel
import app.marqueevr.BrowseState
import app.marqueevr.Route
import app.marqueevr.SoundDevices
import app.marqueevr.party.RoomMode
import app.marqueevr.stormamp.Music
import app.marqueevr.stormamp.MusicPage
import app.marqueevr.stormamp.StormAmpLink
import app.marqueevr.stormamp.StormAmpState
import app.marqueevr.party.Together
import app.marqueevr.cinema.Environment
import app.marqueevr.plex.MediaItem

/**
 * True on a phone's screen, which is too narrow for the sidebar beside the pages, or (held sideways) too low for
 * the sidebar's rows. The headsets' and the PC's menus are never this small, and look the same as ever.
 */
internal val LocalCompact = compositionLocalOf { false }

/** True when the menu is as narrow as a phone held upright. */
internal val LocalNarrow = compositionLocalOf { false }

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
    /** StormAmp's library and player in the menu, once a StormAmp is connected. */
    music: Music? = null,
    /** On a PC with Steam: puts the app back in Steam's library, and says whether that could start. */
    steam: (() -> Boolean)? = null,
    /** On a PC: Settings offers just the film, full screen on the monitor with no cinema. */
    plain: Boolean = false,
    /** On a PC's monitor: the menu of full screen cinema, full screen film and a window. */
    view: ViewSwitch? = null,
) {
  val state by model.browse.collectAsState()
  FollowMenuColour(model)
  // The menu colour or sound page, over whatever page was open; going anywhere closes it.
  var side by remember { mutableStateOf<SidePage?>(null) }
  LaunchedEffect(state.route) { side = null }
  // The page the Cinema page was opened over, to go back to once a place is picked.
  var before by remember { mutableStateOf<SidePage?>(null) }
  val open: (SidePage) -> Unit = { page ->
    if (page == SidePage.Cinema) {
      if (side == SidePage.Cinema) side = before
      else {
        before = side
        side = page
      }
    } else side = if (side == page) null else page
  }
  // StormAmp's page of connections, over its library, while the viewer asks for it or none is connected.
  var connection by remember { mutableStateOf(false) }
  val songs = music?.state?.collectAsState()?.value
  // Songs play only while the viewer is in StormAmp's part of the menu, or picks a place over it.
  LaunchedEffect(side) {
    if (side != SidePage.StormAmp && !(side == SidePage.Cinema && before == SidePage.StormAmp)) music?.leave()
  }
  // The Full screen menu in the sidebar closes at a click anywhere else, on the menu or off it.
  var views by remember { mutableStateOf(false) }
  val viewMenu = remember { MenuBounds() }
  val away = view?.away?.collectAsState()?.value
  // So does the Cinema page of places, at a click out in the cinema.
  LaunchedEffect(away) {
    views = false
    if (side == SidePage.Cinema) side = before
  }
  androidx.compose.runtime.SideEffect { view?.menuOpen = views || side == SidePage.Cinema }
  androidx.compose.runtime.DisposableEffect(view) { onDispose { view?.menuOpen = false } }
  BoxWithConstraints(
      Modifier.fillMaxSize().clip(PanelShape).background(Palette.Background).closesMenu(views, viewMenu) { views = false }
  ) {
    val narrow = maxWidth < 600.dp
    val compact = narrow || maxHeight < 480.dp
    CompositionLocalProvider(LocalCompact provides compact, LocalNarrow provides narrow) {
    when (val route = state.route) {
      is Route.SignIn -> SignIn(route, model)
      is Route.PickServer -> PickServer(route, model)
      else ->
          CompositionLocalProvider(LocalPointerKeyboard provides keyboard) {
          val pages: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
              if (side == SidePage.Settings) SettingsPage(state, model, sound != null, steam, plain) { side = it }
              else if (side == SidePage.Colours) MenuColourPage(model) { side = SidePage.Settings }
              else if (side == SidePage.Sound && sound != null) SoundPage(sound)
              else if (side == SidePage.Libraries) LibrariesPage(state, model)
              else if (side == SidePage.PlayerBar) PlayerBarPage(model)
              else if (side == SidePage.Buttons) ButtonsPage(model)
              else if (side == SidePage.Cinema && environments.isNotEmpty()) {
                // On a PC, a click on the page beside the places closes it, as with a Windows menu.
                Box(Modifier.fillMaxSize().clickBeside(view != null) { side = before }) {
                  CinemaPage(model, environments) { side = before }
                }
              }
              else if (side == SidePage.StormAmp && stormAmp != null) {
                if (music != null && songs?.connected == true && !connection) MusicSection(music, onFull = view?.let { { it.pick(ViewMode.FilmFull) } }) { connection = true }
                else StormAmpPage(stormAmp, music?.takeIf { songs?.connected == true }) { connection = false }
              }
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
              else if (music != null && songs?.connected == true && !connection && songs.page == MusicPage.Search) {
                VrKeyboard(music::type) { music.erase() }
              }
            }
            }
          }
          if (compact) {
            Column(Modifier.fillMaxSize()) {
              TopStrip(state, model, environments.isNotEmpty(), together != null, side, { side = null }, open)
              pages(Modifier.weight(1f).fillMaxWidth())
            }
          } else {
            Row(Modifier.fillMaxSize()) {
              Sidebar(state, model, environments.isNotEmpty(), together != null, stormAmp, view, views, viewMenu, { views = it }, side, { side = null }, open)
              pages(Modifier.weight(1f).fillMaxHeight())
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
internal enum class SidePage { Settings, Sound, Colours, Libraries, StormAmp, PlayerBar, Buttons, Cinema }

/** The pages reached through Settings, which stays lit in the sidebar while one of them is open. */
private val SettingsPages = SidePage.entries.toSet() - SidePage.StormAmp - SidePage.Cinema


// ---- Signing in ----

@Composable
private fun SignIn(route: Route.SignIn, model: AppModel) = Centered {
  val compact = LocalCompact.current
  BrandLogo(if (compact) 44.dp else 64.dp)
  Spacer(Modifier.height(if (compact) 20.dp else 32.dp))
  Label("Link your Plex account", size = if (compact) 26 else 34, weight = FontWeight.SemiBold)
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
      Label(
          if (compact) "Go to plex.tv/link and enter:" else "On your phone or computer, go to plex.tv/link and enter:",
          color = Palette.Muted,
      )
      Spacer(Modifier.height(if (compact) 14.dp else 24.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp)) {
        code.uppercase().forEach { letter ->
          Box(
              Modifier.size(if (compact) 60.dp else 92.dp, if (compact) 76.dp else 116.dp)
                  .clip(CardShape)
                  .background(Palette.Raised2),
              contentAlignment = Alignment.Center,
          ) {
            Label("$letter", size = if (compact) 40 else 60, weight = FontWeight.Bold, color = Palette.Bulb)
          }
        }
      }
      Spacer(Modifier.height(if (compact) 14.dp else 24.dp))
      if (compact) {
        // The phone is the device the code would be typed on, so it can open the page itself.
        val links = LocalUriHandler.current
        Pill("Open plex.tv/link", selected = true) { runCatching { links.openUri("https://plex.tv/link") } }
        Spacer(Modifier.height(14.dp))
      }
      Label("This screen continues by itself once the code is entered.", color = Palette.Muted, lines = 2)
    }
  }
}

@Composable
private fun PickServer(route: Route.PickServer, model: AppModel) = Centered {
  Label(
      if (route.busy) "Connecting to your Plex server" else "Choose a Plex server",
      size = if (LocalNarrow.current) 24 else 34,
      weight = FontWeight.SemiBold,
      lines = 2,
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

/**
 * What there is to watch, first: Home, Search and the server's libraries, which always keep room for themselves
 * (the list scrolls): nothing else is ever shown in their place. The Cinema row, named after the current place,
 * opens the places as a page beside the sidebar. The app's own settings are one row at the bottom.
 */
@Composable
private fun Sidebar(
    state: BrowseState,
    model: AppModel,
    places: Boolean,
    together: Boolean,
    stormAmp: StormAmpLink?,
    view: ViewSwitch?,
    views: Boolean,
    viewMenu: MenuBounds,
    onViews: (Boolean) -> Unit,
    side: SidePage?,
    onLeave: () -> Unit,
    onSide: (SidePage) -> Unit,
) {
  val covered = side != null
  val cinema by model.cinema.collectAsState()
  Column(
      Modifier.width(236.dp)
          .fillMaxHeight()
          .background(Palette.Raised)
          // A click on the sidebar beside its rows closes the Cinema page too.
          .clickBeside(view != null && side == SidePage.Cinema) { onSide(SidePage.Cinema) }
          .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    BrandLogo(36.dp, Modifier.padding(start = 8.dp, top = 8.dp, bottom = 16.dp))
    val route = state.route
    SidebarRow("Home", Icons.Default.Home, route is Route.Home && !covered) { onLeave(); model.openHome() }
    SidebarRow("Search", Icons.Default.Search, route is Route.Search && !covered) { onLeave(); model.openSearch() }
    // The libraries have whatever room is left, and scroll.
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      state.sections.forEach { section ->
        SidebarRow(
            section.title,
            libraryIcon(section.type),
            (route as? Route.Library)?.section == section && !covered,
        ) {
          onLeave()
          model.openLibrary(section)
        }
      }
    }
    if (together) {
      SidebarRow("Watch together", Icons.Default.Groups, route is Route.Together && !covered) {
        onLeave()
        model.openTogether()
      }
    }
    if (stormAmp != null) {
      SidebarRow("StormAmp", Icons.Default.LibraryMusic, side == SidePage.StormAmp) {
        if (side != SidePage.StormAmp) onSide(SidePage.StormAmp)
        stormAmp.refresh()
        if (stormAmp.state.value.connections.isEmpty() && stormAmp.state.value.step == StormAmpState.Step.Idle) stormAmp.find()
      }
    }
    if (places) {
      SidebarRow(cinema.environment.label, Icons.Default.Chair, side == SidePage.Cinema) { onSide(SidePage.Cinema) }
    }
    if (view != null) {
      Column(Modifier.menuPart(viewMenu, 0), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (views) ViewOptions(view, compact = true) { onViews(false) }
        SidebarRow("Full screen", ViewMenuIcon, views) { onViews(!views) }
      }
    }
    SidebarRow("Settings", Icons.Default.Settings, side in SettingsPages) { onSide(SidePage.Settings) }
  }
}

/**
 * The sidebar for a phone's screen: Home, Search, the libraries, Watch together and Settings in one row along the
 * top, which scrolls sideways. StormAmp needs the cinema, which a phone doesn't show, and so do the places: their
 * pill only shows where there are any.
 */
@Composable
private fun TopStrip(
    state: BrowseState,
    model: AppModel,
    places: Boolean,
    together: Boolean,
    side: SidePage?,
    onLeave: () -> Unit,
    onSide: (SidePage) -> Unit,
) {
  val covered = side != null
  val route = state.route
  val cinema by model.cinema.collectAsState()
  Row(
      Modifier.fillMaxWidth()
          .background(Palette.Raised)
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Pill("Home", icon = Icons.Default.Home, selected = route is Route.Home && !covered) { onLeave(); model.openHome() }
    Pill("Search", icon = Icons.Default.Search, selected = route is Route.Search && !covered) {
      onLeave()
      model.openSearch()
    }
    state.sections.forEach { section ->
      Pill(
          section.title,
          icon = libraryIcon(section.type),
          selected = (route as? Route.Library)?.section == section && !covered,
      ) {
        onLeave()
        model.openLibrary(section)
      }
    }
    if (together) {
      Pill("Watch together", icon = Icons.Default.Groups, selected = route is Route.Together && !covered) {
        onLeave()
        model.openTogether()
      }
    }
    if (places) {
      Pill(cinema.environment.label, icon = Icons.Default.Chair, selected = side == SidePage.Cinema) {
        onSide(SidePage.Cinema)
      }
    }
    Pill("Settings", icon = Icons.Default.Settings, selected = side in SettingsPages) { onSide(SidePage.Settings) }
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
    if (LocalNarrow.current) {
      // Too narrow for the title and the three orders side by side.
      Label(route.section.title, Modifier.padding(20.dp, 14.dp, 20.dp, 6.dp), size = 24, weight = FontWeight.SemiBold)
      Row(
          Modifier.horizontalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 10.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        sorts.forEach { (key, label) -> Pill(label, selected = grid.sort == key) { model.setSort(key) } }
      }
    } else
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
      GridCells.Adaptive(if (LocalNarrow.current) 100.dp else 150.dp),
      Modifier.fillMaxSize(),
      contentPadding = if (LocalNarrow.current) PaddingValues(16.dp, 8.dp, 16.dp, 20.dp) else PaddingValues(28.dp, 8.dp, 28.dp, 28.dp),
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
  val narrow = LocalNarrow.current
  // On a phone the poster is small, and the buttons and the summary go under it at full width.
  val small = LocalCompact.current
  LazyColumn(Modifier.fillMaxSize(), contentPadding = if (narrow) PaddingValues(16.dp, 12.dp) else PaddingValues(28.dp, 20.dp)) {
    item {
      RoundButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", size = 48.dp) { model.back() }
      Spacer(Modifier.height(8.dp))
      val facts =
          listOfNotNull(
              item.subline.takeIf { it.isNotEmpty() },
              item.duration.takeIf { it > 0 && item.isPlayable }?.let(::runtime),
              item.contentRating,
              item.media.firstOrNull()?.videoResolution?.let(::resolution),
              (item.rating ?: item.audienceRating)?.let { "★ $it" },
          )
      if (narrow) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
          Box(Modifier.size(110.dp, 165.dp).clip(CardShape).background(Palette.Raised2)) {
            Picture(item.poster, 460, 690, model, Modifier.fillMaxSize())
          }
          Column(Modifier.weight(1f)) {
            Label(item.headline, size = 24, weight = FontWeight.Bold, lines = 3)
            Label(facts.joinToString("   "), Modifier.padding(top = 6.dp), color = Palette.Muted, lines = 3)
          }
        }
        Spacer(Modifier.height(14.dp))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        if (!narrow) {
        Box(
            Modifier.size(if (small) 150.dp else 230.dp, if (small) 225.dp else 345.dp).clip(CardShape).background(Palette.Raised2),
        ) {
          Picture(item.poster, 460, 690, model, Modifier.fillMaxSize())
        }
        }
        Column(Modifier.weight(1f)) {
          if (!narrow) {
          Label(item.headline, size = if (small) 26 else 34, weight = FontWeight.Bold, lines = 2)
          Label(facts.joinToString("   "), Modifier.padding(top = 6.dp), color = Palette.Muted)
          Spacer(Modifier.height(18.dp))
          }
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
    val narrow = LocalNarrow.current
    Box(Modifier.size(if (narrow) 112.dp else 192.dp, if (narrow) 63.dp else 108.dp).clip(CardShape).background(Palette.Raised2)) {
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
      if (!narrow) Label(item.summary, size = 15, lines = 2, color = Palette.Muted)
    }
    RoundButton(Icons.Default.PlayArrow, "Play ${item.title}", size = if (narrow) 44.dp else 56.dp, primary = true) { model.play(item) }
  }
}

private fun resolution(value: String) =
    when (value) {
      "4k" -> "4K"
      "sd" -> "SD"
      else -> "${value}p"
    }
