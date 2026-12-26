package app.stormlight

import app.stormlight.files.DavSource
import app.stormlight.files.DlnaSource
import app.stormlight.files.FileException
import app.stormlight.files.FileGate
import app.stormlight.files.FileNames
import app.stormlight.files.FileServer
import app.stormlight.files.FileSource
import app.stormlight.files.FindServers
import app.stormlight.files.FtpList
import app.stormlight.files.FtpSource
import app.stormlight.files.LocalSource
import app.stormlight.files.ServerKind
import app.stormlight.files.SmbSource
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Each kind of place files can come from, against a stand-in for it on this PC. */
class FileSourceTest {
  private val folder = File.createTempFile("files", "").let { it.delete(); it.mkdirs(); it.canonicalFile }
  private val film = ByteArray(3_000_000) { (it * 31 + it / 7919).toByte() }
  private val closing = ArrayList<AutoCloseable>()

  @Before
  fun files() {
    File(folder, "Film 10.mkv").writeBytes(film)
    File(folder, "Film 2.mkv").writeText("two")
    File(folder, "hidden.mkv").writeText("not shown")
    File(folder, "locked.mkv").writeText("not opened")
    File(folder, "Shows & Séries").mkdirs()
    File(folder, "Shows & Séries/Show S01E01 #1 100%.mkv").writeText("one")
  }

  @After
  fun tidy() {
    closing.reversed().forEach { runCatching { it.close() } }
    folder.deleteRecursively()
  }

  private fun <T : AutoCloseable> T.later() = also { closing += it }

  private fun problem(what: () -> Unit): String {
    try {
      what()
    } catch (e: FileException) {
      return e.message!!
    }
    fail("It should have failed.")
    return ""
  }

  private fun FileSource.readAll(path: String): ByteArray =
      open(path).use { file ->
        val all = ByteArray(file.size.toInt())
        var at = 0
        while (at < all.size) {
          val count = file.read(at.toLong(), all, at, minOf(all.size - at, 700_001))
          check(count > 0)
          at += count
        }
        assertEquals(-1, file.read(file.size, ByteArray(10), 0, 10))
        all
      }

  /** Reads from the middle, then from before that, as seeking in a film does. */
  private fun FileSource.jumps(path: String) =
      open(path).use { file ->
        for (from in listOf(2_000_000, 5, 2_999_990)) {
          val piece = ByteArray(1000)
          val count = file.read(from.toLong(), piece, 0, piece.size)
          assertTrue(count > 0)
          assertArrayEquals(film.copyOfRange(from, from + count), piece.copyOf(count))
        }
      }

  // ---- SMB ----

  private fun smb(server: FakeSmb, user: String = "sam", password: String = "s3cret!", folder: String = "") =
      SmbSource(FileServer(kind = ServerKind.Smb, name = "NAS", address = "127.0.0.1:${server.port}", user = user, password = password, folder = folder)).later()

  @Test
  fun aShareIsListedAndRead() {
    val server = FakeSmb(folder).later()
    val source = smb(server)
    assertEquals(listOf("Films"), source.list("").map { it.name })
    val files = source.list("Films")
    assertEquals(setOf("Film 10.mkv", "Film 2.mkv", "locked.mkv", "Shows & Séries"), files.map { it.name }.toSet())
    val ten = files.first { it.name == "Film 10.mkv" }
    assertEquals(film.size.toLong(), ten.size)
    assertEquals(File(folder, "Film 10.mkv").lastModified() / 1000, ten.modified / 1000)
    assertTrue(files.first { it.name.startsWith("Shows") }.folder)
    assertEquals("Films/Shows & Séries/Show S01E01 #1 100%.mkv", source.list("Films/Shows & Séries").single().path)
    assertArrayEquals(film, source.readAll(ten.path))
    source.jumps(ten.path)
    assertEquals(emptyList<String>(), server.refused.toList())
  }

  @Test
  fun aFolderToStartInCanBeSetEitherWay() {
    val server = FakeSmb(folder).later()
    assertEquals("Show S01E01 #1 100%.mkv", smb(server, folder = "\\Films\\Shows & Séries\\").list("").single().path)
    val typed = FileServer(address = "smb://nas/Films/Shows/", folder = "")
    assertEquals("nas" to 445, typed.hostAndPort(445))
    assertEquals("Films/Shows", typed.start)
    assertEquals("nas" to 445, FileServer(address = "\\\\nas\\Films").hostAndPort(445))
  }

  @Test
  fun aBigShareIsListedWhole() {
    val many = File(folder, "Many").apply { mkdirs() }
    repeat(1500) { File(many, "A film with quite a long name, number $it.mkv").createNewFile() }
    val source = smb(FakeSmb(folder).later())
    assertEquals(1500, source.list("Films/Many").map { it.name }.toSet().size)
  }

  @Test
  fun aWrongPasswordAndAMissingServerAreSaidPlainly() {
    val server = FakeSmb(folder).later()
    val wrong = problem { smb(server, password = "wr0ng-one").list("") }
    assertEquals("NAS didn't accept that name and password.", wrong)
    assertTrue(problem { smb(server, user = "", password = "").list("") }.startsWith("NAS doesn't let guests in"))
    assertEquals("NAS has no share by that name.", problem { smb(server, folder = "Nothing").list("") })
    assertEquals("That isn't on NAS any more.", problem { smb(server).open("Films/gone.mkv") })
    assertEquals("sam isn't allowed to open that on NAS.", problem { smb(server).open("Films/locked.mkv") })
    server.close()
    assertTrue(problem { smb(server).list("") }.startsWith("NAS can't be reached. Nothing answered there."))
  }

  @Test
  fun guestsAreLetInWhereTheyMayBe() {
    val source = smb(FakeSmb(folder, guests = true).later(), user = "", password = "")
    assertEquals(listOf("Films"), source.list("").map { it.name })
    assertArrayEquals(film, source.readAll("Films/Film 10.mkv"))
  }

  @Test
  fun aDroppedConnectionIsMadeAgain() {
    val server = FakeSmb(folder).later()
    val source = smb(server)
    source.list("Films")
    server.hangUp()
    assertEquals(4, source.list("Films").size)
    assertEquals(2, server.connections.get())
  }

  // ---- The way to the players ----

  private val web = OkHttpClient()

  private fun ask(url: String, range: String? = null) =
      web.newCall(Request.Builder().url(url).apply { if (range != null) header("Range", range) }.build()).execute()

  @Test
  fun theGateServesAnyPartOfAFile() {
    val gate = FileGate().later()
    val url = gate.offer(smb(FakeSmb(folder).later()), "Films/Film 10.mkv", "Film 10.mkv")
    assertTrue(url, Regex("http://127\\.0\\.0\\.1:\\d+/[0-9a-f]{32}/Film%2010\\.mkv").matches(url))
    ask(url).use {
      assertEquals(200, it.code)
      assertArrayEquals(film, it.body!!.bytes())
    }
    ask(url, "bytes=2500000-").use {
      assertEquals(206, it.code)
      assertEquals("bytes 2500000-2999999/3000000", it.header("Content-Range"))
      assertArrayEquals(film.copyOfRange(2_500_000, 3_000_000), it.body!!.bytes())
    }
    ask(url, "bytes=10-19").use { assertArrayEquals(film.copyOfRange(10, 20), it.body!!.bytes()) }
    ask(url, "bytes=-5").use { assertArrayEquals(film.copyOfRange(2_999_995, 3_000_000), it.body!!.bytes()) }
    ask(url, "bytes=3000000-").use { assertEquals(416, it.code) }
    ask(url.replace(Regex("/[0-9a-f]{32}/"), "/" + "0".repeat(32) + "/")).use { assertEquals(404, it.code) }
    gate.clear()
    ask(url).use { assertEquals(404, it.code) }
  }

  @Test
  fun theGateCarriesOnOverADroppedConnection() {
    val server = FakeSmb(folder).later()
    val gate = FileGate().later()
    File(folder, "Long.mkv").writeBytes(ByteArray(24_000_000) { (it / 1000).toByte() })
    val url = gate.offer(smb(server), "Films/Long.mkv", "Long.mkv")
    ask(url).use { response ->
      val from = response.body!!.byteStream()
      val first = from.readNBytes(500_000)
      server.hangUp()
      val all = first + from.readBytes()
      assertArrayEquals(File(folder, "Long.mkv").readBytes(), all)
      assertNull(gate.failure)
    }
    server.close()
    ask(url).use { assertEquals(502, it.code) }
    assertTrue(gate.failure!!.startsWith("NAS can't be reached."))
  }

  // ---- This device ----

  @Test
  fun aFolderOnThisDeviceIsListedAndRead() {
    val source = LocalSource()
    val files = source.list(folder.path)
    assertEquals(5, files.size)
    val ten = files.first { it.name == "Film 10.mkv" }
    assertEquals(File(folder, "Film 10.mkv").path, ten.path)
    assertEquals(film.size.toLong(), ten.size)
    source.jumps(ten.path)
    assertTrue(problem { source.list(File(folder, "gone").path) }.startsWith("That folder isn't there any more."))
  }

  // ---- WebDAV ----

  private fun dav(password: String = "s3cret!", user: String = "sam", types: String = "Basic realm=\"dav\""): Pair<DavSource, MockWebServer> {
    val web = MockWebServer()
    web.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.getHeader("Authorization") != okhttp3.Credentials.basic("sam", "s3cret!")) {
              return MockResponse().setResponseCode(401).setHeader("WWW-Authenticate", types)
            }
            if (request.method == "PROPFIND") {
              return MockResponse().setResponseCode(207).setBody(
                  """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">
                  <D:response><D:href>/dav/Films/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
                  <D:response><D:href>http://other.example/dav/Films/A%20%26%20B+C.mkv</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>3000000</D:getcontentlength><D:getlastmodified>Fri, 02 Jan 2026 03:04:05 GMT</D:getlastmodified></D:prop></D:propstat></D:response>
                  <D:response><D:href>/dav/Films/Shows/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response></D:multistatus>""")
            }
            val from = request.getHeader("Range")!!.removePrefix("bytes=").removeSuffix("-").toInt()
            return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-2999999/3000000")
                .setBody(Buffer().write(film, from, film.size - from))
          }
        }
    web.start(InetAddress.getByName("127.0.0.1"), 0)
    closing += AutoCloseable { web.shutdown() }
    return DavSource(FileServer(kind = ServerKind.Dav, name = "Web", address = web.url("/dav").toString(), user = user, password = password)) to web
  }

  @Test
  fun aWebFolderIsListedAndRead() {
    val (source, web) = dav()
    val files = source.list("Films")
    assertEquals(listOf("A & B+C.mkv", "Shows"), files.map { it.name })
    assertEquals(listOf(false, true), files.map { it.folder })
    assertEquals(1767323045000, files[0].modified)
    val asked = web.takeRequest()
    assertEquals("PROPFIND", asked.method)
    assertEquals("/dav/Films/", asked.path)
    source.jumps(files[0].path)
    // Always the server the viewer gave, whatever address its list names.
    assertEquals("/dav/Films/A%20&%20B+C.mkv", web.takeRequest().path)
    assertEquals("Web didn't accept that name and password.", problem { dav(password = "no").first.list("") })
    assertTrue(problem { dav(user = "").first.list("") }.startsWith("Web needs a name and password."))
    assertTrue(problem { dav(password = "no", types = "Digest realm=x").first.list("") }.contains("a kind of sign-in"))
  }

  // ---- DLNA ----

  @Test
  fun aMediaServerIsListed() {
    val web = MockWebServer()
    web.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse =
              if (request.method == "GET") MockResponse().setBody(DESCRIPTION)
              else {
                val body = request.body.readUtf8()
                val id = body.substringAfter("<ObjectID>").substringBefore("<")
                val from = body.substringAfter("<StartingIndex>").substringBefore("<").toInt()
                MockResponse().setBody(browse(id, from))
              }
        }
    web.start(InetAddress.getByName("127.0.0.1"), 0)
    closing += AutoCloseable { web.shutdown() }
    val source = DlnaSource(FileServer(kind = ServerKind.Dlna, name = "TV", address = web.url("/desc.xml").toString()))
    val top = source.list("")
    // Two pages of one each.
    assertEquals(listOf("Films & more", "Beach.mp4", "Sunset.jpg"), top.map { it.name })
    assertEquals("64$1", top[0].path)
    assertEquals(web.url("/media/7.mp4?x=1&y=2").toString(), top[1].url)
    assertEquals(3_723_500L, top[1].durationMs)
    // Of a photo, the biggest form.
    assertEquals(web.url("/8.jpg").toString(), top[2].url)
    assertEquals("/ctl/ContentDir", web.run { takeRequest(); takeRequest() }.path)
  }

  private fun browse(id: String, from: Int): String {
    val list =
        if (from == 0) """<container id="64$1" parentID="0"><dc:title>Films &amp; more</dc:title></container>"""
        else """<item id="7" parentID="0"><dc:title>Beach</dc:title><res protocolInfo="http-get:*:image/jpeg:*">/7.jpg</res><res protocolInfo="http-get:*:video/mp4:*" size="12" duration="1:02:03.500">/media/7.mp4?x=1&amp;y=2</res></item><item id="8" parentID="0"><dc:title>Sunset</dc:title><res protocolInfo="http-get:*:image/jpeg:*" resolution="160x120">/8s.jpg</res><res protocolInfo="http-get:*:image/jpeg:*" resolution="4000x3000">/8.jpg</res></item>"""
    val didl =
        """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/">$list</DIDL-Lite>"""
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    check(id == "0")
    return """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>$didl</Result><NumberReturned>1</NumberReturned><TotalMatches>2</TotalMatches></u:BrowseResponse></s:Body></s:Envelope>"""
  }

  // ---- FTP ----

  /** Just enough of an FTP server: one folder and one film, for sam. */
  private fun ftp(exact: Boolean, asked: MutableList<String>): Int {
    val local = InetAddress.getByName("127.0.0.1")
    val control = ServerSocket(0, 50, local).later()
    thread(isDaemon = true) {
      while (true) {
        val line = runCatching { control.accept() }.getOrNull() ?: break
        thread(isDaemon = true) {
          runCatching {
            line.use {
              val out = line.getOutputStream()
              fun say(text: String) = out.write("$text\r\n".toByteArray())
              say("220-Hello\r\n220 there")
              var data: ServerSocket? = null
              var from = 0
              for (command in line.getInputStream().bufferedReader().lineSequence()) {
                asked += command
                when (command.substringBefore(' ')) {
                  "USER" -> say("331 Password?")
                  "PASS" -> say(if (command == "PASS s3cret!") "230 In" else "530 No")
                  "TYPE", "CWD" -> say("200 Fine")
                  "SIZE" -> say("213 ${film.size}")
                  "REST" -> { from = command.substringAfter(' ').toInt(); say("350 From there") }
                  "EPSV" -> if (exact) { data = ServerSocket(0, 5, local); say("229 Go (|||${data.localPort}|)") } else say("500 What?")
                  // (an address elsewhere, which must not be believed)
                  "PASV" -> { data = ServerSocket(0, 5, local); data.localPort.let { say("227 Go (10,9,8,7,${it / 256},${it % 256})") } }
                  "MLSD", "LIST" ->
                      if (command == "MLSD" && !exact) say("500 What?")
                      else {
                        say("150 Here")
                        data!!.accept().use { it.getOutputStream().write((if (exact) EXACT else LISTED).toByteArray()) }
                        say("226 Done")
                      }
                  "RETR" -> { say("150 Here"); data!!.accept().use { it.getOutputStream().write(film, from, film.size - from) } }
                  else -> say("500 What?")
                }
              }
            }
          }
        }
      }
    }
    return control.localPort
  }

  @Test
  fun anFtpServerIsListedAndRead() {
    for (exact in listOf(true, false)) {
      val asked = Collections.synchronizedList(ArrayList<String>())
      val port = ftp(exact, asked)
      val source = FtpSource(FileServer(kind = ServerKind.Ftp, name = "Box", address = "ftp://127.0.0.1:$port/pub", user = "sam", password = "s3cret!"))
      val files = source.list("Films")
      assertEquals(listOf("Séries", "Film 10.mkv"), files.map { it.name })
      assertEquals(listOf(true, false), files.map { it.folder })
      assertEquals("Films/Film 10.mkv", files[1].path)
      assertEquals(3_000_000L, files[1].size)
      assertTrue("CWD /pub/Films" in asked)
      source.jumps(files[1].path)
      assertTrue(asked.none { it.substringBefore(' ') in setOf("STOR", "DELE", "RNFR", "MKD", "RMD", "APPE") })
      val wrong = FtpSource(FileServer(kind = ServerKind.Ftp, name = "Box", address = "127.0.0.1:$port", user = "sam", password = "no"))
      assertEquals("Box didn't accept that name and password.", problem { wrong.list("") })
    }
  }

  @Test
  fun ftpListsAreReadAsServersWriteThem() {
    val now = 1767323045000 // 2 January 2026
    val unix = FtpList.text("-rw-r--r--   1 owner group  1234567 Dec 30 13:45 A film  (2025).mkv", now)!!
    assertEquals("A film  (2025).mkv", unix.name)
    assertEquals(1234567L, unix.size)
    assertEquals(1767102300000, unix.modified)
    assertNull(FtpList.text("total 12"))
    val windows = FtpList.text("01-02-26  03:04PM       <DIR>          My Films")!!
    assertTrue(windows.folder)
    assertEquals("My Films", windows.name)
  }

  // ---- Names ----

  @Test
  fun namesSortAsPeopleCount() {
    val sorted = listOf("part 10", "Part 2", "part 02", "alpha", "Part 1", "part").sortedWith(FileNames.natural)
    assertEquals(listOf("alpha", "part", "Part 1", "Part 2", "part 02", "part 10"), sorted)
  }

  @Test
  fun subtitlesAreMatchedAndNamed() {
    val video = "Film (2020).mkv"
    assertTrue(FileNames.belongs("film (2020).srt", video))
    assertTrue(FileNames.belongs("Film (2020).en.forced.srt", video))
    assertFalse(FileNames.belongs("Film (2020)b.srt", video))
    assertFalse(FileNames.belongs("Film.srt", video))
    assertEquals("Subtitles · file", FileNames.subtitleLabel("Film (2020).srt", video))
    assertEquals("English (forced) · file", FileNames.subtitleLabel("Film (2020).en.forced.srt", video))
    assertEquals("German · file", FileNames.subtitleLabel("Film (2020).ger.srt", video))
    assertEquals("French · file", FileNames.subtitleLabel("2_French.srt", video))
    assertTrue(FileNames.sameShow("Show.S01E01.mkv", "show s01e02 title.mkv"))
    assertFalse(FileNames.sameShow("Show S01E01.mkv", "Other S01E02.mkv"))
    assertFalse(FileNames.sameShow("Film 1.mkv", "Film 2.mkv"))
  }

  @Test
  fun passwordsStayOutOfText() {
    val server = FileServer(address = "nas", user = "sam", password = "s3cret!")
    assertFalse("s3cret!" in "$server")
    assertFalse("s3cret!" in "${app.stormlight.files.ServerForm(server, true)}")
    assertEquals(listOf(server), FileServer.read(FileServer.write(listOf(server))))
  }

  @Test
  fun answersToTheLookRoundAreRead() {
    assertEquals("http://10.0.0.5:8200/desc.xml", FindServers.location("HTTP/1.1 200 OK\r\nST: x\r\nLocation: http://10.0.0.5:8200/desc.xml\r\n\r\n"))
    assertEquals(50, FindServers.nameQuestion().size)
    fun name(text: String, kind: Int, flags: Int) = text.padEnd(15).toByteArray() + byteArrayOf(kind.toByte(), flags.toByte(), 0)
    val answer = ByteArray(56) + byteArrayOf(2) + name("WORKGROUP", 0, 0x84) + name("TOWER", 0, 4)
    assertEquals("TOWER", FindServers.nameIn(answer))
    assertNull(FindServers.nameIn(ByteArray(10)))
  }

  private companion object {
    const val EXACT =
        "type=cdir;modify=20260102030405; .\r\ntype=dir;modify=20260102030405; Séries\r\ntype=file;size=3000000;modify=20260102030405; Film 10.mkv\r\n"
    const val LISTED =
        "total 2\r\ndrwxr-xr-x 2 a b 4096 Jan 02 2025 Séries\r\n-rw-r--r-- 1 a b 3000000 Jan 02 2025 Film 10.mkv\r\n"
    const val DESCRIPTION =
        """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><friendlyName>TV</friendlyName><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/ctl/ConnMgr</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType><controlURL>/ctl/ContentDir</controlURL></service></serviceList></device></root>"""
  }
}
