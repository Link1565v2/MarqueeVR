package app.stormlight.files

import app.stormlight.plex.MediaStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Reads mpv's own list of a file's tracks, for every version that plays with it. */
object MpvTracks {
  /** The sound and subtitle tracks inside the file, in its order, as Plex would list them. */
  fun read(list: String?): List<MediaStream> =
      entries(list).mapNotNull { track ->
        fun text(key: String) = (track[key] as? JsonPrimitive)?.contentOrNull
        val type = when (text("type")) {
          "audio" -> MediaStream.AUDIO
          "sub" -> MediaStream.SUBTITLE
          else -> return@mapNotNull null
        }
        if (text("external") == "true") return@mapNotNull null
        val number = text("id")?.toLongOrNull() ?: return@mapNotNull null
        val codec = text("codec").orEmpty()
        MediaStream(
            id = type * 1000 + number, streamType = type, codec = codec, selected = text("selected") == "true",
            displayTitle = FileNames.trackLabel(number, text("lang"), text("title"), codec, text("demux-channel-count")?.toIntOrNull() ?: 0))
      }

  fun hasPicture(list: String?) = entries(list).any { (it["type"] as? JsonPrimitive)?.contentOrNull == "video" }

  private fun entries(list: String?): List<JsonObject> =
      (list?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
}
