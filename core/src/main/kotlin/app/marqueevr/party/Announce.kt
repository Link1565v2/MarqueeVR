package app.marqueevr.party

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * How a device hosting a room tells the rest of the house: a small UDP broadcast every couple of
 * seconds. A PC that passes rooms on (a [RoomForwarder]) hears it and knows where to send friends.
 */
object RoomAnnounce {
  const val PORT = 8791
  private const val MAGIC = 0x4D51524D // "MQRM"

  /** [address] is where the room listens when that's one adapter only, or empty for every one. */
  data class Heard(val port: Int, val machine: String, val hosting: Boolean, val address: String = "")

  fun encode(port: Int, machine: String, hosting: Boolean, address: String = ""): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).apply {
      writeInt(MAGIC)
      writeByte(Wire.VERSION)
      writeShort(port)
      writeBoolean(hosting)
      writeUTF(machine.take(100))
      writeUTF(address.take(60))
    }
    return bytes.toByteArray()
  }

  fun decode(data: ByteArray, length: Int = data.size): Heard? =
      try {
        DataInputStream(ByteArrayInputStream(data, 0, length)).run {
          if (readInt() != MAGIC || readUnsignedByte() != Wire.VERSION) return null
          val port = readUnsignedShort()
          val hosting = readBoolean()
          Heard(port, readUTF(), hosting, readUTF())
        }
      } catch (_: IOException) {
        null
      }

  /** Where a broadcast reaches every device on each home network this machine is on. */
  internal fun broadcasts(): List<InetAddress> =
      runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }
                .filter { (it.address as? Inet4Address)?.isSiteLocalAddress == true }
                .mapNotNull { it.broadcast }
          }
          .getOrDefault(emptyList())

  /** This machine's own addresses, so it never passes rooms on to itself in a loop. */
  internal fun own(): Set<InetAddress> =
      runCatching {
            NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.toSet()
          }
          .getOrDefault(emptySet())
}

/** Tells the house that a room is open on [port] here, until closed. */
class Announcer(private val port: Int, private val machine: String, private val address: String? = null) : Closeable {
  @Volatile private var open = true
  private val socket = DatagramSocket().apply { broadcast = true }

  init {
    thread(name = "Marquee announcer", isDaemon = true) {
      while (open) {
        send(true)
        try {
          Thread.sleep(2_000)
        } catch (_: InterruptedException) {
          break
        }
      }
    }
  }

  private fun send(hosting: Boolean) {
    val data = RoomAnnounce.encode(port, machine, hosting, address ?: "")
    val targets = RoomAnnounce.broadcasts() + InetAddress.getByName("255.255.255.255")
    for (target in targets.distinct()) {
      runCatching { socket.send(DatagramPacket(data, data.size, target, RoomAnnounce.PORT)) }
    }
  }

  override fun close() {
    if (!open) return
    open = false
    // Says the room has closed, so friends aren't sent to it in the meantime.
    repeat(2) { send(false) }
    socket.close()
  }
}

/**
 * Passes rooms on: listens on [port] (where nginx or a forwarded router port sends friends) and
 * connects each friend to whichever device in the house says it is hosting. Only rooms that watch
 * from the same Plex server as this PC are passed on, so a visitor's headset hosting its own room
 * can't take over.
 */
class RoomForwarder(
    private val port: Int = Relay.DEFAULT_PORT,
    /** This PC's Plex server, by machine id, or null when not known yet. */
    private val machine: () -> String?,
    bindAddress: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : Closeable {
  private class Target(val address: InetSocketAddress, val seen: Long)

  @Volatile private var target: Target? = null
  @Volatile private var open = true
  private val connections = AtomicInteger()
  private val server =
      ServerSocket().apply {
        reuseAddress = true
        bind(if (bindAddress == null) InetSocketAddress(port) else InetSocketAddress(bindAddress, port))
      }
  private val listener =
      DatagramSocket(null).apply {
        reuseAddress = true
        bind(InetSocketAddress(RoomAnnounce.PORT))
      }

  /** The port friends reach this PC on. */
  val listening: Int
    get() = server.localPort

  /** The device rooms go to now, like "192.168.1.20:8790", or null when nobody is hosting. */
  val passingTo: String?
    get() = fresh()?.address?.let { "${it.address.hostAddress}:${it.port}" }

  init {
    thread(name = "Marquee announcements", isDaemon = true) { listen() }
    thread(name = "Marquee forwarder", isDaemon = true) { accept() }
  }

  private fun fresh(): Target? = target?.takeIf { clock() - it.seen < 7_000 }

  private fun listen() {
    val buffer = ByteArray(512)
    while (open) {
      val packet = DatagramPacket(buffer, buffer.size)
      try {
        listener.receive(packet)
      } catch (_: IOException) {
        break
      }
      val heard = RoomAnnounce.decode(packet.data, packet.length) ?: continue
      val from = packet.address
      if (!from.isSiteLocalAddress && !from.isLoopbackAddress) continue
      // This PC's own room on the port we listen on would be a loop.
      val own = from.isLoopbackAddress || from in RoomAnnounce.own()
      if (own && heard.port == port) continue
      val ours = machine()
      if (ours != null && heard.machine != ours) continue
      // A room elsewhere is reached where its announcement came from. Only a room on this PC may
      // say which of its addresses to use, so nobody can point friends at some other machine.
      val claimed = heard.address.takeIf { own && it.isNotEmpty() }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
      val host = when {
        claimed != null && claimed in RoomAnnounce.own() -> claimed
        own -> InetAddress.getLoopbackAddress()
        else -> from
      }
      val address = InetSocketAddress(host, heard.port)
      if (heard.hosting) target = Target(address, clock())
      else if (target?.address == address) target = null
    }
  }

  private fun accept() {
    while (open) {
      val friend = try { server.accept() } catch (_: IOException) { break }
      if (connections.incrementAndGet() > MAX_CONNECTIONS) {
        connections.decrementAndGet()
        runCatching { friend.close() }
        continue
      }
      val to = fresh()
      thread(name = "Marquee pass-on", isDaemon = true) {
        try {
          if (to == null) turnAway(friend) else pass(friend, to.address)
        } finally {
          connections.decrementAndGet()
        }
      }
    }
  }

  /** Tells a friend plainly that nobody is hosting, the way a room turns someone away. */
  private fun turnAway(friend: Socket) {
    try {
      friend.soTimeout = 5_000
      val ws = ServerWebSocket.accept(friend) ?: return
      ws.read() // Their hello.
      ws.send(Wire.write(Wire.REJECT) { writeUTF(NOBODY_HOSTING) })
      Thread.sleep(200)
    } catch (_: IOException) {
    } finally {
      runCatching { friend.close() }
    }
  }

  private fun pass(friend: Socket, to: InetSocketAddress) {
    val room = Socket()
    try {
      room.connect(to, 3_000)
      friend.tcpNoDelay = true
      room.tcpNoDelay = true
      val back = thread(name = "Marquee pass-back", isDaemon = true) { copy(room.getInputStream(), friend.getOutputStream(), friend, room) }
      copy(friend.getInputStream(), room.getOutputStream(), friend, room)
      back.join(1_000)
    } catch (_: IOException) {
    } finally {
      runCatching { friend.close() }
      runCatching { room.close() }
    }
  }

  private fun copy(input: InputStream, output: OutputStream, a: Socket, b: Socket) {
    val buffer = ByteArray(16 * 1024)
    try {
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        output.write(buffer, 0, read)
        output.flush()
      }
    } catch (_: IOException) {
    } finally {
      // Either side leaving ends both.
      runCatching { a.close() }
      runCatching { b.close() }
    }
  }

  override fun close() {
    open = false
    runCatching { server.close() }
    runCatching { listener.close() }
  }

  companion object {
    private const val MAX_CONNECTIONS = 32
    const val NOBODY_HOSTING = "Nobody is hosting a room there right now."
  }
}
