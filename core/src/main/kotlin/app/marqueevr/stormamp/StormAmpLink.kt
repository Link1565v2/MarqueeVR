package app.marqueevr.stormamp

import app.marqueevr.Store
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A StormAmp this device is signed in to: its address, and the Plex server it plays from, once known. */
@Serializable
data class StormAmpConnection(val address: String, val cookie: String, val plexId: String? = null)

/** The StormAmps found and connected, and what the StormAmp page is doing. */
data class StormAmpState(
    val step: Step = Step.Idle,
    /** The StormAmps this device is signed in to (their sign-ins aren't shown here). */
    val connections: List<Connected> = emptyList(),
    /** StormAmps the last look found that this device isn't signed in to. */
    val found: List<String> = emptyList(),
    /** The StormAmp being asked about, or connected to now. */
    val address: String? = null,
    /** The Plex account it would sign in as, for the question. */
    val account: String? = null,
    /** An address typed by the viewer. */
    val typed: String = "",
    val error: String? = null,
    /** The StormAmp on the screen now, or null. */
    val showing: String? = null,
    /** Goes up when the page should load again (its sign-in was put back). */
    val reloads: Int = 0,
) {
  data class Connected(
      val address: String,
      /** True: it plays from the Plex server open in Marquee VR; false: from another; null: not known yet. */
      val samePlex: Boolean?,
  )

  enum class Step {
    Idle,
    Finding,
    /** The look is done: [found] lists the StormAmps to choose from (maybe none). */
    Found,
    /** Asking the viewer once before their Plex sign-in goes to [address]. */
    Asking,
    Connecting,
  }
}

/**
 * Marquee VR's links to StormAmp, the music player for a Plex server: finds every StormAmp on the home network
 * (as StormAmp's own apps do: each address on this network's /24 asked for /api/find on port 8765), asks the
 * viewer once for each, then hands that StormAmp the Plex sign-in (its /api/marquee/signin), which gives back a
 * sign-in of its own for the page. Each StormAmp's sign-in is kept, with the Plex server it plays from (its
 * /api/session says, once signed in), so the StormAmp item opens the one for the Plex server open now.
 *
 * The Plex token is sent only after the viewer says yes, and only over https or to an address on the home
 * network.
 */
class StormAmpLink(
    private val scope: CoroutineScope,
    private val store: Store,
    /** The Plex account's own token (AppModel.plexAccountToken). */
    private val plexToken: () -> String?,
    /** The Plex account's name, for the question (AppModel.accountName). */
    private val accountName: suspend () -> String?,
    /** The Plex server open in Marquee VR now (AppModel.serverId). */
    private val plexServer: () -> String?,
    /** This device's name for StormAmp's list: "Marquee VR on Quest" or "Marquee VR on PC". */
    private val device: String,
    /** Sets a StormAmp's sign-in cookie in the platform's browser, or with null clears it. */
    private val setCookie: (address: String, cookie: String?) -> Unit,
) {
  private val http =
      OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
  private val quick =
      http.newBuilder().connectTimeout(700, TimeUnit.MILLISECONDS).readTimeout(1500, TimeUnit.MILLISECONDS).build()
  private val json = Json { ignoreUnknownKeys = true }
  private val links = ArrayList(load())
  private val _state = MutableStateFlow(StormAmpState(connections = listed()))
  val state: StateFlow<StormAmpState> = _state.asStateFlow()
  private var job: Job? = null

  init {
    // The browser may have lost its cookies (cleared, or its part updated): set each again.
    links.forEach { setCookie(it.address, it.cookie) }
  }

  /**
   * The StormAmp item in the menu: the StormAmp for the Plex server open now goes on the screen; with none, the
   * only one there is (if its Plex server isn't known to be another); otherwise the page lists them, and with
   * none at all it looks for StormAmp.
   */
  fun open() {
    refresh()
    val here = plexServer()
    val pick = links.firstOrNull { here != null && it.plexId == here } ?: links.singleOrNull()?.takeIf { it.plexId == null }
    when {
      pick != null -> show(pick.address)
      links.isEmpty() && _state.value.step == StormAmpState.Step.Idle -> find()
    }
  }

  fun show(address: String) {
    if (links.any { it.address == address }) _state.update { it.copy(showing = address) }
  }

  fun hide() = _state.update { it.copy(showing = null) }

  /** Looks for every StormAmp: the home network, and the addresses that answered before. */
  fun find() {
    job?.cancel()
    _state.update { it.copy(step = StormAmpState.Step.Finding, error = null, found = emptyList()) }
    job =
        scope.launch {
          val all = withContext(Dispatchers.IO) { look() }
          val known = all.filter { it in links.map(StormAmpConnection::address) }
          val fresh = all - known.toSet()
          store.set(KEY_FOUND, all.joinToString(" ").ifEmpty { null })
          _state.update { it.copy(step = StormAmpState.Step.Found, found = fresh) }
        }
  }

  /** An address typed by the viewer (a name or IP, with or without http:// and the port). */
  fun type(text: String) = _state.update { it.copy(typed = (it.typed + text).take(120)) }

  fun erase() = _state.update { it.copy(typed = it.typed.dropLast(1)) }

  fun tryTyped() {
    val text = _state.value.typed.trim().trimEnd('/')
    if (text.isEmpty()) return
    val address =
        when {
          text.startsWith("http://") || text.startsWith("https://") -> text
          ':' in text -> "http://$text"
          else -> "http://$text:$PORT"
        }
    job?.cancel()
    _state.update { it.copy(step = StormAmpState.Step.Finding, error = null) }
    job =
        scope.launch {
          val found = withContext(Dispatchers.IO) { probe(address) }
          if (found == null) {
            _state.update {
              it.copy(step = StormAmpState.Step.Found, error = "StormAmp didn't answer at $address.")
            }
          } else if (links.any { it.address == found }) {
            _state.update { it.copy(step = StormAmpState.Step.Idle, typed = "") }
            show(found)
          } else {
            ask(found)
          }
        }
  }

  /** Picking a StormAmp from the list: the question, before anything is sent. */
  fun choose(address: String) {
    job?.cancel()
    job = scope.launch { ask(address) }
  }

  private suspend fun ask(address: String) {
    val name = accountName()
    _state.update { it.copy(step = StormAmpState.Step.Asking, address = address, account = name, error = null) }
  }

  /** "Not now": nothing is sent; asked again next time. */
  fun notNow() = _state.update { it.copy(step = StormAmpState.Step.Idle, address = null, error = null) }

  /** "Connect": the one time the Plex sign-in goes to this StormAmp. */
  fun connect() {
    val address = _state.value.address ?: return
    val token = plexToken() ?: return
    if (!sendable(address)) {
      _state.update {
        it.copy(error = "Marquee VR only signs in to StormAmp over https or on your home network.")
      }
      return
    }
    _state.update { it.copy(step = StormAmpState.Step.Connecting, error = null) }
    job =
        scope.launch {
          try {
            val link = withContext(Dispatchers.IO) { signIn(address, token) }
            links.removeAll { it.address == address }
            links += link
            save()
            setCookie(address, link.cookie)
            _state.update {
              it.copy(
                  step = StormAmpState.Step.Idle,
                  connections = listed(),
                  found = it.found - address,
                  address = null,
                  typed = "",
                  showing = address,
              )
            }
          } catch (e: IOException) {
            _state.update { it.copy(step = StormAmpState.Step.Asking, error = e.message ?: "StormAmp couldn't be reached.") }
          }
        }
  }

  /** Signs this device out of one StormAmp and forgets it; it asks again before it next signs in there. */
  fun disconnect(address: String) {
    val link = links.firstOrNull { it.address == address } ?: return
    forget(address)
    scope.launch(Dispatchers.IO) {
      try {
        val request =
            Request.Builder()
                .url("$address/api/logout")
                .header("X-PPE", "1")
                .header("Cookie", link.cookie.substringBefore(';'))
                .post(ByteArray(0).toRequestBody())
                .build()
        http.newCall(request).execute().close()
      } catch (_: IOException) {
        // Signed out here anyway; StormAmp's owner can sign it out there too (Services › Marquee VR).
      }
    }
  }

  /**
   * The page found itself signed out. If StormAmp agrees (its owner signed this device out, in Services › Marquee
   * VR), it's forgotten and asked about again; if the sign-in is still good (the page was quicker than the
   * browser's copy of it), it's put back and the page loads again.
   */
  fun signedOut(address: String) {
    val link = links.firstOrNull { it.address == address } ?: return
    scope.launch {
      val good = withContext(Dispatchers.IO) { stillSignedIn(link) }
      when (good) {
        true -> {
          setCookie(address, link.cookie)
          _state.update { it.copy(reloads = it.reloads + 1) }
        }
        false -> forget(address)
        null -> {} // (StormAmp didn't answer: left as it is)
      }
    }
  }

  /** True or false as StormAmp says this sign-in is good; null if it didn't answer. */
  private fun stillSignedIn(link: StormAmpConnection): Boolean? =
      try {
        val request =
            Request.Builder()
                .url("${link.address}/api/session")
                .header("X-PPE", "1")
                .header("Cookie", link.cookie.substringBefore(';'))
                .build()
        http.newCall(request).execute().use { response ->
          if (!response.isSuccessful) return null
          val session = Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
          session["loggedIn"]?.jsonPrimitive?.content == "true"
        }
      } catch (_: Exception) {
        null
      }

  private fun forget(address: String) {
    links.removeAll { it.address == address }
    save()
    setCookie(address, null)
    _state.update {
      it.copy(connections = listed(), showing = it.showing.takeIf { s -> s != address })
    }
  }

  /** The list again, as the Plex server open now sees it (Marquee VR may have changed server). */
  fun refresh() = _state.update { it.copy(connections = listed()) }

  private fun listed(): List<StormAmpState.Connected> {
    val here = plexServer()
    return links.map { link ->
      StormAmpState.Connected(link.address, if (here == null || link.plexId == null) null else link.plexId == here)
    }
  }

  // ---- Kept between visits ----

  private fun load(): List<StormAmpConnection> {
    store.get(KEY_LINKS)?.let { text ->
      runCatching { return json.decodeFromString(ListSerializer(StormAmpConnection.serializer()), text) }
    }
    // The single StormAmp kept before there could be several.
    val address = store.get(OLD_ADDRESS)
    val cookie = store.get(OLD_COOKIE)
    store.set(OLD_ADDRESS, null)
    store.set(OLD_COOKIE, null)
    return if (address != null && cookie != null) listOf(StormAmpConnection(address, cookie)).also { save(it) }
    else emptyList()
  }

  private fun save(list: List<StormAmpConnection> = links) =
      store.set(KEY_LINKS, if (list.isEmpty()) null else json.encodeToString(ListSerializer(StormAmpConnection.serializer()), list))

  /** A random id for this device, made once and kept; nothing about the device is in it. */
  private fun deviceId(): String =
      store.get(KEY_DEVICE) ?: java.util.UUID.randomUUID().toString().also { store.set(KEY_DEVICE, it) }

  // ---- Talking to StormAmp ----

  /** Signs in with the Plex token, then asks the new sign-in which Plex server this StormAmp plays from. */
  private fun signIn(address: String, token: String): StormAmpConnection {
    val body =
        buildJsonObject {
              put("token", token)
              put("device", device)
              // (this headset's or PC's own id: a new sign-in here replaces its last one in StormAmp's list)
              put("deviceId", deviceId())
            }
            .toString()
            .toRequestBody("application/json".toMediaType())
    val request = Request.Builder().url("$address/api/marquee/signin").header("X-PPE", "1").post(body).build()
    val cookie =
        http.newCall(request).execute().use { response ->
          val answer = runCatching { Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject }.getOrNull()
          if (!response.isSuccessful) throw IOException(answer.text("error") ?: "StormAmp said no (${response.code}).")
          answer.text("cookie") ?: throw IOException("StormAmp didn't send a sign-in.")
        }
    return StormAmpConnection(address, cookie, plexOf(address, cookie))
  }

  /** The Plex server a StormAmp plays from, as its /api/session tells someone signed in; null if it won't say. */
  private fun plexOf(address: String, cookie: String): String? =
      try {
        val request =
            Request.Builder().url("$address/api/session").header("X-PPE", "1").header("Cookie", cookie.substringBefore(';')).build()
        http.newCall(request).execute().use { response ->
          val session = Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
          (session["plex"] as? JsonObject).text("id")
        }
      } catch (_: Exception) {
        null
      }

  private fun JsonObject?.text(key: String) = this?.get(key)?.jsonPrimitive?.content?.takeIf { it != "null" }

  /**
   * The address to use for the StormAmp answering at [address], or null: its https web address when it has one
   * and that answers from here, otherwise the address it answered on.
   */
  private fun probe(address: String): String? {
    val answer = findAt(address, quick) ?: findAt(address, http) ?: return null
    val web = answer.text("web")
    return if (web != null && web.startsWith("https://") && findAt(web, http) != null) web else address
  }

  private fun findAt(address: String, client: OkHttpClient): JsonObject? =
      try {
        client.newCall(Request.Builder().url("$address/api/find").build()).execute().use { response ->
          if (!response.isSuccessful) return null
          Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject.takeIf { it.text("app") == "StormAmp" }
        }
      } catch (_: Exception) {
        null
      }

  /**
   * Every StormAmp answering: the ones signed in to and found before, then each address on this device's own
   * home network (its /24), 48 at a time. Each by the address to use for it, once.
   */
  private suspend fun look(): List<String> = coroutineScope {
    val gate = Semaphore(48)
    val before = (links.map { it.address } + store.get(KEY_FOUND).orEmpty().split(' ').filter { it.isNotBlank() }).distinct()
    val own = homeAddresses()
    val nearby = own.flatMap { mine -> (1..254).map { "${mine.substringBeforeLast('.')}.$it" }.filter { it != mine } }.distinct()
    val candidates = before + nearby.map { "http://$it:$PORT" }.filter { it !in before }
    candidates
        .map { address -> async(Dispatchers.IO) { gate.withPermit { if (findAt(address, quick) != null) address else null } } }
        .awaitAll()
        .filterNotNull()
        .map { async(Dispatchers.IO) { probe(it) } }
        .awaitAll()
        .filterNotNull()
        .distinct()
  }

  companion object {
    const val PORT = 8765
    private const val KEY_FOUND = "stormamp_found"
    private const val KEY_LINKS = "stormamp_links"
    private const val KEY_DEVICE = "stormamp_device_id"
    private const val OLD_ADDRESS = "stormamp_address"
    private const val OLD_COOKIE = "stormamp_cookie"

    /** This device's IPv4 addresses on a home network (10.x, 172.16-31.x, 192.168.x). */
    fun homeAddresses(): List<String> =
        try {
          NetworkInterface.getNetworkInterfaces().toList()
              .filter { it.isUp && !it.isLoopback && !it.isVirtual }
              .flatMap { it.inetAddresses.toList() }
              .filterIsInstance<Inet4Address>()
              .filter { it.isSiteLocalAddress }
              .map { it.hostAddress }
              .distinct()
        } catch (_: Exception) {
          emptyList()
        }

    /** True when a Plex token may go to [address]: https anywhere, or plain http only to the home network. */
    fun sendable(address: String): Boolean {
      if (address.startsWith("https://")) return true
      val host = address.removePrefix("http://").substringBefore('/').substringBefore(':')
      val parts = host.split('.').mapNotNull { it.toIntOrNull() }
      if (parts.size != 4) return false
      return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168) ||
          parts[0] == 127
    }
  }
}
