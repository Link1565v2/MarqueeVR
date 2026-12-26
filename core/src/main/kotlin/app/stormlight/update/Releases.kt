package app.stormlight.update

import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Which of a release's files a version of the app updates itself with. */
enum class UpdateKind(private val before: String, private val after: String) {
  Pc("StormLight-Setup-", ".exe"),
  Quest("StormLight-Quest-", ".apk"),
  OpenXr("StormLight-OpenXR-", ".apk"),
  Phone("StormLight-Phone-", ".apk"),
  /** Linux: a package for Debian's family, one for Arch's, and a folder for the rest. */
  LinuxDeb("StormLight-Linux-", ".deb"),
  LinuxArch("StormLight-Linux-", ".pkg.tar.zst"),
  LinuxFolder("StormLight-Linux-", ".tar.gz");

  fun fileName(version: AppVersion) = "$before$version$after"
}

/** A released version, "1.2.3". Anything else (a test build's "1.2.3-beta") isn't one, and is never offered. */
class AppVersion private constructor(private val parts: List<Int>) : Comparable<AppVersion> {
  override fun compareTo(other: AppVersion): Int =
      parts.indices.map { parts[it].compareTo(other.parts[it]) }.firstOrNull { it != 0 } ?: 0

  override fun equals(other: Any?) = other is AppVersion && parts == other.parts

  override fun hashCode() = parts.hashCode()

  override fun toString() = parts.joinToString(".")

  companion object {
    private val SHAPE = Regex("""v?(\d{1,6})\.(\d{1,6})\.(\d{1,6})""")

    fun parse(text: String): AppVersion? =
        SHAPE.matchEntire(text.trim())?.let { found -> AppVersion(found.groupValues.drop(1).map(String::toInt)) }
  }
}

/** A newer version this app can update to: the file, and what it must turn out to be. */
data class UpdateOffer(val version: AppVersion, val fileName: String, val size: Long, val sha256: String) {
  /** For the settings, so a version found yesterday is still offered today. */
  fun save() = "$version $size $sha256"

  companion object {
    fun load(text: String?, kind: UpdateKind): UpdateOffer? {
      val (version, size, sha) = text?.split(' ')?.takeIf { it.size == 3 } ?: return null
      val parsed = AppVersion.parse(version) ?: return null
      return UpdateOffer(parsed, kind.fileName(parsed), size.toLongOrNull() ?: return null, sha.takeIf(SHA::matches) ?: return null)
    }

    internal val SHA = Regex("[0-9a-f]{64}")
  }
}

/** What the release list said. */
sealed interface Latest {
  data object UpToDate : Latest

  data class Newer(val offer: UpdateOffer) : Latest

  /** There is a newer version, but not (or not yet, or not safely) a file of it for this app. */
  data class Unusable(val version: AppVersion) : Latest
}

/**
 * Where updates come from. The app only ever uses [GitHub]; tests use a server on this PC.
 * The address of a file is worked out here from its name, and never taken from the reply.
 */
class UpdateSource
private constructor(val latest: String, private val files: String, private val mayServe: (scheme: String, host: String) -> Boolean) {
  fun file(offer: UpdateOffer) = "$files/v${offer.version}/${offer.fileName}"

  /** GitHub hands a download on to its file store. Nowhere else may, and never without https. */
  fun allows(scheme: String, host: String) = mayServe(scheme, host)

  companion object {
    private const val REPOSITORY = "Link1565v2/StormLight-Public"

    /** Where a person can fetch a version by hand. */
    const val PAGE = "github.com/$REPOSITORY/releases"

    val GitHub =
        UpdateSource(
            "https://api.github.com/repos/$REPOSITORY/releases/latest",
            "https://github.com/$REPOSITORY/releases/download",
        ) { scheme, host ->
          scheme == "https" && (host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com"))
        }

    /** tools/fake_releases.py, on this computer ([base] is http://127.0.0.1:port). For tests. */
    fun local(base: String): UpdateSource {
      val host = java.net.URI(base).host
      return UpdateSource("$base/latest", "$base/download") { _, asked -> asked == host }
    }
  }
}

object Releases {
  /**
   * Reads GitHub's reply about the latest release. A file counts only if it's fully uploaded and GitHub gives
   * its SHA-256: without that there is nothing to check a download against.
   */
  fun read(reply: String, kind: UpdateKind, current: AppVersion): Latest {
    val release =
        try {
          Json.parseToJsonElement(reply) as? JsonObject
        } catch (e: SerializationException) {
          throw IOException("The list of versions couldn't be read.", e)
        } ?: throw IOException("The list of versions couldn't be read.")
    val version = release.text("tag_name")?.let(AppVersion::parse)
    if (version == null || version <= current || release.flag("draft") || release.flag("prerelease")) return Latest.UpToDate
    val name = kind.fileName(version)
    val file =
        (release["assets"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull { it.text("name") == name && it.text("state") == "uploaded" }
            ?: return Latest.Unusable(version)
    val size = (file["size"] as? JsonPrimitive)?.longOrNull ?: 0
    val sha = file.text("digest")?.lowercase()?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
    if (size !in 1..MAX_SIZE || sha == null || !UpdateOffer.SHA.matches(sha)) return Latest.Unusable(version)
    return Latest.Newer(UpdateOffer(version, name, size, sha))
  }

  private const val MAX_SIZE = 2L * 1024 * 1024 * 1024

  private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

  private fun JsonObject.flag(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull == true
}
