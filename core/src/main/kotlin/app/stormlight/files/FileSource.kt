package app.stormlight.files

import java.io.Closeable
import java.io.IOException
import java.util.Locale

/** One folder or file in a list. [path] is whatever its [FileSource] knows it by. */
data class Entry(
    val name: String,
    val path: String,
    val folder: Boolean,
    val size: Long = 0,
    /** Milliseconds since 1970, or 0 when it isn't known. */
    val modified: Long = 0,
    val durationMs: Long = 0,
    /** Where a media server serves it from; other sources open [path] themselves. */
    val url: String? = null,
)

/** A failure worded for the viewer. It never holds a password. */
class FileException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** A file open for reading, from any place in it. For one thread at a time. */
interface OpenFile : Closeable {
  val size: Long

  /** Reads up to [length] bytes from [position] on, and says how many, or -1 at the end. */
  fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int
}

/**
 * Somewhere with folders and videos: this device, a network share, a media server. Only ever read: there is
 * nothing here that could rename, move, delete or write. Its functions wait for disks and networks, so they are
 * called off the main thread, and fail with an [IOException].
 */
interface FileSource : Closeable {
  /** What is in the folder at [path]; "" is the top. */
  fun list(path: String): List<Entry>

  fun open(path: String): OpenFile

  override fun close() {}
}

/** What the names of files say about them. */
object FileNames {
  private val VIDEOS =
      setOf(
          "mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mts", "mpg", "mpeg", "m2v", "wmv", "asf", "flv",
          "f4v", "ogv", "ogm", "3gp", "3g2", "vob", "divx", "mk3d")
  private val IMAGES = setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "tif", "tiff", "heic", "heif", "avif")
  /** What media servers and players call the pictures they keep beside films. */
  private val ARTWORK =
      setOf("poster", "folder", "cover", "fanart", "banner", "logo", "clearlogo", "clearart", "landscape", "thumb", "backdrop", "disc", "discart", "keyart", "movie")
  /** Subtitle files every version can show. */
  private val SUBTITLES = setOf("srt", "ass", "ssa", "vtt")
  private val SUBTITLE_FOLDERS = setOf("subs", "sub", "subtitles", "subtitle")
  private val HIDDEN = setOf("\$recycle.bin", "system volume information", "@eadir", "#recycle", "lost+found")

  fun extension(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

  fun isVideo(name: String) = extension(name) in VIDEOS

  fun isImage(name: String) = extension(name) in IMAGES

  /**
   * Whether the picture [name] is a film's poster or the like, not a photo to look at. [films] are the titles, in
   * small letters, of the videos in the same folder.
   */
  fun isArtwork(name: String, films: Set<String>): Boolean {
    if (films.isEmpty()) return false
    val plain = title(name).lowercase(Locale.ROOT)
    fun art(text: String) = text.trimEnd('0', '1', '2', '3', '4', '5', '6', '7', '8', '9') in ARTWORK
    val before = plain.substringBeforeLast('-', "")
    return art(plain) || (before.startsWith("season") || before in films) && art(plain.substringAfterLast('-'))
  }

  fun isSubtitle(name: String) = extension(name) in SUBTITLES

  fun isSubtitleFolder(name: String) = name.lowercase(Locale.ROOT) in SUBTITLE_FOLDERS

  /** Folders and files that systems keep for themselves. */
  fun isHidden(name: String) = name.startsWith(".") || name.lowercase(Locale.ROOT) in HIDDEN

  /** The name without its ending, as a title. */
  fun title(name: String) = if (isVideo(name) || isSubtitle(name) || isImage(name)) name.substringBeforeLast('.') else name

  /** By name as people count: "Part 2" before "Part 10", and capitals the same as small letters. */
  val natural: Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    var result = 0
    while (result == 0 && i < a.length && j < b.length) {
      if (a[i].isAsciiDigit() && b[j].isAsciiDigit()) {
        val m = digits(a, i)
        val n = digits(b, j)
        val x = a.substring(i, m).trimStart('0')
        val y = b.substring(j, n).trimStart('0')
        result = if (x.length != y.length) x.length - y.length else x.compareTo(y)
        i = m
        j = n
      } else {
        result = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
        i++
        j++
      }
    }
    if (result != 0) result else (a.length - i).compareTo(b.length - j).takeIf { it != 0 } ?: a.compareTo(b)
  }

  private fun Char.isAsciiDigit() = this in '0'..'9'

  private fun digits(text: String, from: Int): Int {
    var end = from
    while (end < text.length && text[end].isAsciiDigit()) end++
    return end
  }

  /**
   * Whether the subtitle file [subtitle] goes with [video] beside it: the same name, perhaps with a language or
   * the like after it ("Film.srt", "Film.en.forced.srt" for "Film.mkv").
   */
  fun belongs(subtitle: String, video: String): Boolean {
    val film = title(video).lowercase(Locale.ROOT)
    val name = title(subtitle).lowercase(Locale.ROOT)
    return name == film || (name.startsWith(film) && name[film.length] in ".-_ ([")
  }

  /** What to call the subtitle file [subtitle] of [video] in the list of subtitles: "English (forced)". */
  fun subtitleLabel(subtitle: String, video: String): String {
    val name = title(subtitle)
    val rest = if (belongs(subtitle, video)) name.drop(title(video).length) else name
    val words = rest.split('.', '-', '_', ' ', '(', ')', '[', ']').filter { it.isNotBlank() }
    val language = words.firstNotNullOfOrNull(::language)
    val extras = words.filter { it.lowercase(Locale.ROOT) in setOf("forced", "sdh", "cc", "hi") }
    val label =
        when {
          language != null && extras.isNotEmpty() -> "$language (${extras.joinToString().lowercase(Locale.ROOT)})"
          language != null -> language
          words.isNotEmpty() -> words.joinToString(" ")
          else -> "Subtitles"
        }
    return "$label · file"
  }

  /** The English name of the language a code or word stands for, or null. */
  fun language(word: String): String? {
    val code = word.lowercase(Locale.ROOT)
    if (code == "und") return null
    val known =
        if (code.length == 2 || code.length == 3) {
          Locale.getISOLanguages().find { it == code || iso3(it) == code } ?: OLDER_CODES[code]
        } else Locale.getISOLanguages().find { Locale(it).getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT) == code }
    return known?.let { Locale(it).getDisplayLanguage(Locale.ENGLISH) }
  }

  private fun iso3(code: String) = runCatching { Locale(code).isO3Language }.getOrNull()

  /** Three-letter codes video files use that differ from the ones Java knows. */
  private val OLDER_CODES =
      mapOf("ger" to "de", "fre" to "fr", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "rum" to "ro",
          "slo" to "sk", "per" to "fa", "ice" to "is", "may" to "ms", "alb" to "sq", "arm" to "hy", "baq" to "eu",
          "bur" to "my", "geo" to "ka", "mac" to "mk", "wel" to "cy")

  /** What to call a track inside a file: "2. English, Commentary (AAC 5.1)". */
  fun trackLabel(number: Long, language: String?, title: String?, codec: String, channels: Int): String {
    val name = listOfNotNull(language?.substringBefore('-')?.let(::language), title?.trim()?.takeIf { it.isNotEmpty() }).distinct()
    val kind = CODECS[codec.lowercase(Locale.ROOT)] ?: codec.substringBefore('_').uppercase(Locale.ROOT)
    val speakers = when (channels) {
      0 -> null
      1 -> "mono"
      2 -> "stereo"
      6 -> "5.1"
      8 -> "7.1"
      else -> "$channels channels"
    }
    val facts = listOfNotNull(kind.takeIf { it.isNotEmpty() }, speakers).joinToString(" ")
    return "$number. " + name.joinToString().ifEmpty { "Track" } + if (facts.isEmpty()) "" else " ($facts)"
  }

  private val CODECS =
      mapOf("dts" to "DTS", "dca" to "DTS", "eac3" to "Dolby Digital+", "ac3" to "Dolby Digital", "truehd" to "TrueHD",
          "subrip" to "SRT", "hdmv_pgs_subtitle" to "picture", "dvd_subtitle" to "picture", "dvb_subtitle" to "picture", "mov_text" to "text")

  private val EPISODE = Regex("(?i)^(.*?)[ ._-]*s\\d{1,2}[ ._-]?e\\d{1,3}")

  /** Whether [next] is another episode of the same show as [name], by "S01E02" in both names. */
  fun sameShow(name: String, next: String): Boolean {
    fun show(text: String) =
        EPISODE.find(text)?.groupValues?.get(1)?.lowercase(Locale.ROOT)?.filter { it.isLetterOrDigit() }
    val show = show(name) ?: return false
    return show == show(next)
  }

  fun mime(name: String): String =
      when (extension(name)) {
        "mkv", "mk3d" -> "video/x-matroska"
        "mp4", "m4v", "f4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "avi", "divx" -> "video/x-msvideo"
        "ts", "m2ts", "mts" -> "video/mp2t"
        "mpg", "mpeg", "vob", "m2v" -> "video/mpeg"
        "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg"
        "png", "webp", "gif", "bmp", "heic", "heif", "avif" -> "image/" + extension(name)
        "tif", "tiff" -> "image/tiff"
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "vtt" -> "text/vtt"
        else -> "application/octet-stream"
      }
}
