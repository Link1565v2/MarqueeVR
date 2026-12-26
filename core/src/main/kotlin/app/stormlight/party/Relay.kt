package app.stormlight.party

import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The room, run inside the host's app: it lets people in who know the code, and passes what each
 * member sends on to the others. It keeps the place and what is playing, for people who join late.
 */
class Relay(
    port: Int,
    private val code: String,
    /** Proves the host is the host: only their own app knows it. */
    private val hostKey: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The host's Plex server, by its machine id. */
    private val machine: String = "",
    /**
     * Checks a token with the host's Plex server. Guests must have one that's good there: only
     * people the server is shared with get in. Null lets anyone with the code in (for tests).
     */
    private val verify: ((String) -> Verdict)? = null,
    /** Listens on this address only, or on every adapter when null. */
    bindAddress: String? = null,
    /**
     * The host's own token for its Plex server. Another device signed in to the same Plex account
     * proves it knows this instead of sending it ([Wire.PROOF]). Null when there's none to check by.
     */
    private val ownToken: (() -> String?)? = null,
) : Closeable {
  /** What the host's Plex server said about a token: good or not, and whose it is when known. */
  data class Verdict(val ok: Boolean, val name: String? = null, val reason: String? = null)

  /** One connection, admitted or not, and when it is given up on unless it has moved on by then. */
  private class Conn(val socket: Socket, @Volatile var until: Long)

  /** Things that happened lately, to slow down whoever keeps doing them. */
  private class Recent(private val many: Int, private val clock: () -> Long) {
    private val times = ArrayDeque<Long>()

    fun add() = synchronized(times) { times.addLast(clock()) }

    fun many(): Boolean = synchronized(times) {
      val now = clock()
      while (times.isNotEmpty() && now - times.first() > 60_000) times.removeFirst()
      times.size >= many
    }
  }

  /** A friend's app checking in from outside the room, to see what's on and hear invites. */
  private class Watcher(val name: String, val socket: ServerWebSocket) {
    val outbox = ArrayBlockingQueue<ByteArray>(4)
    @Volatile var open = true
  }

  private class Member(
      val id: Int, val name: String, val colour: Int, val socket: ServerWebSocket, val isHost: Boolean,
  ) {
    val outbox = ArrayBlockingQueue<ByteArray>(OUTBOX)
    @Volatile var open = true
    // What it has sent in the current second, to catch a member flooding the room.
    var second = 0L
    var messages = 0
    var bytes = 0
    var places = 0
  }

  private val server = ServerSocket().apply {
    reuseAddress = true
    bind(if (bindAddress == null) InetSocketAddress(port) else InetSocketAddress(bindAddress, port))
  }
  private val lock = Any()
  private val members = LinkedHashMap<Int, Member>()
  private var hostId = -1
  private var place: ByteArray? = null
  private var watch: ByteArray? = null
  @Volatile private var closed = false
  private val watchers = ArrayList<Watcher>()
  private var invited = emptySet<String>()
  private var shownTitle = ""
  private val connections = AtomicInteger()
  /** Every connection there is, so none outstays its welcome and all end with the room. */
  private val open = java.util.concurrent.ConcurrentHashMap.newKeySet<Conn>()
  private val random = java.security.SecureRandom()
  /**
   * Recent wrong codes and failed Plex checks, from anyone. Friends arrive through nginx or a PC
   * that passes them on, so they can't be told apart by address: once there have been many, each
   * further wrong try is made to wait instead, which makes guessing hopeless and still lets the
   * right code straight in.
   */
  private val wrongCodes = Recent(MAX_WRONG_CODES, clock)
  private val failedChecks = Recent(MAX_FAILED_CHECKS, clock)

  /** The port it listens on, which is the one asked for unless that was 0. */
  val port: Int = server.localPort

  init {
    thread(name = "StormLight room", isDaemon = true) {
      while (!closed) {
        val socket = try { server.accept() } catch (_: IOException) { break }
        // A pile of connections that never join would otherwise each hold a thread.
        if (connections.incrementAndGet() > MAX_CONNECTIONS) {
          connections.decrementAndGet()
          runCatching { socket.close() }
          continue
        }
        thread(name = "StormLight member", isDaemon = true) {
          try { serve(socket) } finally { connections.decrementAndGet() }
        }
      }
    }
    // A connection that dawdles (a hello that never comes, pings and nothing else, a reply it never
    // reads) is closed when its time is up, whatever its thread is waiting on.
    thread(name = "StormLight room watch", isDaemon = true) {
      while (!closed) {
        val now = System.nanoTime()
        for (conn in open) if (now - conn.until > 0) runCatching { conn.socket.close() }
        try { Thread.sleep(1_000) } catch (_: InterruptedException) { break }
      }
    }
  }

  private fun Conn.allow(seconds: Int) {
    until = System.nanoTime() + seconds * 1_000_000_000L
  }

  val memberCount
    get() = synchronized(lock) { members.size }

  private fun serve(socket: Socket) {
    var member: Member? = null
    val conn = Conn(socket, 0).apply { allow(HELLO_SECONDS) }
    open += conn
    try {
      socket.tcpNoDelay = true
      // Someone who connects and says nothing is let go.
      socket.soTimeout = 10_000
      val ws = ServerWebSocket.accept(socket) ?: return socket.close()
      val hello = ws.read() ?: return ws.close()
      if (hello.isNotEmpty() && hello[0].toInt() == Wire.LOOK) return look(conn, ws, hello)
      if (hello.isEmpty() || hello[0].toInt() != Wire.HELLO) return ws.close()
      val (version, code, key, name) =
          Wire.read(hello).run { listOf(readInt().toString(), readUTF(), readUTF(), readUTF()) }
      val isHost = same(key, hostKey)
      val reason =
          when {
            version.toInt() != Wire.VERSION -> "The host has a different version of StormLight."
            !isHost && !same(code.trim().uppercase(), this.code) -> {
              // After many wrong codes each further one waits, so nobody can guess their way in.
              if (wrongCodes.many()) Thread.sleep(SLOW_MS)
              wrongCodes.add()
              "That room code isn't right."
            }
            memberCount >= MAX_MEMBERS -> FULL
            else -> null
          }
      if (reason != null) return reject(ws, reason)
      val verdict = if (!isHost && verify != null) onServer(conn, ws, verify, this.code) else Verdict(true)
      if (!verdict.ok) return reject(ws, verdict.reason ?: NOT_ON_SERVER)
      // The name Plex gives them, when the host's Plex knows it, so nobody can pose as someone else.
      // (Others may have come in while Plex was asked, so the room can be full by now.)
      member = admit(ws, (verdict.name ?: name).take(24).ifBlank { "Guest" }, isHost) ?: return reject(ws, FULL)
      // Clients ping every couple of seconds; silence for longer than this means they've gone.
      socket.soTimeout = 20_000
      while (!closed) {
        conn.allow(IDLE_SECONDS)
        val message = ws.read() ?: break
        if (message.isEmpty()) continue
        if (flooding(member, message.size)) break
        handle(member, message)
      }
    } catch (_: SocketTimeoutException) {
    } catch (_: IOException) {
    } catch (_: InterruptedException) {
    } catch (_: RuntimeException) {
      // Nothing a stranger sends may take the host's app down with it: they are just let go.
    } finally {
      open -= conn
      member?.let { leave(it) }
      runCatching { socket.close() }
    }
  }

  private fun reject(ws: ServerWebSocket, reason: String) {
    ws.send(Wire.write(Wire.REJECT) { writeUTF(reason) })
    Thread.sleep(200) // Let the reason arrive before the connection closes.
    ws.close()
  }

  /**
   * Asks a guest to prove they can use the host's Plex server, and checks their answer with the
   * server itself. The token is used for that one check and kept nowhere.
   */
  private fun onServer(conn: Conn, ws: ServerWebSocket, verify: (String) -> Verdict, code: String): Verdict {
    val no = Verdict(false)
    val nonce = ByteArray(Wire.NONCE).also(random::nextBytes)
    ws.send(Wire.write(Wire.NEED_PLEX) {
      writeUTF(machine)
      write(nonce)
    })
    conn.socket.soTimeout = 20_000 // Their app asks plex.tv first.
    conn.allow(CHECK_SECONDS)
    val until = clock() + 20_000
    while (clock() < until) {
      val message = ws.read() ?: return no
      if (message.isEmpty() || message[0].toInt() == Wire.PING) continue
      // Many failed checks lately: each further one waits, so the host's Plex server isn't pestered.
      if (failedChecks.many()) Thread.sleep(SLOW_MS)
      val verdict =
          when (message[0].toInt()) {
            Wire.PLEX -> {
              val token = Wire.read(message).readUTF()
              if (token.isBlank()) no else runCatching { verify(token) }.getOrDefault(no)
            }
            // The host's own account on another device: it shows it knows the token, without sending it.
            Wire.PROOF -> {
              val mine = ownToken?.invoke()
              val shown = message.copyOfRange(1, message.size)
              if (mine != null && java.security.MessageDigest.isEqual(shown, Wire.proof(mine, nonce, code))) Verdict(true)
              else Verdict(false, reason = OWNER_ELSEWHERE)
            }
            else -> no
          }
      if (!verdict.ok) failedChecks.add()
      return verdict
    }
    return no
  }

  // ---- Friends checking in ----

  /**
   * A friend's app checking in: once it proves it's on the host's Plex server, it hears what's on
   * (and the code), and hears straight away when the host invites it.
   */
  private fun look(conn: Conn, ws: ServerWebSocket, hello: ByteArray) {
    val socket = conn.socket
    val (version, claimed) = Wire.read(hello).run { readInt() to readUTF() }
    if (version != Wire.VERSION) return reject(ws, "The host has a different version of StormLight.")
    val verdict = if (verify != null) onServer(conn, ws, verify, "") else Verdict(true)
    if (!verdict.ok) return reject(ws, verdict.reason ?: NOT_ON_SERVER)
    val watcher = Watcher((verdict.name ?: claimed).take(60), ws)
    val room = synchronized(lock) {
      if (watchers.size >= MAX_WATCHERS) null
      else {
        watchers += watcher
        watcher.outbox.offer(roomFor(watcher))
        true
      }
    }
    // (Said outside the lock: turning someone away takes a moment, and the whole room waits on the lock.)
    if (room == null) return reject(ws, "Too many people are checking in. Try again soon.")
    thread(name = "StormLight lobby sender", isDaemon = true) {
      try {
        while (watcher.open && !closed) {
          val message = watcher.outbox.poll(1, TimeUnit.SECONDS) ?: continue
          ws.send(message)
        }
      } catch (_: IOException) {
      } catch (_: InterruptedException) {
      } finally {
        ws.close()
      }
    }
    try {
      socket.soTimeout = 40_000 // Their app pings now and then.
      while (watcher.open && !closed) {
        conn.allow(LOOK_SECONDS)
        val message = ws.read() ?: break
        if (message.isNotEmpty() && message[0].toInt() == Wire.PING) {
          val sent = Wire.read(message).readLong()
          watcher.outbox.offer(Wire.write(Wire.PONG) {
            writeLong(sent)
            writeLong(clock())
          })
        }
      }
    } finally {
      watcher.open = false
      synchronized(lock) { watchers.remove(watcher) }
    }
  }

  /** What [watcher] is told about the room. Call holding the lock. */
  private fun roomFor(watcher: Watcher): ByteArray {
    val host = members[hostId]
    return Wire.write(Wire.ROOM) {
      writeUTF(host?.name.orEmpty())
      writeUTF(shownTitle)
      writeByte(members.size)
      writeUTF(code)
      writeBoolean(watcher.name.lowercase() in invited)
    }
  }

  /** Tells everyone checking in that something changed. Call holding the lock. */
  private fun tellWatchers() {
    for (watcher in watchers) {
      // A full queue already holds news; they'll hear the latest next time.
      watcher.outbox.offer(roomFor(watcher))
    }
  }

  /** Compares in the same time whatever matches, so timing gives nothing away. */
  private fun same(a: String, b: String) =
      java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

  /**
   * True when [member] sends far more than anyone does (poses, voice and pings are about 75 small
   * messages a second): they're let go, so they can't push everyone else's queues over.
   */
  private fun flooding(member: Member, size: Int): Boolean {
    val second = clock() / 1000
    if (second != member.second) {
      member.second = second
      member.messages = 0
      member.bytes = 0
      member.places = 0
    }
    member.messages++
    member.bytes += size
    return member.messages > MAX_MESSAGES_PER_SECOND || member.bytes > MAX_BYTES_PER_SECOND
  }

  /** Lets someone in, or returns null when the room has filled up meanwhile. */
  private fun admit(ws: ServerWebSocket, name: String, isHost: Boolean): Member? {
    val member: Member
    val welcome: ByteArray
    synchronized(lock) {
      if (members.size >= MAX_MEMBERS) return null
      val id = (1..255).first { it !in members }
      val colour = (0 until MAX_MEMBERS).first { c -> members.values.none { it.colour == c } }
      member = Member(id, name, colour, ws, isHost)
      if (isHost) hostId = id
      val others = members.values.toList()
      welcome =
          Wire.write(Wire.WELCOME) {
            writeByte(id)
            writeByte(colour)
            writeByte(hostId.coerceAtLeast(0))
            writeByte(others.size)
            for (other in others) {
              writeByte(other.id)
              writeUTF(other.name)
              writeByte(other.colour)
            }
            // The name everyone else sees them by, which Plex may have given.
            writeUTF(name)
          }
      val joined = Wire.write(Wire.JOINED) {
        writeByte(id)
        writeUTF(name)
        writeByte(colour)
      }
      for (other in others) offer(other, joined)
      // The welcome goes in first, under the lock, so news of others can't overtake it.
      offer(member, welcome)
      place?.let { offer(member, it) }
      watch?.let { offer(member, it) }
      members[id] = member
      tellWatchers()
    }
    thread(name = "StormLight sender", isDaemon = true) { send(member) }
    return member
  }

  private fun handle(member: Member, message: ByteArray) {
    val type = message[0].toInt()
    when {
      type == Wire.INVITE -> {
        if (!member.isHost) return
        val names = Wire.read(message).run { List(readUnsignedByte()) { readUTF().lowercase() } }.toSet()
        synchronized(lock) {
          invited = names
          tellWatchers()
        }
      }
      type == Wire.PING -> {
        val sent = Wire.read(message).readLong()
        offer(member, Wire.write(Wire.PONG) {
          writeLong(sent)
          writeLong(clock())
        })
      }
      Wire.isPassed(type) -> {
        // What everyone else would choke on goes no further.
        if (!Wire.wellFormed(message)) return
        // Changing the place moves everyone, so it's kept to the odd change, not a stream of them.
        if (type == Wire.PLACE && ++member.places > MAX_PLACES_PER_SECOND) return
        val stamped = Wire.stamped(message, member.id)
        synchronized(lock) {
          when (type) {
            Wire.WATCH -> {
              if (!member.isHost) return
              watch = stamped
              val title = runCatching { Wire.read(stamped, 2).run { readUTF(); readUTF(); readUTF(); readUTF() } }.getOrDefault("")
              if (title != shownTitle) {
                shownTitle = title
                tellWatchers()
              }
            }
            Wire.PLACE -> place = stamped
          }
          for (other in members.values) {
            if (other === member) continue
            offer(other, stamped)
          }
        }
      }
    }
  }

  private fun offer(member: Member, message: ByteArray) {
    if (member.outbox.offer(message)) return
    // Too far behind: voice and poses are worth losing, but nothing else is.
    if (Wire.isDroppable(message[0].toInt())) return
    member.open = false
    member.socket.close()
  }

  private fun send(member: Member) {
    try {
      while (member.open && !closed) {
        val message = member.outbox.poll(1, TimeUnit.SECONDS) ?: continue
        member.socket.send(message)
      }
    } catch (_: IOException) {
    } catch (_: InterruptedException) {
    } finally {
      member.socket.close()
    }
  }

  private fun leave(member: Member) {
    member.open = false
    val left = Wire.write(Wire.LEFT) { writeByte(member.id) }
    synchronized(lock) {
      if (members.remove(member.id) == null) return
      // Whoever takes this number next must not take the host's say with it.
      if (member.id == hostId) hostId = -1
      for (other in members.values) offer(other, left)
      tellWatchers()
    }
  }

  override fun close() {
    closed = true
    runCatching { server.close() }
    synchronized(lock) {
      for (member in members.values) {
        member.open = false
        member.socket.close()
      }
      members.clear()
      for (watcher in watchers) {
        watcher.open = false
        watcher.socket.close()
      }
      watchers.clear()
    }
    // And everyone still on the doorstep.
    for (conn in open) runCatching { conn.socket.close() }
  }

  companion object {
    const val DEFAULT_PORT = 8790
    const val MAX_MEMBERS = 8
    const val NOT_ON_SERVER =
        "You need to be on the host's Plex server to join. Ask the host to share their library with you in Plex."
    private const val OUTBOX = 400
    private const val MAX_CONNECTIONS = 64
    private const val MAX_WATCHERS = 32
    private const val MAX_WRONG_CODES = 20
    private const val MAX_FAILED_CHECKS = 20
    /** How long a wrong try waits once there have been many. */
    private const val SLOW_MS = 3_000L
    private const val MAX_PLACES_PER_SECOND = 2
    // How long a connection has for each step before it is closed.
    private const val HELLO_SECONDS = 15
    private const val CHECK_SECONDS = 30
    private const val IDLE_SECONDS = 30
    private const val LOOK_SECONDS = 60
    private const val FULL = "The room is full."
    const val OWNER_ELSEWHERE =
        "This room can't check the Plex server's own account. Its owner can join rooms hosted from their own Plex account."
    private const val MAX_MESSAGES_PER_SECOND = 300
    private const val MAX_BYTES_PER_SECOND = 64 * 1024

    /** Six letters and numbers that can't be mistaken for each other. */
    fun newCode(random: java.security.SecureRandom = java.security.SecureRandom()): String {
      val letters = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
      return (1..6).map { letters[random.nextInt(letters.length)] }.joinToString("")
    }
  }
}
