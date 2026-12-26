package app.stormlight.files

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * A DLNA (UPnP) media server: asks its content directory what is in each folder. Paths are the server's own ids,
 * and it says itself where each video is served from, so a player reads that address directly.
 */
class DlnaSource(private val server: FileServer) : FileSource {
  /** Where questions go, and the kind of directory it says it is. */
  private var control: Pair<HttpUrl, String>? = null

  override fun list(path: String): List<Entry> {
    try {
      val entries = ArrayList<Entry>()
      while (true) {
        val page = browse(path.ifEmpty { "0" }, entries.size)
        entries += page.entries
        // (one that gives nothing more ends it, whatever total it claims)
        if (page.returned == 0 || page.from + page.returned >= page.total || entries.size >= MOST) return entries
      }
    } catch (e: IOException) {
      throw unreachable(server.title, e)
    }
  }

  override fun open(path: String): OpenFile = throw FileException("That video has no address to play from.")

  private fun browse(id: String, from: Int): Page {
    val (address, type) = control ?: describe().also { control = it }
    val question =
        """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:Browse xmlns:u="$type"><ObjectID>${escape(id)}</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter><StartingIndex>$from</StartingIndex><RequestedCount>$PAGE</RequestedCount><SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>"""
    val request =
        Request.Builder()
            .url(address)
            // (some servers only take this header in quotes, and with the type exactly so)
            .header("SOAPAction", "\"$type#Browse\"")
            .post(question.toByteArray().toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .build()
    Web.client.newCall(request).execute().use { response ->
      if (!response.isSuccessful) throw FileException("${server.title} couldn't list that folder (${response.code}).")
      return read(Web.text(response), address, from)
    }
  }

  /** Reads the server's description of itself for its content directory. */
  private fun describe(): Pair<HttpUrl, String> {
    val typed = server.address.trim().let { if ("://" in it) it else "http://$it" }
    val address = typed.toHttpUrlOrNull() ?: throw FileException("${server.title}'s address isn't a web address.")
    val root =
        Web.client.newCall(Request.Builder().url(address).build()).execute().use { response ->
          if (!response.isSuccessful) {
            throw FileException("${server.title} answered with an error (${response.code}). Look for media servers again: its address may have changed.")
          }
          Web.xml(Web.text(response))
        }
    val base = root.first("URLBase")?.toHttpUrlOrNull()?.takeIf { it.host == address.host } ?: address
    for (service in root.all("service")) {
      val type = service.first("serviceType") ?: continue
      if (!type.startsWith(DIRECTORY)) continue
      val at = service.first("controlURL")?.let(base::resolve) ?: continue
      return at to type
    }
    throw FileException("${server.title} isn't a media server.")
  }

  internal class Page(val entries: List<Entry>, val from: Int, val returned: Int, val total: Int)

  companion object {
    const val DIRECTORY = "urn:schemas-upnp-org:service:ContentDirectory:"
    private const val PAGE = 500
    private const val MOST = 20_000

    internal fun read(reply: String, address: HttpUrl, from: Int): Page {
      val root = Web.xml(reply)
      val list = root.first("Result") ?: throw IOException("No list.")
      val entries = ArrayList<Entry>()
      val directory = if (list.isBlank()) null else Web.xml(list)
      directory?.all("container")?.forEach {
        entries += Entry(it.first("title") ?: "Folder", it.getAttribute("id"), folder = true)
      }
      directory?.all("item")?.forEach { item ->
        // A video may come in several forms: the first is the file itself, the rest are converted.
        val forms = item.all("res")
        val form =
            forms.firstOrNull { ":video/" in it.getAttribute("protocolInfo") }
                // Of a photo the other forms are smaller ones.
                ?: forms.filter { ":image/" in it.getAttribute("protocolInfo") }.maxByOrNull { pixels(it.getAttribute("resolution")) }
                ?: return@forEach
        val url = address.resolve(form.textContent.trim()) ?: return@forEach
        val title = item.first("title") ?: url.pathSegments.last()
        // Titles usually come without the file's ending, which the rest of the app tells videos by.
        val name = if (FileNames.isVideo(title) || FileNames.isImage(title)) title else title + "." + ending(url, form.getAttribute("protocolInfo"))
        entries +=
            Entry(
                name, item.getAttribute("id"), folder = false,
                size = form.getAttribute("size").toLongOrNull() ?: 0,
                modified = item.first("date")?.let(::date) ?: 0,
                durationMs = duration(form.getAttribute("duration")),
                url = url.toString())
      }
      val returned = root.first("NumberReturned")?.toIntOrNull() ?: entries.size
      return Page(entries, from, returned, root.first("TotalMatches")?.toIntOrNull() ?: 0)
    }

    private fun ending(url: HttpUrl, protocol: String): String {
      FileNames.extension(url.pathSegments.last()).takeIf { FileNames.isVideo("x.$it") || FileNames.isImage("x.$it") }?.let { return it }
      return when (protocol.split(':').getOrNull(2)?.lowercase()) {
        "video/x-matroska", "video/x-mkv" -> "mkv"
        "video/x-msvideo", "video/avi" -> "avi"
        "video/mpeg" -> "mpg"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "video/mp2t", "video/vnd.dlna.mpeg-tts" -> "ts"
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/tiff" -> "tiff"
        "image/heic", "image/heif" -> "heic"
        else -> if (":image/" in protocol) "jpg" else "mp4"
      }
    }

    /** How many there are in "4000x3000". */
    private fun pixels(text: String) =
        text.split('x').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 }?.let { it[0] * it[1] } ?: 0

    /** "1:02:03.456" in milliseconds. */
    internal fun duration(text: String): Long {
      val parts = text.split(':').map { it.toDoubleOrNull() ?: return 0 }
      if (parts.size != 3) return 0
      return ((parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000).toLong()
    }

    private fun date(text: String): Long =
        runCatching {
              java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ENGLISH).parse(text.take(10))!!.time
            }
            .getOrDefault(0)

    private fun escape(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
  }
}
