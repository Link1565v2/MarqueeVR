package app.stormlight.stormamp

import app.stormlight.AppModel
import app.stormlight.Player
import app.stormlight.Store
import app.stormlight.VolumeBoost
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaStream
import app.stormlight.plex.PlexAccount
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** StormAmp's part of the menu against a stand-in StormAmp, with a player that only keeps count. */
class MusicTest {
  private class MemoryStore : Store {
    val map = HashMap<String, String>()

    override fun get(key: String) = map[key]

    override fun set(key: String, value: String?) {
      if (value == null) map.remove(key) else map[key] = value
    }
  }

  private class FakePlayer : Player {
    val loads = ArrayList<PlaybackPlan>()
    var stops = 0
    var going = true
    override var positionMs = 0L
    override val durationMs = 0L

    override fun load(plan: PlaybackPlan) {
      loads += plan
      positionMs = plan.startMs
    }

    override fun setPlaying(playing: Boolean) {
      going = playing
    }

    override fun seekTo(positionMs: Long) {
      this.positionMs = positionMs
    }

    override fun stop() {
      stops++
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

  private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
  private val timelines: MutableList<String> = Collections.synchronizedList(ArrayList())

  private fun track(n: Int, extra: String = "") =
      """{"ratingKey":${1000 + n},"title":"Song $n","artist":"Band","album":"Album","albumKey":"200","artistKey":101,"duration":180000,"track":$n$extra}"""

  /** A stand-in StormAmp: a sign-in, one album of three songs, a playlist with one that can't be played, a book, videos. */
  private fun fakeStormAmp(): HttpServer =
      HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        fun reply(ex: HttpExchange, text: String, status: Int = 200) {
          val body = text.toByteArray()
          ex.sendResponseHeaders(status, body.size.toLong())
          ex.responseBody.use { it.write(body) }
        }
        fun route(path: String, answer: (HttpExchange) -> String) =
            createContext(path) { ex ->
              asked += ex.requestURI.toString()
              if (ex.requestHeaders.getFirst("Cookie") != "ppe_session=good") reply(ex, """{"error":"Please log in"}""", 401)
              else reply(ex, answer(ex))
            }
        createContext("/api/find") { reply(it, """{"app":"StormAmp","web":null}""") }
        createContext("/api/stormlight/signin") { reply(it, """{"cookie":"ppe_session=good; Path=/; HttpOnly"}""") }
        createContext("/api/session") { reply(it, """{"loggedIn":true,"plex":{"id":"plexA"}}""") }
        route("/api/foryou") { """{"mixes":[{"id":"daily1","title":"Daily Mix 1","subtitle":null,"thumb":"/a/b"}]}""" }
        route("/api/playlists") {
          if (it.requestURI.path == "/api/playlists")
              """[{"id":7,"title":"Zed","count":2,"smart":true,"thumb":null},{"id":"p1","title":"Alpha","count":3,"smart":false}]"""
          else """{"playlist":{"id":"p1","title":"Alpha"},"items":[${track(1)},{"ratingKey":"","title":"Elsewhere","extOnly":true},${track(2)}]}"""
        }
        route("/api/browse/album/200") {
          """{"album":{"key":"200","title":"Album","artist":"Band","year":"2021","tracks":3},"tracks":[${track(1)},${track(2)},${track(3)}]}"""
        }
        route("/api/videos/all") {
          // Two pages of one, as StormAmp gives them: thumb says only that there is a picture.
          if (it.requestURI.query.orEmpty().contains("offset=0"))
              """{"ready":true,"missing":0,"total":2,"offset":0,"next":1,"videos":[
              {"ratingKey":"v1","title":"One","artistKey":"101","artist":"Band","duration":60000,"thumb":true,"live":false}]}"""
          else
              """{"ready":true,"missing":0,"total":2,"offset":1,"next":null,"videos":[
              {"ratingKey":"v2","title":"Two","artistKey":"101","artist":"Band","duration":60000,"thumb":false}]}"""
        }
        route("/api/videos/101") {
          """{"videos":[{"ratingKey":"v9","title":"Song 2 (Live)","duration":60000}],"tracks":{"1002":["gone","v9"]}}"""
        }
        route("/api/books/item/b1") {
          """{"id":"b1","title":"Book","at":130.5,"chapters":[],"tracks":[
              {"ratingKey":"abs-0-b1","book":"b1","start":0,"duration":100000,"title":"Part 1"},
              {"ratingKey":"abs-1-b1","book":"b1","start":100,"duration":100000,"title":"Part 2"}]}"""
        }
        route("/api/timeline") {
          timelines += it.requestBody.readBytes().decodeToString() + " X-PPE=" + it.requestHeaders.getFirst("X-PPE")
          "{}"
        }
        route("/api/books/finished/b1") { "{}" }
        start()
      }

  private fun HttpServer.url() = "http://127.0.0.1:${address.port}"

  /** Runs [test] with a StormAmp connected and its first page read. */
  private fun connected(test: suspend (Music, AppModel, FakePlayer, HttpServer) -> Unit) = runBlocking {
    val server = fakeStormAmp()
    val scope = CoroutineScope(coroutineContext + Job())
    try {
      val player = FakePlayer()
      val model = AppModel(scope, MemoryStore(), Everything, "Test", "Test", "1", player) { PlexAccount(it, "http://127.0.0.1:1/api/v2".toHttpUrl()) }
      val link = StormAmpLink(scope, MemoryStore(), { "plex-token" }, { "Sam" }, { "plexA" }, "StormLight test")
      val music = Music(scope, model, link)
      assertFalse(music.state.value.connected)
      server.url().removePrefix("http://").forEach { link.type("$it") }
      link.tryTyped()
      withTimeout(5000) { link.state.first { it.step == StormAmpState.Step.Asking } }
      link.connect()
      withTimeout(5000) { music.state.first { it.connected && it.playlists.isNotEmpty() } }
      music.open()
      test(music, model, player, server)
    } finally {
      scope.cancel()
      server.stop(0)
    }
  }

  @Test
  fun theFirstPageHasMixesAndPlaylistsInOrder() = connected { music, _, _, server ->
    val state = music.state.value
    assertEquals(server.url(), state.address)
    assertEquals(listOf("Daily Mix 1"), state.mixes.map { it.title })
    // The viewer's own before the ones StormAmp fills in, and a number for an id read as text.
    assertEquals(listOf("Alpha" to "p1", "Zed" to "7"), state.playlists.map { it.title to it.id })
    assertTrue(asked.none { it.contains("plex-token") })
  }

  @Test
  fun anAlbumPlaysThroughAndTellsStormAmp() = connected { music, model, player, server ->
    music.go(MusicPage.AlbumOf("200", "Album"))
    val album = withTimeout(5000) { music.state.first { it.album != null } }.album!!
    assertEquals(2021, album.album.year)
    assertTrue(music.state.value.canGoBack)

    music.play(album.tracks, 1, "Album")
    val now = music.state.value.now!!
    assertEquals("Song 2", now.track.title)
    assertEquals(180_000, now.durationMs)
    val plan = player.loads.single()
    assertEquals("${server.url()}/api/stream/1002", plan.url)
    assertEquals(mapOf("Cookie" to "ppe_session=good", "X-PPE" to "1"), plan.headers)
    // Nothing of it is a film: the screen and the player bar are left alone.
    assertNull(model.playing.value)
    assertTrue(music.onScreen)

    // The song ends: the next one; the last one ends: nothing left, and the player is put away.
    model.onEnded()
    assertEquals("Song 3", music.state.value.now?.track?.title)
    assertEquals(2, player.loads.size)
    model.onEnded()
    assertNull(music.state.value.now)
    assertEquals(1, player.stops)
    withTimeout(5000) { while (timelines.count { it.contains("\"stopped\"") } < 2) delay(20) }
    assertTrue(timelines.all { it.endsWith("X-PPE=1") && it.contains("\"device\"") })

    // Back goes to the page before, then says there is no further to go.
    assertTrue(music.back())
    assertFalse(music.back())
  }

  @Test
  fun aSongThatWillNotPlayIsTriedOnceAsMp3() = connected { music, model, player, _ ->
    music.go(MusicPage.PlaylistOf("p1", "Alpha"))
    val list = withTimeout(5000) { music.state.first { it.playlist != null } }.playlist!!
    // The one that isn't in the library is left out of what plays.
    music.play(list.items, 2, "Alpha")
    assertEquals(listOf("Song 1", "Song 2"), music.state.value.now!!.queue.map { it.title })
    assertEquals(1, music.state.value.now!!.index)

    model.onPlayerError("Can't decode")
    assertTrue(player.loads.last().url.endsWith("/api/stream/1002?fmt=mp3&whole=1"))
    assertNull(music.state.value.now?.error)
    model.onPlayerError("Still can't")
    assertNotNull(music.state.value.now?.error)
    assertEquals(2, player.loads.size)

    // Leaving StormAmp's part of the menu leaves it playing; Stop ends it.
    music.leave()
    assertNotNull(music.state.value.now)
    assertFalse(music.back())
    model.showMenu(true)
    assertFalse(music.barMode)
    music.hideMenu()
    assertTrue(music.barMode)
    music.stop()
    assertNull(music.state.value.now)
    assertFalse(music.mediaOn)
  }

  @Test
  fun aSongSwapsForItsVideoAndBack() = connected { music, model, player, server ->
    music.go(MusicPage.AlbumOf("200", "Album"))
    val album = withTimeout(5000) { music.state.first { it.album != null } }.album!!
    music.play(album.tracks, 0, "Album")
    delay(300)
    // Song 1 has no video; nothing is offered, and asking for it does nothing.
    assertNull(music.state.value.now?.video)
    music.watchVideo()
    assertNull(model.playing.value)

    music.next()
    val video = withTimeout(5000) { music.state.first { it.now?.video != null } }.now!!.video!!
    assertEquals("Song 2 (Live)", video.title)
    music.watchVideo()
    assertNull(music.state.value.now)
    assertEquals("${server.url()}/api/video/101/v9", model.playing.value?.plan?.url)

    // Closed: the same song again.
    model.closePlayer()
    assertEquals("Song 2", withTimeout(5000) { music.state.first { it.now != null } }.now!!.track.title)

    // Watched to its end: the song after it.
    withTimeout(5000) { music.state.first { it.now?.video != null } }
    music.watchVideo()
    model.onEnded()
    assertEquals("Song 3", withTimeout(5000) { music.state.first { it.now != null } }.now!!.track.title)

    // The pictures go round.
    // The pictures go round, StormAmp's own first; its page is told what plays.
    assertEquals(Visualiser.StormAmp, music.state.value.visualiser)
    assertEquals("${server.url()}/viz.html", music.vizUrl)
    assertEquals(server.url() to "ppe_session=good", music.vizCookie)
    assertTrue(music.vizScript()!!.startsWith("window.stormViz&&window.stormViz.set({\"rk\":\"1003\",\"title\":\"Song 3\""))
    music.vizTitle("Flow")
    assertEquals("Flow", music.state.value.vizName)
    music.setVisualiser(false)
    assertEquals(Visualiser.Off, music.state.value.visualiser)
    // The menu brings the visualiser back, asks the page for its first page, and shows what the page says.
    music.vizMenu()
    assertEquals(Visualiser.StormAmp, music.state.value.visualiser)
    assertTrue(music.state.value.vizMenuOpen)
    music.vizMessage("something else the page wrote")
    assertEquals(null, music.state.value.vizMenu)
    music.vizMessage(
        "stormviz:0/1:" + """{"ready":true,"has":true,"menu":{"id":"","title":"Visualiser","rows":[
        {"id":"s:bars","label":"Bars","kind":"pick","on":true},
        {"id":"s:flow","label":"Flow","kind":"pick","more":true},
        {"id":"theme","label":"Theme","kind":"more"},
        {"id":"h","label":"Shapes","kind":"heading"},
        {"id":"t:xmas","label":"Christmas","kind":"check","off":true,"note":"Off"}]}}""")
    val rows = music.state.value.vizMenu!!.rows
    assertEquals(listOf("Bars", "Flow", "Theme", "Shapes", "Christmas"), rows.map { it.label })
    assertTrue(rows[0].on && rows[0].picks && !rows[0].more)
    assertTrue(rows[1].picks && rows[1].more)
    assertTrue(rows[2].more && !rows[2].picks)
    assertTrue(rows[3].heading)
    assertTrue(rows[4].ticks && rows[4].off && rows[4].note == "Off")
    assertTrue(music.state.value.vizMenu!!.first)
    // Back from the first page shuts it.
    assertTrue(music.back())
    assertTrue(!music.state.value.vizMenuOpen)
    // A StormAmp whose page has no menu says so.
    music.vizMenu()
    // (an answer in two pieces)
    music.vizMessage("stormviz:0/2:" + """{"ready":true,"has":""")
    music.vizMessage("stormviz:1/2:" + """false,"menu":null}""")
    assertTrue(music.state.value.vizMenuNote!!.contains("doesn't have"))
    music.vizMenuClose()
    // No page to be had (an older StormAmp): the built-in ones, and StormAmp's is passed over.
    music.vizFailed()
    assertEquals(Visualiser.Off, music.state.value.visualiser)
    music.setVisualiser(true)
    assertEquals(Visualiser.Off, music.state.value.visualiser)
  }

  @Test
  fun aBookCarriesOnWhereItWasLeft() = connected { music, _, player, server ->
    music.go(MusicPage.BookOf("b1", "Book"))
    val book = withTimeout(5000) { music.state.first { it.book != null } }.book!!
    music.playBook(book)
    assertEquals("${server.url()}/api/stream/abs-1-b1", player.loads.single().url)
    assertEquals(30_500, player.loads.single().startMs)
    assertEquals("Part 2", music.state.value.now?.track?.title)
  }

  @Test
  fun aVideoGoesOnTheScreenAsAFilmAndTheNextFollows() = connected { music, model, player, server ->
    music.tab(MusicPage.Videos)
    val videos = withTimeout(5000) { music.state.first { it.videos?.size == 2 } }.videos!!
    music.go(MusicPage.AlbumOf("200", "Album"))
    val album = withTimeout(5000) { music.state.first { it.album != null } }.album!!
    music.play(album.tracks, 0, "Album")

    music.playVideo(videos[0], videos)
    // The song gives way to it.
    assertNull(music.state.value.now)
    val film = model.playing.value!!
    assertEquals("One", film.item.title)
    assertEquals("Two", film.next?.title)
    assertEquals("${server.url()}/api/video/101/v1", film.plan?.url)
    assertEquals("ppe_session=good", film.plan?.headers?.get("Cookie"))
    assertFalse(music.onScreen)

    model.onEnded()
    assertEquals("Two", model.playing.value?.item?.title)
    assertNull(model.playing.value?.next)
    model.onEnded()
    assertNull(model.playing.value)
    // (the song, and the two videos)
    assertEquals(3, player.loads.size)
    // Nothing of Plex's was told about any of it.
    assertTrue(asked.none { it.contains("timeline") && it.contains("v1") })
  }
}
