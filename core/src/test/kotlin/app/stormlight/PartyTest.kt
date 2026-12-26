package app.stormlight

import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.V3
import app.stormlight.party.Adpcm
import app.stormlight.party.Relay
import app.stormlight.party.RoomAddress
import app.stormlight.party.RoomConnection
import app.stormlight.party.Together
import app.stormlight.party.Voice
import app.stormlight.party.VoiceMixer
import app.stormlight.party.Wire
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sin
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyTest {
  private val client = OkHttpClient()
  private val relay = Relay(0, "ABC234", "secret")
  private val url = "ws://127.0.0.1:${relay.port}/stormlight"
  private val opened = ArrayList<RoomConnection>()

  private fun <T> need(value: T?): T {
    assertNotNull(value)
    return value!!
  }

  @After fun close() {
    opened.forEach { it.close() }
    relay.close()
  }

  private class Member(val inbox: LinkedBlockingQueue<ByteArray>, val closed: LinkedBlockingQueue<String>) {
    lateinit var connection: RoomConnection

    /** The next message of [type], skipping others. */
    fun next(type: Int, seconds: Long = 5): ByteArray? {
      val until = System.currentTimeMillis() + seconds * 1000
      while (true) {
        val left = until - System.currentTimeMillis()
        if (left <= 0) return null
        val message = inbox.poll(left, TimeUnit.MILLISECONDS) ?: return null
        if (message[0].toInt() == type) return message
      }
    }
  }

  /** A friend's app checking in from outside the room. */
  private fun look(name: String, url: String, plexToken: String): Member {
    val member = Member(LinkedBlockingQueue(), LinkedBlockingQueue())
    val hello = Wire.write(Wire.LOOK) {
      writeInt(Wire.VERSION)
      writeUTF(name)
    }
    member.connection =
        RoomConnection(
            client, url, hello,
            {
              member.inbox.add(it)
              if (it[0].toInt() == Wire.NEED_PLEX) member.connection.send(Wire.write(Wire.PLEX) { writeUTF(plexToken) })
            },
            { member.closed.add(it ?: "closed") },
            pingMs = 15_000,
        )
    opened += member.connection
    return member
  }

  private fun join(
      name: String,
      code: String = "ABC234",
      key: String = "",
      url: String = this.url,
      plexToken: String? = null,
  ): Member {
    val member = Member(LinkedBlockingQueue(), LinkedBlockingQueue())
    val hello = Wire.write(Wire.HELLO) {
      writeInt(Wire.VERSION)
      writeUTF(code)
      writeUTF(key)
      writeUTF(name)
    }
    member.connection =
        RoomConnection(
            client, url, hello,
            {
              member.inbox.add(it)
              // What a guest's app does when asked: answer with its token for that server.
              if (it[0].toInt() == Wire.NEED_PLEX && plexToken != null) {
                member.connection.send(Wire.write(Wire.PLEX) { writeUTF(plexToken) })
              }
            },
            { member.closed.add(it ?: "closed") },
        )
    opened += member.connection
    return member
  }

  /** A pose as the app sends it: place, chair, snacks, head, forward, up, then the hands. */
  private fun pose(hands: Int) =
      Wire.write(Wire.POSE) {
        writeByte(0)
        writeShort(0)
        writeBoolean(false)
        repeat(9) { writeFloat(0.5f) }
        writeByte(hands)
        repeat(hands) {
          repeat(3) { writeFloat(0.25f) }
          writeByte(255)
        }
      }

  private val key = app.stormlight.party.RoomAnnounce.key("the account's token")

  @Test
  fun guestsGetInWithTheCodeAndHearEachOther() {
    val host = join("Host", code = "", key = "secret")
    val welcome = need(host.next(Wire.WELCOME)).let { Wire.read(it) }
    val hostId = welcome.readUnsignedByte()
    welcome.readUnsignedByte()
    assertEquals(hostId, welcome.readUnsignedByte())

    val guest = join("Guest", code = "abc234 ")
    need(guest.next(Wire.WELCOME))
    val joined = Wire.read(need(host.next(Wire.JOINED)))
    val guestId = joined.readUnsignedByte()
    assertEquals("Guest", joined.readUTF())

    // A voice frame from the guest reaches the host, with who sent it.
    guest.connection.send(Wire.write(Wire.VOICE) { writeInt(42) })
    val voice = Wire.read(need(host.next(Wire.VOICE)))
    assertEquals(guestId, voice.readUnsignedByte())
    assertEquals(42, voice.readInt())

    // A pose cut short would trip up whoever read it, so it goes no further; a whole one does.
    guest.connection.send(Wire.write(Wire.POSE) { writeInt(42) })
    guest.connection.send(pose(hands = 1))
    val whole = need(host.next(Wire.POSE))
    assertEquals(pose(hands = 1).size + 1, whole.size)
    assertTrue(Wire.wellFormed(pose(hands = 2)))
    assertTrue(!Wire.wellFormed(pose(hands = 2).copyOf(pose(hands = 2).size - 1)))
    assertTrue(!Wire.wellFormed(Wire.write(Wire.THROW) { writeByte(200) }))

    // Leaving is noticed.
    guest.connection.close()
    assertEquals(guestId, Wire.read(need(host.next(Wire.LEFT))).readUnsignedByte())
  }

  @Test
  fun onlyPeopleOnTheHostsPlexServerGetIn() {
    val checked = Relay(0, "ABC234", "secret", machine = "server-1", verify = { Relay.Verdict(it == "shared-with-you", if (it == "shared-with-you") "Alex" else null) })
    try {
      val url = "ws://127.0.0.1:${checked.port}/stormlight"
      // The host needs no proof.
      val host = join("Host", code = "", key = "secret", url = url)
      need(host.next(Wire.WELCOME))
      val friend = join("Friend", url = url, plexToken = "shared-with-you")
      assertEquals("server-1", Wire.read(need(friend.next(Wire.NEED_PLEX))).readUTF())
      need(friend.next(Wire.WELCOME))
      val outsider = join("Outsider", url = url, plexToken = "someone-elses")
      assertEquals(Relay.NOT_ON_SERVER, Wire.read(need(outsider.next(Wire.REJECT))).readUTF())
      assertEquals(2, checked.memberCount)
    } finally {
      checked.close()
    }
  }

  @Test
  fun aRoomCanListenOnOneAdapterOnly() {
    val one = Relay(0, "ABC234", "secret", bindAddress = "127.0.0.1")
    try {
      val host = join("Host", code = "", key = "secret", url = "ws://127.0.0.1:${one.port}/stormlight")
      need(host.next(Wire.WELCOME))
      // Every adapter found has an address on a home network.
      RoomAddress.adapters().forEach { assertTrue(it.address.isNotEmpty() && it.name.isNotEmpty()) }
    } finally {
      one.close()
    }
  }

  @Test
  fun aPcPassesFriendsOnToTheDeviceThatSaysItIsHosting() {
    val forwarder = app.stormlight.party.RoomForwarder(0, { "server-1" }, key = { key })
    // Before anyone hosts, friends are told so.
    val early = join("Early", url = "ws://127.0.0.1:${forwarder.listening}/stormlight")
    assertEquals(
        app.stormlight.party.RoomForwarder.NOBODY_HOSTING, Wire.read(need(early.next(Wire.REJECT))).readUTF())
    val stranger = app.stormlight.party.Announcer(relay.port, "someone-elses-server", key = key)
    // Something else in the house that knows the server's id, but isn't signed in to the account.
    val pretender =
        app.stormlight.party.Announcer(relay.port + 1, "server-1", key = app.stormlight.party.RoomAnnounce.key("not the token"))
    Thread.sleep(2_500)
    assertNull(forwarder.passingTo)
    val announcer = app.stormlight.party.Announcer(relay.port, "server-1", key = key)
    try {
      val until = System.currentTimeMillis() + 6_000
      while (forwarder.passingTo == null && System.currentTimeMillis() < until) Thread.sleep(100)
      assertTrue(need(forwarder.passingTo).endsWith(":${relay.port}"))
      val friend = join("Friend", url = "ws://127.0.0.1:${forwarder.listening}/stormlight")
      need(friend.next(Wire.WELCOME))
      assertEquals(1, relay.memberCount)
      // Once the room closes, friends aren't sent anywhere.
      announcer.close()
      Thread.sleep(500)
      assertNull(forwarder.passingTo)
    } finally {
      pretender.close()
      stranger.close()
      announcer.close()
      forwarder.close()
    }
  }

  @Test
  fun anAnnouncementSaysWhereAndWhose() {
    val sent = app.stormlight.party.RoomAnnounce.encode(key, 8790, "server-1", true, from = "192.168.1.20", sent = 7)
    val heard = need(app.stormlight.party.RoomAnnounce.decode(key, sent))
    assertEquals(8790, heard.port)
    assertEquals("server-1", heard.machine)
    assertTrue(heard.hosting)
    assertEquals("192.168.1.20", heard.from)
    assertEquals(7L, heard.sent)
    assertNull(app.stormlight.party.RoomAnnounce.decode(key, ByteArray(12)))
    // Signed by someone else, or changed on the way: not heard at all.
    assertNull(app.stormlight.party.RoomAnnounce.decode(app.stormlight.party.RoomAnnounce.key("another"), sent))
    assertNull(app.stormlight.party.RoomAnnounce.decode(key, sent.clone().also { it[6] = (it[6] + 1).toByte() }))
  }

  @Test
  fun friendsCheckingInSeeTheRoomAndHearInvitations() {
    val people = mapOf("alex-token" to "Alex", "sam-token" to "Sam")
    val house = Relay(0, "ABC234", "secret", machine = "server-1", verify = { Relay.Verdict(it in people, people[it]) })
    try {
      val url = "ws://127.0.0.1:${house.port}/stormlight"
      val host = join("Host", code = "", key = "secret", url = url)
      need(host.next(Wire.WELCOME))
      host.connection.send(Wire.write(Wire.WATCH) {
        writeUTF("server-1"); writeUTF("Server"); writeUTF("42"); writeUTF("Iron Man 3")
        writeLong(0); writeLong(0); writeBoolean(true)
      })
      // Alex's app says it's someone else: the room goes by what Plex says.
      val alex = look("Pretender", url, "alex-token")
      val sam = look("Sam", url, "sam-token")
      val stranger = look("Stranger", url, "nobodys-token")
      assertEquals(Relay.NOT_ON_SERVER, Wire.read(need(stranger.next(Wire.REJECT))).readUTF())

      fun room(member: Member, invited: Boolean): List<Any> {
        while (true) {
          val room = Wire.read(need(member.next(Wire.ROOM))).run {
            listOf(readUTF(), readUTF(), readUnsignedByte(), readUTF(), readBoolean())
          }
          if (room[4] == invited && room[1] == "Iron Man 3") return room
        }
      }
      assertEquals(listOf("Host", "Iron Man 3", 1, "ABC234", false), room(alex, false))
      room(sam, false)

      host.connection.send(Wire.write(Wire.INVITE) { writeByte(1); writeUTF("Alex") })
      assertEquals(listOf("Host", "Iron Man 3", 1, "ABC234", true), room(alex, true))
      assertNull(sam.next(Wire.ROOM, seconds = 1)?.let { Wire.read(it).run { readUTF(); readUTF(); readUnsignedByte(); readUTF(); readBoolean() } }?.takeIf { it })

      // Joining with the code, Alex appears under the name Plex gives, whatever the app says.
      val joining = join("Pretender", url = url, plexToken = "alex-token")
      need(joining.next(Wire.WELCOME))
      val joined = Wire.read(need(host.next(Wire.JOINED)))
      joined.readUnsignedByte()
      assertEquals("Alex", joined.readUTF())
    } finally {
      house.close()
    }
  }

  @Test
  fun plexsShareListIsRead() {
    val xml = """<?xml version="1.0" encoding="UTF-8"?>
      <MediaContainer friendlyName="myPlex" identifier="com.plexapp.plugins.myplex">
        <SharedServer id="1" username="Alex &amp; Co" email="a@example.com" userID="7" accessToken="tok1" name="Server" owned="0"/>
        <SharedServer id="2" username="" email="sam@example.com" userID="8" accessToken="tok2" name="Server">
          <Section key="1" title="Films" shared="1"/>
        </SharedServer>
      </MediaContainer>"""
    val users = app.stormlight.plex.SharedUser.parse(xml)
    assertEquals(listOf("Alex & Co" to "tok1", "sam@example.com" to "tok2"), users.map { it.name to it.token })
  }

  @Test
  fun theWrongCodeIsTurnedAway() {
    val stranger = join("Stranger", code = "NOPE99")
    val reject = need(stranger.next(Wire.REJECT))
    assertEquals("That room code isn't right.", Wire.read(reject).readUTF())
    need(stranger.closed.poll(5, TimeUnit.SECONDS))
    assertEquals(0, relay.memberCount)
  }

  @Test
  fun guessingCodesIsSlowedWithoutLockingFriendsOut() {
    repeat(20) { i ->
      val stranger = join("Stranger", code = "NOPE%02d".format(i))
      need(stranger.next(Wire.REJECT))
    }
    // Each further wrong code now waits, so nobody can guess their way through...
    val began = System.currentTimeMillis()
    val guesser = join("Stranger", code = "NOPE99")
    need(guesser.next(Wire.REJECT, seconds = 8))
    assertTrue(System.currentTimeMillis() - began >= 2_500)
    // ...while the right code, and the host, get straight in.
    val friend = join("Friend")
    need(friend.next(Wire.WELCOME))
    val host = join("Host", code = "", key = "secret")
    need(host.next(Wire.WELCOME))
  }

  @Test
  fun theServersOwnAccountProvesItselfWithoutSendingItsToken() {
    val house = Relay(0, "ABC234", "secret", machine = "server-1", verify = { Relay.Verdict(false) }, ownToken = { "owner" })
    val there = "ws://127.0.0.1:${house.port}/stormlight"
    fun owner(token: String): Member {
      val member = Member(LinkedBlockingQueue(), LinkedBlockingQueue())
      val hello = Wire.write(Wire.HELLO) {
        writeInt(Wire.VERSION)
        writeUTF("ABC234")
        writeUTF("")
        writeUTF("Owner")
      }
      member.connection =
          RoomConnection(
              client, there, hello,
              {
                member.inbox.add(it)
                if (it[0].toInt() == Wire.NEED_PLEX) {
                  val input = Wire.read(it)
                  assertEquals("server-1", input.readUTF())
                  val nonce = ByteArray(Wire.NONCE).also(input::readFully)
                  member.connection.send(Wire.write(Wire.PROOF) { write(Wire.proof(token, nonce, "ABC234")) })
                }
              },
              { member.closed.add(it ?: "closed") },
          )
      opened += member.connection
      return member
    }
    try {
      need(owner("owner").next(Wire.WELCOME))
      val other = owner("someone else's")
      assertEquals(Relay.OWNER_ELSEWHERE, Wire.read(need(other.next(Wire.REJECT))).readUTF())
    } finally {
      house.close()
    }
  }

  @Test
  fun theHostsSayDoesNotPassToWhoeverComesNext() {
    val host = join("Host", code = "", key = "secret")
    need(host.next(Wire.WELCOME))
    val guest = join("Guest")
    need(guest.next(Wire.WELCOME))
    host.connection.close()
    need(guest.next(Wire.LEFT))
    // The next to arrive gets the host's old number, but not the host's say over what is watched.
    val next = join("Next")
    need(next.next(Wire.WELCOME))
    next.connection.send(Wire.write(Wire.WATCH) {
      writeUTF("server-1"); writeUTF("Server"); writeUTF("5"); writeUTF("Film")
      writeLong(0); writeLong(0); writeBoolean(true)
    })
    assertNull(guest.next(Wire.WATCH, seconds = 1))
  }

  @Test
  fun aWebPageCannotComeIn() {
    java.net.Socket("127.0.0.1", relay.port).use { socket ->
      socket.soTimeout = 5_000
      socket.getOutputStream().write(
          ("GET /stormlight HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                  "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n" +
                  "Origin: https://example.com\r\n\r\n")
              .toByteArray())
      assertTrue(socket.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 200"))
    }
  }

  @Test
  fun aConnectionOfPingsAndNothingElseIsLetGo() {
    java.net.Socket("127.0.0.1", relay.port).use { socket ->
      socket.soTimeout = 5_000
      socket.getOutputStream().write(
          ("GET /stormlight HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                  "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n")
              .toByteArray())
      val input = socket.getInputStream()
      // Past the answer to the handshake.
      var last = ""
      while (!last.endsWith("\r\n\r\n")) last = (last + input.read().toChar()).takeLast(4)
      // Empty pings (unmasked: the room doesn't mind), far more than any app sends with no message.
      val ping = byteArrayOf(0x89.toByte(), 0)
      val closed = runCatching {
        repeat(200) {
          socket.getOutputStream().write(ping)
          socket.getOutputStream().flush()
        }
        while (input.read() >= 0) Unit
      }
      // Closed by the room (the end of the stream, or a reset), not left open until this test gave up.
      assertTrue(closed.exceptionOrNull() !is java.net.SocketTimeoutException)
    }
  }

  @Test
  fun someoneFloodingTheRoomIsLetGo() {
    val host = join("Host", code = "", key = "secret")
    need(host.next(Wire.WELCOME))
    val pest = join("Pest")
    need(pest.next(Wire.WELCOME))
    repeat(1000) { pest.connection.send(Wire.write(Wire.PLACE) { writeByte(it and 0xFF) }) }
    need(pest.closed.poll(5, TimeUnit.SECONDS))
    assertEquals(1, relay.memberCount)
  }

  @Test
  fun onlyTheHostSaysWhatIsPlayingAndLatecomersHearIt() {
    val host = join("Host", code = "", key = "secret")
    need(host.next(Wire.WELCOME))
    val guest = join("Guest")
    need(guest.next(Wire.WELCOME))
    fun watch(film: String) =
        Wire.write(Wire.WATCH) {
          writeUTF(film); writeUTF("Server"); writeUTF("5"); writeUTF("Film")
          writeLong(0); writeLong(0); writeBoolean(true)
        }
    guest.connection.send(watch("guest's film"))
    assertNull(host.next(Wire.WATCH, seconds = 1))
    host.connection.send(watch("host's film"))
    host.connection.send(Wire.write(Wire.PLACE) { writeByte(3) })
    need(guest.next(Wire.WATCH))

    val late = join("Late")
    need(late.next(Wire.WELCOME))
    need(late.next(Wire.PLACE))
    val watch = Wire.read(need(late.next(Wire.WATCH)))
    watch.readUnsignedByte()
    assertEquals("host's film", watch.readUTF())
  }

  @Test
  fun theRelaysClockIsKnown() {
    val host = join("Host", code = "", key = "secret")
    need(host.next(Wire.WELCOME))
    Thread.sleep(1_500)
    assertTrue(abs(host.connection.relayNow() - System.currentTimeMillis()) < 50)
  }

  @Test
  fun aBrowserVisitGetsAPageNotAnError() {
    val page = URL("http://127.0.0.1:${relay.port}/stormlight").readText()
    assertTrue(page.startsWith("StormLight room"))
  }

  @Test
  fun addressesAreUnderstood() {
    assertEquals("wss://stormlight.example.com/stormlight", RoomAddress.parse("stormlight.example.com"))
    assertEquals("wss://example.com/films", RoomAddress.parse("https://example.com/films/"))
    assertEquals("ws://203.0.113.5:8790/stormlight", RoomAddress.parse("203.0.113.5:8790"))
    assertEquals("wss://example.com:8443/stormlight", RoomAddress.parse("wss://example.com:8443"))
    assertNull(RoomAddress.parse(""))
    assertNull(RoomAddress.parse("two words"))
  }

  @Test
  fun voiceSurvivesBeingSquashed() {
    val pcm = ShortArray(Voice.FRAME) { (8000 * sin(it * 0.12) + 3000 * sin(it * 0.53)).toInt().toShort() }
    val data = Adpcm.encode(pcm)
    assertEquals(3 + Voice.FRAME / 2, data.size)
    val back = Adpcm.decode(data, pcm.size)
    var signal = 0.0
    var noise = 0.0
    for (i in pcm.indices) {
      signal += pcm[i].toDouble() * pcm[i]
      noise += (pcm[i] - back[i]).toDouble() * (pcm[i] - back[i])
    }
    assertTrue("signal to noise ${signal / noise}", signal / noise > 100)
  }

  @Test
  fun voicesComeFromWhereTheyAre() {
    val mixer = VoiceMixer()
    mixer.listener = V3(0f, 1.2f, 0f)
    mixer.places[1] = V3(2f, 1.2f, 0f) // To the right.
    repeat(3) { mixer.add(1, ShortArray(Voice.FRAME) { 10_000 }) }
    val out = ShortArray(Voice.FRAME * 2)
    assertTrue(mixer.mix(out))
    assertTrue("left ${out[0]} right ${out[1]}", out[1] > out[0] * 2)
  }

  @Test
  fun headAnglesComeBackFromTheWayItLooks() {
    for ((yaw, pitch, roll) in listOf(Triple(30f, 10f, 0f), Triple(-120f, -20f, 15f), Triple(0f, 0f, -25f))) {
      val forward = CinemaLayout.turn(V3(0f, 0f, 1f), yaw, pitch)
      val r = Math.toRadians(roll.toDouble())
      val up = CinemaLayout.turn(V3(-sin(r).toFloat(), kotlin.math.cos(r).toFloat(), 0f), yaw, pitch)
      val (y, p, o) = Together.angles(forward, up)
      assertEquals(yaw, y, 0.1f)
      assertEquals(pitch, p, 0.1f)
      assertEquals(roll, o, 0.1f)
    }
  }
}
