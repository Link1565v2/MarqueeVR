package app.stormlight.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicVideo
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.stormlight.stormamp.Album
import app.stormlight.stormamp.Artist
import app.stormlight.stormamp.Book
import app.stormlight.stormamp.Music
import app.stormlight.stormamp.MusicPage
import app.stormlight.stormamp.MusicState
import app.stormlight.stormamp.MusicVideo
import app.stormlight.stormamp.NowPlaying
import app.stormlight.stormamp.StormAmpApi
import app.stormlight.stormamp.StormAmpLink
import app.stormlight.stormamp.Track
import app.stormlight.stormamp.Visualiser

/**
 * StormAmp in the menu: what it made for the viewer, its artists, videos and books to look through, and the song
 * that is playing along the bottom. [onConnection] opens the page of StormAmps signed in to.
 */
@Composable
internal fun MusicSection(music: Music, onFull: (() -> Unit)? = null, onConnection: () -> Unit) {
  val state by music.state.collectAsState()
  LaunchedEffect(Unit) { music.open() }
  val api = music.site
  Column(Modifier.fillMaxSize()) {
    Row(
        Modifier.fillMaxWidth().padding(24.dp, 18.dp, 24.dp, 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // (the visualiser menu has its own Back, beside its name)
      if (state.canGoBack && !state.vizMenuOpen) Pill("Back", icon = Icons.AutoMirrored.Filled.ArrowBack) { music.back() }
      Tab("For You", state.page == MusicPage.Home) { music.tab(MusicPage.Home) }
      Tab("Artists", state.page == MusicPage.Artists) { music.tab(MusicPage.Artists) }
      Tab("Videos", state.page == MusicPage.Videos) { music.tab(MusicPage.Videos) }
      Tab("Books", state.page == MusicPage.Books) { music.tab(MusicPage.Books) }
      Tab("Search", state.page == MusicPage.Search) { music.tab(MusicPage.Search) }
      Spacer(Modifier.weight(1f))
      // Out of the big screen's way while a song plays: the small player bar has Menu, to come back here.
      if (state.now != null) Pill("Small player") { music.hideMenu() }
      Pill("Connection", onClick = onConnection)
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      if (api != null) {
        when (val page = state.page) {
          MusicPage.Home -> Home(state, music, api)
          MusicPage.Artists -> Artists(state, music, api)
          is MusicPage.ArtistOf -> ArtistView(state, music, api, page)
          is MusicPage.AlbumOf ->
              Tracks(
                  state.album?.album?.title ?: page.title,
                  state.album?.album?.let { listOfNotNull(it.artist, it.year?.toString()).joinToString(" · ") },
                  api.cover(page.key, 480), state.album?.tracks, numbered = true, music = music, api = api)
          is MusicPage.PlaylistOf ->
              Tracks(
                  state.playlist?.playlist?.title ?: page.title, state.playlist?.playlist?.summary,
                  state.playlist?.playlist?.let { api.playlistPicture(it, 480) }, state.playlist?.items, music = music, api = api)
          is MusicPage.MixOf ->
              Tracks(
                  state.mix?.mix?.title ?: page.title, state.mix?.mix?.subtitle,
                  state.mix?.mix?.thumb?.let { api.picture(it, 480) }, state.mix?.tracks, music = music, api = api)
          MusicPage.Search -> SearchView(state, music, api)
          MusicPage.Videos -> Videos(state, music, api)
          MusicPage.Books -> Books(state, music, api)
          is MusicPage.BookOf -> BookView(state, music, api, page)
        }
      }
      if (state.vizMenuOpen && state.now != null) VizMenuPage(state, music, onFull)
      if (state.loading) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(24.dp).size(28.dp), color = Palette.Bulb)
      state.error?.let { error ->
        Row(
            Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(CardShape).background(Palette.Raised2).padding(16.dp, 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Label(error, Modifier.widthIn(max = 520.dp), color = Palette.Alert, lines = 2)
          Pill("Try Again") { music.retry() }
        }
      }
    }
    state.now?.let { NowBar(it, state, music, api) }
  }
}

@Composable
private fun Tab(text: String, selected: Boolean, onClick: () -> Unit) = Pill(text, selected = selected, onClick = onClick)

/** A picture of StormAmp's, on the colour of a card until it comes. */
@Composable
internal fun Art(url: String?, modifier: Modifier, round: Boolean = false) {
  Box(modifier.clip(if (round) CircleShape else CardShape).background(Palette.Raised2)) {
    if (url != null) LocalPoster.current(url, Modifier.fillMaxSize())
  }
}

/** A square picture with a name under it, and a line of smaller words under that. */
@Composable
private fun Card(url: String?, title: String, under: String?, round: Boolean = false, width: Dp? = null, onClick: () -> Unit) {
  Column(
      (if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).clip(CardShape).clickable(onClick = onClick).padding(6.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Art(url, Modifier.fillMaxWidth().aspectRatio(1f), round)
    Label(title, size = 15, weight = FontWeight.Medium, lines = 2)
    if (!under.isNullOrBlank()) Label(under, size = 13, color = Palette.Muted)
  }
}

private val Cells = GridCells.Adaptive(150.dp)
private val Edge = PaddingValues(24.dp, 8.dp, 24.dp, 24.dp)

private fun LazyGridScope.heading(text: String) {
  item(span = { GridItemSpan(maxLineSpan) }) {
    Label(text, Modifier.padding(6.dp, 12.dp, 6.dp, 2.dp), size = 22, weight = FontWeight.Bold)
  }
}

@Composable
private fun Empty(text: String) {
  Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Label(text, Modifier.widthIn(max = 560.dp), color = Palette.Muted, lines = 3)
  }
}

@Composable
private fun Home(state: MusicState, music: Music, api: StormAmpApi) {
  if (state.mixes.isEmpty() && state.playlists.isEmpty()) {
    if (!state.loading && state.error == null) Empty("Nothing here yet. Your mixes and playlists show once StormAmp has them.")
    return
  }
  LazyVerticalGrid(Cells, Modifier.fillMaxSize(), contentPadding = Edge) {
    if (state.mixes.isNotEmpty()) {
      heading("Made for you")
      items(state.mixes, key = { "m" + it.id }) { mix ->
        Card(mix.thumb?.let { api.picture(it) }, mix.title, mix.subtitle) { music.go(MusicPage.MixOf(mix.id, mix.title)) }
      }
    }
    if (state.playlists.isNotEmpty()) {
      heading("Playlists")
      items(state.playlists, key = { "p" + it.id }) { list ->
        Card(api.playlistPicture(list), list.title, songs(list.count)) { music.go(MusicPage.PlaylistOf(list.id, list.title)) }
      }
    }
  }
}

private fun songs(count: Int) = if (count == 1) "1 song" else "$count songs"

@Composable
private fun Artists(state: MusicState, music: Music, api: StormAmpApi) {
  LazyVerticalGrid(Cells, Modifier.fillMaxSize(), contentPadding = Edge) {
    items(state.artists, key = { it.key }) { artist -> ArtistCard(artist, music, api) }
  }
}

@Composable
private fun ArtistCard(artist: Artist, music: Music, api: StormAmpApi, width: Dp? = null) {
  Card(
      artist.thumb?.let { api.picture(it) }, artist.title,
      if (artist.albums > 0) (if (artist.albums == 1) "1 album" else "${artist.albums} albums") else null,
      round = true, width = width,
  ) {
    music.go(MusicPage.ArtistOf(artist.key, artist.title))
  }
}

@Composable
private fun AlbumCard(album: Album, music: Music, api: StormAmpApi, width: Dp? = null) {
  Card(api.cover(album.key), album.title, listOfNotNull(album.artist.takeIf { it.isNotBlank() }, album.year?.toString()).joinToString(" · "), width = width) {
    music.go(MusicPage.AlbumOf(album.key, album.title))
  }
}

@Composable
private fun ArtistView(state: MusicState, music: Music, api: StormAmpApi, page: MusicPage.ArtistOf) {
  val artist = state.artist
  LazyVerticalGrid(Cells, Modifier.fillMaxSize(), contentPadding = Edge) {
    item(span = { GridItemSpan(maxLineSpan) }) {
      Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Art(artist?.artist?.thumb?.let { api.picture(it, 480) }, Modifier.size(120.dp), round = true)
        Label(artist?.artist?.title ?: page.title, size = 30, weight = FontWeight.Bold, lines = 2)
      }
    }
    artist?.sections?.forEach { section ->
      if (section.albums.isNotEmpty()) {
        heading(section.name)
        items(section.albums, key = { section.name + it.key }) { AlbumCard(it, music, api) }
      }
    }
    if (state.artistVideos.isNotEmpty()) {
      heading("Videos")
      items(state.artistVideos, key = { "v" + it.ratingKey }) { VideoCard(it, state.artistVideos, music, api) }
    }
  }
}

@Composable
private fun VideoCard(video: MusicVideo, list: List<MusicVideo>, music: Music, api: StormAmpApi) {
  val artist = video.artistKey ?: return
  Column(
      Modifier.fillMaxWidth().clip(CardShape).clickable { music.playVideo(video, list) }.padding(6.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Art(api.videoThumb(artist, video), Modifier.fillMaxWidth().aspectRatio(16f / 9f))
    Label(video.title, size = 15, weight = FontWeight.Medium, lines = 2)
    Label(listOfNotNull(video.artist, video.variant, video.year?.toString()).joinToString(" · "), size = 13, color = Palette.Muted)
  }
}

@Composable
private fun Videos(state: MusicState, music: Music, api: StormAmpApi) {
  val videos = state.videos
  when {
    videos == null -> Empty("This StormAmp can't list all its videos yet. Each artist's videos are on their page, under Artists.")
    videos.isEmpty() ->
        if (state.videosPending) Empty("StormAmp is looking through its music videos. They'll show here in a minute or two.")
        else if (!state.loading && state.error == null) Empty("StormAmp has no music videos yet.")
    else ->
        LazyVerticalGrid(GridCells.Adaptive(220.dp), Modifier.fillMaxSize(), contentPadding = Edge) {
          items(videos, key = { it.artistKey + "/" + it.ratingKey }) { VideoCard(it, videos, music, api) }
        }
  }
}

/** An album, playlist or mix: what it is, and its songs to play from any one of them. */
@Composable
private fun Tracks(
    title: String,
    under: String?,
    picture: String?,
    tracks: List<Track>?,
    numbered: Boolean = false,
    music: Music,
    api: StormAmpApi,
) {
  val now = music.state.collectAsState().value.now
  LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(30.dp, 8.dp, 30.dp, 24.dp)) {
    item {
      Row(Modifier.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Art(picture, Modifier.size(150.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Label(title, size = 28, weight = FontWeight.Bold, lines = 2)
          if (!under.isNullOrBlank()) Label(under, color = Palette.Muted, lines = 2)
          if (!tracks.isNullOrEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              Pill("Play", icon = Icons.Default.PlayArrow, selected = true) { music.play(tracks, firstPlayable(tracks), title) }
              Pill("Shuffle", icon = Icons.Default.Shuffle) { music.play(tracks.filter { !it.extOnly }.shuffled(), 0, title) }
            }
          }
        }
      }
    }
    if (tracks != null) {
      itemsIndexed(tracks) { index, track ->
        TrackRow(track, if (numbered) track.track?.toString() else null, now?.track?.ratingKey == track.ratingKey, if (numbered) null else api) {
          music.play(tracks, index, title)
        }
      }
    }
  }
}

private fun firstPlayable(tracks: List<Track>) = tracks.indexOfFirst { !it.extOnly }.coerceAtLeast(0)

/** One song in a list. With [api] its cover shows; with [number], its place on the album. */
@Composable
private fun TrackRow(track: Track, number: String?, playing: Boolean, api: StormAmpApi?, onClick: () -> Unit) {
  Row(
      Modifier.fillMaxWidth().clip(CardShape).background(if (playing) Palette.Raised2 else Color.Transparent)
          .clickable(enabled = !track.extOnly, onClick = onClick).padding(10.dp, 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    if (number != null) Label(number, Modifier.width(30.dp), color = Palette.Muted)
    if (api != null) Art(track.albumKey?.let { api.cover(it, 60) }, Modifier.size(44.dp))
    Column(Modifier.weight(1f)) {
      Label(track.title, weight = FontWeight.Medium, color = if (track.extOnly) Palette.Muted else if (playing) Palette.Bulb else Palette.Text)
      Label(listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · "), size = 13, color = Palette.Muted)
    }
    if (track.duration > 0) Label(clock(track.duration), size = 14, color = Palette.Muted)
  }
}

@Composable
private fun SearchView(state: MusicState, music: Music, api: StormAmpApi) {
  val results = state.results
  LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(30.dp, 8.dp, 30.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    item {
      Row(
          Modifier.fillMaxWidth().clip(CardShape).background(Palette.Raised).padding(18.dp, 14.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        if (state.query.isEmpty()) Label("Search StormAmp for an artist, album or song", color = Palette.Muted)
        else Label(state.query, size = 20, weight = FontWeight.Medium)
      }
    }
    if (results != null) {
      if (results.artists.isEmpty() && results.albums.isEmpty() && results.tracks.isEmpty()) {
        item { Label("Nothing found for \"${state.query.trim()}\".", Modifier.padding(6.dp, 16.dp), color = Palette.Muted) }
      }
      if (results.artists.isNotEmpty()) {
        item { Label("Artists", Modifier.padding(top = 10.dp), size = 20, weight = FontWeight.Bold) }
        item { LazyRow { items(results.artists, key = { it.key }) { ArtistCard(it, music, api, 150.dp) } } }
      }
      if (results.albums.isNotEmpty()) {
        item { Label("Albums", Modifier.padding(top = 10.dp), size = 20, weight = FontWeight.Bold) }
        item { LazyRow { items(results.albums, key = { it.key }) { AlbumCard(it, music, api, 150.dp) } } }
      }
      if (results.tracks.isNotEmpty()) {
        item { Label("Songs", Modifier.padding(top = 10.dp), size = 20, weight = FontWeight.Bold) }
        itemsIndexed(results.tracks) { index, track ->
          TrackRow(track, null, state.now?.track?.ratingKey == track.ratingKey, api) { music.play(results.tracks, index, "Search") }
        }
      }
    }
  }
}

@Composable
private fun BookCard(book: Book, music: Music, api: StormAmpApi) {
  val under =
      when {
        book.finished -> "Finished"
        book.progress > 0.005 -> "${(book.progress * 100).toInt()}% · ${book.author.orEmpty()}"
        else -> book.author
      }
  Card(api.bookCover(book.id), book.title, under) { music.go(MusicPage.BookOf(book.id, book.title)) }
}

@Composable
private fun Books(state: MusicState, music: Music, api: StormAmpApi) {
  if (!state.booksOn) return Empty("Books aren't set up for you on this StormAmp. Sign in to your books on StormAmp's own page once, and they show here.")
  val audio = state.books.filter { it.audio }
  val going = state.going.filter { it.audio && !it.finished }
  if (audio.isEmpty() && going.isEmpty()) {
    if (!state.loading && state.error == null) Empty("StormAmp has no audiobooks yet.")
    return
  }
  LazyVerticalGrid(Cells, Modifier.fillMaxSize(), contentPadding = Edge) {
    if (going.isNotEmpty()) {
      heading("Carry on listening")
      items(going, key = { "g" + it.id }) { BookCard(it, music, api) }
    }
    if (audio.isNotEmpty()) {
      heading("Audiobooks")
      items(audio, key = { "b" + it.id }) { BookCard(it, music, api) }
    }
  }
}

@Composable
private fun BookView(state: MusicState, music: Music, api: StormAmpApi, page: MusicPage.BookOf) {
  val book = state.book
  LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(30.dp, 8.dp, 30.dp, 24.dp)) {
    item {
      Row(Modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Art(api.bookCover(page.id, 480), Modifier.size(170.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Label(book?.title ?: page.title, size = 28, weight = FontWeight.Bold, lines = 2)
          book?.author?.let { Label(it, color = Palette.Muted) }
          book?.narrator?.takeIf { it.isNotBlank() }?.let { Label("Read by $it", size = 14, color = Palette.Muted) }
          if (book != null && book.duration > 0) Label(runtime((book.duration * 1000).toLong()), size = 14, color = Palette.Muted)
          if (book != null && book.tracks.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              val begun = book.at > 5 && !book.finished
              Pill(if (begun) "Carry On from ${clock((book.at * 1000).toLong())}" else "Play", icon = Icons.Default.PlayArrow, selected = true) {
                if (begun) music.playBook(book) else music.play(book.tracks, 0, book.title, book)
              }
              if (begun) Pill("From the Start") { music.play(book.tracks, 0, book.title, book) }
            }
          }
        }
      }
    }
    book?.description?.takeIf { it.isNotBlank() }?.let { text ->
      item { Label(text.replace(Regex("<[^>]+>"), " ").trim(), Modifier.padding(bottom = 12.dp), size = 15, color = Palette.Muted, lines = 6) }
    }
    if (book != null && book.chapters.size > 1) {
      item { Label("Chapters", Modifier.padding(vertical = 6.dp), size = 20, weight = FontWeight.Bold) }
      items(book.chapters) { chapter ->
        Row(
            Modifier.fillMaxWidth().clip(CardShape)
                .clickable { music.playBook(book.copy(at = chapter.start)) }
                .padding(10.dp, 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          Label(chapter.title, Modifier.weight(1f))
          Label(clock((chapter.start * 1000).toLong()), size = 14, color = Palette.Muted)
        }
      }
    }
  }
}

/** The song that is playing, along the bottom of StormAmp's pages. */
@Composable
private fun NowBar(now: NowPlaying, state: MusicState, music: Music, api: StormAmpApi?) {
  val visualiser = state.visualiser
  val track = now.track
  // While the slider is held, it shows where it is held, not where the song is.
  var held by remember { mutableStateOf<Float?>(null) }
  Column(Modifier.fillMaxWidth().background(Palette.Raised).padding(20.dp, 8.dp, 20.dp, 10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Label(clock(held?.toLong() ?: now.positionMs), size = 13, color = Palette.Muted)
      Slider(
          value = (held ?: now.positionMs.toFloat()).coerceIn(0f, now.durationMs.toFloat().coerceAtLeast(1f)),
          onValueChange = { held = it },
          onValueChangeFinished = {
            held?.let { music.seekTo(it.toLong()) }
            held = null
          },
          valueRange = 0f..now.durationMs.toFloat().coerceAtLeast(1f),
          modifier = Modifier.weight(1f).height(28.dp),
          colors = sliderColors(),
      )
      Label(clock(now.durationMs), size = 13, color = Palette.Muted)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Art((track.albumKey ?: now.book?.let { "abs-" + it.id })?.let { api?.cover(it, 120) }, Modifier.size(56.dp))
      Column(Modifier.weight(1f)) {
        Label(now.error ?: track.title, weight = FontWeight.Medium, color = if (now.error != null) Palette.Alert else Palette.Text)
        Label(listOf(track.artist, now.from).filter { it.isNotBlank() }.distinct().joinToString(" · "), size = 13, color = Palette.Muted)
      }
      // What the big screen shows with the song: StormAmp's visualiser menu, or the song's own video.
      Pill(
          if (visualiser == Visualiser.StormAmp) state.vizName ?: visualiser.label else visualiser.label,
          selected = state.vizMenuOpen, icon = Icons.Default.GraphicEq) {
        music.vizMenu()
      }
      if (visualiser == Visualiser.StormAmp) {
        // StormAmp's own: one of its styles back, or on.
        RoundButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous visualiser", size = 40.dp) { music.vizPrevious() }
        RoundButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next visualiser", size = 40.dp) { music.vizNext() }
      }
      if (now.video != null) Pill("Video", icon = Icons.Default.MusicVideo) { music.watchVideo() }
      RoundButton(Icons.Default.SkipPrevious, "Previous", size = 48.dp) { music.previous() }
      RoundButton(if (now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (now.playing) "Pause" else "Play", primary = true) {
        music.toggle()
      }
      RoundButton(Icons.Default.SkipNext, "Next", size = 48.dp, enabled = now.hasNext) { music.next() }
      RoundButton(Icons.Default.Stop, "Stop", size = 48.dp) { music.stop() }
    }
  }
}

/**
 * StormAmp's visualiser menu, over its part of the menu: the rows are the ones StormAmp's own page gives, a page of
 * them at a time, and it does what is picked. Above its first page, this app's own two: the visualiser filling a
 * PC's window ([onFull], where there is one), and the cover alone. The small player bar opens it above itself.
 */
@Composable
internal fun VizMenuPage(state: MusicState, music: Music, onFull: (() -> Unit)?, modifier: Modifier = Modifier.fillMaxSize()) {
  val menu = state.vizMenu
  val first = menu?.first != false
  Column(modifier.background(Palette.Background).clickable(remember { MutableInteractionSource() }, indication = null) {}) {
    Row(
        Modifier.fillMaxWidth().padding(24.dp, 10.dp, 24.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (!first) Pill("Back", icon = Icons.AutoMirrored.Filled.ArrowBack) { music.vizMenuBack() }
      Label(if (first) "Visualiser" else menu?.title.orEmpty(), Modifier.weight(1f), size = 22, weight = FontWeight.SemiBold)
      Pill("Close") { music.vizMenuClose() }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(24.dp, 0.dp, 24.dp, 16.dp)) {
      if (first) {
        if (onFull != null) item { VizLine("Full screen, just the visualiser", note = "F") { onFull() } }
        item {
          VizLine("Cover only", on = state.visualiser == Visualiser.Off, ticks = true) {
            music.setVisualiser(state.visualiser == Visualiser.Off)
          }
        }
      }
      state.vizMenuNote?.let { note -> item { Label(note, Modifier.padding(10.dp, 14.dp), color = Palette.Muted, lines = 3) } }
      if (menu == null && state.vizMenuNote == null) {
        item { Label("Asking StormAmp…", Modifier.padding(10.dp, 14.dp), color = Palette.Muted) }
      }
      items(menu?.rows.orEmpty()) { row ->
        if (row.line) Box(Modifier.fillMaxWidth().padding(10.dp, 6.dp).height(1.dp).background(Palette.Raised2))
        else if (row.heading) Label(row.label, Modifier.padding(10.dp, 14.dp, 10.dp, 4.dp), size = 13, color = Palette.Muted, lines = 4)
        else {
          VizLine(
              row.label, on = row.on, some = row.some, ticks = row.ticks, greyed = row.off, note = row.note,
              more = if (row.more && row.picks) ({ music.vizMore(row) }) else null, arrow = row.more,
              // A shape or scene: its name puts it on the screen, its box ticks it (as in StormAmp).
              onTick = if (row.shows && row.ticks) ({ music.vizPick(row) }) else null) {
            // Whatever was on the screen, the visualiser is now.
            if (row.picks) music.setVisualiser(true)
            if (row.shows && row.ticks) music.vizShow(row) else music.vizPick(row)
          }
        }
      }
    }
  }
}

/** One row of the visualiser menu. [more]: its arrow is a button of its own, for a row that is also picked. */
@Composable
private fun VizLine(
    label: String,
    on: Boolean = false,
    some: Boolean = false,
    ticks: Boolean = false,
    greyed: Boolean = false,
    note: String? = null,
    more: (() -> Unit)? = null,
    arrow: Boolean = false,
    onTick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
  Row(
      Modifier.fillMaxWidth().clip(CardShape).background(if (on && !ticks) Palette.Raised2 else Color.Transparent)
          .clickable(onClick = onClick).padding(10.dp, 4.dp).heightIn(min = 44.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // A tick box shows as a box, ticked or not; something chosen has just its tick.
    Box(
        Modifier.size(if (onTick != null) 40.dp else 24.dp).let { if (onTick != null) it.clip(CircleShape).clickable(onClick = onTick) else it },
        contentAlignment = Alignment.Center,
    ) {
      if (ticks) Box(Modifier.size(22.dp).clip(RoundedCornerShape(5.dp)).background(Palette.Raised2))
      if (on) Icon(Icons.Default.Check, null, tint = Palette.Bulb, modifier = Modifier.size(22.dp))
      else if (some) Box(Modifier.size(12.dp, 3.dp).background(Palette.Bulb))
    }
    Label(label, Modifier.weight(1f), weight = FontWeight.Medium, color = if (greyed) Palette.Muted else if (on) Palette.Bulb else Palette.Text)
    if (note != null) Label(note, size = 14, color = Palette.Muted)
    if (more != null) RoundButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Open $label", size = 40.dp, onClick = more)
    else if (arrow) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.Muted, modifier = Modifier.size(26.dp))
  }
}

/**
 * The big screen while a song plays: StormAmp's own visualiser where its page can be shown ([page]), and
 * otherwise the song's cover and names. Nothing here is pressed; the menu has the buttons.
 */
@Composable
fun MusicScreen(music: Music, page: (@Composable () -> Unit)? = null) {
  val state by music.state.collectAsState()
  val now = state.now
  val api = music.site
  Box(
      Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF0B0B0D), Color(0xFF15151A)))),
  ) {
    if (now == null) return@Box
    // StormAmp's own visualiser, where this version can show its page: all of the screen is the page's.
    if (state.visualiser == Visualiser.StormAmp && page != null) {
      page()
      return@Box
    }
    val track = now.track
    Row(
        Modifier.fillMaxWidth().padding(56.dp, 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
      Art((track.albumKey ?: now.book?.let { "abs-" + it.id })?.let { api?.cover(it, 480) }, Modifier.size(260.dp))
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(track.title, size = 54, weight = FontWeight.Bold, lines = 2)
        if (track.artist.isNotBlank()) Label(track.artist, size = 34, color = Palette.Bulb)
        val under = now.book?.title ?: track.album
        if (under.isNotBlank()) Label(under, size = 26, color = Palette.Muted)
        if (now.error != null) Label(now.error.orEmpty(), size = 24, color = Palette.Alert)
      }
    }
  }
}

