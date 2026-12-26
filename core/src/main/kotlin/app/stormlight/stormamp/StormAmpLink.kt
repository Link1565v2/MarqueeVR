package app.stormlight.stormamp

import app.stormlight.Store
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
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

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
    /**
     * For a StormAmp offered at an address other than the one it answered on (it named its own web address):
     * the address offered, to the address on the home network that pointed there.
     */
    val foundVia: Map<String, String> = emptyMap(),
    /** The StormAmp being asked about, or connected to now. */
    val address: String? = null,
    /** Where the StormAmp being asked about was found, when that isn't [address]; for the question to say. */
    val via: String? = null,
    /** The Plex account it would sign in as, for the question. */
    val account: String? = null,
    /** An address typed by the viewer. */
    val typed: String = "",
    val error: String? = null,
    /** Who StormLight is signing in to StormAmp as, now that they watch ([StormAmpLink.follow]). */
    val following: String? = null,
) {
  data class Connected(
      val address: String,
      /** True: it plays from the Plex server open in StormLight; false: from another; null: not known yet. */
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
 * StormLight's links to StormAmp, the music player for a Plex server: finds every StormAmp on the home network
 * (as StormAmp's own apps do: each address on this network's /24 asked for /api/find on port 8765), asks the
 * viewer once for each, then hands that StormAmp the Plex sign-in (its /api/stormlight/signin), which gives back a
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
    /** The Plex server open in StormLight now (AppModel.serverId). */
    private val plexServer: () -> String?,
    /** This device's name for StormAmp's list: "StormLight on Quest" or "StormLight on PC". */
    private val device: String,
) {
  // Redirects aren't followed: the sign-in and the cookie go to the address the viewer saw, or nowhere. Each
  // call also has an end, so an address that answers a byte at a time can't hold a look open.
  private val http =
      OkHttpClient.Builder()
          .connectTimeout(4, TimeUnit.SECONDS)
          .readTimeout(15, TimeUnit.SECONDS)
          .callTimeout(25, TimeUnit.SECONDS)
          .followRedirects(false)
          .followSslRedirects(false)
          .build()
  private val quick =
      http.newBuilder()
          .connectTimeout(700, TimeUnit.MILLISECONDS)
          .readTimeout(1500, TimeUnit.MILLISECONDS)
          .callTimeout(3, TimeUnit.SECONDS)
          .build()
  /** For the library and its pictures: a long list takes longer to send than a sign-in does. */
  private val media = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
  private val json = Json { ignoreUnknownKeys = true }
  private val links = ArrayList(load())
  private val _state = MutableStateFlow(StormAmpState(connections = listed()))
  val state: StateFlow<StormAmpState> = _state.asStateFlow()
  private var job: Job? = null
  private var followJob: Job? = null
  /** Sign-outs on their way: whoever is next waits for them ([follow]). */
  private val leaving = ArrayList<Job>()

  /**
   * The StormAmp to play from: the one for the Plex server open now; with none, the only one there is (if its
   * Plex server isn't known to be another). Null when there is none, or the viewer has to pick.
   */
  fun api(): StormAmpApi? {
    val here = plexServer()
    val pick =
        links.firstOrNull { here != null && it.plexId == here }
            ?: links.singleOrNull()?.takeIf { it.plexId == null || here == null }
            ?: return null
    return StormAmpApi(pick.address, pick.cookie, media)
  }

  /** The StormAmp at [address], which the viewer picked from the list. */
  fun api(address: String): StormAmpApi? =
      links.firstOrNull { it.address == address }?.let { StormAmpApi(it.address, it.cookie, media) }

  /** What StormLight calls itself to StormAmp, and the name it keeps for this device. */
  val deviceName
    get() = device

  val deviceKey
    get() = deviceId()

  /** Looks for every StormAmp: the home network, and the addresses that answered before. */
  fun find() {
    job?.cancel()
    _state.update {
      it.copy(step = StormAmpState.Step.Finding, error = null, found = emptyList(), foundVia = emptyMap())
    }
    // (read here, not on the thread that looks: the list can change while it does)
    val known = links.map { it.address }
    val before = (known + store.get(KEY_FOUND).orEmpty().split(' ').filter { it.isNotBlank() }).distinct()
    job =
        scope.launch {
          val answers = withContext(Dispatchers.IO) { look(before) }
          val all = answers.map { it.address }.distinct()
          val fresh = all.filter { address -> links.none { it.address == address } }
          val via = answers.filter { it.via != null && it.address in fresh }.associate { it.address to it.via!! }
          store.set(KEY_FOUND, all.joinToString(" ").ifEmpty { null })
          _state.update { it.copy(step = StormAmpState.Step.Found, found = fresh, foundVia = via) }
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
          } else if (links.any { it.address == found.address }) {
            _state.update { it.copy(step = StormAmpState.Step.Idle, typed = "") }
          } else {
            ask(found.address, found.via)
          }
        }
  }

  /** Picking a StormAmp from the list: the question, before anything is sent. */
  fun choose(address: String) {
    job?.cancel()
    job = scope.launch { ask(address, _state.value.foundVia[address]) }
  }

  private suspend fun ask(address: String, via: String?) {
    val name = accountName()
    _state.update {
      it.copy(step = StormAmpState.Step.Asking, address = address, via = via, account = name, error = null)
    }
  }

  /** "Not now": nothing is sent; asked again next time. */
  fun notNow() = _state.update { it.copy(step = StormAmpState.Step.Idle, address = null, via = null, error = null) }

  /** "Connect": the one time the Plex sign-in goes to this StormAmp. */
  fun connect() {
    // A second press while the first is on its way would send the sign-in twice.
    if (_state.value.step == StormAmpState.Step.Connecting) return
    val address = _state.value.address ?: return
    val token = plexToken() ?: return
    if (!sendable(address)) {
      _state.update {
        it.copy(error = "StormLight only signs in to StormAmp over https or on your home network.")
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
            approve(approved() + address)
            _state.update {
              it.copy(
                  step = StormAmpState.Step.Idle,
                  connections = listed(),
                  found = it.found - address,
                  foundVia = it.foundVia - address,
                  address = null,
                  via = null,
                  typed = "",
              )
            }
          } catch (e: IOException) {
            _state.update { it.copy(step = StormAmpState.Step.Asking, error = e.message ?: "StormAmp couldn't be reached.") }
          } catch (_: IllegalArgumentException) {
            // (an address or a reply nothing could be made of: back to the question, not left on "Connecting")
            _state.update { it.copy(step = StormAmpState.Step.Asking, error = "StormAmp couldn't be reached.") }
          }
        }
  }

  /** Signs this device out of one StormAmp and forgets it; it asks again before it next signs in there. */
  fun disconnect(address: String) {
    val link = links.firstOrNull { it.address == address } ?: return
    approve(approved() - address)
    forget(address)
    logOut(link)
  }

  private fun logOut(link: StormAmpConnection) {
    leaving.removeAll { it.isCompleted }
    leaving += scope.launch(Dispatchers.IO) {
      try {
        val request =
            Request.Builder()
                .url("${link.address}/api/logout")
                .header("X-PPE", "1")
                .header("Cookie", link.cookie.substringBefore(';'))
                .post(ByteArray(0).toRequestBody())
                .build()
        http.newCall(request).execute().close()
      } catch (_: Exception) {
        // Signed out here anyway; StormAmp's owner can sign it out there too (Services › StormLight).
      }
    }
  }

  /**
   * Signs this device out of every StormAmp and forgets them all, with the addresses found before: for when the
   * viewer signs out of Plex, so the next person here doesn't open the last one's music.
   */
  fun disconnectAll() {
    job?.cancel()
    followJob?.cancel()
    links.map { it.address }.forEach { disconnect(it) }
    store.set(KEY_FOUND, null)
    _state.update {
      it.copy(
          step = StormAmpState.Step.Idle,
          found = emptyList(),
          foundVia = emptyMap(),
          address = null,
          via = null,
          account = null,
          typed = "",
          error = null,
          following = null,
      )
    }
  }

  // ---- Whoever is watching (AppModel's Plex Home) ----

  /**
   * The person watching is going: signed out everywhere, so the next one never opens their music. The StormAmps
   * said yes to on this device are kept, for [follow].
   */
  fun personLeaves() {
    val keep = approved() + links.map { it.address }
    disconnectAll()
    approve(keep)
  }

  /**
   * Someone else is watching: signs in as them, with their own Plex sign-in, to each StormAmp already said yes to
   * here, so StormAmp opens as the same person as StormLight. When one says no, the page says why and offers to
   * try again. Not [linked] to Plex any more: those are forgotten, and it asks again next time.
   */
  fun follow(linked: Boolean) {
    followJob?.cancel()
    _state.update { it.copy(following = null) }
    if (!linked) return approve(emptySet())
    val token = plexToken() ?: return // Nobody is chosen yet.
    val waiting = approved().filter { address -> sendable(address) && links.none { it.address == address } }
    if (waiting.isEmpty()) return
    _state.update { it.copy(following = "") }
    val before = leaving.toList()
    followJob =
        scope.launch {
          // The last person's sign-out first: with both signed in, StormAmp would ask who's listening. Not for
          // ever, though, for a StormAmp that doesn't answer.
          withTimeoutOrNull(5000) { before.joinAll() }
          val name = accountName()
          _state.update { it.copy(following = name.orEmpty()) }
          var refused: Pair<String, String>? = null
          for (address in waiting) {
            try {
              val link = withContext(Dispatchers.IO) { signIn(address, token) }
              if (links.any { it.address == address }) logOut(link) // Connected by hand meanwhile.
              else {
                links += link
                save()
                _state.update { it.copy(connections = listed()) }
              }
            } catch (e: IOException) {
              if (refused == null) refused = address to (e.message ?: "StormAmp couldn't be reached.")
            } catch (_: IllegalArgumentException) {
              if (refused == null) refused = address to "StormAmp couldn't be reached."
            }
          }
          _state.update {
            val said = refused
            if (said == null || it.step != StormAmpState.Step.Idle) it.copy(following = null)
            else
                it.copy(
                    following = null,
                    step = StormAmpState.Step.Asking,
                    address = said.first,
                    via = null,
                    account = name,
                    error = said.second)
          }
        }
  }

  /** The StormAmps the viewer has said yes to on this device, whoever was watching. */
  private fun approved(): Set<String> = store.get(KEY_APPROVED).orEmpty().split(' ').filter { it.isNotBlank() }.toSet()

  private fun approve(addresses: Set<String>) = store.set(KEY_APPROVED, addresses.joinToString(" ").ifEmpty { null })

  /**
   * StormAmp refused the sign-in at [address]. If it says so again when asked (its owner signed this device out,
   * in Services › StormLight), the sign-in is forgotten, and the viewer is asked about connecting again.
   */
  fun signedOut(address: String) {
    val link = links.firstOrNull { it.address == address } ?: return
    scope.launch {
      if (withContext(Dispatchers.IO) { stillSignedIn(link) } == false) forget(address)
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
          val session = Json.parseToJsonElement(response.capped()).jsonObject
          session.text("loggedIn") == "true"
        }
      } catch (_: Exception) {
        null
      }

  private fun forget(address: String) {
    links.removeAll { it.address == address }
    save()
    _state.update {
      it.copy(connections = listed())
    }
  }

  /** The list again, as the Plex server open now sees it (StormLight may have changed server). */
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
    val request =
        try {
          Request.Builder().url(address + SIGN_IN).header("X-PPE", "1").post(body).build()
        } catch (_: IllegalArgumentException) {
          throw IOException("$address isn't an address StormLight can use.")
        }
    val cookie =
        http.newCall(request).execute().use { response ->
          val text = response.capped()
          val answer = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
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
          if (!response.isSuccessful) return null
          val session = Json.parseToJsonElement(response.capped()).jsonObject
          (session["plex"] as? JsonObject).text("id")
        }
      } catch (_: Exception) {
        null
      }

  /** The text or number under [key]; null when it's missing, null, or something else (a list, an object). */
  private fun JsonObject?.text(key: String) = (this?.get(key) as? JsonPrimitive)?.content?.takeIf { it != "null" }

  /**
   * A reply's text. Nothing StormAmp says here is long, so one that runs past [MAX_REPLY] is given up on
   * rather than read into memory: any address on the network can be the one answering.
   */
  private fun Response.capped(): String {
    val source = body?.source() ?: return ""
    if (source.request(MAX_REPLY + 1)) throw IOException("StormAmp sent more than StormLight expected.")
    return source.readUtf8()
  }

  /** A StormAmp that answered: the address to use for it, and where it was found when that's another address. */
  private class Answer(val address: String, val via: String?)

  /**
   * The address to use for the StormAmp answering at [address], or null: its https web address when it has one
   * and that answers from here, otherwise the address it answered on. A web address is only the answerer's word,
   * so where it was found is kept with it, for the question to show.
   */
  private fun probe(address: String): Answer? {
    val answer = findAt(address, quick) ?: findAt(address, http) ?: return null
    val web = answer.text("web")?.trimEnd('/')
    return if (web != null && web != address && web.startsWith("https://") && findAt(web, http) != null) {
      Answer(web, via = address)
    } else Answer(address, via = null)
  }

  private fun findAt(address: String, client: OkHttpClient): JsonObject? =
      try {
        client.newCall(Request.Builder().url("$address/api/find").build()).execute().use { response ->
          if (!response.isSuccessful) return null
          Json.parseToJsonElement(response.capped()).jsonObject.takeIf { it.text("app") == "StormAmp" }
        }
      } catch (_: Exception) {
        null
      }

  /**
   * Every StormAmp answering: the ones signed in to and found before ([before]), then each address on this
   * device's own home network (its /24), 48 at a time. Each by the address to use for it.
   */
  private suspend fun look(before: List<String>): List<Answer> = coroutineScope {
    val gate = Semaphore(48)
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
  }

  companion object {
    const val PORT = 8765
    private const val SIGN_IN = "/api/stormlight/signin"
    private const val KEY_FOUND = "stormamp_found"
    private const val KEY_LINKS = "stormamp_links"
    private const val KEY_APPROVED = "stormamp_approved"
    private const val KEY_DEVICE = "stormamp_device_id"
    private const val OLD_ADDRESS = "stormamp_address"
    private const val OLD_COOKIE = "stormamp_cookie"
    private const val MAX_REPLY = 64 * 1024L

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

    /**
     * True when a Plex token may go to [address]: https anywhere, or plain http only to the home network. The
     * address is read the way the request will read it, so a name that only starts like a home address
     * (10.0.0.1.example.com), or one hiding its host behind a sign-in (10.0.0.1:x@example.com), doesn't pass.
     */
    fun sendable(address: String): Boolean {
      val url = address.toHttpUrlOrNull() ?: return false
      if (url.isHttps) return true
      if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
      // Exactly four numbers, 0 to 255: nothing else is a home network address.
      val labels = url.host.split('.')
      if (labels.size != 4 || labels.any { it.length !in 1..3 || !it.all { c -> c in '0'..'9' } }) return false
      val parts = labels.map { it.toInt() }
      if (parts.any { it > 255 }) return false
      return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168) ||
          parts[0] == 127
    }
  }
}
