package app.stormlight.files

import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** A web folder (WebDAV, RFC 4918). Paths are the names below the address the viewer gave, joined by "/". */
class DavSource(private val server: FileServer) : FileSource {
  private val base: HttpUrl by lazy {
    val typed = server.address.trim().let { if ("://" in it) it else "http://$it" }
    val url = typed.toHttpUrlOrNull() ?: throw FileException("${server.title}'s address isn't a web address.")
    val folder = server.folder.replace('\\', '/').split('/').filter { it.isNotBlank() }
    url.newBuilder().username("").password("").query(null).fragment(null)
        .apply { folder.forEach(::addPathSegment) }
        .build()
  }

  private fun address(path: String, folder: Boolean): HttpUrl {
    val url = base.newBuilder()
    if (base.pathSegments.last().isEmpty()) url.removePathSegment(base.pathSize - 1)
    path.split('/').filter { it.isNotEmpty() }.forEach(url::addPathSegment)
    if (folder) url.addPathSegment("") // A folder's address ends in a slash; some servers insist.
    return url.build()
  }

  override fun list(path: String): List<Entry> {
    val at = address(path, folder = true)
    val request =
        request(at)
            .method("PROPFIND", QUESTION.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .build()
    val xml = send(request).use { Web.xml(Web.text(it)) }
    val here = segments(at.encodedPath)
    return xml.all("response").mapNotNull { response ->
      val address = response.first("href") ?: return@mapNotNull null
      val segments = segments(address.substringAfter("://").let { if ("://" in address) "/" + it.substringAfter('/', "") else address })
      // The folder itself is in its own list.
      if (segments.size <= here.size) return@mapNotNull null
      val name = segments.last()
      Entry(
          name,
          if (path.isEmpty()) name else "$path/$name",
          folder = response.all("collection").isNotEmpty(),
          size = response.first("getcontentlength")?.toLongOrNull() ?: 0,
          modified = response.first("getlastmodified")?.let(::date) ?: 0,
      )
    }
  }

  override fun open(path: String): OpenFile {
    val address = address(path, folder = false)
    val first = get(address, 0)
    val size =
        first.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            ?: first.body?.contentLength()?.takeIf { it >= 0 }
            ?: run {
              first.close()
              throw FileException("${server.title} doesn't say how big that file is, so it can't be played.")
            }
    return StreamedFile(size, first.body!!.byteStream()) { from -> get(address, from).body!!.byteStream() }
  }

  private fun get(address: HttpUrl, from: Long): Response {
    val response = send(request(address).header("Range", "bytes=$from-").header("Accept-Encoding", "identity").build())
    if (from > 0 && response.code != 206) {
      response.close()
      throw FileException("${server.title} can't start partway into a file, so it can't be played from there.")
    }
    return response
  }

  private fun request(address: HttpUrl) =
      Request.Builder().url(address).apply {
        if (server.user.isNotBlank()) header("Authorization", Credentials.basic(server.user, server.password, Charsets.UTF_8))
      }

  private fun send(request: Request): Response {
    val response =
        try {
          Web.client.newCall(request).execute()
        } catch (e: IOException) {
          throw unreachable(server.title, e)
        }
    if (response.isSuccessful) return response
    val schemes = response.headers("WWW-Authenticate")
    response.close()
    val name = server.title
    throw FileException(
        when (response.code) {
          401 ->
              when {
                server.user.isBlank() -> "$name needs a name and password. Edit it to add them."
                schemes.isNotEmpty() && schemes.none { it.startsWith("Basic", ignoreCase = true) } ->
                    "$name only takes a kind of sign-in StormLight doesn't have."
                else -> "$name didn't accept that name and password."
              }
          403 -> "$name doesn't allow that to be opened."
          404 -> "That isn't on $name. Check the address, or it may have moved."
          405, 501 -> "That address answers, but isn't a WebDAV folder."
          else -> "$name answered with an error (${response.code})."
        })
  }

  private fun segments(path: String) =
      path.substringBefore('?').split('/').filter { it.isNotEmpty() }.map {
        // ("+" is itself in a path, and only means a space in a form)
        runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it)
      }

  private fun date(text: String): Long =
      runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.ENGLISH).parse(text)!!.time }.getOrDefault(0)

  private companion object {
    const val QUESTION =
        """<?xml version="1.0" encoding="utf-8"?><propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/><getlastmodified/></prop></propfind>"""
  }
}

/** A file that comes as a stream from wherever it is asked to start: reading on is free, and a jump starts another. */
internal class StreamedFile(
    override val size: Long,
    private var stream: InputStream,
    private val restart: (Long) -> InputStream,
) : OpenFile {
  private var at = 0L

  override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
    if (position >= size) return -1
    if (position != at) {
      runCatching { stream.close() }
      stream = restart(position)
      at = position
    }
    val count = stream.read(into, offset, length)
    if (count > 0) at += count
    return count
  }

  override fun close() {
    runCatching { stream.close() }
  }
}
