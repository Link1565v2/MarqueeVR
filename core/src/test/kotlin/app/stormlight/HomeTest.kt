package app.stormlight

import app.stormlight.files.Files
import app.stormlight.files.LocalFiles
import app.stormlight.files.LocalRoot
import app.stormlight.party.RoomMode
import app.stormlight.party.Together
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaItem
import app.stormlight.plex.MediaStream
import app.stormlight.plex.PlexAccount
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Switching between the people of a Plex Home, against a stand-in where each has tokens and libraries of their own. */
class HomeTest {
  private class Someone(val id: Int, val name: String, val pin: String?, val library: String)

  private val sam = Someone(1, "Sam", "1234", "Everything")
  private val kit = Someone(2, "Kit", null, "Cartoons")
  private var people = listOf(sam, kit)
  /** Who the Home's list names, when that isn't everyone with a token. */
  private var listed: List<Someone>? = null
  private val web = MockWebServer()

  /** "path who" for each request; who is null for a token nobody has. */
  private val asked = ArrayList<Pair<String, String?>>()
  private var ended = emptySet<Someone>()
  private var homeStatus = 200

  /** Kept waiting until counted down: a slow reply to [slowPath]. */
  @Volatile private var slowPath: String? = null
  private val slow = CountDownLatch(1)

  private class Memory : Store {
    val map = HashMap<String, String>()

    override fun get(key: String) = map[key]

    override fun set(key: String, value: String?) {
      if (value == null) map.remove(key) else map[key] = value
    }
  }

  private class Screen : Player {
    var loaded: PlaybackPlan? = null
    override val positionMs = 60_000L
    override val durationMs = 600_000L

    override fun load(plan: PlaybackPlan) {
      loaded = plan
    }

    override fun setPlaying(playing: Boolean) {}

    override fun seekTo(positionMs: Long) {}

    override fun stop() {
      loaded = null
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
            val url = request.requestUrl!!
            val path = url.encodedPath
            if (path == "/identity") return ok("""{"MediaContainer":{"machineIdentifier":"m1"}}""")
            if (path.startsWith("/api/v2/pins")) return ok("""{"id":5,"code":"AB12"}""")
            // The two kinds of token are never good at the other place.
            val kind = if (path.startsWith("/api/")) "account" else "server"
            val who = people.find { request.getHeader("X-Plex-Token") == "${it.name}-$kind" && it !in ended }
            synchronized(asked) { asked += path to who?.name }
            who ?: return failed(401, 1001)
            if (path == slowPath) slow.await(10, TimeUnit.SECONDS)
            return when {
              path == "/api/v2/user" -> ok("""{"id":${who.id},"uuid":"u${who.id}","username":"${who.name}","title":"${who.name}"}""")
              path == "/api/v2/home/users" ->
                  if (homeStatus != 200) failed(homeStatus, 0)
                  else ok((listed ?: people).joinToString(",", """{"id":9,"users":[""", "]}") {
                    """{"id":${it.id},"uuid":"u${it.id}","title":"${it.name}","friendlyName":null,"protected":${it.pin != null},"restricted":${it == kit}}"""
                  })
              path.endsWith("/switch") -> {
                val to = people.find { "/u${it.id}/" in path } ?: return failed(404, 0)
                if (to.pin != url.queryParameter("pin")) failed(403, PlexAccount.WRONG_PIN)
                else ok("""{"authToken":"${to.name}-account"}""")
              }
              path == "/api/v2/resources" ->
                  ok("""[{"name":"Home","provides":"server","clientIdentifier":"m1","accessToken":"${who.name}-server","owned":${who == sam},
                  "connections":[{"uri":"${web.url("/").toString().trimEnd('/')}","local":true}]}]""")
              path == "/library/sections" -> ok("""{"MediaContainer":{"Directory":[{"key":"${who.id}","type":"movie","title":"${who.library}"},{"key":"9","type":"movie","title":"More"}]}}""")
              path == "/hubs/promoted" -> ok("""{"MediaContainer":{"Hub":[{"title":"For ${who.name}","Metadata":[{"ratingKey":"42","type":"movie"}]}]}}""")
              path == "/library/metadata/42" ->
                  ok("""{"MediaContainer":{"Metadata":[{"ratingKey":"42","type":"movie","title":"${who.name}'s film","duration":600000,"Media":[{"container":"mkv",
                  "Part":[{"id":7,"key":"/library/parts/7/1/film.mkv","container":"mkv","Stream":[{"id":1,"streamType":1,"codec":"h264"}]}]}]}]}}""")
              else -> ok("""{"MediaContainer":{}}""")
            }
          }
        }
    web.start()
  }

  @After
  fun stop() {
    slow.countDown()
    web.shutdown()
  }

  private fun ok(body: String) = MockResponse().setBody(body)

  private fun failed(status: Int, code: Int) =
      MockResponse().setResponseCode(status).setBody("""{"errors":[{"code":$code,"message":"No","status":$status}]}""")

  private fun run(store: Memory, test: suspend CoroutineScope.(AppModel, Screen) -> Unit) = runBlocking {
    val scope = CoroutineScope(coroutineContext + Job())
    val screen = Screen()
    val model = AppModel(scope, store, Everything, "Test", "Test", "1", screen) { PlexAccount(it, web.url("/api/v2")) }
    try {
      scope.test(model, screen)
    } finally {
      scope.cancel()
    }
  }

  private fun linked(vararg more: Pair<String, String>) = Memory().apply { map += mapOf("token" to "Sam-account", *more) }

  private suspend fun AppModel.until(what: (BrowseState) -> Boolean) = withTimeout(8000) { browse.first(what) }

  private suspend fun AppModel.page(what: (Route.Who) -> Boolean = { !it.busy }) =
      until { (it.route as? Route.Who)?.let(what) == true }.route as Route.Who

  private suspend fun AppModel.homeOf(someone: Someone) = until { s -> s.route == Route.Home && s.hubs.any { it.title == "For ${someone.name}" } }

  private suspend fun AppModel.pick(someone: Someone) = chooseUser(page().people.first { it.name == someone.name })

  private suspend fun AppModel.become(someone: Someone) {
    if (browse.value.route !is Route.Who) whoIsWatching()
    pick(someone)
    someone.pin?.let(::typePin)
    homeOf(someone)
  }

  @Test
  fun `an account with nobody else is never asked`() {
    people = listOf(sam)
    val store = linked()
    run(store) { model, _ ->
      val routes = ArrayList<Route>()
      launch { model.browse.collect { routes += it.route } }
      model.start()
      model.homeOf(sam)
      assertTrue("$routes", routes.none { it is Route.Who })
      assertFalse(model.home.value.shared)
    }
    // The next start doesn't even wait for the list.
    run(store) { model, _ ->
      assertFalse(model.choosing)
      model.start()
      model.homeOf(sam)
    }
  }

  @Test
  fun `a switch takes everything along and leaves nothing behind`() {
    val store = linked("incognito" to "true", "libraries_m1" to "9=0")
    run(store) { model, screen ->
      model.start()
      assertNull("nobody is watching yet, so nobody's sign-in is given out", model.plexAccountToken())
      model.become(sam)
      assertEquals(listOf("Everything"), model.browse.value.sections.map { it.title })
      assertTrue(model.incognito.value)
      assertEquals("Sam-account", model.plexAccountToken())

      model.search("mine")
      model.play(MediaItem(ratingKey = "42", type = "movie"))
      withTimeout(8000) { model.playing.first { it?.plan != null } }
      val hooks = ArrayList<String?>()
      model.onSignOut { hooks += model.plexAccountToken() }
      model.become(kit)

      assertEquals("told while it was still Sam", listOf<String?>("Sam-account"), hooks)
      assertNull(model.playing.value)
      assertNull(screen.loaded)
      val shown = model.browse.value
      assertEquals("", shown.query)
      // (Sam hid "More" and turned incognito on: neither is Kit's doing)
      assertEquals(listOf("Cartoons", "More"), shown.sections.map { it.title })
      assertFalse(model.incognito.value)
      assertEquals("Kit-server", model.server?.token)
      assertEquals("Kit-account", model.plexAccountToken())
      assertEquals("Kit", model.accountName())
      assertEquals("the room announcements stay this account's", "Sam-account", model.deviceToken())
      assertEquals("Kit-server" to false, model.serverAccess("m1"))
      delay(300)
      assertTrue("$asked", synchronized(asked) { asked.none { it.second == null } })
      assertEquals("the main sign-in is kept as it was", "Sam-account", store.get("token"))
      // Back to the main user, whose own choices are still there.
      model.become(sam)
      assertEquals(listOf("Everything"), model.browse.value.sections.map { it.title })
      assertTrue(model.incognito.value)
      model.become(kit)
    }
    // Remembered on this device.
    run(store) { model, _ ->
      model.start()
      model.homeOf(kit)
      assertEquals("Kit", model.home.value.watching?.name)
      // Asked for at the start: nobody until someone is picked, whoever watched last.
      model.setAskAtStart(true)
    }
    run(store) { model, _ ->
      assertEquals(AppModel.NOBODY, model.person)
      model.start()
      model.page()
      assertNull(model.plexAccountToken())
      assertNull(model.serverAccess("m1"))
      model.pickServer(autoConnect = true)
      model.openHome()
      model.whoIsWatching()
      model.page()
      assertNull(model.server)
      model.back()
      // "Always use this user" on the page isn't a way past anyone's PIN: it counts once somebody is let in.
      model.askOnPage(false)
      assertFalse(model.page().ask)
      assertEquals("true", store.get("home_ask_at_start"))
      model.become(sam)
      assertNull(store.get("home_ask_at_start"))
    }
  }

  @Test
  fun `a wrong PIN is said, isn't kept, and lets nobody in`() {
    val store = linked()
    run(store) { model, _ ->
      model.start()
      model.become(kit)
      model.whoIsWatching()
      model.pick(sam)
      assertEquals("Sam", model.page().asking?.name)
      model.typePin("9x99")
      assertEquals(3, model.page().digits)
      model.erasePin()
      assertEquals(2, model.page().digits)
      model.typePin("99")
      val said = model.page { !it.busy && it.error != null }
      assertEquals("That PIN isn't right. Try again.", said.error)
      assertEquals(0, said.digits)
      assertEquals("Kit-account", model.plexAccountToken())
      // Back to the people, and from there to Kit's home.
      model.back()
      assertNull(model.page().asking)
      model.back()
      model.homeOf(kit)
      assertFalse("$store", store.map.values.any { "9999" in it })
      assertFalse(model.browse.value.toString().contains("9999"))
    }
  }

  @Test
  fun `no connection and an ended sign-in are said`() {
    val store = linked()
    run(store) { model, _ ->
      model.start()
      model.become(kit)
      // Kit's sign-in ends: it doesn't fall back to the main user, and the device stays linked.
      ended = setOf(kit)
      model.pickServer(autoConnect = true)
      val page = model.page { !it.busy && it.error != null }
      assertEquals("Kit's sign-in has ended. Choose who's watching again.", page.error)
      assertFalse(page.canLeave)
      assertNull(model.plexAccountToken())
      assertEquals("Sam-account", store.get("token"))
      ended = emptySet()
      model.become(kit)
      // The main one ends too: linked again from the start, and Sam's own things aren't there for whoever does it.
      ended = setOf(sam)
      model.whoIsWatching()
      val out = model.until { (it.route as? Route.SignIn)?.code != null }.route as Route.SignIn
      assertEquals("Your Plex sign-in has ended. Link this device again to carry on.", out.note)
      assertNull(store.get("token"))
      assertNull(store.get("home_user"))
      assertEquals(AppModel.NOBODY, model.person)
    }
    ended = emptySet()
    val other = linked()
    run(other) { model, _ ->
      model.start()
      model.page()
      web.shutdown()
      model.pick(kit)
      assertEquals("No connection. Check your network and try again.", model.page { !it.busy && it.error != null }.error)
      assertTrue(model.choosing)
    }
  }

  @Test
  fun `a slow reply for the last person never reaches the next`() {
    run(linked()) { model, _ ->
      model.start()
      model.become(sam)
      slowPath = "/library/metadata/42"
      model.openItem(MediaItem(ratingKey = "42", type = "movie"))
      model.followOpen("42", 0, true)
      withTimeout(8000) { while (synchronized(asked) { asked.count { it.first == slowPath } } < 2) delay(10) }
      model.become(kit)
      slowPath = null
      slow.countDown()
      delay(500)
      assertNull(model.playing.value)
      assertNull(model.browse.value.detail)
      assertEquals(listOf("For Kit"), model.browse.value.hubs.map { it.title })
    }
  }

  @Test
  fun `someone taken out of the Home has to choose again`() {
    val store = linked()
    run(store) { model, _ ->
      model.start()
      model.become(kit)
    }
    // Their token still works, but the list no longer has them in it.
    listed = listOf(sam, Someone(3, "Pat", null, "Pat's"))
    run(store) { model, _ ->
      model.start()
      val page = model.page { !it.busy && it.error != null }
      assertEquals("Kit isn't in your Plex Home any more.", page.error)
      assertNull(model.server)
    }
  }

  @Test
  fun `own files and rooms are each person's`() {
    val store = linked("room_address" to "sams-friend.example", "room_code" to "ABCDEF", "room_houses" to "")
    run(store) { model, _ ->
      val device =
          object : LocalFiles {
            override val label = "This"

            override fun roots() = emptyList<LocalRoot>()
          }
      model.start()
      model.become(sam)
      val files = Files(this, model, store, device)
      val together = Together(model, this, store, OkHttpClient())
      files.add(app.stormlight.files.FoundServer(app.stormlight.files.ServerKind.Dlna, "NAS", "http://127.0.0.1:1/d.xml"))
      assertEquals(1, files.state.value.servers.size)
      assertEquals("ABCDEF", together.state.value.code6)
      model.become(kit)
      assertEquals(0, files.state.value.servers.size)
      assertEquals("", together.state.value.code6)
      assertEquals(RoomMode.Off, together.state.value.mode)
      // Signing out as Kit doesn't bring Sam's servers back either.
      model.signOut()
      assertEquals(0, files.state.value.servers.size)
      store.set("token", "Sam-account")
      model.whoIsWatching()
      model.become(sam)
      assertEquals(1, files.state.value.servers.size)
      assertEquals("ABCDEF", together.state.value.code6)
      files.close()
    }
  }

  @Test
  fun `a Plex that can't list Homes changes nothing for the account`() {
    homeStatus = 404
    run(linked()) { model, _ ->
      model.start()
      model.homeOf(sam)
      assertEquals("Sam-account", model.plexAccountToken())
      assertEquals("", model.person)
    }
  }

  @Test
  fun `a picture's request carries only the sign-in of the server it is on`() {
    run(linked()) { model, _ ->
      model.start()
      model.become(kit)
      assertEquals(mapOf("X-Plex-Token" to "Kit-server"), model.pictureHeaders(web.url("/photo/x").toString()))
      assertEquals(emptyMap<String, String>(), model.pictureHeaders("https://plex.tv/users/u2/avatar"))
      assertEquals(emptyMap<String, String>(), model.pictureHeaders("https://${web.hostName}:${web.port}/x"))
    }
  }
}
