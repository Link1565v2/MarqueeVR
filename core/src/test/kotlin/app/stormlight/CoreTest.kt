package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Collider
import app.stormlight.cinema.Hand
import app.stormlight.cinema.Snack
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Mesh3
import app.stormlight.cinema.Projection
import app.stormlight.cinema.ScreenPlacement
import app.stormlight.cinema.ScreenMemory
import app.stormlight.cinema.Seat
import app.stormlight.cinema.Stereo
import app.stormlight.cinema.Surface
import app.stormlight.cinema.V3
import app.stormlight.cinema.Venue
import app.stormlight.cinema.VideoFormats
import app.stormlight.cinema.scenery
import app.stormlight.cinema.surround
import app.stormlight.cinema.wrap
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.playback.PlaybackOptions
import app.stormlight.playback.PlaybackPlanner
import app.stormlight.playback.Quality
import app.stormlight.plex.ClientIdentity
import app.stormlight.plex.Media
import app.stormlight.plex.MediaItem
import app.stormlight.plex.MediaStream
import app.stormlight.plex.Part
import app.stormlight.plex.PlexAccount
import app.stormlight.plex.PlexConnection
import app.stormlight.plex.PlexException
import app.stormlight.plex.PlexHttp
import app.stormlight.plex.PlexPin
import app.stormlight.plex.PlexResource
import app.stormlight.plex.PlexServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private object Headset : DeviceCapabilities {
  override val maxAudioChannels = 2

  override fun canOpen(container: String) = container in setOf("mkv", "mp4")

  override fun canDecodeVideo(stream: MediaStream) = stream.codec in setOf("h264", "hevc")

  override fun canDecodeAudio(stream: MediaStream) = stream.codec in setOf("aac", "flac")

  override fun canRenderSubtitle(stream: MediaStream) = stream.codec == "srt"
}

class CoreTest {
  private val web = MockWebServer()
  private val http = PlexHttp(ClientIdentity("client", "Test", "Test", "1"))
  private val planner = PlaybackPlanner(Headset)

  @Before fun start() = web.start()

  @After fun stop() = web.shutdown()

  private fun server() = PlexServer("Home", web.url("/"), "secret", true, http)

  private fun json(body: String) = web.enqueue(MockResponse().setBody(body))

  private fun part(audio: String = "aac", video: String = "h264", subtitle: MediaStream? = null) =
      Part(
          id = 7,
          key = "/library/parts/7/1/film.mkv",
          container = "mkv",
          streams =
              listOfNotNull(
                  MediaStream(id = 1, streamType = 1, codec = video),
                  MediaStream(id = 2, streamType = 2, codec = audio, selected = true),
                  subtitle,
              ),
      )

  private fun film(part: Part) =
      MediaItem(ratingKey = "42", type = "movie", media = listOf(Media(bitrate = 9000, parts = listOf(part))))

  // ---- Plex ----

  @Test
  fun signInWaitsForTheCodeToBeUsed() = runBlocking {
    json("""{"id":5,"code":"AB12","expiresIn":900,"authToken":null}""")
    web.enqueue(MockResponse().setResponseCode(500))
    json("""{"id":5,"code":"AB12","authToken":null}""")
    json("""{"id":5,"code":"AB12","authToken":"tok"}""")
    val account = PlexAccount(http, web.url("/api/v2"))
    val pin = account.createPin()
    assertEquals("AB12", pin.code)
    assertEquals("tok", account.awaitToken(pin, pollMs = 1))
    assertEquals("/api/v2/pins", web.takeRequest().path)
    assertEquals("/api/v2/pins/5", web.takeRequest().path)
  }

  @Test
  fun expiredCodeGivesUp() = runBlocking {
    web.enqueue(MockResponse().setResponseCode(404))
    assertNull(PlexAccount(http, web.url("/")).awaitToken(PlexPin(1, "X"), pollMs = 1))
  }

  @Test
  fun connectChecksIdentityBeforeSendingTheToken() = runBlocking {
    json("""{"MediaContainer":{"machineIdentifier":"m1"}}""")
    val url = web.url("/").toString().trimEnd('/')
    val resource =
        PlexResource("Home", "server", "m1", "tok", true, listOf(PlexConnection(uri = url, local = true)))
    assertEquals("tok", PlexAccount(http).connect(resource, "account").token)
    val request = web.takeRequest()
    assertEquals("/identity", request.path)
    assertNull(request.getHeader("X-Plex-Token"))
  }

  @Test
  fun connectRejectsADifferentServer() {
    json("""{"MediaContainer":{"machineIdentifier":"someone-else"}}""")
    val url = web.url("/").toString().trimEnd('/')
    val resource = PlexResource("Home", "server", "m1", "tok", true, listOf(PlexConnection(uri = url)))
    assertThrows(PlexException::class.java) {
      runBlocking { PlexAccount(http).connect(resource, "account") }
    }
  }

  @Test
  fun localConnectionsBeatRemoteAndRelay() {
    val relay = PlexConnection(uri = "https://relay", relay = true)
    val remote = PlexConnection(uri = "https://remote")
    val local = PlexConnection(uri = "https://local", address = "10.0.0.2", local = true)
    val ranked = PlexAccount.candidates(listOf(relay, remote, local)).sortedBy(PlexAccount::rank)
    // Every https address comes before the plain one, which is there for routers that block plex.direct names.
    assertEquals(
        listOf("https://local", "https://remote", "https://relay", "http://10.0.0.2:32400"),
        ranked.map { it.uri },
    )
  }

  @Test
  fun plainAddressesAreOnlyTriedWhenNoSecureOneIsTheServer() = runBlocking {
    val remote = PlexConnection(uri = "https://remote")
    val local = PlexConnection(uri = "https://local", address = "10.0.0.2", local = true)
    val tried = java.util.Collections.synchronizedList(ArrayList<String>())

    // The remote https address answers: the plain local one is never asked, though it would have ranked first.
    val secure = PlexAccount.reachable(listOf(remote, local)) { tried += it.host; it.host == "remote" || !it.isHttps }
    assertEquals("https://remote", secure?.first?.uri)
    assertEquals(setOf("remote", "local"), tried.toSet())

    // No https address answers: now the plain one is.
    tried.clear()
    val plain = PlexAccount.reachable(listOf(remote, local)) { tried += it.host; !it.isHttps }
    assertEquals("http://10.0.0.2:32400", plain?.first?.uri)
    assertTrue("10.0.0.2" in tried)

    assertNull(PlexAccount.reachable(listOf(remote, local)) { false })
  }

  @Test
  fun theAccountTokenNeverGoesOutUnencrypted() {
    json("""{"MediaContainer":{"machineIdentifier":"m1"}}""")
    val url = web.url("/").toString().trimEnd('/')
    // (no token of the server's own, and only a plain http address)
    val resource = PlexResource("Home", "server", "m1", null, true, listOf(PlexConnection(uri = url, local = true)))
    assertThrows(PlexException::class.java) { runBlocking { PlexAccount(http).connect(resource, "account") } }
    assertEquals(1, web.requestCount)
    assertNull(web.takeRequest().getHeader("X-Plex-Token"))
  }

  @Test
  fun theTokenStaysOnTheHostItWasSentTo() = runBlocking {
    val elsewhere = MockWebServer()
    elsewhere.start()
    // The same machine by its other name: another host, as far as a request can tell.
    val otherName = if (web.hostName == "127.0.0.1") "localhost" else "127.0.0.1"
    web.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://$otherName:${elsewhere.port}/library/sections"))
    elsewhere.enqueue(MockResponse().setBody("{}"))
    web.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/moved"))
    json("{}")

    http.get(web.url("/library/sections"), "secret")
    assertEquals("secret", web.takeRequest().getHeader("X-Plex-Token"))
    val followed = elsewhere.takeRequest()
    assertNull(followed.getHeader("X-Plex-Token"))
    assertEquals("client", followed.getHeader("X-Plex-Client-Identifier"))

    // Sent on within the same host, it keeps its token.
    http.get(web.url("/library/sections"), "secret")
    web.takeRequest()
    assertEquals("secret", web.takeRequest().getHeader("X-Plex-Token"))
    elsewhere.shutdown()
  }

  @Test
  fun addressesFromTheServerStayOnTheServer() {
    val server = server()
    assertEquals("/library/parts/7/1/film.mkv", server.url("/library/parts/7/1/film.mkv").encodedPath)
    // A "path" that would turn the server's address into the sign-in for another host.
    assertThrows(PlexException::class.java) { server.url("@evil.example/library/parts/7") }
    assertThrows(PlexException::class.java) { server.url(".evil.example/library/parts/7") }
    assertThrows(PlexException::class.java) { server.url("0/library/parts/7") } // (another port)
  }

  @Test
  fun aReplyOfTheWrongShapeIsOneKindOfFailure() {
    // An object where text belongs fails differently from broken JSON; both are a PlexException.
    assertThrows(PlexException::class.java) { PlexHttp.decode<PlexResource>("""{"owned":{}}""") }
    assertThrows(PlexException::class.java) { PlexHttp.decode<PlexResource>("""{"owned":""") }
  }

  @Test
  fun parsesMetadataWithMixedFlagStyles() = runBlocking {
    json(
        """{"MediaContainer":{"size":1,"Metadata":[{"ratingKey":"42","type":"episode","title":"Pilot",
        "grandparentTitle":"Show","parentIndex":1,"index":2,"duration":1000,"viewOffset":250,"unknown":{},
        "Marker":[{"type":"intro","startTimeOffset":1,"endTimeOffset":9}],
        "Media":[{"container":"mkv","Part":[{"id":7,"key":"/p","Stream":[
        {"id":1,"streamType":2,"codec":"aac"},{"id":2,"streamType":2,"codec":"dca","selected":1},
        {"id":3,"streamType":3,"codec":"srt","selected":true}]}]}]}]}}""",
    )
    val item = server().item("42")
    assertEquals("Show", item.headline)
    assertEquals("S1 E2 · Pilot", item.subline)
    assertEquals(0.25f, item.progress)
    assertEquals(2L, item.media[0].parts[0].selectedAudio?.id)
    assertEquals(3L, item.media[0].parts[0].selectedSubtitle?.id)
    val request = web.takeRequest()
    assertEquals("secret", request.getHeader("X-Plex-Token"))
    assertFalse("tokens stay out of addresses", "secret" in request.path!!)
  }

  // ---- Playback decisions ----

  @Test
  fun supportedFilePlaysUntouched() = runBlocking {
    val plan = planner.plan(server(), film(part()), 5_000, PlaybackOptions())
    assertNull(plan.conversion)
    assertTrue(plan.url.endsWith("/library/parts/7/1/film.mkv"))
    assertEquals(0, web.requestCount)
  }

  @Test
  fun dolbyAudioIsConvertedButVideoIsCopied() = runBlocking {
    json("""{"MediaContainer":{"generalDecisionCode":1001,"transcodeDecisionCode":1001}}""")
    val plan = planner.plan(server(), film(part(audio = "eac3", video = "hevc")), 90_000, PlaybackOptions())
    assertEquals("unsupported audio (EAC3)", plan.conversion)
    val query = web.takeRequest().requestUrl!!
    assertEquals("1", query.queryParameter("directStream"))
    assertEquals("90", query.queryParameter("offset"))
    assertEquals("none", query.queryParameter("subtitles"))
    assertTrue("h264%2Chevc" in query.queryParameter("X-Plex-Client-Profile-Extra")!!)
    assertTrue("/video/:/transcode/universal/start.m3u8?" in plan.url)
  }

  @Test
  fun refusedConversionExplainsWhy() {
    json("""{"MediaContainer":{"transcodeDecisionCode":4005,"transcodeDecisionText":"No room"}}""")
    val error =
        assertThrows(PlexException::class.java) {
          runBlocking { planner.plan(server(), film(part(audio = "dca")), 0, PlaybackOptions()) }
        }
    assertEquals("No room", error.message)
  }

  @Test
  fun subtitlesLoadSeparatelyOrAreBurnedIn() = runBlocking {
    val file = MediaStream(id = 3, streamType = 3, codec = "srt", key = "/library/streams/3", selected = true)
    assertTrue(
        planner.plan(server(), film(part(subtitle = file)), 0, PlaybackOptions()).subtitleUrl!!
            .endsWith("/library/streams/3"),
    )
    json("""{"MediaContainer":{}}""")
    val image = MediaStream(id = 4, streamType = 3, codec = "pgs", selected = true)
    planner.plan(server(), film(part(subtitle = image)), 0, PlaybackOptions())
    assertEquals("burn", web.takeRequest().requestUrl!!.queryParameter("subtitles"))
  }

  @Test
  fun qualityAndHdrLimits() {
    val hdr = MediaStream(streamType = 1, codec = "hevc", colorTrc = "smpte2084")
    val file = Part(streams = listOf(hdr))
    assertNull(planner.conversionReason(file, "mkv", 50_000, PlaybackOptions()))
    assertEquals(
        "HDR conversion is on",
        planner.conversionReason(file, "mkv", 1, PlaybackOptions(convertHdr = true)),
    )
    assertTrue(planner.conversionReason(file, "mkv", 50_000, PlaybackOptions(Quality.Hd8)) != null)
    assertNull(planner.conversionReason(file, "mkv", 5_000, PlaybackOptions(Quality.Hd8)))
  }

  // ---- Cinema ----

  @Test
  fun detectsFormatsFromFileNames() {
    fun check(name: String, stereo: Stereo, projection: Projection = Projection.Flat) {
      val format = VideoFormats.detect(name)
      assertEquals(name, stereo, format.stereo)
      assertEquals(name, projection, format.projection)
    }
    check("/films/Gravity.2013.3D.HSBS.1080p.mkv", Stereo.SideBySide)
    check("D:\\Films\\Avatar (2009) 3D H-OU.mkv", Stereo.OverUnder)
    check("Dive_VR180_LR.mp4", Stereo.SideBySide, Projection.Dome180)
    check("Skydive VR 360.mp4", Stereo.Mono, Projection.Sphere360)
    check("Chat ou Chien.mkv", Stereo.Mono)
    check("360 (2011).mkv", Stereo.Mono)
    check("/Films 3D SBS/Alien (1979).mkv", Stereo.Mono)
  }

  @Test
  fun stereoPicturesKeepTheirRealShape() {
    val wide = 16f / 9f
    assertEquals(wide, VideoFormats.eyeAspect(1920, 1080, Stereo.SideBySide), 0.01f)
    assertEquals(wide, VideoFormats.eyeAspect(3840, 1080, Stereo.SideBySide), 0.01f)
    assertEquals(wide, VideoFormats.eyeAspect(1920, 1080, Stereo.OverUnder), 0.01f)
    assertEquals(wide, VideoFormats.eyeAspect(1920, 2160, Stereo.OverUnder), 0.01f)
    assertEquals(2.4f, VideoFormats.eyeAspect(1920, 800, Stereo.Mono), 0.01f)
  }

  private val cinemas = Environment.entries.filter { it.hasSeats }

  private val scenes by lazy {
    Environment.entries.filter { it.hasScenery }.associateWith { scenery(it)!!.mesh }
  }

  private val lit by lazy { cinemas.associateWith { scenery(it)!! }
  }

  @Test
  fun screenKeepsItsShape() {
    for (place in cinemas) for (aspect in listOf(1.33f, 1.78f, 2.39f)) {
      val screen = CinemaLayout.screen(CinemaSettings(place, screenScale = 1.1f), aspect)
      assertTrue("$place", screen.y - screen.height / 2 > 0.2f)
      assertEquals(aspect, screen.width / screen.height, 0.01f)
    }
  }

  /** Looks from every seat to points all over the picture and checks that no triangle is in between. */
  @Test
  fun nothingBlocksTheScreen() {
    for (place in cinemas) {
      val mesh = scenes.getValue(place)
      for (seat in Seat.entries) for (aspect in listOf(1.33f, 1.78f, 2.39f)) {
        val settings = CinemaSettings(place, seat)
        val (x, y, z) = CinemaLayout.seat(settings)
        val eye = V3(x, y + CinemaLayout.eyeHeight(settings) - 0.08f, z)
        val screen = CinemaLayout.screen(settings, aspect)
        val fitted = surround(place, screen, lit.getValue(place))
        for (u in listOf(0.01f, 0.25f, 0.5f, 0.75f, 0.99f)) for (v in listOf(0.01f, 0.5f, 0.99f)) {
          val target =
              screen.wrap((u - 0.5f) * screen.width, screen.y + (v - 0.5f) * screen.height, 0.02f)
          val hit = firstHit(mesh, eye, target) ?: firstHit(fitted, eye, target)
          assertNull("$place $seat $aspect at $u $v: $hit", hit)
        }
      }
    }
  }

  /** Anything right behind the film could show through it in places, as flickering triangles. */
  @Test
  fun nothingTouchesTheFilmFromBehind() {
    for (place in cinemas) for (curve in listOf(0f, 0.5f, 1f)) for (scale in listOf(0.4f, 1f, 1.1f)) {
      val settings = CinemaSettings(place, curve = curve, screenScale = scale)
      val screen = CinemaLayout.screen(settings, 1.78f)
      val fitted = surround(place, screen, lit.getValue(place), film = true)
      for (u in listOf(0.03f, 0.27f, 0.5f, 0.77f, 0.97f)) for (v in listOf(0.05f, 0.52f, 0.95f)) {
        val x = (u - 0.5f) * screen.width
        val y = screen.y + (v - 0.5f) * screen.height
        val from = screen.wrap(x, y, 0f)
        val to = screen.wrap(x, y, if (place == Environment.DriveIn) -0.45f else -0.15f)
        val hit = firstHit(scenes.getValue(place), from, to) ?: firstHit(fitted, from, to)
        assertTrue("$place curve $curve size $scale at $u $v: $hit", hit == null || "Mask" in hit)
      }
    }
  }

  /**
   * A web page is flat whatever the screen's curve, with the frame and curtains built round it: nothing of them
   * stands in front of the page, or right behind it.
   */
  @Test
  fun nothingCoversAPageOnACurvedScreen() {
    for (place in cinemas) for (curve in listOf(0f, 0.5f, 1f)) for (scale in listOf(0.4f, 1f, 1.1f)) {
      val settings = CinemaSettings(place, curve = curve, screenScale = scale)
      val page = CinemaLayout.page(settings)
      assertEquals(null, page.radius)
      assertEquals(1.6f, page.width / page.height, 0.001f)
      val fitted = surround(place, page, lit.getValue(place), film = true)
      for (u in listOf(0.03f, 0.27f, 0.5f, 0.77f, 0.97f)) for (v in listOf(0.05f, 0.52f, 0.95f)) {
        val x = (u - 0.5f) * page.width
        val y = page.y + (v - 0.5f) * page.height
        val from = page.wrap(x, y, 0.3f)
        val to = page.wrap(x, y, -0.15f)
        val hit = firstHit(scenes.getValue(place), from, to) ?: firstHit(fitted, from, to)
        assertTrue("$place curve $curve size $scale at $u $v: $hit", hit == null || "Mask" in hit)
      }
    }
  }

  /** The menu and the controls are drawn inside the room, so furniture must stay clear of them. */
  @Test
  fun nothingCoversThePanels() {
    for (place in cinemas) for (seat in Seat.entries) {
      val settings = CinemaSettings(place, seat)
      val (x, y, z) = CinemaLayout.seat(settings)
      val eye = V3(x, y + CinemaLayout.eyeHeight(settings), z)
      for (u in listOf(-1f, -0.5f, 0f, 0.5f, 1f)) for (v in listOf(-1f, 0f, 1f)) {
        val menu = V3(u * 0.975f, CinemaLayout.menuHeight(settings) + v * 0.61f, 1.75f)
        val controls = V3(u * 0.4f, -0.36f + v * 0.23f, 0.66f + v * 0.093f)
        for ((name, at) in listOf("menu" to menu, "controls" to controls)) {
          val hit = firstHit(scenes.getValue(place), eye, eye + at)
          assertNull("$place $seat $name at $u $v: $hit", hit)
        }
      }
    }
  }

  /** From any chair, the menu and the controls turn towards the screen and stay clear too. */
  @Test
  fun nothingCoversThePanelsFromAnyChair() {
    val covered = ArrayList<String>()
    for (place in cinemas) {
      val chairs = Venue.of(place)!!.chairs
      for (chair in chairs.indices step 5) {
        val settings = CinemaSettings(place, chair = chair)
        val floor = CinemaLayout.floor(settings)
        // Only the car the viewer sits in is open.
        val scene = if (place == Environment.DriveIn) scenery(place, chair)!!.mesh else scenes.getValue(place)
        val eye = floor + V3(0f, CinemaLayout.eyeHeight(settings), 0f)
        for (u in listOf(-1f, 0f, 1f)) for (v in listOf(-1f, 0f, 1f)) {
          val menu = V3(u * 0.975f, CinemaLayout.menuHeight(settings) + v * 0.61f, 1.75f)
          val controls = V3(u * 0.4f, -0.36f + v * 0.23f, 0.66f + v * 0.093f)
          for ((name, at) in listOf("menu" to menu, "controls" to controls)) {
            val hit = firstHit(scene, eye, eye + CinemaLayout.turn(settings, at))
            if (hit != null) covered += "$place chair $chair (${floor.x}, ${floor.z}) $name at $u $v: $hit"
          }
        }
      }
    }
    assertTrue(covered.joinToString("\n"), covered.isEmpty())
  }

  @Test
  fun pointingAtAChairPicksIt() {
    for (place in cinemas) {
      val venue = Venue.of(place)!!
      val settings = CinemaSettings(place)
      val eye = CinemaLayout.floor(settings) + V3(0f, 1.2f, 0f)
      for (chair in venue.chairs.indices step 3) {
        if (chair == CinemaLayout.chair(settings)) continue
        val mark = venue.chairs[chair] + V3(0f, venue.chairHeight, 0f)
        val way = (mark - eye).let { it * (1 / it.length()) }
        val picked = CinemaLayout.chairAt(settings, eye, way)
        // Something nearer may be in the way, but never a chair beyond the one pointed at.
        assertNotNull("$place chair $chair", picked)
        val gap = venue.chairs[picked!!] + V3(0f, venue.chairHeight, 0f) - eye
        assertTrue("$place chair $chair picked $picked", gap.length() <= (mark - eye).length() + 0.01f)
      }
      val jumped = CinemaLayout.jumped(settings, venue.chairs.indices.maxBy { venue.chairs[it].x })
      assertTrue("$place faces the screen from the right", CinemaLayout.facing(jumped) < 0f)
      assertEquals(0f, CinemaLayout.facing(settings), 0.001f)
    }
    assertNull(CinemaLayout.chairAt(CinemaSettings(Environment.Void), V3(0f, 1f, 0f), V3(0f, 0f, 1f)))
  }

  /** Hands a hand through a throw: reach to [from], grip, swing to [to] in [seconds], let go. */
  private fun throwFrom(snacks: Snacks, from: V3, to: V3, seconds: Float) {
    snacks.step(listOf(Hand(0, from, false)), 1 / 72f)
    snacks.step(listOf(Hand(0, from, true)), 1 / 72f)
    val frames = (seconds * 72).toInt()
    for (i in 1..frames) snacks.step(listOf(Hand(0, from + (to - from) * (i / frames.toFloat()), true)), 1 / 72f)
    snacks.step(listOf(Hand(0, to, false)), 1 / 72f)
  }

  private fun snacksIn(place: Environment): Pair<Snacks, CinemaSettings> {
    val settings = CinemaSettings(place)
    val snacks = Snacks()
    snacks.tray = Snacks.tray(settings)
    snacks.collider = Collider(scenes.getValue(place))
    snacks.screen = CinemaLayout.screen(settings, 1.78f)
    return snacks to settings
  }

  @Test
  fun aTomatoThrownAtTheScreenSplatsInFrontOfIt() {
    for (place in listOf(Environment.Theatre, Environment.Lounge, Environment.Giant, Environment.Rooftop)) {
      val (snacks, settings) = snacksIn(place)
      val bowl = snacks.tray!!.first.at + V3(0f, 0.08f, 0f)
      val screen = snacks.screen!!
      // Aimed a little high, as people do over a long way.
      val way = (V3(screen.x, screen.y + screen.height * 0.3f, screen.z) - bowl).normalized()
      throwFrom(snacks, bowl, bowl + way * 0.6f + V3(0f, 0.25f, 0f), 0.05f)
      repeat(72 * 4) { snacks.step(emptyList(), 1 / 72f) }
      val splat = snacks.shown().find { it.kind == Snack.Splat }
      assertNotNull("$place: no splat in ${snacks.shown().map { it.kind }}", splat)
      // On the film, just in front of it, wherever it is curved.
      if (screen.radius == null) assertEquals("$place", screen.z - Snacks.SCREEN_GAP, splat!!.at.z, 0.01f)
      assertTrue("$place splat at ${splat!!.at.z}", splat.at.z < screen.z && splat.at.z > screen.z - 0.5f)
    }
  }

  /**
   * A bare hand's overarm throw in the Theatre: up and back behind the head, then forwards for
   * 0.15 s and down to the lap. [grip] and [seen] say what the headset makes of it at each moment,
   * counted from when the hand starts forwards. Returns the splat, if it reached anything.
   */
  private fun overarm(grip: (Float) -> Boolean, seen: (Float) -> Boolean = { true }): Pair<V3?, Float> {
    val (snacks, settings) = snacksIn(Environment.Theatre)
    val bowl = snacks.tray!!.first.at + V3(0f, 0.08f, 0f)
    val head = CinemaLayout.floor(settings) + V3(0f, 1.2f, 0f)
    val screen = snacks.screen!!
    snacks.look = (V3(screen.x, screen.y, screen.z) - head).normalized()
    fun mix(a: V3, b: V3, k: Float) = a + (b - a) * k.coerceIn(0f, 1f)
    val back = head + V3(-0.2f, 0.15f, -0.2f)
    val front = head + V3(-0.1f, 0.1f, 0.4f)
    val lap = head + V3(-0.1f, -0.5f, 0.25f)
    snacks.step(listOf(Hand(0, bowl, false, bare = true, tracked = true)), 1 / 72f)
    var t = -0.5f
    while (t < 0.6f) {
      val at = if (t < 0f) mix(bowl, back, (t + 0.5f) / 0.4f) else if (t < 0.15f) mix(back, front, t / 0.15f) else mix(front, lap, (t - 0.15f) / 0.15f)
      snacks.step(if (seen(t)) listOf(Hand(0, at, grip(t), bare = true, tracked = true)) else emptyList(), 1 / 72f)
      t += 1 / 72f
    }
    repeat(72 * 4) { snacks.step(listOf(Hand(0, lap, false, bare = true, tracked = true)), 1 / 72f) }
    return snacks.shown().find { it.kind == Snack.Splat }?.at to screen.z
  }

  private fun assertReaches(what: String, throwIt: Pair<V3?, Float>) {
    val (splat, screen) = throwIt
    assertTrue("$what: splat at ${splat?.let { "${it.x} ${it.y} ${it.z}" }}, screen at $screen", splat != null && splat.z > screen - 0.6f)
  }

  @Test
  fun aThrowReachesTheScreenHoweverLateTheHandIsSeenToOpen() {
    for (open in listOf(0.1f, 0.15f, 0.2f, 0.28f, 0.4f, 9f)) assertReaches("open at $open", overarm({ it < open }))
  }

  @Test
  fun aBlinkWhileWindingUpDropsNothing() {
    assertReaches("blink", overarm({ it < 0.15f && it !in -0.2f..-0.18f }))
    assertReaches("out of sight behind the head", overarm({ it < 0.15f }, seen = { it !in -0.2f..0.05f }))
    assertReaches("never seen again", overarm({ it < 0.15f }, seen = { it < -0.15f }))
  }

  @Test
  fun aHandLoweredOutOfSightThrowsNothing() {
    val (snacks, _) = snacksIn(Environment.Theatre)
    val bowl = snacks.tray!!.first.at + V3(0f, 0.08f, 0f)
    snacks.look = V3(0f, 0f, 1f)
    fun hand(at: V3, grip: Boolean) = listOf(Hand(0, at, grip, bare = true, tracked = true))
    snacks.step(hand(bowl, false), 1 / 72f)
    for (i in 0..20) snacks.step(hand(bowl + V3(0f, 0.3f * i / 20, 0f), true), 1 / 72f)
    assertEquals(Snack.Tomato, snacks.holding(0))
    for (i in 0..12) snacks.step(hand(bowl + V3(0f, 0.3f - 0.03f * i, -0.01f * i), true), 1 / 72f)
    repeat(300) { snacks.step(emptyList(), 1 / 72f) }
    val at = snacks.shown().filter { it.kind == Snack.Tomato || it.kind == Snack.Splat }.map { (it.at - bowl).length() }
    assertTrue("$at", at.isNotEmpty() && at.all { it < 2.5f })
  }

  @Test
  fun lettingGoOfSomethingGentlyJustDropsIt() {
    val (snacks, _) = snacksIn(Environment.Theatre)
    val bowl = snacks.tray!!.first.at + V3(0f, 0.08f, 0f)
    snacks.look = V3(0f, 0f, 1f)
    fun hand(at: V3, grip: Boolean) = listOf(Hand(0, at, grip, bare = true, tracked = true))
    snacks.step(hand(bowl, false), 1 / 72f)
    for (i in 0..72) snacks.step(hand(bowl + V3(0f, 0.2f, 0.3f) * (i / 72f), true), 1 / 72f)
    assertEquals(Snack.Tomato, snacks.holding(0)) // Carried slowly, it stays in the hand.
    repeat(200) { snacks.step(hand(bowl + V3(0f, 0.2f, 0.3f), false), 1 / 72f) }
    val at = snacks.shown().first { it.kind == Snack.Tomato || it.kind == Snack.Splat }.at
    assertTrue("rolled to ${at.z - bowl.z}", (at - bowl).length() < 2.5f)
  }

  @Test
  fun popcornSettlesOnTheFloorOrSeats() {
    for (place in cinemas) {
      val (snacks, settings) = snacksIn(place)
      val tub = snacks.tray!!.second.at + V3(0f, 0.08f, 0f)
      throwFrom(snacks, tub, tub + V3(0.1f, 0.15f, 0.5f), 0.12f)
      repeat(72 * 8) { snacks.step(emptyList(), 1 / 72f) }
      val pieces = snacks.shown().filter { it.kind == Snack.Popcorn }
      assertTrue("$place: ${pieces.size} pieces", pieces.size >= 5)
      val floor = CinemaLayout.floor(settings).y
      for (piece in pieces) {
        assertTrue("$place popcorn fell through to ${piece.at.y}", piece.at.y > floor - 2f)
        assertTrue("$place popcorn floating at ${piece.at.y}", piece.at.y < floor + 1.5f)
      }
    }
  }

  @Test
  fun thereAreNeverTooManySnacks() {
    val (snacks, _) = snacksIn(Environment.Theatre)
    val tub = snacks.tray!!.second.at + V3(0f, 0.08f, 0f)
    repeat(40) { throwFrom(snacks, tub, tub + V3(0f, 0.2f, 0.4f), 0.1f) }
    val count = snacks.shown().count { it.kind == Snack.Popcorn }
    assertTrue("$count popcorn", count <= Snacks.MAX_POPCORN)
  }

  /** A tracking glitch can make a hand jump metres in a frame: nothing may fly off for ever. */
  @Test
  fun aWildFlickStaysInTheRoom() {
    val (snacks, settings) = snacksIn(Environment.Palace)
    val tub = snacks.tray!!.second.at + V3(0f, 0.08f, 0f)
    snacks.step(listOf(Hand(0, tub, false)), 1 / 72f)
    snacks.step(listOf(Hand(0, tub, true)), 1 / 72f)
    snacks.step(listOf(Hand(0, tub + V3(0f, 3f, 40f), false)), 0.001f)
    repeat(72 * 6) { snacks.step(emptyList(), 1 / 72f) }
    for (piece in snacks.shown().filter { it.kind == Snack.Popcorn }) {
      assertTrue("popcorn at ${piece.at.x} ${piece.at.y} ${piece.at.z}", (piece.at - CinemaLayout.floor(settings)).length() < 40f)
    }
  }

  @Test
  fun aThrownTomatoCanBePickedUpAgain() {
    val (snacks, _) = snacksIn(Environment.Lounge)
    val bowl = snacks.tray!!.first.at + V3(0f, 0.08f, 0f)
    // Dropped gently, so it rolls rather than splats.
    throwFrom(snacks, bowl, bowl + V3(0f, 0f, 0.3f), 0.5f)
    repeat(72 * 5) { snacks.step(emptyList(), 1 / 72f) }
    val lying = snacks.shown().single { it.kind == Snack.Tomato }.at
    throwFrom(snacks, lying, lying + V3(0f, 0.4f, 0f), 0.5f)
    val after = snacks.shown().single { it.kind == Snack.Tomato }.at
    assertTrue("picked up from ${lying.y} to ${after.y}", after.y > lying.y + 0.2f)
  }

  @Test
  fun everyPlaceRemembersItsChair() {
    val memory = ScreenMemory(null)
    val hall = CinemaSettings(Environment.Palace, chair = 40)
    val lounge = memory.change(hall, hall.copy(environment = Environment.Lounge))
    assertEquals(-1, lounge.chair)
    val back = ScreenMemory("$memory").change(lounge, lounge.copy(environment = Environment.Palace))
    assertEquals(40, back.chair)
    // Saves from before chairs could be picked still load.
    assertEquals(-1, ScreenMemory("Void:1.5:0:5:0:0").change(hall, CinemaSettings(Environment.Void)).chair)
  }

  @Test
  fun everyPlaceKeepsItsOwnScreen() {
    val memory = ScreenMemory(null)
    val void = CinemaSettings(Environment.Void, screenScale = 1.7f, yaw = 20f, subtitleScale = 1.5f)
    val room = memory.change(void, void.copy(environment = Environment.Room))
    assertEquals(CinemaSettings(Environment.Room, subtitleScale = 1.5f), room)
    val small = memory.change(room, room.copy(screenScale = 0.5f))
    val restarted = ScreenMemory(memory.toString())
    assertEquals(void, restarted.change(small, small.copy(environment = Environment.Void)))
    assertEquals(small, restarted.change(void, void.copy(environment = Environment.Room)))
    assertEquals(CinemaSettings(Environment.Void, subtitleScale = 1.5f), CinemaLayout.reset(void))
    for (broken in listOf("", "Void", "Void:1:2", "Nowhere:1:2:3:4:5", "Void:a:b:c:d:e")) {
      assertEquals("", ScreenMemory(broken).toString())
    }
  }

  @Test
  fun voidAndPassthroughAreJustAScreen() {
    for (place in listOf(Environment.Void, Environment.Room)) {
      assertFalse(place.hasScenery)
      assertFalse(place.stars)
      assertNull(scenery(place))
    }
  }

  @Test
  fun surroundFitsEverySize() {
    for (place in cinemas) for (aspect in listOf(1.33f, 2.39f)) for (curve in listOf(0f, 1f)) {
      for (scale in listOf(0.4f, 1.1f)) {
        val screen = CinemaLayout.screen(CinemaSettings(place, screenScale = scale, curve = curve), aspect)
        val mesh = surround(place, screen, lit.getValue(place))
        assertTrue("$place", (mesh.positions + mesh.normals).all { it.isFinite() })
        assertTrue("$place", mesh.vertexCount < 20_000)
      }
    }
  }

  private fun firstHit(mesh: Mesh3, from: V3, to: V3): String? {
    val ray = to - from
    fun corner(i: Int) =
        mesh.indices[i].let {
          V3(mesh.positions[it * 3], mesh.positions[it * 3 + 1], mesh.positions[it * 3 + 2])
        }
    for (i in mesh.indices.indices step 3) {
      val a = corner(i)
      val ab = corner(i + 1) - a
      val ac = corner(i + 2) - a
      val p = ray.cross(ac)
      val scale = ab.dot(p)
      if (kotlin.math.abs(scale) < 1e-9f) continue
      val offset = from - a
      val u = offset.dot(p) / scale
      val q = offset.cross(ab)
      val v = ray.dot(q) / scale
      val t = ac.dot(q) / scale
      if (u >= 0 && v >= 0 && u + v <= 1 && t in 0.0f..1.0f) {
        val surface = Surface.entries[mesh.uvs[mesh.indices[i] * 2].toInt()]
        return "$surface ${t * ray.length()} m away"
      }
    }
    return null
  }

  @Test
  fun curveAndDistance() {
    assertNull(CinemaLayout.screen(CinemaSettings(curve = 0f), 1.78f).radius)
    val near = CinemaLayout.screen(CinemaSettings(Environment.Void, distance = 3f), 1.78f)
    val far = CinemaLayout.screen(CinemaSettings(Environment.Void, distance = 9f), 1.78f)
    assertEquals(near.width / near.z, far.width / far.z, 0.001f)
  }

  @Test
  fun freeScreensGoWhereTheyAreAimed() {
    val start = CinemaSettings(Environment.Void)
    for (yaw in listOf(-150f, 0f, 40f)) for (pitch in listOf(-30f, 0f, 70f)) {
      val direction = CinemaLayout.direction(start.copy(yaw = yaw, pitch = pitch))
      assertEquals(pitch > 0, direction.y > 0.01f)
      val aimed = CinemaLayout.aimed(start, direction)
      assertEquals(yaw, aimed.yaw, 0.01f)
      assertEquals(pitch, aimed.pitch, 0.01f)
      // Moving it keeps its size and its distance from the eyes.
      val before = CinemaLayout.screen(start, 1.78f)
      val after = CinemaLayout.screen(aimed, 1.78f)
      fun away(it: ScreenPlacement) = V3(it.x, it.y - 1.2f, it.z).length()
      assertEquals(before.width, after.width, 0.001f)
      assertEquals(away(before), away(after), 0.001f)
    }
    // Cinemas ignore it.
    val hall = CinemaSettings(Environment.Palace)
    assertEquals(
        CinemaLayout.screen(hall, 1.78f),
        CinemaLayout.screen(hall.copy(yaw = 40f, pitch = 20f), 1.78f),
    )
  }

  @Test
  fun freeScreensResizeWithinLimits() {
    val start = CinemaSettings(Environment.Room)
    assertTrue(CinemaLayout.resized(start, 0.1f).screenScale > 1f)
    assertEquals(2f, CinemaLayout.resized(start, 9f).screenScale, 0.001f)
    assertEquals(0.2f, CinemaLayout.resized(start, -9f).screenScale, 0.001f)
  }

  @Test
  fun scenesAreValid() {
    for ((place, mesh) in scenes) {
      println("$place: ${mesh.vertexCount} corners, ${mesh.indices.size / 3} triangles")
      assertEquals(mesh.vertexCount * 3, mesh.normals.size)
      assertEquals(mesh.vertexCount * 2, mesh.uvs.size)
      assertEquals(mesh.vertexCount, mesh.colors.size)
      assertTrue(mesh.indices.all { it in 0 until mesh.vertexCount })
      assertTrue("$place", mesh.positions.all { it.isFinite() })
      for (i in 0 until mesh.vertexCount) {
        val (x, y, z) = List(3) { mesh.normals[i * 3 + it] }
        assertEquals("$place", 1f, x * x + y * y + z * z, 0.01f)
      }
      // Standalone headsets need a limit.
      assertTrue("$place", mesh.indices.size / 3 < 500_000)
    }
  }

  @Test
  fun blocksKeepEveryTriangle() {
    fun corners(mesh: Mesh3) = mesh.indices.map { mesh.positions[it * 3] to mesh.colors[it] }
    for ((place, mesh) in scenes) {
      val blocks = mesh.blocks(6f)
      println("$place: ${blocks.size} blocks")
      assertEquals(mesh.indices.size, blocks.sumOf { it.indices.size })
      val key = compareBy<Pair<Float, Int>>({ it.first }, { it.second })
      assertEquals(
          "$place",
          corners(mesh).sortedWith(key),
          blocks.flatMap(::corners).sortedWith(key),
      )
    }
  }
}
