package app.stormlight.plex

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Sign-in and server discovery through plex.tv. */
class PlexAccount(
    private val http: PlexHttp,
    private val api: HttpUrl = "https://plex.tv/api/v2".toHttpUrl(),
) {
  /** A short code the user types at plex.tv/link. */
  suspend fun createPin(): PlexPin =
      PlexHttp.decode(http.send(api.path("pins"), null, "POST"))

  /** Waits until the code is used. Returns null once it has expired. */
  suspend fun awaitToken(pin: PlexPin, pollMs: Long = 2_000): String? {
    var waited = 0L
    while (waited < pin.expiresIn * 1_000L) {
      delay(pollMs)
      waited += pollMs
      val status =
          try {
            PlexHttp.decode<PlexPin>(http.get(api.path("pins/${pin.id}"), null))
          } catch (e: PlexException) {
            if (e.status == 404) return null else continue
          } catch (_: IOException) {
            continue // Brief network drop: keep waiting.
          }
      status.authToken?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return null
  }

  /** Whose [token] is. */
  suspend fun me(token: String): PlexUser = PlexHttp.decode(http.get(api.path("user"), token))

  /** The account's name, as Plex shows it. */
  suspend fun user(token: String): String? = me(token).let { it.username.ifBlank { it.title }.ifBlank { null } }

  /** Everyone in the account's Plex Home. */
  suspend fun homeUsers(token: String): List<HomeUser> =
      PlexHttp.decode<PlexHome>(http.get(api.path("home/users"), token)).users.filter { it.key.isNotEmpty() }

  /**
   * Switches to [user] of the account's Plex Home, and returns their own token. This is the only way to become a
   * managed user, who has no sign-in to link with. A PIN that is wrong, or missing, fails with [WRONG_PIN].
   */
  suspend fun switchUser(token: String, user: HomeUser, pin: String?): String {
    val url = api.path("home/users").newBuilder().addPathSegment(user.key).addPathSegment("switch")
    if (pin != null) url.addQueryParameter("pin", pin)
    return PlexHttp.decode<SwitchedUser>(http.send(url.build(), token, "POST")).authToken.ifEmpty {
      throw PlexException("Plex sent a reply this app doesn't understand.")
    }
  }

  /**
   * The people the server with [machineId] is shared with, for its owner: their names, and each
   * one's own token for that server, which is how a guest is told apart from everyone else.
   */
  suspend fun sharedUsers(token: String, machineId: String): List<SharedUser> {
    val url = api.newBuilder().encodedPath("/api/servers/$machineId/shared_servers").build()
    return SharedUser.parse(http.get(url, token))
  }

  suspend fun servers(token: String): List<PlexResource> {
    val url =
        api.path("resources")
            .newBuilder()
            .addQueryParameter("includeHttps", "1")
            .addQueryParameter("includeRelay", "1")
            .addQueryParameter("includeIPv6", "1")
            .build()
    return PlexHttp.decode<List<PlexResource>>(http.get(url, token)).filter {
      it.isServer
    }
  }

  /**
   * Tries every https address at once and returns the best one that answers: local network first, then
   * remote, then Plex's bandwidth-limited relay. Plain http addresses are tried only when none of those did.
   */
  suspend fun connect(server: PlexResource, accountToken: String): PlexServer {
    val probe =
        http.client
            .newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    val (connection, url) =
        reachable(server.connections) { url ->
          // Check identity before sending a token, so it only goes to the right machine.
          val id =
              try {
                PlexHttp.decode<Envelope>(http.get(url.path("identity"), null, probe))
                    .container
                    .machineIdentifier
              } catch (_: IOException) {
                null // Unreachable, or something other than Plex answered.
              }
          id == server.clientIdentifier
        }
            ?: throw PlexException(
                "Couldn't reach ${server.name}. Check that it's on and that you're on the same network.",
            )
    // The account's own token is good everywhere on Plex, so it never goes out unencrypted.
    val token =
        server.accessToken
            ?: accountToken.takeIf { url.isHttps }
            ?: throw PlexException(
                "${server.name} could only be reached without encryption, and Plex gave no sign-in that's safe to send that way.",
            )
    return PlexServer(server.name, url, token, connection.local, http, server.clientIdentifier)
  }

  companion object {
    /** plex.tv's own number for a PIN it didn't accept ([PlexException.code]). */
    const val WRONG_PIN = 1041

    /** Lowest is best. Any https address comes before any plain http one. */
    internal fun rank(c: PlexConnection) =
        (if (c.relay) 4 else if (c.local) 0 else 2) + (if (c.uri.startsWith("https://")) 0 else 8)

    /**
     * The best address that [verify] says is the right server, or null. Anyone on the network can pass that
     * check (a server tells its id to all who ask), and over plain http the token that follows could be read.
     * So the https addresses are all tried first, and the plain ones only when none of them is the server.
     */
    internal suspend fun reachable(
        connections: List<PlexConnection>,
        verify: suspend (HttpUrl) -> Boolean,
    ): Pair<PlexConnection, HttpUrl>? {
      val (secure, plain) =
          candidates(connections)
              .mapNotNull { c -> c.uri.toHttpUrlOrNull()?.let { c to it } }
              .partition { (_, url) -> url.isHttps }
      for (group in listOf(secure, plain)) {
        val answered = coroutineScope {
          group.map { found -> async { found.takeIf { verify(it.second) } } }.awaitAll().filterNotNull()
        }
        answered.minByOrNull { (candidate, _) -> rank(candidate) }?.let { return it }
      }
      return null
    }

    /** Some routers block plex.direct names, so local servers are also tried by plain address. */
    internal fun candidates(connections: List<PlexConnection>): List<PlexConnection> {
      val plain =
          connections
              .filter { it.local && !it.relay && it.address.isNotEmpty() && ':' !in it.address }
              .map { it.copy(uri = "http://${it.address}:${it.port}", protocol = "http") }
      return (connections + plain).distinctBy { it.uri }
    }
  }
}

internal fun HttpUrl.path(segments: String): HttpUrl =
    newBuilder().addPathSegments(segments).build().let { url ->
      // A bare host has one empty segment, which would otherwise leave a double slash.
      if ("//" !in url.encodedPath) url
      else url.newBuilder().encodedPath(url.encodedPath.replace("//", "/")).build()
    }
