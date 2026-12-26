package app.stormlight.plex

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.jsonPrimitive

/** Plex sends some flags as true/false and others as 0/1, depending on server version. */
object FlexibleBoolean : KSerializer<Boolean> {
  override val descriptor = PrimitiveSerialDescriptor("FlexibleBoolean", PrimitiveKind.BOOLEAN)

  override fun deserialize(decoder: Decoder): Boolean {
    val text = (decoder as JsonDecoder).decodeJsonElement().jsonPrimitive.content
    return text == "1" || text.equals("true", ignoreCase = true)
  }

  override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)
}

/** Plex sends some ids as numbers and others as text, depending on the list. */
object FlexibleString : KSerializer<String?> {
  override val descriptor = PrimitiveSerialDescriptor("FlexibleString", PrimitiveKind.STRING)

  override fun deserialize(decoder: Decoder): String? =
      (decoder as JsonDecoder).decodeJsonElement().jsonPrimitive.content

  override fun serialize(encoder: Encoder, value: String?) = encoder.encodeString(value ?: "")
}

@Serializable
data class PlexPin(
    val id: Long,
    val code: String,
    val expiresIn: Int = 900,
    val authToken: String? = null,
)

@Serializable
data class PlexUser(
    val username: String = "",
    val title: String = "",
    @Serializable(FlexibleString::class) val id: String? = null,
    @Serializable(FlexibleString::class) val uuid: String? = null,
)

/** plex.tv's list of everyone in the account's Plex Home. */
@Serializable data class PlexHome(val users: List<HomeUser> = emptyList())

/** Someone in a Plex Home: the account itself, someone else's account, or a managed user, who has no sign-in of their own. */
@Serializable
data class HomeUser(
    @Serializable(FlexibleString::class) val id: String? = null,
    val uuid: String = "",
    val title: String = "",
    val friendlyName: String = "",
    /** The address of their picture. */
    val thumb: String = "",
    /** The Home's owner. */
    @Serializable(FlexibleBoolean::class) val admin: Boolean = false,
    /** A managed user, whose libraries and age ratings the Home's owner chooses. */
    @Serializable(FlexibleBoolean::class) val restricted: Boolean = false,
    /** Switching to them takes their PIN. */
    @SerialName("protected") @Serializable(FlexibleBoolean::class) val hasPin: Boolean = false,
) {
  val name
    get() = friendlyName.ifBlank { title }.ifBlank { "Someone" }

  /** What plex.tv knows them by when switching. */
  val key
    get() = uuid.ifBlank { id.orEmpty() }

  fun isSame(user: PlexUser) = if (uuid.isNotBlank() && !user.uuid.isNullOrBlank()) uuid == user.uuid else !id.isNullOrBlank() && id == user.id
}

/** plex.tv's answer to a switch: only their token is read, whatever else comes with it. */
@Serializable internal data class SwitchedUser(val authToken: String = "")

@Serializable
data class PlexResource(
    val name: String = "",
    val provides: String = "",
    val clientIdentifier: String = "",
    val accessToken: String? = null,
    @Serializable(FlexibleBoolean::class) val owned: Boolean = false,
    val connections: List<PlexConnection> = emptyList(),
) {
  val isServer
    get() = provides.split(',').any { it.trim() == "server" }
}

@Serializable
data class PlexConnection(
    val uri: String = "",
    val address: String = "",
    val port: Int = 32400,
    val protocol: String = "",
    @Serializable(FlexibleBoolean::class) val local: Boolean = false,
    @Serializable(FlexibleBoolean::class) val relay: Boolean = false,
)

@Serializable
data class Envelope(@SerialName("MediaContainer") val container: MediaContainer = MediaContainer())

@Serializable
data class MediaContainer(
    val size: Int = 0,
    val totalSize: Int? = null,
    val offset: Int = 0,
    val machineIdentifier: String? = null,
    val generalDecisionCode: Int? = null,
    val generalDecisionText: String? = null,
    val transcodeDecisionCode: Int? = null,
    val transcodeDecisionText: String? = null,
    val terminationText: String? = null,
    @SerialName("Directory") val directories: List<LibrarySection> = emptyList(),
    @SerialName("Metadata") val metadata: List<MediaItem> = emptyList(),
    @SerialName("Hub") val hubs: List<Hub> = emptyList(),
)

@Serializable
data class LibrarySection(val key: String = "", val type: String = "", val title: String = "")

@Serializable
data class Hub(
    val title: String = "",
    val type: String = "",
    val hubIdentifier: String = "",
    @SerialName("Metadata") val metadata: List<MediaItem> = emptyList(),
)

@Serializable
data class MediaItem(
    val ratingKey: String = "",
    /** Where its page is; for something holding others, where they are. */
    val key: String? = null,
    val type: String = "",
    val title: String = "",
    val summary: String = "",
    val year: Int? = null,
    val index: Int? = null,
    val parentIndex: Int? = null,
    val parentTitle: String? = null,
    val grandparentTitle: String? = null,
    val parentRatingKey: String? = null,
    val grandparentRatingKey: String? = null,
    /** A day, as 2024-05-31. For a photo, the day it was taken. */
    val originallyAvailableAt: String? = null,
    val thumb: String? = null,
    /** An album's picture, put together from the ones in it. */
    val composite: String? = null,
    val parentThumb: String? = null,
    val grandparentThumb: String? = null,
    val art: String? = null,
    val duration: Long = 0,
    val viewOffset: Long = 0,
    val viewCount: Int = 0,
    val leafCount: Int = 0,
    val viewedLeafCount: Int = 0,
    val contentRating: String? = null,
    /** Which library this came from; Plex leaves it out of some lists. */
    @Serializable(FlexibleString::class) val librarySectionID: String? = null,
    val rating: Double? = null,
    val audienceRating: Double? = null,
    @SerialName("Media") val media: List<Media> = emptyList(),
    @SerialName("Marker") val markers: List<Marker> = emptyList(),
) {
  val isPlayable
    get() = type == "movie" || type == "episode" || type == "clip"

  /** (Plex calls albums photos too, and only their address says which.) */
  val isAlbum
    get() = type == "photoalbum" || (type == "photo" && key?.endsWith("/children") == true)

  val isPhoto
    get() = type == "photo" && !isAlbum

  val isContainer
    get() = type == "show" || type == "season"

  val isWatched
    get() = if (isContainer) leafCount > 0 && viewedLeafCount >= leafCount else viewCount > 0

  val progress
    get() = if (duration > 0) (viewOffset.toFloat() / duration).coerceIn(0f, 1f) else 0f

  val poster
    get() =
        if (type == "episode") grandparentThumb ?: parentThumb ?: thumb else thumb ?: composite ?: parentThumb

  val episodeCode
    get() = if (parentIndex != null && index != null) "S$parentIndex E$index" else null

  val headline
    get() = if (type == "episode") grandparentTitle ?: title else title

  val subline
    get() =
        when (type) {
          "episode" -> listOfNotNull(episodeCode, title).joinToString(" · ")
          "season" -> parentTitle.orEmpty()
          "photo" -> originallyAvailableAt ?: if (isAlbum) "Album" else ""
          "photoalbum" -> "Album"
          else -> year?.toString().orEmpty()
        }
}

@Serializable
data class Media(
    val id: Long = 0,
    val container: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val bitrate: Int = 0,
    val videoResolution: String? = null,
    @SerialName("Part") val parts: List<Part> = emptyList(),
)

@Serializable
data class Part(
    val id: Long = 0,
    val key: String = "",
    val file: String? = null,
    val container: String? = null,
    val duration: Long = 0,
    @SerialName("Stream") val streams: List<MediaStream> = emptyList(),
) {
  val video
    get() = streams.firstOrNull { it.streamType == MediaStream.VIDEO }

  val audio
    get() = streams.filter { it.streamType == MediaStream.AUDIO }

  val subtitles
    get() = streams.filter { it.streamType == MediaStream.SUBTITLE }

  val selectedAudio
    get() = audio.firstOrNull { it.selected } ?: audio.firstOrNull()

  val selectedSubtitle
    get() = subtitles.firstOrNull { it.selected }
}

@Serializable
data class MediaStream(
    val id: Long = 0,
    val streamType: Int = 0,
    val index: Int? = null,
    val codec: String = "",
    /** Only present for sidecar files, which are downloaded separately from the video. */
    val key: String? = null,
    val language: String? = null,
    val languageTag: String? = null,
    val title: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val channels: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val bitDepth: Int = 8,
    val colorTrc: String? = null,
    @SerialName("DOVIProfile") val dolbyVisionProfile: Int? = null,
    @Serializable(FlexibleBoolean::class) val selected: Boolean = false,
) {
  val label
    get() = extendedDisplayTitle ?: displayTitle ?: title ?: language ?: codec.uppercase()

  val isExternal
    get() = !key.isNullOrEmpty()

  val isHdr
    get() = colorTrc == "smpte2084" || colorTrc == "arib-std-b67" || dolbyVisionProfile != null

  companion object {
    const val VIDEO = 1
    const val AUDIO = 2
    const val SUBTITLE = 3
  }
}

@Serializable
data class Marker(
    val type: String = "",
    val startTimeOffset: Long = 0,
    val endTimeOffset: Long = 0,
)

/** Someone a server is shared with, as plex.tv tells the server's owner. */
data class SharedUser(val id: String, val name: String, val token: String) {
  companion object {
    private val element = Regex("<SharedServer\\b([^>]*)>")
    private val attribute = Regex("([A-Za-z]+)=\"([^\"]*)\"")

    /** Reads plex.tv's reply, which comes as XML whatever is asked for. */
    fun parse(xml: String): List<SharedUser> =
        element.findAll(xml).mapNotNull { match ->
          val values = attribute.findAll(match.groupValues[1]).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
          // "name" is the server's name here, not the person's.
          val name = values["username"].orEmpty().ifBlank { values["email"].orEmpty() }
          val token = values["accessToken"].orEmpty()
          if (name.isBlank()) null else SharedUser(values["userID"] ?: values["id"].orEmpty(), name, token)
        }.toList()

    private fun unescape(text: String) =
        text.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
  }
}
