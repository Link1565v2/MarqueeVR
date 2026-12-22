package app.marqueevr.party

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Turns what someone types into a room's address. A name on its own is taken to be behind nginx or
 * Cloudflare, on the usual secure port; an address with a port is a direct connection.
 */
object RoomAddress {
  const val PATH = "/marquee"

  fun parse(text: String): String? {
    var rest = text.trim().trimEnd('/')
    if (rest.isEmpty() || rest.any { it.isWhitespace() }) return null
    val scheme =
        when {
          rest.startsWith("wss://") || rest.startsWith("https://") -> "wss"
          rest.startsWith("ws://") || rest.startsWith("http://") -> "ws"
          else -> null
        }
    rest = rest.substringAfter("://")
    val slash = rest.indexOf('/')
    val host = if (slash < 0) rest else rest.substring(0, slash)
    val path = if (slash < 0) PATH else rest.substring(slash)
    if (host.isEmpty()) return null
    val hasPort = host.substringAfterLast(':', "").let { it.isNotEmpty() && it.all(Char::isDigit) }
    val chosen = scheme ?: if (hasPort) "ws" else "wss"
    return "$chosen://$host$path"
  }

  /** This machine's addresses on the home network, for friends in the same house. */
  fun local(port: Int, adapter: Adapter? = null): List<String> =
      (adapter?.let(::listOf) ?: adapters()).map { "${it.address}:$port" }

  /** The network adapters with an address on a home network, which a room can listen on. */
  fun adapters(): List<Adapter> =
      runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { adapter ->
                  adapter.inetAddresses.toList()
                      .filterIsInstance<Inet4Address>()
                      .filter { it.isSiteLocalAddress }
                      .map { Adapter(adapter.name, adapter.displayName ?: adapter.name, it.hostAddress) }
                }
                .distinctBy { it.name }
          }
          .getOrDefault(emptyList())
}

/** A network adapter: [name] is the system's own, which stays the same; [label] is for people. */
data class Adapter(val name: String, val label: String, val address: String)

/**
 * One member's connection to a room. Messages arrive on OkHttp's thread. Keeps an estimate of the
 * relay's clock, which the host's timeline is measured by.
 */
class RoomConnection(
    client: OkHttpClient,
    url: String,
    private val hello: ByteArray,
    private val onMessage: (ByteArray) -> Unit,
    private val onClosed: (String?) -> Unit,
    /** How often to ping once the clock is known: a member keeps it close, a check-in rarely. */
    private val pingMs: Long = 2_000,
) {
  private val samples = ArrayDeque<Pair<Long, Long>>() // round trip, offset
  @Volatile private var offset = 0L
  @Volatile private var open = true
  private val socket: WebSocket

  init {
    val request = Request.Builder().url(url).header("User-Agent", "MarqueeVR").build()
    socket =
        client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
            .newWebSocket(
                request,
                object : WebSocketListener() {
                  override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(hello.toByteString())
                    thread(name = "Marquee ping", isDaemon = true) { pings() }
                  }

                  override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val message = bytes.toByteArray()
                    if (message.isEmpty()) return
                    if (message[0].toInt() == Wire.PONG) pong(message) else onMessage(message)
                  }

                  override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    finish(null)
                  }

                  override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish(null)

                  override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                      finish(
                          when {
                            response != null && response.code != 101 ->
                                "The address answered, but not as a Marquee VR room (${response.code})."
                            else -> t.message
                          },
                      )
                },
            )
  }

  private fun finish(reason: String?) {
    if (!open) return
    open = false
    onClosed(reason)
  }

  private fun pings() {
    while (open) {
      send(Wire.write(Wire.PING) { writeLong(System.currentTimeMillis()) })
      Thread.sleep(if (samples.size < 4 && pingMs <= 2_000) 300 else pingMs)
    }
  }

  private fun pong(message: ByteArray) {
    val now = System.currentTimeMillis()
    val (sent, relay) = Wire.read(message).run { readLong() to readLong() }
    val trip = now - sent
    synchronized(samples) {
      samples.addLast(trip to relay - (sent + now) / 2)
      while (samples.size > 10) samples.removeFirst()
      // The quickest round trip has the least delay hiding in it.
      offset = samples.minBy { it.first }.second
    }
  }

  /** The relay's clock now. */
  fun relayNow() = System.currentTimeMillis() + offset

  /** Sends [message]. Voice and poses are skipped while the connection is backed up. */
  fun send(message: ByteArray): Boolean {
    if (!open) return false
    if (Wire.isDroppable(message[0].toInt()) && socket.queueSize() > 48 * 1024) return false
    return socket.send(message.toByteString())
  }

  fun close() {
    open = false
    socket.close(1000, null)
  }
}
