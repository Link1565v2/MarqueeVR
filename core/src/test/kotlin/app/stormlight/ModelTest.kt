package app.stormlight

import app.stormlight.playback.DeviceCapabilities
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaItem
import app.stormlight.plex.MediaStream
import app.stormlight.plex.PlexAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The model against a stand-in for plex.tv and one Plex server, with a player that only keeps count. */
class ModelTest {
  private val web = MockWebServer()

  /** Path (without its query) to what the stand-in answers; anything else gets an empty container. */
  private val replies = HashMap<String, MockResponse>()
  private val asked = ArrayList<String>()

  private class MemoryStore : Store {
    val map = HashMap<String, String>()

    override fun get(key: String) = map[key]

    override fun set(key: String, value: String?) {
      if (value == null) map.remove(key) else map[key] = value
    }
  }

  /** Says it's a minute in while something is loaded, and 0 once stopped, as the real players do. */
  private class FakePlayer : Player {
    val loads = ArrayList<PlaybackPlan>()
    var loaded = false
    override val positionMs
      get() = if (loaded) 60_000L else 0L
    override val durationMs = 600_000L

    override fun load(plan: PlaybackPlan) {
      loads += plan
      loaded = true
    }

    override fun setPlaying(playing: Boolean) {}

    override fun seekTo(positionMs: Long) {}

    override fun stop() {
      loaded = false
    }

    override fun setBoost(boost: VolumeBoost) {}
  }

  private object Everything : DeviceCapabilities {
    override val maxAudioChannels = 2

    override fun canOpen(container: String) = true

    override fun canDecodeVideo(stream: MediaStream) = true

    override fun canDecodeAudio(stream: MediaStream) = true

    override fun canRenderSubtitle(stream: MediaStream) = true
  }

  @Before
  fun start() {
    web.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            synchronized(asked) { asked += path }
            return synchronized(replies) { replies[path] } ?: MockResponse().setBody("""{"MediaContainer":{}}""")
          }
        }
    web.start()
    val here = web.url("/").toString().trimEnd('/')
    reply(
        "/api/v2/resources",
        """[{"name":"Home","provides":"server","clientIdentifier":"m1","accessToken":"tok",
        "connections":[{"uri":"$here","local":true}]}]""",
    )
    reply("/api/v2/pins", """{"id":5,"code":"AB12"}""")
    reply("/identity", """{"MediaContainer":{"machineIdentifier":"m1"}}""")
    reply("/library/metadata/42", item("movie"))
  }

  @After fun stop() = web.shutdown()

  private fun reply(path: String, body: String) = synchronized(replies) { replies[path] = MockResponse().setBody(body) }

  private fun item(type: String, extra: String = "") =
      """{"MediaContainer":{"Metadata":[{"ratingKey":"42","type":"$type","duration":600000$extra,
      "Media":[{"container":"mkv","Part":[{"id":7,"key":"/library/parts/7/1/film.mkv","container":"mkv","Stream":[
      {"id":1,"streamType":1,"codec":"h264"},{"id":2,"streamType":2,"codec":"aac","selected":true}]}]}]}]}}"""

  /** Runs [test] with a model signed in and on the stand-in server's Home. */
  private fun signedIn(test: suspend (AppModel, FakePlayer, MemoryStore) -> Unit) = runBlocking {
    // (its own scope: the model's loops never end by themselves, and this test shouldn't wait for them)
    val scope = CoroutineScope(coroutineContext + Job())
    val store = MemoryStore().apply { set("token", "account-token") }
    val player = FakePlayer()
    val model =
        AppModel(scope, store, Everything, "Test", "Test", "1", player) { PlexAccount(it, web.url("/api/v2")) }
    try {
      model.start()
      withTimeout(5000) { model.browse.first { it.route == Route.Home } }
      test(model, player, store)
    } finally {
      scope.cancel()
    }
  }

  private fun told(what: String) = synchronized(asked) { asked.count { it == what } }

  @Test
  fun `incognito tells Plex nothing about a film, even once switched off, until it is closed`() = signedIn { model, player, store ->
    model.setIncognito(true)
    assertEquals("true", store.get("incognito"))
    val film = MediaItem(ratingKey = "42", type = "movie", title = "A film")
    model.play(film)
    model.playingWith(1, player)
    model.setPlaying(false)
    model.setIncognito(false)
    model.setPlaying(true)
    delay(300)
    // (loaded again, as for other subtitles)
    model.retry()
    model.playingWith(2, player)
    model.closePlayer()
    delay(300)
    assertEquals(0, told("/:/timeline"))
    // The next time it is opened is a time of its own.
    model.play(film)
    model.playingWith(3, player)
    delay(300)
    assertEquals(true, told("/:/timeline") > 0)
    // Switched on partway: nothing more from here, its end included.
    model.setIncognito(true)
    val before = told("/:/timeline")
    model.setPlaying(false)
    model.closePlayer()
    delay(300)
    assertEquals(before, told("/:/timeline"))
  }

  @Test
  fun `incognito is still on the next time the app starts`() {
    val store = MemoryStore().apply { set("incognito", "true") }
    val model = AppModel(CoroutineScope(Job()), store, Everything, "Test", "Test", "1", FakePlayer())
    assertEquals(true, model.incognito.value)
    model.setIncognito(false)
    assertNull(store.get("incognito"))
  }

  @Test
  fun `clearing Continue Watching takes out each of them once`() = signedIn { model, _, _ ->
    reply("/hubs/continueWatching", """{"MediaContainer":{"Hub":[{"title":"Continue Watching","Metadata":[
        {"ratingKey":"42","type":"movie"},{"ratingKey":"43","type":"episode"}]}]}}""")
    model.clearContinueWatching()
    val end = withTimeout(5000) { model.plexClearing.first { it is PlexClearing.Done || it is PlexClearing.Failed } }
    assertEquals(PlexClearing.Done(2), end)
    assertEquals(2, told("/actions/removeFromContinueWatching"))
    assertEquals(0, told("/:/unscrobble"))
    synchronized(replies) { replies["/actions/removeFromContinueWatching"] = MockResponse().setResponseCode(500) }
    model.clearContinueWatching()
    assertEquals(true, withTimeout(5000) { model.plexClearing.first { it is PlexClearing.Failed } } is PlexClearing.Failed)
  }

  private suspend fun AppModel.playingWith(loads: Int, player: FakePlayer) =
      withTimeout(5000) { playing.first { it?.plan != null && player.loads.size == loads } }

  @Test
  fun aFailedLookForTheNextEpisodeLeavesTheEpisodePlaying() = signedIn { model, player, _ ->
    reply("/library/metadata/42", item("episode", ""","grandparentRatingKey":"9""""))
    synchronized(replies) { replies["/library/metadata/9/allLeaves"] = MockResponse().setResponseCode(500) }
    model.play(MediaItem(ratingKey = "42", type = "episode"))
    model.playingWith(1, player)
    withTimeout(5000) { while (synchronized(asked) { "/library/metadata/9/allLeaves" !in asked }) delay(20) }
    delay(200)
    assertNull(model.playing.value?.error)
    assertNull(model.playing.value?.next)
  }

  @Test
  fun aDroppedConnectionIsRetriedOnceWithoutConverting() = signedIn { model, player, _ ->
    model.play(MediaItem(ratingKey = "42", type = "movie"))
    model.playingWith(1, player)
    delay(600) // (a tick of the position, so there is a place to come back to)

    model.onPlayerError("Playback stopped (network).", network = true)
    val again = model.playingWith(2, player)
    assertNull("played as it is, not converted", player.loads[1].conversion)
    assertEquals(60_000L, player.loads[1].startMs)
    assertNull(again?.error)

    // It fails again at the same spot: said, not tried for ever.
    model.onPlayerError("Playback stopped (network).", network = true)
    assertEquals("Playback stopped (network).", model.playing.value?.error)
    assertEquals(2, player.loads.size)

    // "Try again" is the viewer's own say: it gets one more.
    model.retry()
    model.playingWith(3, player)
    model.onPlayerError("Playback stopped (network).", network = true)
    model.playingWith(4, player)
    assertNull(player.loads[3].conversion)
  }

  @Test
  fun anyOtherPlayerErrorStillGoesThroughTheServer() = signedIn { model, player, _ ->
    reply("/video/:/transcode/universal/decision", """{"MediaContainer":{"generalDecisionCode":1001,"transcodeDecisionCode":1001}}""")
    model.play(MediaItem(ratingKey = "42", type = "movie"))
    model.playingWith(1, player)
    model.onPlayerError("Playback stopped (decoder).")
    model.playingWith(2, player)
    assertNotNull(player.loads[1].conversion)
  }

  @Test
  fun thePlaceIsKeptWhenTheServerEndsTheSession() = signedIn { model, player, _ ->
    reply("/:/timeline", """{"MediaContainer":{"terminationText":"Stopped by the owner"}}""")
    model.play(MediaItem(ratingKey = "42", type = "movie"))
    model.playingWith(1, player)
    // The first report goes out a tick after the position is first read; the answer ends the session.
    val ended = withTimeout(15_000) { model.playing.first { it?.error != null } }
    assertEquals("Stopped by the owner", ended?.error)
    delay(1_200) // (more than two ticks: nothing reads the emptied player's 0)
    assertEquals(60_000L, model.playing.value?.positionMs)

    model.retry()
    model.playingWith(2, player)
    assertEquals(60_000L, player.loads[1].startMs)
  }

  @Test
  fun signOutHooksRunWhileStillSignedInAndThePlayerCloses() = signedIn { model, player, store ->
    model.play(MediaItem(ratingKey = "42", type = "movie"))
    model.playingWith(1, player)
    // A room that keeps hold of closing, as a guest's does.
    model.shared =
        object : Shared {
          override val following = true

          override fun play(item: MediaItem, startMs: Long) = true

          override fun setPlaying(playing: Boolean) = true

          override fun seek(positionMs: Long) = true

          override fun close() = true

          override fun placeChanged(environment: app.stormlight.cinema.Environment) {}
        }
    val seen = ArrayList<String?>()
    model.onSignOut { error("a hook that fails") }
    model.onSignOut { seen += model.plexAccountToken() }
    model.signOut()
    assertEquals(listOf<String?>("account-token"), seen)
    assertNull(store.get("token"))
    assertNull(model.playing.value)
    assertEquals(false, player.loaded)
  }

  @Test
  fun plexPhotosShowAmongTheirNeighboursAndFetchMoreOfThem() = signedIn { model, player, _ ->
    fun photo(n: Int, kind: String) =
        """{"ratingKey":"$n","key":"/library/metadata/$n","type":"photo","title":"P$n","librarySectionID":3,
        "Media":[{"Part":[{"id":$n,"key":"/library/parts/$n/1/f.$kind","file":"/p/f$n.$kind"}]}]}"""
    fun page(vararg photos: String) = reply("/library/sections/3/all", """{"MediaContainer":{"totalSize":3,"Metadata":[${photos.joinToString(",")}]}}""")
    page(photo(1, "jpg"), photo(2, "heic"))
    model.openLibrary(app.stormlight.plex.LibrarySection(key = "3", type = "photo", title = "Camera"))
    val grid = withTimeout(15_000) { model.browse.first { it.grid.items.size == 2 } }.grid
    page(photo(3, "png"))
    model.openItem(grid.items[0], grid.items)
    withTimeout(15_000) { while (player.loads.size < 1) delay(5) }
    // A JPEG is fetched as it is, without the sign-in in its address.
    assertEquals("/library/parts/1/1/f.jpg", player.loads[0].url.substringAfter(web.port.toString()))
    assertEquals("tok", player.loads[0].headers["X-Plex-Token"])
    assertEquals(3, model.photos.place.value.count)
    model.photos.step(1)
    withTimeout(15_000) { while (player.loads.size < 2) delay(5) }
    // Not every version can read this kind, so the server makes a JPEG of it.
    assertEquals(true, "/photo/:/transcode" in player.loads[1].url && "tok" !in player.loads[1].url)
    model.photos.step(1)
    withTimeout(15_000) { while (player.loads.size < 3) delay(5) }
    assertEquals("P3", model.playing.value?.item?.title)
    // Plex isn't told of photos as it is of films.
    model.closePlayer()
    assertEquals(false, synchronized(asked) { "/:/timeline" in asked })
  }
}
