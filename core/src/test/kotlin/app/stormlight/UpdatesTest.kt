package app.stormlight

import app.stormlight.update.AppVersion
import app.stormlight.update.Latest
import app.stormlight.update.Releases
import app.stormlight.update.UpdateInstaller
import app.stormlight.update.UpdateKind
import app.stormlight.update.UpdateOffer
import app.stormlight.update.UpdateSource
import app.stormlight.update.UpdateState
import app.stormlight.update.UpdateStep
import app.stormlight.update.Updates
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
  private val bytes = ByteArray(600_000) { (it * 31).toByte() }
  private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  private val folder = Files.createTempDirectory("updates").toFile()
  private val web = MockWebServer()
  private val store = object : Store {
    val values = HashMap<String, String>()
    override fun get(key: String) = values[key]
    override fun set(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
  }
  private var clock = 1_000_000_000_000L
  private var busy = false
  private var obstacle: String? = null
  private var refusal: String? = null
  private val installed = ArrayList<ByteArray>()

  @Volatile private var release = reply("0.3.0")
  @Volatile private var file = { MockResponse().setBody(Buffer().write(bytes)) }

  init {
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse =
          when (request.path) {
            "/latest" -> if (release.isEmpty()) MockResponse().setResponseCode(403) else MockResponse().setBody(release)
            "/download/v0.3.0/StormLight-Phone-0.3.0.apk" -> file()
            else -> MockResponse().setResponseCode(404)
          }
    }
    web.start()
  }

  @Test
  fun aTestBuildAsksForNothing() = runBlocking {
    store.set("update_found", "left from somewhere")
    val scope = CoroutineScope(Dispatchers.Default + Job())
    val updates = Updates(scope, store, "0.2.0", UpdateKind.Phone, installer, UpdateSource.local("http://${web.hostName}:${web.port}"), test = true) { false }
    updates.start()
    updates.check()
    updates.setAutomatic(true)
    updates.update()
    delay(300)
    assertEquals(0, web.requestCount)
    assertTrue(updates.state.value.test)
    assertNull(updates.state.value.offer)
    scope.cancel()
  }

  @After fun close() {
    web.shutdown()
    folder.deleteRecursively()
  }

  private fun reply(version: String, digest: String? = "sha256:$sha", size: Int = bytes.size, more: String = "", state: String = "uploaded") =
      """{"tag_name":"v$version","draft":false$more,"assets":[
        {"name":"StormLight-PC-$version.zip","state":"uploaded","size":5,"digest":"sha256:${"0".repeat(64)}"},
        {"name":"StormLight-Phone-$version.apk","state":"$state","size":$size,"digest":${digest?.let { "\"$it\"" }},
         "browser_download_url":"https://evil.example/x.apk"}]}"""

  private val installer = object : UpdateInstaller {
    override val folder = this@UpdatesTest.folder
    override val after = "It closes."
    override fun obstacle() = this@UpdatesTest.obstacle
    override suspend fun install(file: File, offer: UpdateOffer): String? {
      installed += file.readBytes()
      return refusal
    }
  }

  private fun updating(version: String = "0.2.0", source: UpdateSource = UpdateSource.local("http://${web.hostName}:${web.port}"), test: suspend (Updates) -> Unit) = runBlocking {
    val scope = CoroutineScope(coroutineContext + Job())
    try {
      withTimeout(20_000) { test(Updates(scope, store, version, UpdateKind.Phone, installer, source, Dispatchers.IO, { clock }) { busy }) }
    } finally {
      scope.cancel()
    }
  }

  private suspend fun Updates.until(what: (UpdateState) -> Boolean) = state.first(what)

  private suspend fun Updates.looked(): UpdateState {
    check()
    until { it.step == UpdateStep.Checking }
    return until { it.step == UpdateStep.Idle }
  }

  // ---- Reading a release ----

  @Test fun versionsCompareByNumber() {
    fun v(text: String) = AppVersion.parse(text)!!
    assertTrue(v("0.10.0") > v("0.9.9"))
    assertTrue(v("v1.0.0") > v("0.99.99"))
    assertTrue(v("0.2.1") > v("0.2.0"))
    assertEquals(v("v0.2.0"), v("0.2.0"))
    for (bad in listOf("", "1.2", "1.2.3-beta", "1.2.3.4", "latest", "99999999999.0.0", "../../x")) assertNull(bad, AppVersion.parse(bad))
  }

  @Test fun onlyANewerReleaseIsOffered() {
    val now = AppVersion.parse("0.2.0")!!
    fun read(text: String) = Releases.read(text, UpdateKind.Phone, now)
    assertEquals(UpdateOffer(AppVersion.parse("0.3.0")!!, "StormLight-Phone-0.3.0.apk", bytes.size.toLong(), sha), (read(reply("0.3.0")) as Latest.Newer).offer)
    assertEquals(Latest.UpToDate, read(reply("0.2.0")))
    assertEquals("a downgrade", Latest.UpToDate, read(reply("0.1.9")))
    assertEquals(Latest.UpToDate, read(reply("0.3.0", more = ""","prerelease":true""")))
    assertEquals(Latest.UpToDate, read("""{"message":"Not Found"}"""))
    assertThrows(IOException::class.java) { read("<html>Sign in to the hotel Wi-Fi</html>") }
    assertThrows(IOException::class.java) { read("[]") }
  }

  @Test fun aFileThatCannotBeCheckedIsNotOffered() {
    val now = AppVersion.parse("0.2.0")!!
    for (text in listOf(reply("0.3.0", digest = null), reply("0.3.0", digest = "md5:abc"), reply("0.3.0", digest = "sha256:abc"), reply("0.3.0", size = 0), reply("0.3.0", state = "starter"))) {
      assertTrue(text, Releases.read(text, UpdateKind.Phone, now) is Latest.Unusable)
    }
    assertTrue("no file for this version", Releases.read(reply("0.3.0"), UpdateKind.Quest, now) is Latest.Unusable)
  }

  @Test fun eachVersionTakesItsOwnFile() {
    val v = AppVersion.parse("0.2.0")!!
    assertEquals(
        listOf("StormLight-Setup-0.2.0.exe", "StormLight-Quest-0.2.0.apk", "StormLight-OpenXR-0.2.0.apk", "StormLight-Phone-0.2.0.apk",
            "StormLight-Linux-0.2.0.deb", "StormLight-Linux-0.2.0.pkg.tar.zst", "StormLight-Linux-0.2.0.tar.gz"),
        UpdateKind.entries.map { it.fileName(v) })
    assertEquals(
        "https://github.com/Link1565v2/StormLight-Public/releases/download/v0.2.0/StormLight-Phone-0.2.0.apk",
        UpdateSource.GitHub.file(UpdateOffer(v, UpdateKind.Phone.fileName(v), 1, sha)))
  }

  @Test fun gitHubsFilesComeOnlyFromGitHubAndOnlyOverHttps() {
    val source = UpdateSource.GitHub
    for (host in listOf("github.com", "api.github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")) {
      assertTrue(host, source.allows("https", host))
      assertFalse(host, source.allows("http", host))
    }
    for (host in listOf("evil.example", "github.com.evil.example", "githubusercontent.com.evil.example", "evilgithubusercontent.com", "127.0.0.1")) {
      assertFalse(host, source.allows("https", host))
    }
  }

  // ---- The whole way ----

  @Test fun aNewerVersionIsFoundFetchedCheckedAndInstalled() = updating { updates ->
    updates.start()
    val found = updates.until { it.offer != null }
    assertTrue(found.notice)
    assertNull(found.message)
    updates.update()
    updates.until { it.step == UpdateStep.Installing }
    withTimeout(5_000) { while (installed.isEmpty()) delay(10) }
    assertArrayEquals(bytes, installed.single())
    val request = web.takeRequest()
    assertEquals("StormLight", request.getHeader("User-Agent"))
    assertEquals(setOf("host", "connection", "accept-encoding", "user-agent", "accept"), request.headers.names().map { it.lowercase() }.toSet())
  }

  @Test fun aWrongFileIsRefusedAndThrownAway() = updating { updates ->
    val wrong = bytes.clone().also { it[bytes.size / 2]++ }
    for (body in listOf(wrong, bytes + 1)) {
      file = { MockResponse().setBody(Buffer().write(body)) }
      updates.looked()
      updates.update()
      val end = updates.until { it.message != null && it.step == UpdateStep.Idle }
      assertTrue(end.message, "wasn't the file" in end.message!!)
      assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }
    assertTrue(installed.isEmpty())
  }

  @Test fun aDownloadCutShortIsThrownAway() = updating { updates ->
    file = { MockResponse().setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) }
    updates.looked()
    updates.update()
    val end = updates.until { it.message != null && it.step == UpdateStep.Idle }
    assertNotNull(end.offer)
    assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    assertTrue(installed.isEmpty())
  }

  @Test fun aDownloadSentElsewhereIsStopped() = updating { updates ->
    file = { MockResponse().setResponseCode(302).setHeader("Location", "http://evil.example/StormLight.apk") }
    updates.looked()
    updates.update()
    assertTrue("shouldn't" in updates.until { it.message != null && it.step == UpdateStep.Idle }.message!!)
    assertTrue(installed.isEmpty())
  }

  @Test fun offlineIsQuietUnlessAsked() {
    web.shutdown()
    updating { updates ->
      updates.start()
      delay(500)
      assertEquals(UpdateState("0.2.0", automatic = true, after = "It closes."), updates.state.value)
      assertTrue("reached" in updates.looked().message!!)
    }
  }

  @Test fun rateLimitedIsQuietUnlessAsked() = updating { updates ->
    release = ""
    updates.start()
    withTimeout(5_000) { while (web.requestCount == 0) delay(10) }
    delay(200)
    assertNull(updates.state.value.message)
    assertTrue("too often" in updates.looked().message!!)
  }

  @Test fun itLooksOnceADayAndRemembersWhatItFound() {
    updating { updates ->
      updates.start()
      updates.until { it.offer != null }
    }
    clock += 60 * 60 * 1000
    updating { updates ->
      updates.start()
      assertNotNull("still offered with no new look", updates.state.value.offer)
      delay(200)
      assertEquals(1, web.requestCount)
    }
    clock += 24 * 60 * 60 * 1000
    updating { updates ->
      updates.start()
      withTimeout(5_000) { while (web.requestCount < 2) delay(10) }
    }
    // Once updated, the old offer is gone.
    updating(version = "0.3.0") { updates ->
      updates.start()
      assertNull(updates.state.value.offer)
    }
  }

  @Test fun automaticLooksCanBeSwitchedOff() {
    updating { updates ->
      updates.setAutomatic(false)
      updates.start()
      delay(200)
      assertEquals(0, web.requestCount)
    }
    updating { updates ->
      assertFalse(updates.state.value.automatic)
      assertNotNull("asking still works", updates.looked().offer)
    }
  }

  @Test fun notNowHidesTheNoticeUntilTheNextVersion() {
    updating { updates ->
      updates.looked()
      updates.dismiss()
      assertFalse(updates.state.value.notice)
    }
    updating { updates ->
      assertFalse(updates.looked().notice)
      release = reply("0.4.0")
      assertTrue(updates.looked().notice)
    }
  }

  @Test fun aFinishedDownloadWaitsForTheFilm() = updating { updates ->
    busy = true
    updates.looked()
    updates.update()
    updates.until { it.step == UpdateStep.Ready }
    assertTrue(installed.isEmpty())
    updates.update()
    withTimeout(5_000) { while (installed.isEmpty()) delay(10) }
  }

  @Test fun aFileChangedWhileItWaitedIsRefused() = updating { updates ->
    busy = true
    updates.looked()
    updates.update()
    updates.until { it.step == UpdateStep.Ready }
    folder.listFiles()!!.single().writeBytes(ByteArray(bytes.size))
    updates.update()
    assertTrue("wasn't the file" in updates.until { it.step == UpdateStep.Idle && it.message != null }.message!!)
    assertTrue(installed.isEmpty())
  }

  @Test fun whatStandsInTheWayIsSaidBeforeDownloading() = updating { updates ->
    obstacle = "Allow it first."
    updates.looked()
    updates.update()
    assertEquals("Allow it first.", updates.until { it.message != null }.message)
    assertEquals(1, web.requestCount)
  }

  @Test fun aRefusedInstallSaysWhyAndCanBeTriedAgain() = updating { updates ->
    refusal = "Android said no."
    updates.looked()
    updates.update()
    assertEquals("Android said no.", updates.until { it.step == UpdateStep.Idle && it.message != null }.message)
    assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    updates.update()
    withTimeout(5_000) { while (installed.size < 2) delay(10) }
  }

  @Test fun stoppingADownloadLeavesNothing() = updating { updates ->
    file = { MockResponse().setBody(Buffer().write(bytes)).throttleBody(50_000, 200, java.util.concurrent.TimeUnit.MILLISECONDS) }
    updates.looked()
    updates.update()
    updates.until { it.percent > 0 }
    updates.stop()
    assertEquals(UpdateStep.Idle, updates.state.value.step)
    withTimeout(5_000) { while (folder.list().orEmpty().isNotEmpty()) delay(10) }
    assertTrue(installed.isEmpty())
  }

  @Test fun leftoversAreClearedAtStart() = updating { updates ->
    File(folder, "StormLight-Phone-0.2.0.apk.part").writeText("half")
    updates.start()
    withTimeout(5_000) { while (folder.list().orEmpty().isNotEmpty()) delay(10) }
  }

  @Test fun aTestBuildDoesNotUpdateItself() = updating(version = "0.3.0-dev") { updates ->
    updates.check()
    assertTrue("test build" in updates.state.value.message!!)
    assertEquals(0, web.requestCount)
  }
}
