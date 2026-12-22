package app.marqueevr.plex

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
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
    val product: String = "Marquee VR",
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

class PlexException(message: String, val status: Int = 0) : IOException(message)

class PlexHttp(val identity: ClientIdentity) {
  val client: OkHttpClient =
      OkHttpClient.Builder()
          .connectTimeout(10, TimeUnit.SECONDS)
          .readTimeout(30, TimeUnit.SECONDS)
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
    if (token != null) builder.header("X-Plex-Token", token)
    builder.method(method, if (method == "GET") null else ByteArray(0).toRequestBody())
    return client.newCall(builder.build()).await()
  }

  companion object {
    val json = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
      isLenient = true
    }

    /** Unreadable replies become a [PlexException], so callers only handle one kind of failure. */
    inline fun <reified T> decode(body: String): T =
        try {
          json.decodeFromString<T>(body)
        } catch (_: SerializationException) {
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
              if (!it.isSuccessful) throw PlexException(describe(it.code), it.code)
              it.body?.string().orEmpty()
            }
          }
          if (!continuation.isActive) return
          result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
        }
      },
  )
}

private fun describe(status: Int) =
    when (status) {
      401 -> "Plex didn't accept this sign-in. Sign out and link the app again."
      403 -> "This Plex account doesn't have access to that."
      404 -> "The Plex server couldn't find that item."
      429 -> "Plex is limiting requests. Wait a minute and try again."
      else -> "The Plex server returned an error ($status)."
    }
