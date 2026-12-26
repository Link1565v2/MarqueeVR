package app.stormlight.stormamp

import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** StormAmp said no, or sent something that couldn't be read. [status] is 0 when it wasn't an HTTP answer. */
class StormAmpException(message: String, val status: Int = 0) : IOException(message)

/** A song, as StormAmp lists it everywhere: albums, playlists, mixes, search and books (one per audio file). */
@Serializable
data class Track(
    val ratingKey: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumKey: String? = null,
    val artistKey: String? = null,
    /** Milliseconds. */
    val duration: Long = 0,
    val track: Int? = null,
    val disc: Int? = null,
    val year: Int? = null,
    /** The book this file is part of, and where in the book it begins, in seconds. */
    val book: String? = null,
    val start: Double = 0.0,
    /** Listed in a playlist but not in the library: can't be played. */
    val extOnly: Boolean = false,
) {
  /** True for a song in the library, which has pictures to dance to and plays that count. */
  val inLibrary
    get() = ratingKey.isNotEmpty() && ratingKey.all { it.isDigit() }
}

@Serializable
data class Artist(val key: String = "", val title: String = "", val thumb: String? = null, val albums: Int = 0)

@Serializable
data class Album(
    val key: String = "",
    val title: String = "",
    val artist: String = "",
    val artistKey: String? = null,
    val year: Int? = null,
    val thumb: String? = null,
    /** How many songs. */
    val tracks: Int = 0,
)

@Serializable data class AlbumSection(val name: String = "", val albums: List<Album> = emptyList())

@Serializable
data class ArtistPage(val artist: Artist = Artist(), val sections: List<AlbumSection> = emptyList())

@Serializable data class AlbumPage(val album: Album = Album(), val tracks: List<Track> = emptyList())

@Serializable
data class SearchResult(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val tracks: List<Track> = emptyList(),
)

@Serializable
data class Playlist(
    val id: String = "",
    val title: String = "",
    val count: Int = 0,
    val smart: Boolean = false,
    val thumb: String? = null,
    val summary: String? = null,
)

@Serializable
data class PlaylistPage(val playlist: Playlist = Playlist(), val items: List<Track> = emptyList())

@Serializable
data class Mix(val id: String = "", val title: String = "", val subtitle: String? = null, val thumb: String? = null)

@Serializable data class ForYou(val mixes: List<Mix> = emptyList())

@Serializable data class MixPage(val mix: Mix = Mix(), val tracks: List<Track> = emptyList())

@Serializable
data class MusicVideo(
    val ratingKey: String = "",
    val title: String = "",
    val song: String? = null,
    val variant: String? = null,
    val year: Int? = null,
    /** Milliseconds. */
    val duration: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val container: String? = null,
    /** Only in the list of every video: whose it is. An artist's own list leaves these out. */
    val artistKey: String? = null,
    val artist: String? = null,
)

@Serializable
data class ArtistVideos(
    val videos: List<MusicVideo> = emptyList(),
    /** A song's videos, best first, by the song's key. */
    val tracks: Map<String, List<String>> = emptyMap(),
)

/** A page of every music video. [ready] is false until StormAmp has looked through them once; [next] is where the next page starts. */
@Serializable
data class AllVideos(
    val ready: Boolean = true,
    val next: Int? = null,
    val videos: List<MusicVideo> = emptyList(),
)

/** A book in a list. Times are seconds. */
@Serializable
data class Book(
    val id: String = "",
    val title: String = "",
    val author: String? = null,
    val narrator: String? = null,
    val series: String? = null,
    val audio: Boolean = true,
    val duration: Double = 0.0,
    /** How far it has been listened to. */
    val at: Double = 0.0,
    val progress: Double = 0.0,
    val finished: Boolean = false,
)

@Serializable data class BookLibrary(val id: String = "", val name: String = "")

@Serializable
data class BooksHome(val libraries: List<BookLibrary> = emptyList(), val going: List<Book> = emptyList())

@Serializable
data class BookList(val total: Int = 0, val per: Int = 0, val books: List<Book> = emptyList())

@Serializable data class Chapter(val title: String = "", val start: Double = 0.0)

@Serializable
data class BookItem(
    val id: String = "",
    val title: String = "",
    val author: String? = null,
    val narrator: String? = null,
    val description: String? = null,
    val duration: Double = 0.0,
    val at: Double = 0.0,
    val finished: Boolean = false,
    val chapters: List<Chapter> = emptyList(),
    val tracks: List<Track> = emptyList(),
) {
  /** Where to carry on: which file, and how far into it in milliseconds. */
  fun resume(): Pair<Int, Long> {
    val index = tracks.indexOfLast { it.start <= at }.coerceAtLeast(0)
    val start = tracks.getOrNull(index)?.start ?: 0.0
    return index to ((at - start).coerceAtLeast(0.0) * 1000).toLong()
  }
}

/** Whether books can be had at all, and whether this person has signed in to them (on StormAmp's own page). */
@Serializable data class BooksState(val on: Boolean = false, val url: Boolean = false, val allowed: Boolean = true)

/**
 * One StormAmp, signed in to: its library, playlists, videos and books, read with the sign-in StormLight was
 * given ([StormAmpLink]). Nothing here changes anything on StormAmp but what was played and how far.
 */
class StormAmpApi(val address: String, cookie: String, private val client: OkHttpClient) {
  /** What every request carries, the players' and the pictures' too. */
  val headers: Map<String, String> = mapOf("Cookie" to cookie.substringBefore(';'), "X-PPE" to "1")

  suspend fun artists(): List<Artist> = decode(get("/api/browse/artists"))

  suspend fun artist(key: String): ArtistPage = decode(get("/api/browse/artist/${part(key)}"))

  suspend fun album(key: String): AlbumPage = decode(get("/api/browse/album/${part(key)}"))

  suspend fun search(query: String): SearchResult = decode(get("/api/browse/search?q=${part(query)}"))

  suspend fun playlists(): List<Playlist> = decode(get("/api/playlists"))

  suspend fun playlist(id: String): PlaylistPage = decode(get("/api/playlists/${part(id)}"))

  suspend fun forYou(): ForYou = decode(get("/api/foryou"))

  suspend fun mix(id: String): MixPage = decode(get("/api/foryou/mix?id=${part(id)}"))

  suspend fun videos(artistKey: String): ArtistVideos = decode(get("/api/videos/${part(artistKey)}"))

  /** Every music video. An older StormAmp has no such list and answers 404. */
  suspend fun allVideos(offset: Int = 0): AllVideos = decode(get("/api/videos/all?offset=$offset&limit=1000"))

  suspend fun booksState(): BooksState = decode(get("/api/books"))

  suspend fun booksHome(): BooksHome = decode(get("/api/books/home"))

  suspend fun books(library: String, page: Int = 0): BookList =
      decode(get("/api/books/library/${part(library)}?view=books&sort=title" + if (page > 0) "&page=$page" else ""))

  suspend fun book(id: String): BookItem = decode(get("/api/books/item/${part(id)}"))

  suspend fun bookFinished(id: String) {
    post("/api/books/finished/${part(id)}", buildJsonObject { put("finished", true) })
  }

  /**
   * Tells StormAmp what is playing and how far, which is what counts a play and keeps a book's place.
   * [state] is "playing", "paused" or "stopped".
   */
  suspend fun timeline(track: Track, state: String, positionMs: Long, durationMs: Long, device: String, name: String) {
    post(
        "/api/timeline",
        buildJsonObject {
          put("ratingKey", track.ratingKey)
          put("state", state)
          put("time", positionMs)
          put("duration", durationMs)
          put("device", device)
          put("name", name)
          put("platform", "StormLight")
        },
    )
  }

  /**
   * How loud each of [BANDS] pitches is, [FRAMES] times a second, for [seconds] of a song from [from]: one
   * byte each. Null when StormAmp has none for this song.
   */
  suspend fun levels(ratingKey: String, from: Int, seconds: Int): ByteArray? =
      try {
        bytes("/api/vizlevels/${part(ratingKey)}?from=$from&len=$seconds")
      } catch (e: StormAmpException) {
        if (e.status in 400..499) null else throw e
      }

  fun streamUrl(track: Track) = "$address/api/stream/${part(track.ratingKey)}"

  fun videoUrl(artistKey: String, video: MusicVideo) = "$address/api/video/${part(artistKey)}/${part(video.ratingKey)}"

  fun videoThumb(artistKey: String, video: MusicVideo) = "${videoUrl(artistKey, video)}/thumb?s=240"

  /** An album's cover, or a book's ([Book.id]). */
  fun cover(albumKey: String, size: Int = 240) = "$address/api/thumb?a=${part(albumKey)}&s=$size"

  fun bookCover(id: String, size: Int = 240) = cover("abs-$id", size)

  /** A picture StormAmp gave the path of: an artist's, a mix's. */
  fun picture(thumb: String, size: Int = 240) = "$address/api/thumb?u=${part(thumb)}&s=$size"

  fun playlistPicture(playlist: Playlist, size: Int = 240) =
      "$address/api/thumb?p=${part(playlist.id)}&v=${part(playlist.thumb.orEmpty().substringAfterLast('/'))}&s=$size"

  // ---- Asking ----

  private suspend fun get(path: String): String = String(bytes(path), Charsets.UTF_8)

  private suspend fun bytes(path: String): ByteArray = send(request(path).build())

  private suspend fun post(path: String, body: JsonObject): String =
      String(send(request(path).post(body.toString().toRequestBody(JSON)).build()), Charsets.UTF_8)

  private fun request(path: String) =
      Request.Builder().url(address + path).apply { headers.forEach { (name, value) -> header(name, value) } }

  private suspend fun send(request: Request): ByteArray =
      withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
          val source = response.body?.source()
          // A library's whole list of artists is long, but not this long.
          if (source != null && source.request(MAX_REPLY + 1)) throw StormAmpException("StormAmp sent more than StormLight expected.")
          val bytes = source?.readByteArray() ?: ByteArray(0)
          if (!response.isSuccessful) throw StormAmpException(said(bytes) ?: refusal(response.code), response.code)
          bytes
        }
      }

  /** The reason StormAmp gave, when it gave one. */
  private fun said(reply: ByteArray): String? =
      try {
        (Json.parseToJsonElement(String(reply, Charsets.UTF_8)).jsonObject["error"] as? JsonPrimitive)?.content
      } catch (_: Exception) {
        null
      }

  private fun refusal(status: Int) =
      when (status) {
        401 -> "StormAmp has signed StormLight out."
        403 -> "StormAmp doesn't let StormLight do that."
        404 -> "StormAmp doesn't have that."
        503 -> "StormAmp is still getting ready. Try again in a moment."
        else -> "StormAmp didn't answer as expected ($status)."
      }

  private inline fun <reified T> decode(text: String): T =
      try {
        json.decodeFromString<T>(text)
      } catch (_: SerializationException) {
        throw StormAmpException("StormAmp sent something StormLight can't read.")
      } catch (_: IllegalArgumentException) {
        throw StormAmpException("StormAmp sent something StormLight can't read.")
      }

  companion object {
    /** The StormAmp in use, for whoever fetches its pictures ([headersFor]). */
    @Volatile var current: StormAmpApi? = null

    /** What a request for [url] must carry when it is the StormAmp in use's; null when it is somewhere else's. */
    fun headersFor(url: String): Map<String, String>? = current?.takeIf { url.startsWith(it.address + "/") }?.headers

    /** How many pitches [levels] has, and how many times a second. */
    const val BANDS = 64
    const val FRAMES = 50
    private const val MAX_REPLY = 32L * 1024 * 1024
    private val JSON = "application/json".toMediaType()
    private val json = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
      isLenient = true
    }

    private fun part(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
  }
}
