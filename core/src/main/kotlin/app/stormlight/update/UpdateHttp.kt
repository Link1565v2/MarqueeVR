package app.stormlight.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Something about updating that went wrong, in words for the viewer. */
class UpdateException(message: String) : IOException(message)

/**
 * The updater's own web client, sharing nothing with Plex's: no sign-in, no device id, nothing that tells one
 * viewer from another.
 */
internal class UpdateHttp(private val source: UpdateSource, private val io: CoroutineDispatcher) {
  private val client =
      OkHttpClient.Builder()
          .connectTimeout(10, TimeUnit.SECONDS)
          .readTimeout(30, TimeUnit.SECONDS)
          // Followed by hand, so each step can be checked.
          .followRedirects(false)
          .followSslRedirects(false)
          .build()

  suspend fun latest(kind: UpdateKind, current: AppVersion): Latest = request(source.latest) { response ->
    val body = response.body ?: throw IOException("No reply")
    if (body.source().request(MAX_REPLY + 1)) throw IOException("The list of versions couldn't be read.")
    Releases.read(body.string(), kind, current)
  }

  /** Fetches [offer] into [folder]. The file is there under its own name only once its size and SHA-256 are right. */
  suspend fun download(offer: UpdateOffer, folder: File, progress: (Int) -> Unit): File {
    folder.mkdirs()
    val part = File(folder, "${offer.fileName}.part")
    val whole = File(folder, offer.fileName)
    try {
      if (folder.usableSpace < offer.size + SPARE) throw UpdateException("There isn't enough free space to download it.")
      request(source.file(offer)) { response ->
        val job = currentCoroutineContext().job
        val hash = MessageDigest.getInstance("SHA-256")
        var done = 0L
        (response.body ?: throw IOException("No reply")).byteStream().use { from ->
          part.outputStream().use { to ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
              job.ensureActive()
              val count = from.read(buffer)
              if (count < 0) break
              done += count
              // More than was promised is already wrong, and mustn't fill the disk.
              if (done > offer.size) throw UpdateException(NOT_IT)
              hash.update(buffer, 0, count)
              to.write(buffer, 0, count)
              progress((done * 100 / offer.size).toInt())
            }
            to.fd.sync()
          }
        }
        if (done < offer.size) throw IOException("The download stopped early.")
        if (hash.digest().hex() != offer.sha256) throw UpdateException(NOT_IT)
      }
      whole.delete()
      if (!part.renameTo(whole)) throw UpdateException("The download couldn't be saved.")
      return whole
    } finally {
      part.delete()
    }
  }

  /** Whether [file] is still what [offer] says: asked again right before it's run, however long it waited. */
  suspend fun verify(file: File, offer: UpdateOffer): Boolean = withContext(io) {
    file.length() == offer.size && sha256(file) == offer.sha256
  }

  @OptIn(InternalCoroutinesApi::class) // For hearing of a cancel while the thread waits on the network.
  private suspend fun <T> request(address: String, read: suspend (Response) -> T): T = withContext(io) {
    var url = checked(address.toHttpUrl())
    repeat(MAX_STEPS) {
      val call =
          client.newCall(
              Request.Builder().url(url).header("User-Agent", "StormLight").header("Accept", "application/vnd.github+json, */*").build())
      // Stopping doesn't wait for a server that has gone quiet.
      val stop = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { if (it != null) call.cancel() }
      try {
        call.execute().use { response ->
          if (response.isRedirect) {
            url = checked(response.header("Location")?.let(url::resolve) ?: throw IOException("The download went nowhere."))
          } else {
            when (response.code) {
              200 -> return@withContext read(response)
              403, 429 -> throw UpdateException("GitHub is asked too often from this network just now. Try again in an hour.")
              404 -> throw UpdateException("That version isn't there any more. Check for updates again.")
              else -> throw IOException("GitHub answered ${response.code}.")
            }
          }
        }
      } finally {
        stop.dispose()
      }
    }
    throw IOException("The download went round in circles.")
  }

  private fun checked(url: HttpUrl): HttpUrl {
    if (!source.allows(url.scheme, url.host)) throw UpdateException("The download pointed somewhere it shouldn't, so it was stopped.")
    return url
  }

  companion object {
    const val NOT_IT = "The download wasn't the file that was released, so it was thrown away."
    private const val MAX_REPLY = 2L * 1024 * 1024
    private const val MAX_STEPS = 5
    private const val SPARE = 50L * 1024 * 1024

    fun sha256(file: File): String {
      val hash = MessageDigest.getInstance("SHA-256")
      file.inputStream().use { from ->
        val buffer = ByteArray(256 * 1024)
        while (true) {
          val count = from.read(buffer)
          if (count < 0) break
          hash.update(buffer, 0, count)
        }
      }
      return hash.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
  }
}
