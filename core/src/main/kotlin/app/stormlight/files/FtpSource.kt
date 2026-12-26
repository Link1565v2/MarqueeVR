package app.stormlight.files

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * An FTP server (RFC 959 and 3659), reading only. Plain FTP hides nothing on its way, the password included;
 * the page for adding one says so.
 */
class FtpSource(private val server: FileServer) : FileSource {
  override fun list(path: String): List<Entry> =
      explained {
        Line().use { line ->
          val folder = full(path)
          line.expect(line.ask("CWD $folder"), 200..299)
          // Newer servers give a list made for programs; the old kind is a page of text to pick apart.
          val exact = line.fetch("MLSD")
          val rows = exact ?: line.fetch("LIST") ?: throw FileException("${server.title} won't list that folder.")
          val found = rows.lines().mapNotNull { if (exact != null) FtpList.exact(it) else FtpList.text(it) }
          found.map { it.copy(path = if (path.isEmpty()) it.name else "$path/${it.name}") }
        }
      }

  override fun open(path: String): OpenFile =
      explained {
        val size =
            Line().use { line ->
              val (code, text) = line.ask("SIZE ${full(path)}")
              if (code != 213) throw FileException("${server.title} doesn't say how big that file is, so it can't be played.")
              text.trim().toLongOrNull() ?: throw IOException("No size.")
            }
        StreamedFile(size, download(path, 0)) { from -> explained { download(path, from) } }
      }

  /** The file from byte [from] on. It has the whole connection to itself, which closes with it. */
  private fun download(path: String, from: Long): InputStream {
    val line = Line()
    try {
      if (from > 0 && line.ask("REST $from").first != 350) {
        throw FileException("${server.title} can't start partway into a file, so it can't be played from there.")
      }
      val data = line.data()
      line.expect(line.ask("RETR ${full(path)}"), 100..199)
      return object : java.io.FilterInputStream(data.getInputStream()) {
        override fun close() {
          runCatching { data.close() }
          line.close()
        }
      }
    } catch (e: Exception) {
      line.close()
      throw e
    }
  }

  private fun full(path: String): String {
    val all = "/" + listOf(server.start, path).filter { it.isNotEmpty() }.joinToString("/")
    if (all.any { it == '\r' || it == '\n' }) throw FileException("That name can't be used over FTP.")
    return all
  }

  private fun <T> explained(what: () -> T): T =
      try {
        what()
      } catch (e: IOException) {
        throw unreachable(server.title, e)
      }

  /** One signed-in connection. */
  private inner class Line : java.io.Closeable {
    private val socket = Socket()
    private val input: InputStream
    private val host: String

    init {
      val (name, port) = server.hostAndPort(21)
      host = name
      try {
        socket.connect(InetSocketAddress(name, port), 6_000)
        socket.soTimeout = 20_000
        input = socket.getInputStream().buffered()
        expect(reply(), 200..299)
        val user = server.user.ifBlank { "anonymous" }
        val password = if (server.user.isBlank()) "guest" else server.password
        if ((user + password).any { it == '\r' || it == '\n' }) throw FileException("That name or password can't be used over FTP.")
        var answer = ask("USER $user")
        if (answer.first == 331) answer = ask("PASS $password")
        if (answer.first !in 200..299) {
          throw FileException(
              if (server.user.isBlank()) "${server.title} doesn't let guests in. Edit it and add a name and password."
              else "${server.title} didn't accept that name and password.")
        }
        ask("OPTS UTF8 ON")
        expect(ask("TYPE I"), 200..299)
      } catch (e: Exception) {
        runCatching { socket.close() }
        throw e
      }
    }

    fun ask(command: String): Pair<Int, String> {
      socket.getOutputStream().apply {
        write("$command\r\n".toByteArray(Charsets.UTF_8))
        flush()
      }
      return reply()
    }

    private fun reply(): Pair<Int, String> {
      val first = line()
      val code = first.take(3).toIntOrNull() ?: throw IOException("Not an FTP server.")
      if (first.getOrNull(3) == '-') while (!line().startsWith("$code ")) Unit
      return code to first.drop(4)
    }

    private fun line(): String {
      val bytes = java.io.ByteArrayOutputStream()
      while (true) {
        val byte = input.read()
        if (byte < 0) throw IOException("The FTP server hung up.")
        if (byte == '\n'.code) break
        if (bytes.size() > 16_384) throw IOException("Not an FTP server.")
        bytes.write(byte)
      }
      return bytes.toString("UTF-8").trimEnd('\r')
    }

    fun expect(answer: Pair<Int, String>, codes: IntRange) {
      if (answer.first in codes) return
      throw FileException(
          when (answer.first) {
            550 -> "That isn't on ${server.title}, or it isn't allowed to be opened."
            421 -> "${server.title} has too many connections already. Try again shortly."
            530 -> "${server.title} wants a name and password. Edit it to add them."
            else -> "${server.title} answered with an error (${answer.first})."
          })
    }

    /** Opens the second connection, that files and lists come over. Always to the same server, whatever it says. */
    fun data(): Socket {
      val extended = ask("EPSV")
      val port =
          if (extended.first == 229) extended.second.substringAfter("|||").substringBefore('|').toIntOrNull()
          else {
            val passive = ask("PASV")
            expect(passive, 227..227)
            Regex("(\\d+),(\\d+),(\\d+),(\\d+),(\\d+),(\\d+)").find(passive.second)?.groupValues
                ?.let { it[5].toInt() * 256 + it[6].toInt() }
          }
      if (port == null || port !in 1..65535) throw IOException("The FTP server gave no way to fetch files.")
      return Socket().apply {
        connect(InetSocketAddress(this@Line.host, port), 6_000)
        soTimeout = 20_000
      }
    }

    /** What [command] lists, or null if the server doesn't know it. */
    fun fetch(command: String): String? {
      val data = data()
      data.use {
        if (ask(command).first !in 100..199) return null
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        val from = data.getInputStream()
        while (true) {
          val count = from.read(buffer)
          if (count < 0) break
          bytes.write(buffer, 0, count)
          if (bytes.size() > MAX_LIST) throw IOException("Too long a list.")
        }
        expect(reply(), 200..299)
        return bytes.toString("UTF-8")
      }
    }

    override fun close() {
      runCatching { socket.close() }
    }
  }

  private companion object {
    const val MAX_LIST = 32 * 1024 * 1024
  }
}

/** Reads the lines FTP servers list folders with. Their paths are filled in by the caller. */
internal object FtpList {
  /** "type=file;size=12;modify=20260102030405; Film.mkv" */
  fun exact(line: String): Entry? {
    val name = line.substringAfter(' ', "").trimEnd('\r')
    if (name.isEmpty()) return null
    val facts = line.substringBefore(' ').split(';').associate { it.substringBefore('=').lowercase(Locale.ROOT) to it.substringAfter('=') }
    val type = facts["type"]?.lowercase(Locale.ROOT) ?: return null
    if (type == "cdir" || type == "pdir") return null
    return Entry(name, "", type == "dir", facts["size"]?.toLongOrNull() ?: 0, facts["modify"]?.let { date("yyyyMMddHHmmss", it.take(14)) } ?: 0)
  }

  private val UNIX = Regex("^([-dl])[-rwxsStT+.@]{9,}\\s+\\d+\\s+.+?\\s+(\\d+)\\s+(\\w{3}\\s+\\d{1,2}\\s+(?:\\d{4}|\\d{1,2}:\\d{2}))\\s(.+)$")
  private val WINDOWS = Regex("^(\\d{2}-\\d{2}-\\d{2,4})\\s+(\\d{2}:\\d{2}[AP]M)\\s+(<DIR>|\\d+)\\s+(.+)$")

  /** The page of text most servers send: as "ls -l" on Unix writes it, or as "dir" on Windows does. */
  fun text(line: String, now: Long = System.currentTimeMillis()): Entry? {
    UNIX.find(line.trimEnd('\r'))?.groupValues?.let { (_, type, size, date, name) ->
      val clean = if (type == "l") name.substringBefore(" -> ") else name
      if (clean == "." || clean == "..") return null
      // A link might be to either; one with a video's name is taken for a file.
      return Entry(clean, "", type == "d" || (type == "l" && !FileNames.isVideo(clean) && !FileNames.isImage(clean)), size.toLongOrNull() ?: 0, unixDate(date, now))
    }
    WINDOWS.find(line.trimEnd('\r'))?.groupValues?.let { (_, day, time, size, name) ->
      val format = if (day.length == 8) "MM-dd-yy hh:mma" else "MM-dd-yyyy hh:mma"
      return Entry(name, "", size == "<DIR>", size.toLongOrNull() ?: 0, date(format, "$day $time"))
    }
    return null
  }

  /** "Jan 02 2025", or "Jan 02 13:45" for one in the past year. */
  private fun unixDate(text: String, now: Long): Long {
    val parts = text.split(Regex("\\s+"))
    if (':' !in parts[2]) return date("MMM d yyyy", parts.joinToString(" "))
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = now }
    val year = calendar.get(Calendar.YEAR)
    val at = date("MMM d HH:mm yyyy", parts.joinToString(" ") + " $year")
    return if (at > now + 2 * 86_400_000L) date("MMM d HH:mm yyyy", parts.joinToString(" ") + " ${year - 1}") else at
  }

  private fun date(format: String, text: String): Long =
      runCatching {
            SimpleDateFormat(format, Locale.ENGLISH).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(text)!!.time
          }
          .getOrDefault(0)
}
