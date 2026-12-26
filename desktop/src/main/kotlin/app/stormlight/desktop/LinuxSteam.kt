package app.stormlight.desktop

import app.stormlight.TestBuild
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/**
 * "stormlight --steam": puts StormLight in Steam's library with its artwork, as desktop/installer/SteamLibrary.cs
 * does on Windows, and says how it went.
 */
internal object LinuxSteam {
  @JvmStatic
  fun main(args: Array<String>) {
    val title = TestBuild.appName
    val exe = System.getProperty("stormlight.exe") ?: exitProcess(1)
    fun say(text: String, kind: Int = JOptionPane.INFORMATION_MESSAGE) = JOptionPane.showMessageDialog(null, text, title, kind)
    val steam = PcSystem.current.steam.folder()
    if (steam == null) {
      say("Steam wasn't found, or nobody has signed in to it yet.")
      exitProcess(1)
    }
    try {
      if (addToAll(steam, exe) == 0) {
        say("Steam is installed, but nobody has signed in to it yet. Sign in to Steam, then try again.")
        exitProcess(1)
      }
    } catch (e: IOException) {
      say("$title couldn't be added to Steam: ${e.message}\n\nYou can add it yourself with Add a Non-Steam Game, with --play as its launch option.", JOptionPane.WARNING_MESSAGE)
      exitProcess(1)
    }
    if (!PcSystem.current.isRunning("steam")) {
      say("$title is in your Steam library, with its artwork.")
      exitProcess(0)
    }
    // Steam reads its library only as it starts, and may write its own list back as it closes.
    val restart =
        JOptionPane.showConfirmDialog(
            null,
            "$title is in your Steam library, with its artwork, but Steam is open and won't show the change until it restarts." +
                "\n\nRestart Steam now? Anything playing through Steam should be closed first.",
            title, JOptionPane.YES_NO_OPTION)
    if (restart == JOptionPane.YES_OPTION) {
      LinuxSystem.start("steam", "-shutdown")
      repeat(120) { if (PcSystem.current.isRunning("steam")) Thread.sleep(250) }
      Thread.sleep(1000)
      runCatching { addToAll(steam, exe) }
      LinuxSystem.start("setsid", "steam")
    }
    exitProcess(0)
  }

  /** Adds StormLight to the library of every account that has signed in here. Returns how many there are. */
  fun addToAll(steam: File, exe: String): Int {
    val accounts = File(steam, "userdata").listFiles().orEmpty().map { File(it, "config") }.filter { it.isDirectory }
    for (config in accounts) {
      val id = add(File(config, "shortcuts.vdf"), exe)
      // The artwork is a nicety: the game is in the library without it.
      runCatching {
        val grid = File(config, "grid").apply { mkdirs() }
        for ((picture, ending) in PICTURES) {
          File(File(exe).parentFile, "steam/$picture.png").takeIf { it.isFile }
              ?.copyTo(File(grid, "${Integer.toUnsignedString(id)}$ending"), overwrite = true)
        }
      }
    }
    return accounts.size
  }

  private val PICTURES = mapOf("portrait" to "p.png", "wide" to ".png", "hero" to "_hero.png", "logo" to "_logo.png")

  // ---- Steam's file of non-Steam games: nested maps. Every field already there is kept as it was. ----

  /** A field: a map (type 0) of more fields, a string (1), a whole number (2), or others as their bytes. */
  internal class Node(var type: Int, var name: String, var value: Any) {
    @Suppress("UNCHECKED_CAST")
    val children
      get() = value as MutableList<Node>

    fun find(name: String) = children.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun text(name: String) = find(name)?.takeIf { it.type == 1 }?.value as? String

    /** Sets a field, keeping its place. */
    fun set(name: String, value: Any) {
      val type = if (value is String) 1 else 2
      val found = find(name)
      if (found == null) children += Node(type, name, value)
      else {
        found.type = type
        found.value = value
      }
    }

    fun fill(name: String, value: Any) {
      if (find(name) == null) set(name, value)
    }
  }

  /** Adds or updates StormLight's entry in one account's [file], and returns the game's id in Steam. */
  internal fun add(file: File, exe: String): Int {
    val root = Node(0, "", if (file.isFile) read(ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)) else mutableListOf<Node>())
    val list = root.find("shortcuts") ?: Node(0, "shortcuts", mutableListOf<Node>()).also { root.children += it }
    val title = TestBuild.appName
    val entry =
        list.children.firstOrNull { it.text("Exe")?.trim('"') == exe }
            ?: Node(0, "${list.children.size}", mutableListOf<Node>()).also { list.children += it }
    val quoted = "\"$exe\""
    val id = (CRC32().apply { update("$quoted$title".toByteArray()) }.value or 0x80000000L).toInt()
    entry.set("appid", id)
    entry.set("AppName", title)
    entry.set("Exe", quoted)
    entry.set("StartDir", "\"${File(exe).parent}/\"")
    entry.set("icon", File(File(exe).parentFile, "icon.png").path)
    entry.fill("ShortcutPath", "")
    entry.set("LaunchOptions", "--play")
    entry.fill("IsHidden", 0)
    entry.set("AllowDesktopConfig", 1)
    entry.set("AllowOverlay", 1)
    // Listed in SteamVR's library in the headset, unless the user has said otherwise.
    entry.fill("OpenVR", 1)
    entry.fill("Devkit", 0)
    entry.fill("DevkitGameID", "")
    entry.fill("DevkitOverrideAppID", 0)
    entry.fill("LastPlayTime", 0)
    entry.fill("FlatpakAppID", "")
    if (entry.find("tags") == null) entry.children += Node(0, "tags", mutableListOf<Node>())

    val fresh = File(file.path + ".new")
    fresh.writeBytes(ByteArrayOutputStream().also { write(it, root.children) }.toByteArray())
    val backup = File(file.path + ".before-stormlight")
    if (file.isFile && !backup.exists()) file.copyTo(backup)
    Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    return id
  }

  internal fun read(from: ByteBuffer): MutableList<Node> {
    val fields = mutableListOf<Node>()
    while (from.hasRemaining()) {
      val type = from.get().toInt()
      if (type == 8) break
      val name = text(from)
      fields +=
          Node(
              type, name,
              when (type) {
                0 -> read(from)
                1 -> text(from)
                2 -> from.getInt()
                3 -> ByteArray(4).also(from::get)
                7 -> ByteArray(8).also(from::get)
                else -> throw IOException("Steam's list of games has a field StormLight doesn't know.")
              })
    }
    return fields
  }

  private fun text(from: ByteBuffer): String {
    val start = from.position()
    while (from.get().toInt() != 0) {}
    return String(from.array(), start, from.position() - start - 1, Charsets.UTF_8)
  }

  private fun write(to: ByteArrayOutputStream, fields: List<Node>) {
    for (field in fields) {
      to.write(field.type)
      to.write(field.name.toByteArray() + 0)
      when (val value = field.value) {
        is String -> to.write(value.toByteArray() + 0)
        is Int -> to.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        is ByteArray -> to.write(value)
        else -> write(to, field.children) // (which ends the map itself)
      }
    }
    to.write(8)
  }
}
