package app.stormlight.party

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/**
 * The relay's end of a WebSocket (RFC 6455): enough for binary messages, pings and closing. Works
 * behind nginx and Cloudflare, which pass WebSockets through as they are.
 */
class ServerWebSocket private constructor(
    private val socket: Socket,
    private val input: InputStream,
    private val output: OutputStream,
) : Closeable {
  private val writing = Any()

  /** The next message, or null once the other end has closed. */
  fun read(): ByteArray? {
    var parts: java.io.ByteArrayOutputStream? = null
    var frames = 0
    while (true) {
      // Pings and empty pieces must not keep this going for ever without a message coming out.
      if (++frames > MAX_FRAMES) throw IOException("Too many frames without a message")
      val first = input.read()
      if (first < 0) return null
      val second = input.read()
      if (second < 0) return null
      val fin = first and 0x80 != 0
      val opcode = first and 0x0F
      // Browsers and clients must mask what they send; the relay doesn't care either way.
      val masked = second and 0x80 != 0
      var length = (second and 0x7F).toLong()
      if (length == 126L) length = number(2) else if (length == 127L) length = number(8)
      if (length < 0 || length > MAX_MESSAGE) throw IOException("Message too large")
      // Pings, pongs and closes are short and whole (RFC 6455, 5.5).
      if (opcode >= CLOSE && (length > 125 || !fin)) throw IOException("Bad control frame")
      val mask = if (masked) bytes(4) else null
      val payload = bytes(length.toInt())
      if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
      when (opcode) {
        CLOSE -> {
          runCatching { frame(CLOSE, ByteArray(0)) }
          return null
        }
        PING -> frame(PONG, payload)
        PONG -> {}
        CONTINUATION, TEXT, BINARY -> {
          if (fin && parts == null) return payload
          if (payload.isEmpty() && !fin) continue
          val joined = parts ?: java.io.ByteArrayOutputStream().also { parts = it }
          joined.write(payload)
          if (joined.size() > MAX_MESSAGE) throw IOException("Message too large")
          if (fin) return joined.toByteArray()
        }
        else -> throw IOException("Unknown frame")
      }
    }
  }

  fun send(message: ByteArray) = frame(BINARY, message)

  private fun frame(opcode: Int, payload: ByteArray) {
    val header =
        when {
          payload.size < 126 -> byteArrayOf((0x80 or opcode).toByte(), payload.size.toByte())
          payload.size < 65536 ->
              byteArrayOf((0x80 or opcode).toByte(), 126, (payload.size shr 8).toByte(), payload.size.toByte())
          else ->
              ByteArray(10).also {
                it[0] = (0x80 or opcode).toByte()
                it[1] = 127
                for (i in 0 until 8) it[9 - i] = (payload.size.toLong() shr (8 * i)).toByte()
              }
        }
    synchronized(writing) {
      output.write(header)
      output.write(payload)
      output.flush()
    }
  }

  private fun number(count: Int): Long {
    var value = 0L
    for (b in bytes(count)) value = (value shl 8) or (b.toLong() and 0xFF)
    return value
  }

  private fun bytes(count: Int): ByteArray {
    val out = ByteArray(count)
    var at = 0
    while (at < count) {
      val n = input.read(out, at, count - at)
      if (n < 0) throw EOFException()
      at += n
    }
    return out
  }

  override fun close() {
    runCatching { socket.close() }
  }

  companion object {
    /** The largest message anyone sends is a handful of thrown popcorn, a few kilobytes. */
    const val MAX_MESSAGE = 16 * 1024
    /** Frames read for one message: a few pieces and the odd ping, never hundreds. */
    private const val MAX_FRAMES = 64
    private const val CONTINUATION = 0x0
    private const val TEXT = 0x1
    private const val BINARY = 0x2
    private const val CLOSE = 0x8
    private const val PING = 0x9
    private const val PONG = 0xA
    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    /**
     * Answers the HTTP request on [socket]: a WebSocket upgrade becomes a [ServerWebSocket], at any
     * path; anything else gets a short page saying what this is, and null.
     */
    fun accept(socket: Socket): ServerWebSocket? {
      val input = BufferedInputStream(socket.getInputStream())
      val output = socket.getOutputStream()
      val lines = ArrayList<String>()
      val line = StringBuilder()
      var total = 0
      while (true) {
        val c = input.read()
        if (c < 0) return null
        if (++total > 16 * 1024) return null
        if (c == '\n'.code) {
          val text = line.toString().trimEnd('\r')
          line.setLength(0)
          if (text.isEmpty()) break
          lines += text
        } else {
          line.append(c.toChar())
        }
      }
      val headers =
          lines.drop(1).mapNotNull { header ->
            val colon = header.indexOf(':')
            if (colon < 0) null else header.substring(0, colon).trim().lowercase() to header.substring(colon + 1).trim()
          }.toMap()
      val key = headers["sec-websocket-key"]
      val upgrade = headers["upgrade"]?.lowercase() == "websocket"
      // Only web pages send an Origin; StormLight doesn't. A page open in someone's browser has no
      // business in a room, so it gets the same plain answer as any other visit.
      val fromPage = headers.containsKey("origin")
      if (!upgrade || key == null || fromPage || !lines.firstOrNull().orEmpty().startsWith("GET ")) {
        val body = "StormLight room. Join it from StormLight.\n".toByteArray()
        output.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\n" +
                    "Connection: close\r\n\r\n")
                .toByteArray())
        output.write(body)
        output.flush()
        return null
      }
      val accept =
          Base64.getEncoder()
              .encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray()))
      output.write(
          ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                  "Sec-WebSocket-Accept: $accept\r\n\r\n")
              .toByteArray())
      output.flush()
      return ServerWebSocket(socket, input, output)
    }
  }
}
