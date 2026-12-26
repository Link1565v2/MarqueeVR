package app.stormlight.files

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** How much of the device's own storage the app may read. */
enum class Access {
  /** The viewer hasn't let the app read anything. */
  None,
  /** Videos only: Android hides every other file, subtitles beside a film among them. */
  Videos,
  Full,
}

/** A place on this device to start from: a drive, or a folder people keep videos in. */
data class LocalRoot(val name: String, val path: String, val removable: Boolean = false)

/** This device's own storage, provided by each platform. */
interface LocalFiles {
  /** What to call it: "This PC", "This headset". */
  val label: String

  val access: Access
    get() = Access.Full

  /** Drives and folders to start from. Called off the main thread: a drive can be slow to answer. */
  fun roots(): List<LocalRoot>

  /** Has the system ask the viewer to let the app read everything, or with [videosOnly] just videos. */
  fun ask(videosOnly: Boolean) {}
}

/** Files on this device, by their full paths. */
class LocalSource : FileSource {
  override fun list(path: String): List<Entry> {
    val folder = Paths.get(path)
    val entries = ArrayList<Entry>()
    try {
      // One pass that brings each file's size and date with its name: asking for them one by one is what makes
      // a big folder slow.
      Files.walkFileTree(
          folder,
          emptySet(),
          1,
          object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
              entry(file, attributes)?.let(entries::add)
              return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, e: IOException): FileVisitResult {
              if (file == folder) throw e
              return FileVisitResult.CONTINUE // One file that can't be looked at doesn't hide the rest.
            }
          },
      )
    } catch (e: NoSuchFileException) {
      throw FileException("That folder isn't there any more. If it is on a USB drive, check that it is plugged in.", e)
    } catch (e: AccessDeniedException) {
      throw FileException("This device doesn't let StormLight open that folder.", e)
    } catch (e: IOException) {
      throw FileException("That folder couldn't be read.", e)
    }
    return entries
  }

  private fun entry(file: Path, attributes: BasicFileAttributes): Entry? {
    val name = file.fileName?.toString() ?: return null
    var folder = attributes.isDirectory
    var size = attributes.size()
    if (attributes.isSymbolicLink) {
      val target = file.toFile()
      folder = target.isDirectory
      size = target.length()
    } else if (!folder && !attributes.isRegularFile) return null
    // (Windows marks its own folders; Android and the rest use a dot, which FileNames knows.)
    if (attributes is java.nio.file.attribute.DosFileAttributes && attributes.isHidden) return null
    return Entry(name, file.toString(), folder, size, attributes.lastModifiedTime().toMillis())
  }

  override fun open(path: String): OpenFile {
    val file =
        try {
          RandomAccessFile(File(path), "r")
        } catch (e: IOException) {
          throw FileException("That file couldn't be opened.", e)
        }
    return object : OpenFile {
      override val size = file.length()

      override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        file.seek(position)
        return file.read(into, offset, length)
      }

      override fun close() = file.close()
    }
  }
}
