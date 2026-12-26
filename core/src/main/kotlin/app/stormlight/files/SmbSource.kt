package app.stormlight.files

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.PipeShare
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/**
 * Shared folders on a PC, Mac or NAS, over SMB 2 and 3 (not SMB 1, which is old, unsafe and off by default
 * everywhere). Paths are "share/folder/file". Files are opened for reading only, and in a way that doesn't stop
 * anyone else from using them.
 */
class SmbSource(private val server: FileServer) : FileSource {
  private var client: SMBClient? = null
  private var connection: Connection? = null
  private var session: Session? = null
  private val shares = HashMap<String, DiskShare>()

  override fun list(path: String): List<Entry> {
    val full = under(path)
    return attempt {
      if (full.isEmpty()) shareNames().map { Entry(it, it, folder = true) }
      else {
        val (share, inside) = split(full)
        share(share).list(inside).mapNotNull { found ->
          val name = found.fileName
          val marks = found.fileAttributes
          if (name == "." || name == ".." || marks has FileAttributes.FILE_ATTRIBUTE_HIDDEN) null
          else
              Entry(
                  name,
                  if (path.isEmpty()) name else "$path/$name",
                  folder = marks has FileAttributes.FILE_ATTRIBUTE_DIRECTORY,
                  size = found.endOfFile,
                  modified = found.lastWriteTime.toEpochMillis(),
              )
        }
      }
    }
  }

  override fun open(path: String): OpenFile = attempt {
    val (share, inside) = split(under(path))
    val file =
        share(share)
            .openFile(
                inside, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, null)
    val length =
        try {
          file.length
        } catch (e: RuntimeException) {
          runCatching { file.close() }
          throw e
        }
    object : OpenFile {
      override val size = length

      override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int =
          try {
            if (position >= size) -1 else file.read(into, position, offset, length)
          } catch (e: RuntimeException) { // How smbj reports most failures.
            throw explain(e)
          }

      override fun close() {
        runCatching { file.close() }
      }
    }
  }

  /** [path] below the folder the viewer said to start in. */
  private fun under(path: String) = listOf(server.start, path).filter { it.isNotEmpty() }.joinToString("/")

  private fun split(path: String) = path.substringBefore('/') to path.substringAfter('/', "").replace('/', '\\')

  private infix fun Long.has(mark: FileAttributes) = this and mark.value != 0L

  /** Does [what], once more on a new connection if the old one had been dropped (servers drop idle ones). */
  private fun <T> attempt(what: () -> T): T {
    val fresh = synchronized(this) { session == null }
    return try {
      what()
    } catch (e: Exception) {
      if (e is FileException) throw e
      if (fresh || !dropped(e)) throw explain(e)
      close()
      try {
        what()
      } catch (e: IOException) {
        throw explain(e)
      } catch (e: RuntimeException) {
        throw explain(e)
      }
    }
  }

  private fun dropped(e: Exception) =
      e !is SMBApiException ||
          e.status in setOf(
              NtStatus.STATUS_NETWORK_NAME_DELETED, NtStatus.STATUS_USER_SESSION_DELETED,
              NtStatus.STATUS_NETWORK_SESSION_EXPIRED)

  @Synchronized
  private fun session(): Session {
    session?.let { if (it.connection.isConnected) return it }
    close()
    val (host, port) = server.hostAndPort(SMBClient.DEFAULT_PORT)
    val client = client ?: SMBClient(CONFIG).also { client = it }
    val connection = client.connect(host, port).also { connection = it }
    val opened =
        if (server.user.isNotBlank()) {
          // "HOME\sam" is a name on the domain HOME.
          val domain = server.user.substringBefore('\\', "")
          connection.authenticate(
              AuthenticationContext(server.user.substringAfter('\\').trim(), server.password.toCharArray(), domain))
        } else
        // Some servers know a guest by that name, and others only a caller with no name at all.
        try {
          connection.authenticate(AuthenticationContext.guest())
        } catch (e: SMBApiException) {
          connection.authenticate(AuthenticationContext.anonymous())
        }
    session = opened
    return opened
  }

  @Synchronized
  private fun share(name: String): DiskShare {
    val session = session()
    shares[name]?.let { if (it.isConnected) return it }
    val share = session.connectShare(name)
    if (share !is DiskShare) {
      runCatching { share.close() }
      throw FileException("“$name” on ${server.title} isn't a folder.")
    }
    shares[name] = share
    return share
  }

  private fun explain(e: Throwable): FileException {
    if (e is FileException) return e
    var at: Throwable? = e
    while (at != null && at !is SMBApiException) at = at.cause.takeIf { it !== at }
    val name = server.title
    val status = at?.let { (it as SMBApiException).status } ?: return unreachable(name, e)
    // (two that smbj has no names for: locked after too many tries, and not allowed in like this)
    if (at.statusCode and 0xffffffffL in setOf(0xC0000234L, 0xC000006EL)) {
      return FileException("$name doesn't let that account in now. It may be locked, or need a password set.", e)
    }
    return FileException(
        when (status) {
          NtStatus.STATUS_LOGON_FAILURE ->
              if (server.user.isBlank()) "$name doesn't let guests in. Edit it and add a name and password."
              else "$name didn't accept that name and password."
          NtStatus.STATUS_ACCOUNT_DISABLED, NtStatus.STATUS_PASSWORD_EXPIRED, NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED ->
              if (server.user.isBlank()) "$name doesn't let guests in. Edit it and add a name and password."
              else "$name doesn't let that account in now. It may be locked, or need a password set."
          NtStatus.STATUS_ACCESS_DENIED ->
              if (server.user.isBlank()) "$name doesn't let guests open that. Edit it and add a name and password."
              else "${server.user} isn't allowed to open that on $name."
          NtStatus.STATUS_BAD_NETWORK_NAME -> "$name has no share by that name."
          NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.STATUS_NO_SUCH_FILE ->
              "That isn't on $name any more."
          else -> "$name answered with an error ($status)."
        },
        e,
    )
  }

  @Synchronized
  override fun close() {
    shares.clear()
    session = null
    val old = connection
    connection = null
    runCatching { old?.close(true) }
    val done = client
    client = null
    runCatching { done?.close() }
  }

  // ---- The list of shares ----

  /**
   * Asks the server which folders it shares, as Windows' own file browser does: one question to its "server
   * service" (MS-SRVS NetrShareEnum), through a pipe on the share every server has for this.
   */
  private fun shareNames(): List<String> {
    val pipes = session().connectShare("IPC$") as? PipeShare ?: throw FileException(NO_LIST.format(server.title))
    try {
      val pipe =
          pipes.open(
              "srvsvc", SMB2ImpersonationLevel.Impersonation,
              EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL,
              SMB2CreateDisposition.FILE_OPEN, null)
      pipe.use {
        fun ask(question: ByteArray): ByteArray {
          var answer = pipe.transact(question)
          var parts = ShareList.unpack(answer)
          // A long list comes in pieces, which are fetched until the last.
          while (parts == null && answer.size < MAX_LIST) {
            val more = ByteArray(16 * 1024)
            val count = pipe.read(more)
            if (count <= 0) break
            answer += more.copyOf(count)
            parts = ShareList.unpack(answer)
          }
          return parts ?: throw FileException(NO_LIST.format(server.title))
        }
        ask(ShareList.hello())
        return ShareList.parse(ask(ShareList.question(server.hostAndPort(0).first))).sortedWith(FileNames.natural)
      }
    } catch (e: SMBApiException) {
      if (e.status == NtStatus.STATUS_ACCESS_DENIED || e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND) {
        throw FileException(NO_LIST.format(server.title), e)
      }
      throw e
    } finally {
      runCatching { pipes.close() }
    }
  }

  private companion object {
    const val NO_LIST = "%s doesn't list its shares. Edit it and type the name of the share to open."
    const val MAX_LIST = 4 * 1024 * 1024

    val CONFIG: SmbConfig =
        SmbConfig.builder()
            .withSocketFactory(ProxySocketFactory(6_000))
            .withTimeout(20, TimeUnit.SECONDS)
            .build()
  }
}

/** The few messages of DCE/RPC (C706) that listing a server's shares takes. */
internal object ShareList {
  private const val FAULT = 3
  private const val RESPONSE = 2
  private const val BIND_ACK = 12

  /** Says which service is wanted. */
  fun hello(): ByteArray =
      packet(11, 72) {
        putShort(4280).putShort(4280).putInt(0) // The biggest pieces either way; no group.
        putInt(1).putShort(0).putShort(1) // One kind of conversation, in one encoding.
        uuid(0x4b324fc8, 0x1670, 0x01d3, "12785a47bf6ee188").putInt(3)
        uuid(0x8a885d04.toInt(), 0x1ceb, 0x11c9, "9fe808002b104860").putInt(2)
      }

  /** NetrShareEnum for [server], level 1: names, kinds and remarks. */
  fun question(server: String): ByteArray {
    val name = "\\\\$server\u0000"
    val text = name.toByteArray(Charsets.UTF_16LE)
    val padding = (4 - text.size % 4) % 4
    val body = 4 + 12 + text.size + padding + 4 + 4 + 4 + 8 + 4 + 4
    return packet(0, 24 + body) {
      putInt(body).putShort(0).putShort(15)
      putInt(0x20000).putInt(name.length).putInt(0).putInt(name.length).put(text).put(ByteArray(padding))
      putInt(1).putInt(1).putInt(0x20004).putInt(0).putInt(0)
      putInt(-1).putInt(0)
    }
  }

  /** The answer's own bytes out of the pieces it came in, or null while the last piece is still to come. */
  fun unpack(bytes: ByteArray): ByteArray? {
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var at = 0
    var body = ByteArray(0)
    while (at + 16 <= bytes.size) {
      val type = bytes[at + 2].toInt()
      val last = bytes[at + 3].toInt() and 2 != 0
      val length = buffer.getShort(at + 8).toInt() and 0xffff
      if (length < 16 || type == FAULT) throw IOException("The server refused to list its shares.")
      if (at + length > bytes.size) return null
      if (type == RESPONSE && length >= 24) body += bytes.copyOfRange(at + 24, at + length)
      else if (type != BIND_ACK) throw IOException("The server's list of shares made no sense.")
      at += length
      if (last) return body
    }
    return null
  }

  /** The names of the shared folders in [answer], without the ones servers hide (they end in a dollar sign). */
  fun parse(answer: ByteArray): List<String> {
    try {
      val b = ByteBuffer.wrap(answer).order(ByteOrder.LITTLE_ENDIAN)
      b.int // level
      b.int // and again
      if (b.int == 0) return emptyList()
      val count = b.int
      if (b.int == 0 || count == 0) return emptyList()
      b.int
      if (count < 0 || count > b.remaining() / 12) throw IOException("The server's list of shares made no sense.")
      val kinds = List(count) { Triple(b.int, b.int, b.int) }
      fun text(): String {
        b.int
        b.int
        val length = b.int
        if (length < 0 || length > b.remaining() / 2) throw IOException("The server's list of shares made no sense.")
        val bytes = ByteArray(length * 2).also(b::get)
        b.position(minOf(b.limit(), b.position() + (4 - bytes.size % 4) % 4))
        return String(bytes, Charsets.UTF_16LE).trimEnd('\u0000')
      }
      return kinds.mapNotNull { (name, kind, remark) ->
        val called = if (name != 0) text() else ""
        if (remark != 0) text()
        // Kind 0 is a folder; the top bits only mark special and temporary ones.
        called.takeIf { kind and 0xff == 0 && it.isNotEmpty() && !it.endsWith("$") }
      }
    } catch (e: java.nio.BufferUnderflowException) {
      throw IOException("The server's list of shares made no sense.", e)
    }
  }

  private fun packet(type: Int, size: Int, body: ByteBuffer.() -> Unit): ByteArray =
      ByteBuffer.allocate(size)
          .order(ByteOrder.LITTLE_ENDIAN)
          .put(5).put(0).put(type.toByte()).put(3) // Version 5.0; the first piece and the last.
          .putInt(0x10) // Little-endian.
          .putShort(size.toShort()).putShort(0).putInt(1)
          .apply(body)
          .array()

  private fun ByteBuffer.uuid(a: Int, b: Int, c: Int, rest: String): ByteBuffer {
    putInt(a).putShort(b.toShort()).putShort(c.toShort())
    rest.chunked(2).forEach { put(it.toInt(16).toByte()) }
    return this
  }
}
