package app.stormlight.plex

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Who this installation is, as shown in the Plex account's device list. */
data class ClientIdentity(
    val clientId: String,
    val platform: String,
    val device: String,
    val version: String,
    val product: String = "StormLight",
) {
  fun headers(): Map<String, String> =
      mapOf(
          "X-Plex-Client-Identifier" to clientId,
          "X-Plex-Product" to product,
          "X-Plex-Version" to version,
          "X-Plex-Platform" to platform,
          "X-Plex-Device" to device,
          "X-Plex-Device-Name" to "$product ($device)",
          "X-Plex-Provides" to "player",
      )
}

/** [code] is plex.tv's own number for what went wrong, when it gave one: finer than the http [status]. */
class PlexException(message: String, val status: Int = 0, val code: Int = 0) : IOException(message)

/**
 * Keeps the Plex token on the host it was meant for. A reply can send a request on to another address, and the
 * token, being a header of Plex's own, would otherwise go along with it: here it's taken off when that address
 * is on another host, or is plain http when the request began as https. For any client that sends the token.
 */
fun OkHttpClient.Builder.keepPlexTokenOnOneHost(): OkHttpClient.Builder = addNetworkInterceptor { chain ->
  val request = chain.request()
  val first = chain.call().request().url
  val elsewhere = request.url.host != first.host || (first.isHttps && !request.url.isHttps)
  chain.proceed(
      if (elsewhere && request.header(PLEX_TOKEN_HEADER) != null) {
        request.newBuilder().removeHeader(PLEX_TOKEN_HEADER).build()
      } else request,
  )
}

/** The header the Plex token travels in. */
const val PLEX_TOKEN_HEADER = "X-Plex-Token"

class PlexHttp(val identity: ClientIdentity) {
  val client: OkHttpClient =
      OkHttpClient.Builder()
          .connectTimeout(10, TimeUnit.SECONDS)
          .readTimeout(30, TimeUnit.SECONDS)
          .keepPlexTokenOnOneHost()
          .build()

  suspend fun get(url: HttpUrl, token: String?, client: OkHttpClient = this.client) =
      send(url, token, "GET", client)

  suspend fun send(
      url: HttpUrl,
      token: String?,
      method: String,
      client: OkHttpClient = this.client,
  ): String {
    val builder = Request.Builder().url(url).header("Accept", "application/json")
    identity.headers().forEach { (name, value) -> builder.header(name, value) }
    if (token != null) builder.header(PLEX_TOKEN_HEADER, token)
    builder.method(method, if (method == "GET") null else ByteArray(0).toRequestBody())
    return client.newCall(builder.build()).await()
  }

  companion object {
    val json = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
      isLenient = true
    }

    /**
     * Unreadable replies become a [PlexException], so callers only handle one kind of failure. That takes in
     * a value of the wrong shape (an object where text belongs), which fails as a plain
     * IllegalArgumentException; SerializationException is one of those too.
     */
    inline fun <reified T> decode(body: String): T =
        try {
          json.decodeFromString<T>(body)
        } catch (_: IllegalArgumentException) {
          throw PlexException("Plex sent a reply this app doesn't understand.")
        }
  }
}

private suspend fun Call.await(): String = suspendCancellableCoroutine { continuation ->
  continuation.invokeOnCancellation { cancel() }
  enqueue(
      object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
          val result = runCatching {
            response.use {
              if (!it.isSuccessful) {
                val said = runCatching { it.peekBody(MAX_ERROR).string() }.getOrDefault("")
                val code = ERROR_CODE.find(said)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                throw PlexException(describe(it.code), it.code, code)
              }
              val body = it.body ?: return@use ""
              // No list this app asks for comes near this size; past it, something else is answering.
              if (body.source().request(MAX_REPLY + 1)) throw PlexException("Plex sent more than this app can read.")
              body.string()
            }
          }
          if (!continuation.isActive) return
          result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
        }
      },
  )
}

private const val MAX_REPLY = 32L * 1024 * 1024
private const val MAX_ERROR = 4L * 1024
private val ERROR_CODE = Regex("\"code\"\\s*:\\s*(\\d{1,6})")

private fun describe(status: Int) =
    when (status) {
      401 -> "Plex didn't accept this sign-in. Sign out and link the app again."
      403 -> "This Plex account doesn't have access to that."
      404 -> "The Plex server couldn't find that item."
      429 -> "Plex is limiting requests. Wait a minute and try again."
      else -> "The Plex server returned an error ($status)."
    }
