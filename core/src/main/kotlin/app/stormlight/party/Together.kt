package app.stormlight.party

import app.stormlight.AppModel
import app.stormlight.Shared
import app.stormlight.Store
import app.stormlight.cinema.AvatarModels
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Figure
import app.stormlight.cinema.Snack
import app.stormlight.cinema.SnackModels
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.Thrown
import app.stormlight.cinema.V3
import app.stormlight.cinema.Venue
import app.stormlight.plex.MediaItem
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

enum class RoomMode {
  Off,
  Connecting,
  Hosting,
  Guest,
}

data class Person(
    val id: Int,
    val name: String,
    val colour: Int,
    val host: Boolean,
    val me: Boolean = false,
    val talking: Boolean = false,
)

/** A room open at a friend's house, as their room tells this app when it checks in. */
data class OpenRoom(
    val address: String,
    val host: String,
    val title: String,
    val people: Int,
    val code: String,
    val invited: Boolean,
)

data class RoomState(
    val mode: RoomMode = RoomMode.Off,
    /** What guests type to get in. */
    val code: String = "",
    val port: Int = Relay.DEFAULT_PORT,
    /** This machine's addresses on the home network. */
    val addresses: List<String> = emptyList(),
    val people: List<Person> = emptyList(),
    val mic: Boolean = true,
    val notice: String? = null,
    /** The guest closed the film: they're in the room, but not watching along. */
    val apart: Boolean = false,
    /** What is typed in the join form so far. */
    val address: String = "",
    val code6: String = "",
    /** The form field that typing goes into: the address, or else the code. */
    val typingAddress: Boolean = true,
    /** The network adapters a room could listen on. */
    val adapters: List<Adapter> = emptyList(),
    /** The adapter chosen for hosting, by its system name; empty for Auto, which uses them all. */
    val adapter: String = "",
    /** This device can pass rooms on from other devices in the house (the PC app can). */
    val canForward: Boolean = false,
    /** Passing rooms on is switched on. */
    val forwarding: Boolean = false,
    /** Where rooms are passed on to now, like "192.168.1.20:8790", or null when nobody is hosting. */
    val passingTo: String? = null,
    /** Why rooms can't be passed on, when they can't. */
    val forwardProblem: String? = null,
    /** Hosting: the people the Plex server is shared with, who can be invited; null until known. */
    val invitable: List<String>? = null,
    /** Hosting: who has been invited. */
    val invited: Set<String> = emptySet(),
    /** Not in a room: rooms open now at houses this app has joined before. */
    val openRooms: List<OpenRoom> = emptyList(),
    /** An invitation waiting for an answer. */
    val invite: OpenRoom? = null,
)

/** Where the host's film is: [positionMs] in at [at] on the relay's clock. No key, nothing playing. */
class Watch(
    val machine: String,
    val server: String,
    val key: String,
    val title: String,
    val positionMs: Long,
    val at: Long,
    val playing: Boolean,
) {
  fun position(now: Long) = if (playing) positionMs + (now - at) else positionMs
}

/** The viewer's head this frame, in their world: where it is and which way is forward and up. */
class Head(val at: V3, val forward: V3, val up: V3)

/** A controller this frame, in the viewer's world, and what it holds. */
class HandState(val at: V3, val holding: Snack?)

/**
 * Watching with others. The host's app runs the room; everyone follows the host's film, sees the
 * others sitting in their seats, hears them from there, and sees what they throw.
 */
class Together(
    private val model: AppModel,
    private val scope: CoroutineScope,
    private val store: Store,
    private val client: OkHttpClient,
) : Shared {
  /** Someone else's body, relative to their own seat, as last heard and as drawn. */
  private class Body(
      val environment: Environment,
      val chair: Int,
      val snacks: Boolean,
      val head: V3,
      val forward: V3,
      val up: V3,
      val hands: List<Pair<V3, Snack?>?>,
  )

  private class Drawn(var body: Body) {
    var head = body.head
    var forward = body.forward
    var up = body.up
    var hands: List<V3?> = body.hands.map { it?.first }
  }

  private val _state =
      MutableStateFlow(
          RoomState(
              address = model.mine.get(KEY_ADDRESS) ?: "", code6 = model.mine.get(KEY_CODE) ?: "",
              adapter = store.get(KEY_ADAPTER) ?: "",
          ))
  val state: StateFlow<RoomState> = _state.asStateFlow()

  private var relay: Relay? = null
  private var announcer: Announcer? = null
  private var forwarder: RoomForwarder? = null
  private var forwardWatch: Job? = null
  @Volatile private var shares: List<app.stormlight.plex.SharedUser> = emptyList()
  private var shareJob: Job? = null
  private val lookers = HashMap<String, Job>()
  private val dismissed = HashSet<String>()
  @Volatile private var connection: RoomConnection? = null
  @Volatile private var me = -1
  @Volatile private var hostId = -1
  private val members = ConcurrentHashMap<Int, Person>()
  private val bodies = ConcurrentHashMap<Int, Drawn>()
  private val thrown = ConcurrentLinkedQueue<List<Thrown>>()
  val voices = VoiceMixer()
  private val gate = VoiceGate()
  @Volatile private var watch: Watch? = null
  private var loop: Job? = null
  private var name = "Guest"

  /** The Plex server this room showed it wanted (joining), which is the only one its films may come from. */
  @Volatile private var roomMachine: String? = null
  /** The code this app joined with, which its proof to the room is tied to. */
  @Volatile private var joinCode = ""

  // Following the host.
  private var opening: String? = null
  private var openingAt = 0L
  private var apartKey: String? = null
  private var switching = false
  private var lastSeek = 0L
  private var speed = 1f

  // Leading as host.
  private var sentKey: String? = null
  private var sentPlaying = false
  private var sentAt = 0L
  private var sentPosition = 0L

  private var lastPose = 0L

  /** How far ahead of the host this guest's film was when last checked, in milliseconds. */
  @Volatile var drift = 0L
    private set

  init {
    model.shared = this
    scope.launch { state.collect { model.setRoomGuest(it.mode == RoomMode.Guest) } }
    // Out of a room, keep an ear on friends' houses for open rooms and invitations.
    scope.launch {
      state.map { it.mode == RoomMode.Off }.distinctUntilChanged().collect { off ->
        if (off) startLooking() else stopLooking()
      }
    }
    model.onPersonChange { changePerson() }
  }

  /** Someone else is watching: out of the last one's room, and no longer known to their friends by their name. */
  private fun changePerson() {
    if (_state.value.mode != RoomMode.Off) leave()
    stopLooking()
    dismissed.clear()
    shares = emptyList()
    name = "Guest"
    _state.update {
      it.copy(address = model.mine.get(KEY_ADDRESS) ?: "", code6 = model.mine.get(KEY_CODE) ?: "", notice = null)
    }
    startLooking()
  }

  val active
    get() = _state.value.mode == RoomMode.Hosting || _state.value.mode == RoomMode.Guest

  // ---- Starting and leaving ----

  fun host(port: Int = Relay.DEFAULT_PORT) {
    if (_state.value.mode != RoomMode.Off) return
    val machine = model.serverId
    if (machine.isNullOrEmpty()) {
      _state.update { it.copy(notice = "Connect to your Plex server first: guests watch from it.") }
      return
    }
    val wanted = _state.value.adapter
    val adapter = RoomAddress.adapters().find { it.name == wanted }
    val missing = wanted.isNotEmpty() && adapter == null
    val code = Relay.newCode()
    val key = UUID.randomUUID().toString()
    _state.update { it.copy(mode = RoomMode.Connecting, notice = null, code = code, port = port) }
    // This PC hosts on the port it was passing rooms on from.
    stopForwarding()
    scope.launch {
      fun open(at: Int) =
          try {
            Relay(
                at, code, key, machine = machine, bindAddress = adapter?.address,
                verify = { token ->
                  val ok = runBlocking(Dispatchers.IO) { model.serverAccepts(token) }
                  // plex.tv tells the owner each person's token for the server, so it knows who this is.
                  Relay.Verdict(ok, if (ok) shares.find { it.token.isNotEmpty() && it.token == token }?.name else null)
                },
                ownToken = { model.server?.takeIf { it.machineId == machine }?.token },
            )
          } catch (e: IOException) {
            null
          }
      val started =
          withContext(Dispatchers.IO) {
            // StormLight's rooms-only mode may be passing rooms on from this port: it hears where
            // this room is instead, and passes friends on to it.
            open(port) ?: if (port == Relay.DEFAULT_PORT) open(port + 2) else null
          }
      if (started == null) {
        _state.update {
          it.copy(mode = RoomMode.Off, notice = "Couldn't start a room: port $port is in use by something else.")
        }
        if (_state.value.forwarding) startForwarding()
        return@launch
      }
      // Left again while the room was starting: it isn't wanted any more.
      if (_state.value.mode != RoomMode.Connecting) {
        started.close()
        return@launch
      }
      relay = started
      announcer = runCatching {
        model.deviceToken()?.let { Announcer(started.port, machine, adapter?.address, RoomAnnounce.key(it)) }
      }.getOrNull()
      shareJob = scope.launch {
        while (true) {
          val list = model.sharedUsers()
          if (list != null) shares = list
          _state.update { state ->
            state.copy(invitable = if (list == null && shares.isEmpty()) emptyList() else shares.map { it.name }.distinct().sorted())
          }
          delay(5 * 60_000L)
        }
      }
      _state.update {
        it.copy(
            port = started.port,
            addresses = RoomAddress.local(started.port, adapter),
            notice = if (missing) "The chosen network adapter isn't connected, so the room listens on all of them." else null,
        )
      }
      // A room on one adapter only can't be reached at 127.0.0.1, so the host joins at its address.
      connect("ws://${adapter?.address ?: "127.0.0.1"}:${started.port}${RoomAddress.PATH}", code, key)
    }
  }

  fun join(address: String, code: String) {
    if (_state.value.mode != RoomMode.Off) return
    val url = RoomAddress.parse(address)
    if (url == null) {
      _state.update { it.copy(notice = "That address doesn't look right.") }
      return
    }
    model.mine.set(KEY_ADDRESS, address.trim())
    model.mine.set(KEY_CODE, code.trim().uppercase())
    _state.update {
      it.copy(
          mode = RoomMode.Connecting, notice = null, code = code.trim().uppercase(),
          address = address.trim(), code6 = code.trim().uppercase(),
      )
    }
    scope.launch { connect(url, code.trim().uppercase(), "") }
  }

  private suspend fun connect(url: String, code: String, key: String) {
    val called = model.accountName()
    // Left again, or someone else took over, while Plex was asked.
    if (_state.value.mode != RoomMode.Connecting) return
    name = called?.take(24) ?: name
    val hello =
        Wire.write(Wire.HELLO) {
          writeInt(Wire.VERSION)
          writeUTF(code)
          writeUTF(key)
          writeUTF(name)
        }
    joinCode = code
    roomMachine = null
    connection =
        try {
          RoomConnection(client, url, hello, ::received, ::closed)
        } catch (_: IllegalArgumentException) {
          return end("That address doesn't look right.")
        }
  }

  fun leave() = end(null)

  private fun end(notice: String?) {
    connection?.close()
    connection = null
    relay?.close()
    relay = null
    announcer?.close()
    announcer = null
    shareJob?.cancel()
    shareJob = null
    loop?.cancel()
    loop = null
    members.clear()
    bodies.clear()
    thrown.clear()
    voices.clear()
    watch = null
    opening = null
    apartKey = null
    sentKey = null
    roomMachine = null
    me = -1
    hostId = -1
    if (speed != 1f) {
      speed = 1f
      model.setSpeed(1f)
    }
    _state.update {
      it.copy(mode = RoomMode.Off, people = emptyList(), notice = notice, apart = false, invitable = null, invited = emptySet())
    }
    if (_state.value.forwarding) startForwarding()
  }

  fun setMic(on: Boolean) = _state.update { it.copy(mic = on) }

  // ---- Invitations ----

  /** Hosting: invites [person], or takes the invitation back. They hear at once if their app is open. */
  fun invite(person: String, on: Boolean = person !in _state.value.invited) {
    val invited = if (on) _state.value.invited + person else _state.value.invited - person
    _state.update { it.copy(invited = invited) }
    send(Wire.write(Wire.INVITE) {
      val names = invited.take(200)
      writeByte(names.size)
      names.forEach { writeUTF(it) }
    })
  }

  /** Joins the room this app was invited to: one press, nothing to type. */
  fun acceptInvite() {
    val invite = _state.value.invite ?: return
    dismissed += invite.code
    _state.update { it.copy(invite = null, address = invite.address, code6 = invite.code) }
    join(invite.address, invite.code)
  }

  fun dismissInvite() {
    val invite = _state.value.invite ?: return
    dismissed += invite.code
    _state.update { it.copy(invite = null) }
  }

  /** Joins a room open at a friend's house. */
  fun joinOpen(room: OpenRoom) {
    _state.update { it.copy(address = room.address, code6 = room.code) }
    join(room.address, room.code)
  }

  /**
   * Friends' houses, each with the Plex server its room showed it wanted when this app joined there
   * (after a tab; none for a house remembered before that was kept).
   */
  private fun housesKept(): List<Pair<String, String?>> =
      model.mine.get(KEY_HOUSES).orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }.map {
        it.substringBefore('\t') to it.substringAfter('\t', "").ifEmpty { null }
      }

  private fun houses(): List<String> = housesKept().map { it.first }

  /**
   * Remembers a friend's house once a room there let this app in, to check in on it later, with
   * the Plex server ([machine]) it asked about.
   */
  private fun rememberHouse(address: String, machine: String?) {
    if (address.isBlank()) return
    val kept = housesKept().filter { !it.first.equals(address.trim(), ignoreCase = true) }
    val list = (listOf(address.trim() to machine) + kept).take(MAX_HOUSES)
    model.mine.set(KEY_HOUSES, list.joinToString("\n") { (house, server) -> if (server == null) house else "$house\t$server" })
  }

  /**
   * What to say when a room asks this app to show it can use Plex server [machine], or null to say
   * nothing. A room is whoever answers at an address, so it is told as little as will do:
   * - the account's own server never has its token sent, only proof of knowing it ([nonce] needed);
   * - a check-in nobody started ([house] set) answers only for the server that house's room asked
   *   about when this app joined it, and only where nobody on the way can read the answer.
   */
  private suspend fun plexAnswer(machine: String, nonce: ByteArray?, code: String, url: String, house: String?): ByteArray? {
    if (house != null) {
      val kept = housesKept().firstOrNull { it.first.equals(house, ignoreCase = true) }?.second
      if (kept == null || kept != machine) return null
    }
    val (token, owned) = withContext(Dispatchers.IO) { model.serverAccess(machine) } ?: return null
    if (owned) return nonce?.let { Wire.write(Wire.PROOF) { write(Wire.proof(token, it, code)) } }
    if (house != null && !RoomAddress.guarded(url)) return null
    return Wire.write(Wire.PLEX) { writeUTF(token) }
  }

  private fun java.io.DataInputStream.nonce(): ByteArray? =
      if (available() >= Wire.NONCE) ByteArray(Wire.NONCE).also { readFully(it) } else null

  private fun startLooking() {
    if (model.choosing) return // Nobody to look for yet.
    for (house in houses()) {
      if (lookers[house]?.isActive == true) continue
      lookers[house] = scope.launch { lookAt(house) }
    }
  }

  private fun stopLooking() {
    lookers.values.forEach { it.cancel() }
    lookers.clear()
    seen.clear()
    _state.update { it.copy(openRooms = emptyList(), invite = null) }
  }

  /** Keeps checking in with the house at [address]: what's on there, and whether we're invited. */
  private suspend fun lookAt(address: String) {
    val url = RoomAddress.parse(address) ?: return
    val me = model.accountName()?.take(60) ?: name
    while (true) {
      val ended = CompletableDeferred<String?>()
      var turnedAway = false
      lateinit var looking: RoomConnection
      val hello = Wire.write(Wire.LOOK) {
        writeInt(Wire.VERSION)
        writeUTF(me)
      }
      looking =
          RoomConnection(
              client, url, hello,
              onMessage = { message ->
                val input = Wire.read(message)
                when (message[0].toInt()) {
                  Wire.NEED_PLEX -> {
                    val machine = input.readUTF()
                    val nonce = input.nonce()
                    scope.launch {
                      val answer = plexAnswer(machine, nonce, "", url, house = address)
                      if (answer != null) looking.send(answer)
                      else {
                        // Closing it here isn't told back, so say it's over: the next look comes later.
                        turnedAway = true
                        looking.close()
                        ended.complete(null)
                      }
                    }
                  }
                  Wire.ROOM -> {
                    val room = OpenRoom(address, input.readUTF(), input.readUTF(), input.readUnsignedByte(), input.readUTF(), input.readBoolean())
                    scope.launch { heard(room) }
                  }
                  Wire.REJECT -> turnedAway = true
                }
              },
              onClosed = { ended.complete(it) },
              pingMs = 15_000,
          )
      try {
        ended.await()
      } finally {
        looking.close()
        withContext(NonCancellable) { forget(address) }
      }
      // Nobody hosting, or not let in: check again in a while.
      delay(if (turnedAway) 60_000 else 20_000)
    }
  }

  /** What each house said last, by address. Touched on the main thread only. */
  private val seen = LinkedHashMap<String, OpenRoom>()

  private fun heard(room: OpenRoom) {
    if (_state.value.mode != RoomMode.Off) return
    seen[room.address] = room
    val fresh = room.invited && room.code !in dismissed && _state.value.invite?.code != room.code
    _state.update { state ->
      state.copy(
          openRooms = shownRooms(),
          invite = when {
            fresh -> room
            state.invite?.code == room.code && !room.invited -> null // Taken back.
            else -> state.invite
          },
      )
    }
  }

  private fun forget(address: String) {
    if (seen.remove(address) == null) return
    _state.update { state ->
      state.copy(openRooms = shownRooms(), invite = state.invite?.takeIf { invite -> seen.values.any { it.code == invite.code } })
    }
  }

  /** The same house can be known by two addresses (at home and from outside): one room, one code. */
  private fun shownRooms() = seen.values.distinctBy { it.code }

  // ---- Passing rooms on (PC) ----

  /** Lets this device pass rooms on from others in the house; called by the PC app at start. */
  fun offerForwarding() {
    val on = store.get(KEY_FORWARD) != "off"
    _state.update { it.copy(canForward = true, forwarding = on) }
    if (on) startForwarding()
  }

  /** Switches passing rooms on, and remembers it. */
  fun setForwarding(on: Boolean) {
    store.set(KEY_FORWARD, if (on) null else "off")
    _state.update { it.copy(forwarding = on) }
    if (on && _state.value.mode == RoomMode.Off) startForwarding() else if (!on) stopForwarding()
  }

  private fun startForwarding() {
    if (forwardWatch != null) return
    forwardWatch = scope.launch {
      while (true) {
        if (forwarder == null) {
          val adapter = RoomAddress.adapters().find { it.name == _state.value.adapter }
          forwarder =
              try {
                RoomForwarder(
                    Relay.DEFAULT_PORT, { model.serverId ?: store.get(KEY_SERVER) }, adapter?.address,
                    key = { model.deviceToken()?.let(RoomAnnounce::key) },
                )
              } catch (e: IOException) {
                null
              }
          val problem =
              if (forwarder == null) "Port ${Relay.DEFAULT_PORT} is in use, maybe by StormLight's rooms-only mode, which passes rooms on by itself." else null
          if (problem != _state.value.forwardProblem) _state.update { it.copy(forwardProblem = problem) }
        }
        val to = forwarder?.passingTo
        if (to != _state.value.passingTo) _state.update { it.copy(passingTo = to) }
        // Something else has the port: try again now and then, in case it lets go.
        delay(if (forwarder == null) 10_000 else 1_000)
      }
    }
  }

  private fun stopForwarding() {
    forwardWatch?.cancel()
    forwardWatch = null
    forwarder?.close()
    forwarder = null
    _state.update { it.copy(passingTo = null, forwardProblem = null) }
  }

  /** Looks again for network adapters, for the hosting choices. */
  fun refreshAdapters() {
    scope.launch {
      val found = withContext(Dispatchers.IO) { RoomAddress.adapters() }
      _state.update { it.copy(adapters = found) }
    }
  }

  /** Hosts on adapter [name] only, or on all of them when it's empty (Auto). */
  fun chooseAdapter(name: String) {
    store.set(KEY_ADAPTER, name.ifEmpty { null })
    _state.update { it.copy(adapter = name) }
  }

  // ---- The join form ----

  fun editAddress(text: String) = _state.update { it.copy(address = text.take(200), typingAddress = true) }

  fun editCode(text: String) =
      _state.update { it.copy(code6 = text.uppercase().filter(Char::isLetterOrDigit).take(6), typingAddress = false) }

  fun typeInto(address: Boolean) = _state.update { it.copy(typingAddress = address) }

  /** Typing from a keyboard drawn in the headset. */
  fun type(text: String) = _state.value.let { if (it.typingAddress) editAddress(it.address + text) else editCode(it.code6 + text) }

  fun erase() = _state.value.let { if (it.typingAddress) editAddress(it.address.dropLast(1)) else editCode(it.code6.dropLast(1)) }

  fun dismissNotice() = _state.update { it.copy(notice = null) }

  /** A guest who closed the film starts watching along again. */
  fun watchAlong() {
    apartKey = null
    _state.update { it.copy(apart = false) }
  }

  // ---- Messages, on OkHttp's thread ----

  private fun received(message: ByteArray) {
    val type = message[0].toInt()
    val input = Wire.read(message)
    when (type) {
      Wire.WELCOME -> {
        me = input.readUnsignedByte()
        val colour = input.readUnsignedByte()
        hostId = input.readUnsignedByte()
        members.clear()
        members[me] = Person(me, name, colour, host = relay != null, me = true)
        if (relay != null) hostId = me
        repeat(input.readUnsignedByte()) {
          val id = input.readUnsignedByte()
          members[id] = Person(id, input.readUTF(), input.readUnsignedByte(), host = id == hostId)
        }
        input.readUTF().takeIf { it.isNotBlank() }?.let { shown -> members[me] = members.getValue(me).copy(name = shown) }
        scope.launch {
          if (relay == null) rememberHouse(_state.value.address, roomMachine)
          _state.update { it.copy(mode = if (relay != null) RoomMode.Hosting else RoomMode.Guest, notice = null) }
          publishPeople()
          if (relay != null) send(Wire.write(Wire.PLACE) { writeByte(model.cinema.value.environment.ordinal) })
          loop?.cancel()
          loop = scope.launch { run() }
        }
      }
      Wire.NEED_PLEX -> {
        val machine = input.readUTF()
        val nonce = input.nonce()
        val asked = connection
        scope.launch {
          val url = RoomAddress.parse(_state.value.address).orEmpty()
          val answer = plexAnswer(machine, nonce, joinCode, url, house = null)
          if (asked !== connection) return@launch
          when {
            answer != null -> {
              roomMachine = machine
              asked?.send(answer)
            }
            // Its own server, and a host too old to check that without being sent the token.
            model.serverAccess(machine)?.second == true -> end(OLD_HOST)
            else -> end(Relay.NOT_ON_SERVER)
          }
        }
      }
      Wire.REJECT -> {
        val reason = input.readUTF()
        scope.launch { end(reason) }
      }
      Wire.JOINED -> {
        val id = input.readUnsignedByte()
        members[id] = Person(id, input.readUTF(), input.readUnsignedByte(), host = id == hostId)
        scope.launch {
          publishPeople()
          // The newcomer hears at once what is playing.
          if (relay != null) sentAt = 0
        }
      }
      Wire.LEFT -> {
        val id = input.readUnsignedByte()
        members.remove(id)
        bodies.remove(id)
        voices.remove(id)
        scope.launch { publishPeople() }
      }
      else -> {
        val from = input.readUnsignedByte()
        when (type) {
          Wire.POSE -> pose(from, input)
          Wire.VOICE -> {
            val samples = input.readUnsignedShort()
            val data = input.readBytes()
            if (samples <= Voice.FRAME * 4) voices.add(from, Adpcm.decode(data, samples))
          }
          Wire.THROW -> {
            val list = List(input.readUnsignedByte().coerceAtMost(Wire.MAX_THROWN)) {
              Thrown(Snack.entries[input.readUnsignedByte().coerceIn(0, Snack.entries.size - 1)], input.v3(), input.v3())
            }
            thrown.add(list)
          }
          Wire.PLACE -> {
            val environment = Environment.entries.getOrNull(input.readUnsignedByte()) ?: return
            scope.launch {
              val cinema = model.cinema.value
              if (cinema.environment != environment) model.followCinema(cinema.copy(environment = environment))
            }
          }
          Wire.WATCH -> {
            val heard =
                Watch(
                    input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(),
                    input.readLong(), input.readLong(), input.readBoolean(),
                )
            // Only the host says what to watch, only from the Plex server the room asked this app
            // about on the way in, and only by a film's number: nothing else is followed.
            val wanted = roomMachine
            val fair = from == hostId && heard.key.all(Char::isDigit) && (wanted == null || heard.machine == wanted)
            if (fair) watch = heard
          }
        }
      }
    }
  }

  private fun closed(reason: String?) {
    scope.launch {
      val was = _state.value.mode
      if (was == RoomMode.Off) return@launch
      end(
          when {
            was == RoomMode.Connecting -> "Couldn't reach the room${reason?.let { ": $it" } ?: "."}"
            relay == null -> "The room has closed."
            else -> "The room stopped unexpectedly."
          },
      )
    }
  }

  private fun publishPeople() {
    val talking = voices.talking()
    _state.update { state ->
      state.copy(
          people =
              members.values
                  .sortedWith(compareBy({ !it.host }, { it.id }))
                  .map { it.copy(talking = it.id in talking) },
      )
    }
  }

  private fun send(message: ByteArray) = connection?.send(message) ?: false

  // ---- Keeping in step, on the main thread ----

  private suspend fun run() {
    var ticks = 0
    while (true) {
      if (_state.value.mode == RoomMode.Hosting) lead() else follow()
      keepOwnChair()
      if (ticks++ % 2 == 0) {
        val talking = voices.talking()
        if (_state.value.people.any { (it.id in talking) != it.talking }) publishPeople()
      }
      delay(250)
    }
  }

  /** The host tells everyone what is playing whenever it changes, and every couple of seconds. */
  private fun lead() {
    val connection = connection ?: return
    // A file of the host's own, or a StormAmp video, isn't on the Plex server for anyone else to play: the room
    // sees nothing playing, and isn't told its name or where it is.
    val playing = model.playing.value?.takeUnless { it.isOutside }
    val key = playing?.item?.ratingKey?.takeIf { playing.plan != null }
    val position = if (key != null) model.player.positionMs else 0L
    val now = connection.relayNow()
    val isPlaying = playing?.playing == true && playing.buffering.not()
    val expected = if (sentPlaying) sentPosition + (now - sentAt) else sentPosition
    val changed = key != sentKey || isPlaying != sentPlaying || abs(position - expected) > 1_500
    if (!changed && now - sentAt < 2_000) return
    sentKey = key
    sentPlaying = isPlaying
    sentAt = now
    sentPosition = position
    send(Wire.write(Wire.WATCH) {
      writeUTF(model.serverId ?: "")
      writeUTF(model.server?.name ?: "")
      writeUTF(key ?: "")
      writeUTF(playing?.item?.title ?: "")
      writeLong(position)
      writeLong(now)
      writeBoolean(isPlaying)
    })
  }

  /** A guest plays what the host plays, at the same moment. */
  private fun follow() {
    val connection = connection ?: return
    val watch = watch ?: return
    if (apartKey != null) {
      if (watch.key == apartKey) return
      apartKey = null
      _state.update { it.copy(apart = false) }
    }
    val playing = model.playing.value
    if (watch.key.isEmpty()) {
      opening = null
      if (playing != null) model.followClose()
      return
    }
    if (model.serverId != watch.machine) {
      if (switching) return
      switching = true
      scope.launch {
        if (!model.switchServer(watch.machine)) {
          _state.update {
            it.copy(
                notice =
                    "The host is watching from ${watch.server.ifBlank { "a Plex server" }}, which your Plex " +
                        "account can't use. Ask the host to share their library with you.",
            )
          }
          delay(30_000)
        }
        switching = false
      }
      return
    }
    val now = connection.relayNow()
    if (playing == null || playing.item.ratingKey != watch.key) {
      // Still starting. If it never did (the server didn't answer), it's tried again after a while.
      val clock = System.currentTimeMillis()
      if (opening == watch.key && (playing != null || clock - openingAt < 10_000)) return
      opening = watch.key
      openingAt = clock
      // It takes a moment to start, so it starts a moment ahead.
      model.followOpen(watch.key, watch.position(now) + if (watch.playing) 1_500 else 0, watch.playing)
      return
    }
    opening = null
    if (playing.plan == null || playing.buffering) return
    if (playing.playing != watch.playing) model.followPlaying(watch.playing)
    val drift = model.player.positionMs - watch.position(now)
    this.drift = drift
    val clock = System.currentTimeMillis()
    when {
      !watch.playing -> {
        setSpeed(1f)
        if (abs(drift) > 1_000 && clock - lastSeek > 2_000) {
          lastSeek = clock
          model.followSeek(watch.positionMs)
        }
      }
      abs(drift) > 2_500 -> {
        setSpeed(1f)
        if (clock - lastSeek > 4_000) {
          lastSeek = clock
          model.followSeek(watch.position(now) + 400)
        }
      }
      // Small differences are made up by playing a touch faster or slower, which no one notices.
      abs(drift) > 60 -> setSpeed(1f - (drift / 4_000f).coerceIn(-0.05f, 0.05f))
      else -> setSpeed(1f)
    }
  }

  private fun setSpeed(value: Float) {
    if (abs(value - speed) < 0.004f) return
    speed = value
    model.setSpeed(value)
  }

  /** Two people never share a chair: whoever came later moves to the nearest free one. */
  private fun keepOwnChair() {
    val settings = model.cinema.value
    val venue = Venue.of(settings.environment) ?: return
    val mine = CinemaLayout.chair(settings)
    val clash = bodies.entries.any { (id, drawn) ->
      drawn.body.environment == settings.environment && drawn.body.chair == mine && (id == hostId || id < me) && me != hostId
    }
    if (!clash) return
    val taken = takenChairs(settings.environment)
    val free = venue.chairs.indices
        .filter { it != mine && it !in taken }
        .minByOrNull { (venue.chairs[it] - venue.chairs[mine]).length() } ?: return
    model.followCinema(CinemaLayout.jumped(settings, free))
  }

  private fun takenChairs(environment: Environment) =
      bodies.values.filter { it.body.environment == environment }.map { it.body.chair }.toSet()

  /** True when someone else sits in chair [index] of the place shown now. */
  fun taken(index: Int) = active && index in takenChairs(model.cinema.value.environment)

  // ---- The viewer's own choices ----

  override val following: Boolean
    get() = _state.value.mode == RoomMode.Guest && apartKey == null

  // Only the host controls playback: a guest's buttons do nothing while in a room.

  override fun play(item: MediaItem, startMs: Long): Boolean {
    if (_state.value.mode != RoomMode.Guest) return false
    _state.update { it.copy(notice = "Only the host chooses what to watch. Leave the room to watch on your own.") }
    return true
  }

  override fun setPlaying(playing: Boolean): Boolean = _state.value.mode == RoomMode.Guest

  override fun seek(positionMs: Long): Boolean = _state.value.mode == RoomMode.Guest

  override fun close(): Boolean {
    if (_state.value.mode != RoomMode.Guest) return false
    // Only this guest stops watching; the others carry on.
    apartKey = watch?.key
    if (apartKey != null) _state.update { it.copy(apart = true) }
    return false
  }

  override fun placeChanged(environment: Environment) {
    if (active) send(Wire.write(Wire.PLACE) { writeByte(environment.ordinal) })
  }

  // ---- Bodies ----

  /** Sends where the viewer's head and hands are, a few times a second. Call every frame. */
  fun update(settings: CinemaSettings, head: Head?, hands: List<HandState>) {
    if (!active || head == null) return
    val now = System.currentTimeMillis()
    voices.listener = head.at
    voices.listenerYaw = atan2(head.forward.x, head.forward.z) / DEGREES
    if (now - lastPose < 50) return
    lastPose = now
    val (origin, facing) = frame(settings, CinemaLayout.chair(settings), -1)
    // A headset that has lost tracking says its head is somewhere else entirely: it sits as usual.
    val near = local(head.at - origin, facing).takeIf { it.length() < 2.5f }
    send(Wire.write(Wire.POSE) {
      writeByte(settings.environment.ordinal)
      writeShort(CinemaLayout.chair(settings))
      writeBoolean(settings.snacks)
      v3(near ?: V3(0f, CinemaLayout.eyeHeight(settings) - 0.05f, 0.05f))
      v3(if (near != null) local(head.forward, facing) else V3(0f, 0f, 1f))
      v3(if (near != null) local(head.up, facing) else V3(0f, 1f, 0f))
      val tracked = hands.map { local(it.at - origin, facing) to it.holding }.filter { it.first.length() < 2.5f }.take(2)
      writeByte(tracked.size)
      for ((at, holding) in tracked) {
        v3(at)
        writeByte(holding?.ordinal ?: 255)
      }
    })
  }

  private fun pose(from: Int, input: java.io.DataInputStream) {
    val environment = Environment.entries.getOrNull(input.readUnsignedByte()) ?: return
    val chair = input.readShort().toInt()
    val snacks = input.readBoolean()
    val head = input.v3()
    val forward = input.v3()
    val up = input.v3()
    val hands = List(input.readUnsignedByte().coerceAtMost(2)) {
      input.v3() to Snack.entries.getOrNull(input.readUnsignedByte())
    }
    // What a well-behaved app never sends is dropped: a body far from its seat or made of numbers
    // that aren't numbers (which would also silence everyone's voices), or a seat that isn't there.
    val near = { v: V3 -> v.x.isFinite() && v.y.isFinite() && v.z.isFinite() && v.length() < 3f }
    if (!near(head) || !near(forward) || !near(up) || hands.any { !near(it.first) }) return
    val seats = Venue.of(environment)?.chairs?.size
    if (seats != null && chair !in 0 until seats) return
    val body = Body(environment, chair, snacks, head, forward, up, hands)
    val drawn = bodies[from]
    if (drawn == null || drawn.body.environment != environment || drawn.body.chair != chair) bodies[from] = Drawn(body)
    else drawn.body = body
  }

  /**
   * Where seat [chair] is and which way it faces. In places without seats, everyone stands in one
   * row that's the same for all: the spot of person [id] relative to the viewer's own.
   */
  private fun frame(settings: CinemaSettings, chair: Int, id: Int): Pair<V3, Float> {
    val venue = Venue.of(settings.environment)
    if (venue != null && chair in venue.chairs.indices) {
      val at = venue.chairs[chair]
      return at to venue.facing(at)
    }
    val row = members.keys.toList()
    return V3(rowSpot(id, row, hostId) - rowSpot(me, row, hostId), 0f, 0f) to 0f
  }

  /** Everyone else, to draw this frame, after [seconds] since the last. */
  fun figures(settings: CinemaSettings, seconds: Float): List<Figure> {
    if (!active) return emptyList()
    val out = ArrayList<Figure>()
    val smooth = 1f - exp(-seconds * 14f)
    val others = bodies.entries.filter { it.value.body.environment == settings.environment }.sortedBy { it.key }
    for (entry in others) {
      val (id, drawn) = entry
      val body = drawn.body
      val colour = members[id]?.colour ?: id
      drawn.head = mix(drawn.head, body.head, smooth)
      drawn.forward = mix(drawn.forward, body.forward, smooth).normalized()
      drawn.up = mix(drawn.up, body.up, smooth).normalized()
      drawn.hands = body.hands.mapIndexed { i, hand ->
        val was = drawn.hands.getOrNull(i)
        if (hand == null) null else if (was == null) hand.first else mix(was, hand.first, smooth)
      }
      val (origin, facing) = frame(settings, body.chair, id)
      val head = origin + CinemaLayout.turn(drawn.head, facing, 0f)
      val forward = CinemaLayout.turn(drawn.forward, facing, 0f)
      val up = CinemaLayout.turn(drawn.up, facing, 0f)
      val (yaw, pitch, roll) = angles(forward, up)
      voices.places[id] = head
      out += Figure("head$colour", AvatarModels.head(colour), head, yaw, pitch, roll)
      // The body hangs below the head and turns with it, without leaning.
      val flat = V3(forward.x, 0f, forward.z).normalized()
      out += Figure("body$colour", AvatarModels.body(colour), head + V3(0f, -0.2f, 0f) - flat * 0.06f, yaw, 0f)
      // Where everyone stands they have legs too, with their feet on the floor (or through it, crouching).
      if (Venue.of(settings.environment)?.standing == true) {
        val hips = min(head.y - AvatarModels.HIPS, origin.y + AvatarModels.LEGS)
        out += Figure("legs", AvatarModels.legs, V3(head.x, hips, head.z) - flat * 0.06f, yaw, 0f)
      }
      for ((i, hand) in drawn.hands.withIndex()) {
        hand ?: continue
        val at = origin + CinemaLayout.turn(hand, facing, 0f)
        out += Figure("hand$colour", AvatarModels.hand(colour), at, yaw, 0f)
        when (body.hands.getOrNull(i)?.second) {
          Snack.Tomato -> out += Figure("Tomato", SnackModels.tomato, at + V3(0f, 0.035f, 0f), yaw, 0f)
          Snack.Popcorn -> for (k in 0 until 3) {
            out += Figure("Popcorn", SnackModels.popcorn, at + V3(0.015f * (k - 1), 0.03f, 0.01f * k), yaw + k * 70f, 20f)
          }
          else -> {}
        }
      }
      // Their bowl and tub, on their armrests.
      if (body.snacks) {
        Snacks.tray(settings.copy(chair = body.chair))?.let { (basket, tub) ->
          out += Figure.of(basket)
          out += Figure.of(tub)
        }
      }
    }
    return out
  }

  // ---- Throwing ----

  /** Tells the others about something the viewer threw. */
  fun threw(list: List<Thrown>) {
    if (!active) return
    send(Wire.write(Wire.THROW) {
      writeByte(list.size.coerceAtMost(20))
      for (t in list.take(20)) {
        writeByte(t.kind.ordinal)
        v3(t.at)
        v3(t.velocity)
      }
    })
  }

  /** What the others threw since last time. */
  fun takeThrown(): List<Thrown> {
    val out = ArrayList<Thrown>()
    while (true) out += thrown.poll() ?: break
    return out
  }

  // ---- Voice ----

  /** One frame from the microphone: [Voice.FRAME] samples. Any thread. */
  fun microphone(frame: ShortArray) {
    if (!active || !_state.value.mic) return
    if (!gate.pass(frame)) return
    val data = Adpcm.encode(frame)
    send(Wire.write(Wire.VOICE) {
      writeShort(frame.size)
      write(data)
    })
  }

  /** One frame of everyone's voices, in stereo. Any thread. Returns false while no one talks. */
  fun speaker(out: ShortArray): Boolean = active && voices.mix(out)

  companion object {
    private const val KEY_ADDRESS = "room_address"
    private const val KEY_CODE = "room_code"
    private const val KEY_ADAPTER = "room_adapter"
    private const val KEY_FORWARD = "room_forward"
    private const val KEY_HOUSES = "room_houses"
    private const val MAX_HOUSES = 5
    /** The app's own record of the Plex server it uses, by machine id. */
    const val KEY_SERVER = "server"
    /** The app's own record of the Plex account's token, which announcements in the house are signed by. */
    const val KEY_ACCOUNT = "token"
    private const val OLD_HOST =
        "The host's StormLight is older than this one and can't check your own Plex server safely. Ask them to update."
    private const val DEGREES = PI.toFloat() / 180

    private fun java.io.DataOutputStream.v3(v: V3) {
      writeFloat(v.x)
      writeFloat(v.y)
      writeFloat(v.z)
    }

    private fun java.io.DataInputStream.v3() = V3(readFloat(), readFloat(), readFloat())

    private fun mix(a: V3, b: V3, t: Float) = a + (b - a) * t

    /** Undoes turning by [facing] degrees to the right. */
    private fun local(v: V3, facing: Float) = CinemaLayout.turn(v, -facing, 0f)

    /** Yaw, pitch and roll in degrees for a head looking along [forward] with [up] on top. */
    fun angles(forward: V3, up: V3): Triple<Float, Float, Float> {
      val f = forward.normalized()
      val yaw = atan2(f.x, f.z) / DEGREES
      val pitch = asin(f.y.coerceIn(-1f, 1f)) / DEGREES
      val right = CinemaLayout.turn(V3(1f, 0f, 0f), yaw, pitch)
      val level = CinemaLayout.turn(V3(0f, 1f, 0f), yaw, pitch)
      val roll = atan2(-up.dot(right), up.dot(level)) / DEGREES
      return Triple(yaw, pitch, roll)
    }
  }
}

/**
 * How far to the right person [id] stands in the row everyone shares where there are no seats:
 * the host in the middle, then the others by their number in the room, right, left, right...
 * Every device works it out the same way, so whoever is on someone's right sees them on their left.
 */
internal fun rowSpot(id: Int, everyone: Collection<Int>, host: Int): Float {
  val order = everyone.sortedWith(compareBy<Int>({ it != host }, { it }))
  val k = order.indexOf(id)
  if (k <= 0) return 0f
  return ((k + 1) / 2) * ROW_GAP * if (k % 2 == 1) 1 else -1
}

/** Between neighbours in the row, in metres. */
internal const val ROW_GAP = 0.9f
