package app.stormlight.files

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The kinds of place on the network that files can come from. */
enum class ServerKind(val label: String, val about: String, val hint: String, val signsIn: Boolean) {
  Smb("Network share (SMB)", "A shared folder on a PC, Mac or NAS", "192.168.1.20 or nas", true),
  Dlna("Media server (DLNA)", "A NAS, router or PC that shares media", "http://192.168.1.20:8200/rootDesc.xml", false),
  Dav("WebDAV", "A web folder, on a NAS or online", "https://nas.example.com/dav", true),
  Ftp("FTP", "An FTP server", "192.168.1.20 or 192.168.1.20:2121", true),
}

/**
 * A server the viewer saved. It is kept in the app's settings, where its sign-in to Plex is, password included;
 * its text form leaves the password out, so that one printed by mistake doesn't show it.
 */
@Serializable
data class FileServer(
    val id: String = UUID.randomUUID().toString(),
    val kind: ServerKind = ServerKind.Smb,
    val name: String = "",
    val address: String = "",
    /** The share or folder to start in; "" for the top. */
    val folder: String = "",
    val user: String = "",
    val password: String = "",
) {
  val title
    get() = name.ifBlank { address }

  /** The address without what the viewer may have typed round it: smb://, \\, a share or folder after it. */
  internal fun hostAndPort(defaultPort: Int): Pair<String, Int> {
    val bare = address.trim().substringAfter("://").trimStart('\\', '/').split('/', '\\').first().substringAfterLast('@')
    if (bare.startsWith("[")) { // An IPv6 address with a port.
      return bare.substringAfter('[').substringBefore(']') to (bare.substringAfter("]:", "").toIntOrNull() ?: defaultPort)
    }
    if (bare.count { it == ':' } > 1) return bare to defaultPort
    return bare.substringBefore(':') to (bare.substringAfter(':', "").toIntOrNull() ?: defaultPort)
  }

  /** The folder to start in, whether typed in its own box or after the address, with single slashes. */
  internal val start: String
    get() {
      val typed = address.trim().substringAfter("://").trimStart('\\', '/').replace('\\', '/').substringAfter('/', "")
      return (typed + "/" + folder.replace('\\', '/')).split('/').filter { it.isNotBlank() }.joinToString("/")
    }

  override fun toString() = "FileServer($kind $address, ${if (user.isEmpty()) "guest" else "signed in"})"

  companion object {
    private val json = Json {
      ignoreUnknownKeys = true
      encodeDefaults = true
    }

    fun read(text: String?): List<FileServer> =
        text?.let { runCatching { json.decodeFromString<List<FileServer>>(it) }.getOrNull() } ?: emptyList()

    fun write(servers: List<FileServer>): String = json.encodeToString(servers)
  }
}

/** Opens the way to [server]. Nothing is connected to until something is asked of it. */
fun sourceFor(server: FileServer): FileSource =
    when (server.kind) {
      ServerKind.Smb -> SmbSource(server)
      ServerKind.Dlna -> DlnaSource(server)
      ServerKind.Dav -> DavSource(server)
      ServerKind.Ftp -> FtpSource(server)
    }

/** What went wrong reaching a server, for the viewer. [name] is what they call it. */
internal fun unreachable(name: String, cause: Throwable): FileException {
  if (cause is FileException) return cause
  var root: Throwable = cause
  while (root.cause != null && root.cause !== root) root = root.cause!!
  val why =
      when (root) {
        is java.net.UnknownHostException -> "No device called that was found. Check the name, or use its number address."
        is java.net.ConnectException, is java.net.NoRouteToHostException ->
            "Nothing answered there. Check the address, and that it is switched on and sharing."
        is java.net.SocketTimeoutException, is java.util.concurrent.TimeoutException ->
            "It didn't answer in time. Check that it is switched on and on the same network."
        is javax.net.ssl.SSLException -> "Its secure connection couldn't be trusted."
        else -> "The connection was lost."
      }
  return FileException("$name can't be reached. $why", cause)
}
