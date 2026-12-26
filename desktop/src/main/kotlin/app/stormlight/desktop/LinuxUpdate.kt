package app.stormlight.desktop

import app.stormlight.update.UpdateInstaller
import app.stormlight.update.UpdateKind
import app.stormlight.update.UpdateOffer
import app.stormlight.update.UpdateSource
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A copy that apt or pacman put in is theirs to change: this only says there is a new one, and opens its page. */
internal class LinuxPackageUpdate(cache: File, private val kind: UpdateKind) : UpdateInstaller {
  private val deb = kind == UpdateKind.LinuxDeb
  override val folder = File(cache, "updates")
  override val after = "Update opens the download page: this copy is ${if (deb) "apt" else "pacman"}'s to update."

  override fun obstacle(): String {
    val opened = runCatching { LinuxSystem.start("xdg-open", "https://${UpdateSource.PAGE}/latest") }.isSuccess
    val get = "Get the ${if (deb) ".deb" else ".pkg.tar.zst"} file ${if (opened) "from the page that opened" else "from ${UpdateSource.PAGE}"}"
    return "$get, then run: " + if (deb) "sudo apt install ./StormLight-Linux-*.deb" else "sudo pacman -U StormLight-Linux-*.pkg.tar.zst"
  }

  override suspend fun install(file: File, offer: UpdateOffer) = obstacle()
}

/**
 * The copy without a package, in a folder of the user's own: the new one is unpacked beside it, and its update.sh
 * swaps the two once this has closed, and opens it again.
 */
internal class LinuxFolderUpdate(cache: File, private val quit: () -> Unit) : UpdateInstaller {
  override val folder = File(cache, "updates")
  override val after = "StormLight closes, updates and opens again."
  private val home = System.getProperty("stormlight.exe")?.let(::File)?.takeIf { it.isFile }?.parentFile

  override fun obstacle(): String? =
      when {
        home == null -> "This copy wasn't started by its own launcher, so it can't update itself. Get it from ${UpdateSource.PAGE}"
        !File(home, "update.sh").isFile || !home.canWrite() || !home.absoluteFile.parentFile.canWrite() ->
            "StormLight can't write to the folder it's in, so it can't update itself. Get it from ${UpdateSource.PAGE}"
        else -> null
      }

  override suspend fun install(file: File, offer: UpdateOffer): String? {
    val home = home?.absoluteFile ?: return obstacle()
    val fresh = File(home.parentFile, "${home.name}.new")
    try {
      withContext(Dispatchers.IO) {
        fresh.deleteRecursively()
        fresh.mkdirs()
        val unpacked = LinuxSystem.start("tar", "-xzf", file.path, "-C", fresh.path, "--strip-components=1").waitFor()
        if (unpacked != 0 || !File(fresh, "stormlight").canExecute() || !File(fresh, "runtime/bin/java").canExecute()) {
          fresh.deleteRecursively()
          throw IOException("it couldn't be unpacked. Is the disk full?")
        }
        LinuxSystem.start("setsid", "sh", File(fresh, "update.sh").path, home.path, ProcessHandle.current().pid().toString())
      }
    } catch (e: IOException) {
      return "The update couldn't start: ${e.message}"
    }
    quit()
    return null
  }
}
