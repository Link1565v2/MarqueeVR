package app.stormlight.files

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Lets the video players read files from any [FileSource] as if from a web server, any part at a time, which is
 * how they seek. It answers this device only (127.0.0.1), and only for files put on offer, each under a random
 * address nobody else is told: other apps on the device can't read through it. Signing in to a share happens
 * behind it, so no password is ever part of an address a player might write to its log.
 */
class FileGate : Closeable {
  private class Offer(val source: FileSource, val path: String, val name: String)

  private val offers = ConcurrentHashMap<String, Offer>()
  private val random = SecureRandom()
  private val threads = Executors.newCachedThreadPool { Thread(it, "file gate").apply { isDaemon = true } }
  private var socket: ServerSocket? = null

  /** Why the last file couldn't be read, worded for the viewer; null while all goes well. */
  @Volatile
  var failure: String? = null
    private set

  /** Puts the file at [path] on offer and gives its address. */
  @Synchronized
  fun offer(source: FileSource, path: String, name: String): String {
    val port = (socket ?: start()).localPort
    val key = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    offers[key] = Offer(source, path, name)
    // The ending tells the players what kind of file it is.
    return "http://127.0.0.1:$port/$key/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")
  }

  /** Takes everything off offer. */
  fun clear() {
    offers.clear()
    failure = null
  }

  private fun start(): ServerSocket {
    val opened = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    socket = opened
    threads.execute {
      while (!opened.isClosed) {
        val caller =
            try {
              opened.accept()
            } catch (_: IOException) {
              break
            }
        threads.execute { caller.use { runCatching { answer(it) } } }
      }
    }
    return opened
  }

  private fun answer(caller: Socket) {
    caller.soTimeout = 10_000
    caller.tcpNoDelay = true
    val input = caller.getInputStream().buffered()
    val request = line(input).split(' ')
    var range: String? = null
    while (true) {
      val header = line(input)
      if (header.isEmpty()) break
      if (header.substringBefore(':').equals("range", ignoreCase = true)) range = header.substringAfter(':').trim()
    }
    val output = caller.getOutputStream()
    val head = request.first() == "HEAD"
    if (!head && request.first() != "GET") return say(output, "405 Method Not Allowed")
    val offer = offers[request.getOrElse(1) { "" }.trimStart('/').substringBefore('/')] ?: return say(output, "404 Not Found")
    val file =
        try {
          offer.source.open(offer.path)
        } catch (e: IOException) {
          failure = e.message
          return say(output, "502 Bad Gateway")
        }
    Reading(offer, file).use { it.send(output, range, head) }
  }

  /** One request's way through a file. */
  private inner class Reading(private val offer: Offer, private var file: OpenFile) : Closeable {
    fun send(output: OutputStream, range: String?, head: Boolean) {
      val size = file.size
      val wanted = range?.let { parse(it, size) }
      if (range != null && wanted == null) {
        return say(output, "416 Range Not Satisfiable", "Content-Range: bytes */$size")
      }
      val span = wanted ?: 0L..<size
      val length = span.last - span.first + 1
      val headers =
          listOfNotNull(
              "Content-Type: ${FileNames.mime(offer.name)}",
              "Accept-Ranges: bytes",
              "Content-Length: $length",
              if (wanted != null) "Content-Range: bytes ${span.first}-${span.last}/$size" else null,
          )
      output.write(
          ("HTTP/1.1 ${if (wanted != null) "206 Partial Content" else "200 OK"}\r\n" +
                  headers.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n")
              .toByteArray(Charsets.ISO_8859_1))
      if (head) return output.flush()
      var at = span.first
      // Small pieces first, so a seek shows its picture soon; then big ones, which waste less time asking.
      var piece = FIRST_PIECE
      val buffer = ByteArray(BIGGEST_PIECE)
      var retried = false
      while (at <= span.last) {
        val room = minOf(piece.toLong(), span.last - at + 1).toInt()
        val count =
            try {
              file.read(at, buffer, 0, room).also { if (it <= 0) throw IOException("The file ended early.") }
            } catch (e: IOException) {
              // A connection that dropped (a long pause does that) is made again, once for each time it works.
              if (retried || !offers.containsValue(offer)) {
                failure = (e as? FileException)?.message ?: "The file stopped partway. Check the connection to it."
                throw e
              }
              retried = true
              reopen()
              continue
            }
        retried = false
        failure = null
        output.write(buffer, 0, count)
        at += count
        piece = minOf(piece * 2, BIGGEST_PIECE)
      }
      output.flush()
    }

    private fun reopen() {
      runCatching { file.close() }
      try {
        file = offer.source.open(offer.path)
      } catch (e: IOException) {
        failure = e.message
        throw e
      }
    }

    override fun close() = file.close()
  }

  private fun say(output: OutputStream, status: String, vararg headers: String) {
    output.write(
        ("HTTP/1.1 $status\r\n" + headers.joinToString("") { "$it\r\n" } + "Content-Length: 0\r\nConnection: close\r\n\r\n")
            .toByteArray(Charsets.ISO_8859_1))
    output.flush()
  }

  private fun line(input: InputStream): String {
    val text = StringBuilder()
    while (true) {
      val byte = input.read()
      if (byte < 0 || byte == '\n'.code) break
      if (text.length > 8_192) throw IOException("Too long.")
      text.append(byte.toChar())
    }
    return text.trimEnd('\r').toString()
  }

  @Synchronized
  override fun close() {
    offers.clear()
    runCatching { socket?.close() }
    socket = null
    threads.shutdown()
  }

  companion object {
    private const val FIRST_PIECE = 64 * 1024
    private const val BIGGEST_PIECE = 1024 * 1024

    /** The bytes a Range header asks for out of [size], or null when there are none such. */
    fun parse(range: String, size: Long): LongRange? {
      val text = range.lowercase(Locale.ROOT).removePrefix("bytes=").substringBefore(',').trim()
      val from = text.substringBefore('-').trim().toLongOrNull()
      val to = text.substringAfter('-', "").trim().toLongOrNull()
      val span =
          when {
            from != null -> from..minOf(to ?: (size - 1), size - 1)
            to != null && to > 0 -> maxOf(0, size - to)..<size
            else -> return null
          }
      return span.takeIf { it.first < size && !it.isEmpty() }
    }
  }
}
