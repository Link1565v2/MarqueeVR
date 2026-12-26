package app.stormlight.desktop

import app.stormlight.update.UpdateInstaller
import app.stormlight.update.UpdateOffer
import app.stormlight.update.UpdateSource
import java.io.File
import java.io.IOException

/**
 * Updates the PC version with its own setup: started with "/update", it waits for this window to close, swaps the
 * files in the folder StormLight runs from, and opens it again. Settings are elsewhere and aren't touched.
 */
class PcUpdate(data: File, private val quit: () -> Unit) : UpdateInstaller {
  override val folder = File(data, "updates")
  override val after = "StormLight closes, updates and opens again."

  /** StormLight.exe, when it started this. A copy run some other way has nothing to be opened again with. */
  private val exe = System.getProperty("stormlight.exe")?.let(::File)?.takeIf { it.isFile }

  override fun obstacle(): String? =
      if (exe == null) "This copy wasn't started from StormLight.exe, so it can't update itself. Get it from ${UpdateSource.PAGE}" else null

  override suspend fun install(file: File, offer: UpdateOffer): String? {
    val home = exe?.parentFile ?: return obstacle()
    try {
      ProcessBuilder(file.path, "/update", home.path, ProcessHandle.current().pid().toString()).directory(folder).start()
    } catch (e: IOException) {
      return "Windows wouldn't start the update: ${e.message}"
    }
    quit()
    return null
  }
}
