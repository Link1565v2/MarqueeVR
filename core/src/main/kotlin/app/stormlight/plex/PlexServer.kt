package app.stormlight.plex

import app.stormlight.cinema.Projection
import app.stormlight.cinema.VideoFormats
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class TimelineState(val wire: String) {
  Playing("playing"),
  Paused("paused"),
  Buffering("buffering"),
  Stopped("stopped"),
}

/** The parts of a photo library, with the numbers Plex has for them. */
enum class PhotoKind(val label: String, val wire: String) {
  Photos("Photos", "13"),
  Albums("Albums", "14"),
  Videos("Videos", "12"),
}

data class Page(val items: List<MediaItem>, val total: Int)

/** One connected Plex Media Server. */
class PlexServer(
    val name: String,
    val baseUrl: HttpUrl,
    val token: String,
    val isLocal: Boolean,
    private val http: PlexHttp,
    /** The server's own id, the same for every account that uses it. */
    val machineId: String = "",
) {
  suspend fun sections(): List<LibrarySection> =
      get("/library/sections").directories.filter { it.type in WATCHABLE }

  /**
   * Home rows: continue watching first, then the server's own recommended rows. Only things from
   * [libraries] (by key) are kept, so photo albums' home videos and hidden libraries stay out.
   */
  suspend fun home(libraries: Set<String>): List<Hub> {
    val resume = get("/hubs/continueWatching", "count" to "20").hubs
    val rows = get("/hubs/promoted", "count" to "20").hubs
    return (resume + rows)
        .map { hub -> hub.copy(metadata = hub.metadata.filter { it.belongsTo(libraries) }) }
        .filter { it.metadata.isNotEmpty() }
        .distinctBy { it.title }
  }

  suspend fun browse(section: LibrarySection, sort: String, start: Int, size: Int, kind: PhotoKind = PhotoKind.Photos): Page {
    val container =
        get(
            "/library/sections/${section.key}/all",
            "type" to when (section.type) { "show" -> "2"; "photo" -> kind.wire; else -> "1" },
            "sort" to sort,
            "X-Plex-Container-Start" to "$start",
            "X-Plex-Container-Size" to "$size",
        )
    return Page(container.metadata, container.totalSize ?: (start + container.metadata.size))
  }

  suspend fun item(ratingKey: String): MediaItem =
      get("/library/metadata/$ratingKey", "includeMarkers" to "1").metadata.firstOrNull()
          ?: throw PlexException("That item is no longer on the server.", 404)

  suspend fun children(ratingKey: String): List<MediaItem> =
      get("/library/metadata/$ratingKey/children").metadata

  suspend fun nextEpisode(current: MediaItem): MediaItem? {
    val show = current.grandparentRatingKey ?: return null
    val episodes = get("/library/metadata/$show/allLeaves").metadata
    val position = episodes.indexOfFirst { it.ratingKey == current.ratingKey }
    return if (position < 0) null else episodes.getOrNull(position + 1)
  }

  suspend fun search(query: String, libraries: Set<String>): List<MediaItem> =
      get("/hubs/search", "query" to query, "limit" to "30")
          .hubs
          .flatMap { it.metadata }
          .filter { it.belongsTo(libraries) }
          .distinctBy { it.ratingKey }

  /** Remembers the chosen tracks on the server, whose converter also uses them. */
  suspend fun selectStreams(partId: Long, audioId: Long?, subtitleId: Long?) {
    val params =
        listOfNotNull(
            audioId?.let { "audioStreamID" to "$it" },
            subtitleId?.let { "subtitleStreamID" to "$it" },
            "allParts" to "1",
        )
    http.send(url("/library/parts/$partId", *params.toTypedArray()), token, "PUT")
  }

  suspend fun setWatched(item: MediaItem, watched: Boolean) {
    get(
        if (watched) "/:/scrobble" else "/:/unscrobble",
        "identifier" to "com.plexapp.plugins.library",
        "key" to item.ratingKey,
    )
  }

  /**
   * Takes everything out of this account's Continue Watching, hidden libraries' too, and says how many there
   * were. The server only lists some at a time, so it is asked until nothing new is left.
   */
  suspend fun clearContinueWatching(): Int {
    val done = HashSet<String>()
    repeat(MOST_ROUNDS) {
      val left = get("/hubs/continueWatching", "count" to "100").hubs.flatMap { it.metadata }.map { it.ratingKey }.filter { it !in done }
      if (left.isEmpty()) return done.size
      left.distinct().forEach {
        http.send(url("/actions/removeFromContinueWatching", "ratingKey" to it), token, "PUT")
        done += it
      }
    }
    return done.size
  }

  /** Reports progress. Returns a message if the server has ended the session. */
  suspend fun timeline(
      item: MediaItem,
      state: TimelineState,
      positionMs: Long,
      durationMs: Long,
      session: String,
  ): String? =
      get(
              "/:/timeline",
              "ratingKey" to item.ratingKey,
              "key" to "/library/metadata/${item.ratingKey}",
              "state" to state.wire,
              "time" to "$positionMs",
              "duration" to "$durationMs",
              "X-Plex-Session-Identifier" to session,
          )
          .terminationText

  suspend fun decide(params: List<Pair<String, String>>): MediaContainer =
      get("/video/:/transcode/universal/decision", *params.toTypedArray())

  suspend fun keepConversionAlive(session: String) {
    get("/video/:/transcode/universal/ping", "session" to session)
  }

  suspend fun stopConversion(session: String) {
    get("/video/:/transcode/universal/stop", "session" to session)
  }

  fun imageUrl(path: String, width: Int, height: Int): String =
      url(
              "/photo/:/transcode",
              "width" to "$width",
              "height" to "$height",
              "minSize" to "1",
              "upscale" to "1",
              "url" to path,
          )
          .toString()

  /**
   * Where to get [photo] to look at: the file itself, for the kinds every version reads (and for 180° and 360°
   * ones, which need all they have), or a large JPEG the server makes of any other (HEIC, or a camera's raw file).
   */
  fun photoUrl(photo: MediaItem, part: Part?): String {
    val name = part?.file ?: part?.key
    val plain = name?.substringAfterLast('.', "")?.lowercase() in PLAIN_PHOTOS || VideoFormats.detect(name).projection != Projection.Flat
    if (part != null && part.key.isNotEmpty() && plain) return url(part.key).toString()
    val path = part?.key?.takeIf { it.isNotEmpty() } ?: photo.thumb ?: throw PlexException("The Plex server didn't say where that photo is.")
    return url(
            "/photo/:/transcode", "width" to "3840", "height" to "3840", "minSize" to "0", "upscale" to "0",
            // (turned the way the camera was held)
            "rotate" to "1", "format" to "jpeg", "quality" to "95", "url" to path)
        .toString()
  }

  /**
   * Builds an address on this server. Tokens always travel in headers, never in the address. Some paths come
   * from the server's own replies, so one that doesn't make an address, or makes one somewhere other than this
   * server (the token would follow it there), is refused.
   */
  fun url(path: String, vararg params: Pair<String, String>): HttpUrl {
    val built = (baseUrl.toString().trimEnd('/') + path).toHttpUrlOrNull()
    if (built == null || built.scheme != baseUrl.scheme || built.host != baseUrl.host || built.port != baseUrl.port) {
      throw PlexException("The Plex server sent an address this app can't use.")
    }
    return built
        .newBuilder()
        .apply { params.forEach { (name, value) -> addQueryParameter(name, value) } }
        .build()
  }

  /** True when [address] is on this server, so the sign-in for it may go there. */
  fun holds(address: String): Boolean =
      address.toHttpUrlOrNull()?.let { it.scheme == baseUrl.scheme && it.host == baseUrl.host && it.port == baseUrl.port } ?: false

  /** True when this server lets in someone else's [token]. */
  suspend fun accepts(token: String): Boolean =
      try {
        http.get(url("/library/sections"), token)
        true
      } catch (_: java.io.IOException) {
        false
      }

  fun requestHeaders(): Map<String, String> = http.identity.headers() + (PLEX_TOKEN_HEADER to token)

  private suspend fun get(path: String, vararg params: Pair<String, String>): MediaContainer {
    val body = http.get(url(path, *params), token)
    return if (body.trimStart().startsWith("{")) {
      PlexHttp.decode<Envelope>(body).container
    } else MediaContainer() // Some endpoints answer with an empty body or a bare HTML page.
  }
}

/**
 * True for a film, show or episode from one of [libraries]. Something whose library Plex didn't
 * say is kept unless it's a clip, the kind of video photo libraries hold.
 */
/** A list that always has something new would otherwise be asked for ever. */
private const val MOST_ROUNDS = 20

/** Photo files that every version of the app reads. */
private val PLAIN_PHOTOS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

/** Library kinds with something to watch: films, TV, and photos. */
internal val WATCHABLE = setOf("movie", "show", "photo")

internal fun MediaItem.belongsTo(libraries: Set<String>): Boolean =
    (isPlayable || isContainer || isPhoto || isAlbum) &&
        (librarySectionID?.let { it in libraries } ?: (type != "clip" && !isPhoto && !isAlbum))
