package app.stormlight.stormamp

import app.stormlight.Store
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class StormAmpLinkTest {
  private class MemoryStore : Store {
    val map = HashMap<String, String>()

    override fun get(key: String) = map[key]

    override fun set(key: String, value: String?) {
      if (value == null) map.remove(key) else map[key] = value
    }
  }

  /** A stand-in StormAmp for Plex server [plexId]: /api/find, a sign-in that records what it was sent, /api/session. */
  private fun fakeStormAmp(plexId: String, sent: MutableList<String>): HttpServer =
      HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        fun reply(ex: com.sun.net.httpserver.HttpExchange, text: String) {
          val body = text.toByteArray()
          ex.sendResponseHeaders(200, body.size.toLong())
          ex.responseBody.use { it.write(body) }
        }
        createContext("/api/find") { reply(it, """{"app":"StormAmp","web":null}""") }
        createContext("/api/stormlight/signin") { ex ->
          sent += ex.requestBody.readBytes().decodeToString() + " X-PPE=" + ex.requestHeaders.getFirst("X-PPE")
          reply(ex, """{"loggedIn":true,"cookie":"ppe_session=$plexId-cookie; Path=/; HttpOnly"}""")
        }
        createContext("/api/session") { ex ->
          val signedIn = ex.requestHeaders.getFirst("Cookie") == "ppe_session=$plexId-cookie"
          reply(ex, """{"loggedIn":$signedIn,"plex":{"id":${if (signedIn) "\"$plexId\"" else "null"}}}""")
        }
        createContext("/api/logout") { reply(it, "{}") }
        start()
      }

  private fun HttpServer.url() = "http://127.0.0.1:${address.port}"

  private suspend fun StormAmpLink.typeAndAsk(address: String) {
    repeat(state.value.typed.length) { erase() }
    address.removePrefix("http://").forEach { type("$it") }
    tryTyped()
    withTimeout(5000) { state.first { it.step == StormAmpState.Step.Asking } }
  }

  private suspend fun StormAmpLink.connected(address: String) =
      withTimeout(5000) { state.first { s -> s.connections.any { it.address == address } } }

  @Test
  fun asksOnceForEachStormAmpAndOpensTheOneForThePlexServerOpen() = runBlocking {
    val sentA = mutableListOf<String>()
    val sentB = mutableListOf<String>()
    val a = fakeStormAmp("plexA", sentA)
    val b = fakeStormAmp("plexB", sentB)
    val store = MemoryStore()
    var plexOpen = "plexA"
    fun link() = StormAmpLink(this, store, { "plex-token" }, { "Sam" }, { plexOpen }, "StormLight on PC")
    val link = link()

    // StormAmp A: asked first, nothing sent before yes, and Not now sends nothing.
    link.typeAndAsk(a.url())
    assertEquals("Sam", link.state.value.account)
    link.notNow()
    assertTrue(sentA.isEmpty())
    link.typeAndAsk(a.url())
    link.connect()
    val one = link.connected(a.url())
    assertEquals(a.url(), link.api()?.address)
    assertEquals(true, one.connections.single().samePlex)
    assertTrue(sentA.single().contains("\"token\":\"plex-token\"") && sentA.single().endsWith("X-PPE=1"))
    val id = Regex("\"deviceId\":\"([\\w-]{8,64})\"").find(sentA.single())?.groupValues?.get(1)
    assertTrue(sentA.single(), id != null)

    // StormAmp B: asked again, its own question; A's sign-in is kept.
    link.typeAndAsk(b.url())
    link.connect()
    val two = link.connected(b.url())
    assertEquals(2, two.connections.size)
    assertEquals(false, two.connections.first { it.address == b.url() }.samePlex)
    assertEquals(1, sentA.size)
    assertEquals(1, sentB.size)
    assertTrue("the same device id for each StormAmp", sentB.single().contains("\"deviceId\":\"$id\""))

    // Next time (kept between visits): the StormAmp item opens the one for the Plex server open, sending nothing.
    val again = link()
    assertEquals(2, again.state.value.connections.size)
    assertEquals(a.url(), again.api()?.address)
    plexOpen = "plexB"
    assertEquals(b.url(), again.api()?.address)
    assertEquals(1, sentA.size)
    assertEquals(1, sentB.size)

    // Another Plex server, with no StormAmp of its own: the list, not one of the others.
    plexOpen = "plexC"
    assertNull(again.api())

    // Disconnecting one leaves the other.
    again.disconnect(a.url())
    assertEquals(listOf(b.url()), again.state.value.connections.map { it.address })
    assertEquals(listOf(b.url()), link().state.value.connections.map { it.address })
    a.stop(0)
    b.stop(0)
  }

  @Test
  fun theOneStormAmpKeptBeforeIsCarriedOver() = runBlocking {
    val store = MemoryStore()
    store.set("stormamp_address", "http://192.168.1.10:8765")
    store.set("stormamp_cookie", "ppe_session=old")
    val link = StormAmpLink(this, store, { null }, { null }, { "plexA" }, "StormLight on Quest")
    assertEquals(listOf("http://192.168.1.10:8765"), link.state.value.connections.map { it.address })
    assertNull(store.get("stormamp_cookie"))
    // (its Plex server isn't known: it's the only one, so it is the one to play from)
    assertEquals("http://192.168.1.10:8765", link.api()?.address)
  }

  @Test
  fun thePlexSignInOnlyGoesSomewhereSafe() {
    assertTrue(StormAmpLink.sendable("https://music.example.com"))
    assertTrue(StormAmpLink.sendable("http://192.168.1.10:8765"))
    assertTrue(StormAmpLink.sendable("http://10.0.0.5:8765"))
    assertTrue(StormAmpLink.sendable("http://172.20.1.2:8765"))
    assertFalse(StormAmpLink.sendable("http://music.example.com:8765"))
    assertFalse(StormAmpLink.sendable("http://8.8.8.8:8765"))
    assertFalse(StormAmpLink.sendable("http://172.40.1.2:8765"))
    // Names that only look like a home address, and addresses that hide their host.
    assertFalse(StormAmpLink.sendable("http://10.0.0.1.evil.com:8765"))
    assertFalse(StormAmpLink.sendable("http://10.0.0.1:x@evil.com/"))
    assertFalse(StormAmpLink.sendable("http://192.168.1.10.attacker.net"))
    assertFalse(StormAmpLink.sendable("http://user@192.168.1.10:8765"))
    assertFalse(StormAmpLink.sendable("http://192.168.1.999:8765"))
    assertFalse(StormAmpLink.sendable("http://[::1]:8765"))
    assertFalse(StormAmpLink.sendable("http://[fd00::1]:8765"))
    assertFalse(StormAmpLink.sendable("ftp://192.168.1.10"))
    assertFalse(StormAmpLink.sendable("192.168.1.10:8765"))
    assertTrue(StormAmpLink.sendable("http://192.168.1.10:8765/"))
    assertTrue(StormAmpLink.sendable("http://127.0.0.1:8765"))
  }

  /** A stand-in that answers /api/find as StormAmp and everything else with [answer]. */
  private fun oddStormAmp(answer: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer =
      HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api/find") { ex ->
          val body = """{"app":"StormAmp","web":null}""".toByteArray()
          ex.sendResponseHeaders(200, body.size.toLong())
          ex.responseBody.use { it.write(body) }
        }
        createContext("/api/stormlight/signin") { ex ->
          ex.requestBody.readBytes()
          answer(ex)
        }
        start()
      }

  private suspend fun StormAmpLink.connectFails(): StormAmpState {
    connect()
    connect() // (a second press while the first is on its way does nothing)
    return withTimeout(5000) { state.first { it.step == StormAmpState.Step.Asking && it.error != null } }
  }

  @Test
  fun anOddAnswerToTheSignInGoesBackToTheQuestion() = runBlocking {
    var signIns = 0
    val odd = oddStormAmp { ex ->
      signIns++
      val body = """{"cookie":{}}""".toByteArray()
      ex.sendResponseHeaders(200, body.size.toLong())
      ex.responseBody.use { it.write(body) }
    }
    val link = StormAmpLink(this, MemoryStore(), { "plex-token" }, { "Sam" }, { "plexA" }, "StormLight on PC")
    link.typeAndAsk(odd.url())
    assertEquals("StormAmp didn't send a sign-in.", link.connectFails().error)
    assertEquals(1, signIns)
    assertTrue(link.state.value.connections.isEmpty())
    odd.stop(0)
  }

  @Test
  fun aSignInIsNotFollowedSomewhereElse() = runBlocking {
    val sent = mutableListOf<String>()
    val other = fakeStormAmp("plexB", sent)
    val odd = oddStormAmp { ex ->
      ex.responseHeaders.add("Location", "http://localhost:${other.address.port}/api/stormlight/signin")
      ex.sendResponseHeaders(307, -1)
      ex.close()
    }
    val link = StormAmpLink(this, MemoryStore(), { "plex-token" }, { "Sam" }, { "plexA" }, "StormLight on PC")
    link.typeAndAsk(odd.url())
    assertEquals("StormAmp said no (307).", link.connectFails().error)
    assertTrue("the Plex sign-in went nowhere else", sent.isEmpty())
    odd.stop(0)
    other.stop(0)
  }

  @Test
  fun anEndlessAnswerIsGivenUpOn() = runBlocking {
    val odd = oddStormAmp { ex ->
      ex.sendResponseHeaders(200, 0) // (no length: it goes on as long as it's read)
      try {
        ex.responseBody.use { out -> repeat(64) { out.write(ByteArray(4096) { ' '.code.toByte() }) } }
      } catch (_: java.io.IOException) {
        // (the reader hung up, as it should)
      }
    }
    val link = StormAmpLink(this, MemoryStore(), { "plex-token" }, { "Sam" }, { "plexA" }, "StormLight on PC")
    link.typeAndAsk(odd.url())
    assertEquals("StormAmp sent more than StormLight expected.", link.connectFails().error)
    odd.stop(0)
  }

  @Test
  fun signingOutOfThemAllForgetsWhatWasFound() = runBlocking {
    val sent = mutableListOf<String>()
    val a = fakeStormAmp("plexA", sent)
    val store = MemoryStore()
    store.set("stormamp_found", "${a.url()} http://192.168.1.77:8765")
    val link = StormAmpLink(this, store, { "plex-token" }, { "Sam" }, { "plexA" }, "StormLight on PC")
    link.typeAndAsk(a.url())
    assertNull("found where it was asked: nothing more to say", link.state.value.via)
    link.connect()
    link.connected(a.url())
    link.disconnectAll()
    val after = link.state.value
    assertTrue(after.connections.isEmpty())
    assertNull(link.api())
    assertNull(store.get("stormamp_found"))
    assertNull(store.get("stormamp_links"))
    a.stop(0)
  }

  /** Picking a managed user signs StormAmp in as them, with their token, and signs the last person out. */
  @Test
  fun followsWhoeverIsWatching() = runBlocking {
    val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
    val out = java.util.concurrent.CopyOnWriteArrayList<String>()
    val order = java.util.concurrent.CopyOnWriteArrayList<String>()
    val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
          fun reply(ex: com.sun.net.httpserver.HttpExchange, status: Int, text: String) {
            ex.sendResponseHeaders(status, text.length.toLong())
            ex.responseBody.use { it.write(text.toByteArray()) }
          }
          createContext("/api/find") { reply(it, 200, """{"app":"StormAmp","web":null}""") }
          createContext("/api/stormlight/signin") { ex ->
            val token = Regex("\"token\":\"([^\"]+)").find(ex.requestBody.readBytes().decodeToString())!!.groupValues[1]
            sent += token
            order += "in $token"
            if (token == "robin-token") reply(ex, 403, """{"error":"No music for Robin"}""")
            else reply(ex, 200, """{"cookie":"ppe_session=$token-cookie; Path=/"}""")
          }
          createContext("/api/session") { reply(it, 200, """{"loggedIn":true,"plex":{"id":"plexA"}}""") }
          createContext("/api/logout") { ex ->
            Thread.sleep(300) // Slow, as the next sign-in has to wait for it.
            out += ex.requestHeaders.getFirst("Cookie")
            order += "out"
            reply(ex, 200, "{}")
          }
          executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
          start()
        }
    val store = MemoryStore()
    var token: String? = "main-token"
    var name = "Sam"
    val link = StormAmpLink(this, store, { token }, { name }, { "plexA" }, "StormLight on PC")
    suspend fun become(next: String, called: String) {
      link.personLeaves()
      assertNull("the last person's music never opens for the next", link.api())
      token = next
      name = called
      link.follow(linked = true)
    }
    link.typeAndAsk(server.url())
    link.connect()
    link.connected(server.url())

    become("bob-token", "Bob")
    link.connected(server.url())
    assertEquals(listOf("main-token", "bob-token"), sent.toList())
    assertEquals("ppe_session=bob-token-cookie", link.api()?.headers?.get("Cookie"))
    withTimeout(5000) { while (out.isEmpty()) kotlinx.coroutines.delay(20) }
    assertEquals(listOf("ppe_session=main-token-cookie"), out.toList())
    assertEquals("signed out before the next one signs in", listOf("in main-token", "out", "in bob-token"), order.toList())

    // One without the music is told so, and isn't left on anybody else's.
    become("robin-token", "Robin")
    val said = withTimeout(5000) { link.state.first { it.step == StormAmpState.Step.Asking } }
    assertEquals("No music for Robin", said.error)
    assertEquals("Robin", said.account)
    assertNull(link.api())

    // Back to the main user, still without being asked.
    become("main-token", "Sam")
    link.connected(server.url())
    assertEquals("ppe_session=main-token-cookie", link.api()?.headers?.get("Cookie"))

    // While nobody is chosen nothing is sent, and after signing out of Plex it asks again.
    link.personLeaves()
    token = null
    link.follow(linked = true)
    link.follow(linked = false)
    token = "main-token"
    link.follow(linked = true)
    assertNull(link.state.value.following)
    assertNull(store.get("stormamp_approved"))
    assertEquals(4, sent.size)
    server.stop(0)
  }

  /** Against StormAmp's own server, when one is given (STORMAMP_URL: a test copy with stand-ins for Plex). */
  @Test
  fun signsInToARealStormAmp() = runBlocking {
    val url = System.getenv("STORMAMP_URL")
    assumeTrue(url != null)
    val link = StormAmpLink(this, MemoryStore(), { "plex-account-token" }, { "Test Friend" }, { "mid" }, "StormLight on Quest")
    link.typeAndAsk(url!!)
    link.connect()
    val done = withTimeout(8000) { link.state.first { it.connections.isNotEmpty() || it.error != null } }
    assertEquals(done.error, 1, done.connections.size)
    assertEquals("knows StormAmp's Plex server", true, done.connections.single().samePlex)
  }
}
