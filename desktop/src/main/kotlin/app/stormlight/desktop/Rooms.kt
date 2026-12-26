package app.stormlight.desktop

import app.stormlight.TestBuild
import app.stormlight.party.Relay
import app.stormlight.party.RoomAnnounce
import app.stormlight.party.RoomForwarder
import app.stormlight.party.Together
import java.awt.CheckboxMenuItem
import java.awt.Color
import java.awt.Font
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * StormLight on a PC lives by the clock: StormLight.exe starts this. Its menu opens the cinema, and
 * while it runs it passes friends on to whichever device in the house hosts a room, so nginx or the
 * router can always point at this PC. Starting StormLight.exe again just opens the cinema.
 */
fun main(args: Array<String>) {
  val options = Options(args)
  if (options.play) exitProcess(Tray.play(options))
  options.useLog()
  // One tray at a time: a second start asks the first to open the cinema, and leaves.
  val lock = RandomAccessFile(File(options.data.apply { mkdirs() }, "rooms.lock"), "rw").channel.tryLock()
  if (lock == null) {
    if (options.open) Tray.ask("open")
    exitProcess(0)
  }
  Tray(options).run()
}

private class Tray(private val options: Options) {
  @Volatile private var forwarder: RoomForwarder? = null
  @Volatile private var machine: String? = null
  /** What announcements in the house must be signed with, from the cinema's Plex sign-in. */
  @Volatile private var announceKey: ByteArray? = null
  @Volatile private var cinema: Process? = null
  private val status = MenuItem("Starting…").apply { isEnabled = false }
  private var icon: TrayIcon? = null

  /**
   * Off to watch on the monitor with the mouse and keyboard. Then the cinema never looks for a
   * headset, which would start SteamVR on a PC that has it. Kept in a file of the tray's own: the
   * cinema writes its settings file whole and would undo a change made beside it.
   */
  private val trayFile = File(options.data, "tray.properties")
  private var useHeadset: Boolean
    get() = java.util.Properties().apply { runCatching { trayFile.inputStream().use(::load) } }.getProperty("vr") != "off"
    set(on) {
      runCatching {
        val properties = java.util.Properties().apply { runCatching { trayFile.inputStream().use(::load) } }
        properties.setProperty("vr", if (on) "on" else "off")
        trayFile.outputStream().use { properties.store(it, "StormLight tray") }
      }
    }

  fun run() {
    if (SystemTray.isSupported()) {
      val menu = PopupMenu()
      menu.add(MenuItem("Open ${TestBuild.appName}").apply {
        font = Font(Font.DIALOG, Font.BOLD, 12)
        addActionListener { open() }
      })
      menu.addSeparator()
      menu.add(status)
      menu.addSeparator()
      menu.add(CheckboxMenuItem("Use a VR headset", useHeadset).apply {
        addItemListener { useHeadset = state }
      })
      menu.add(CheckboxMenuItem("Start with Windows", Startup.on).apply { addItemListener { Startup.set(state) } })
      menu.add(MenuItem("Quit ${TestBuild.appName}").apply { addActionListener { quit() } })
      val traySize = SystemTray.getSystemTray().trayIconSize.width
      icon = TrayIcon(Brand.icon(traySize) ?: drawIcon(), TestBuild.appName, menu).apply {
        isImageAutoSize = true
        addActionListener { open() } // A double-click on the icon.
      }
      SystemTray.getSystemTray().add(icon)
    }
    listen()
    if (options.open) open()
    while (true) {
      // The Plex server is whatever the cinema last connected to.
      val settings = runCatching { FileStore(options.data) }.getOrNull()
      machine = runCatching { settings?.get(Together.KEY_SERVER) }.getOrNull()
      announceKey = runCatching { settings?.get(Together.KEY_ACCOUNT) }.getOrNull()?.let(RoomAnnounce::key)
      // The rooms' port is the real StormLight's, whichever of the two starts first.
      if (forwarder == null && !TestBuild.on) {
        forwarder =
            try {
              // Announcements are signed by this Plex account's devices; the cinema's settings have the key's source.
              RoomForwarder(Relay.DEFAULT_PORT, { machine }, key = { announceKey })
            } catch (e: IOException) {
              null
            }
      }
      show(
          when {
            TestBuild.on -> "A test build: friends are passed on by the real StormLight"
            forwarder == null -> "Rooms: port ${Relay.DEFAULT_PORT} is in use by another program"
            machine == null -> "Rooms: open StormLight once and sign in to Plex"
            else -> forwarder?.passingTo?.let { "Rooms: passing friends on to $it" } ?: "Rooms: nobody is hosting"
          })
      Thread.sleep(2_000)
    }
  }

  /** Hears a second start of StormLight.exe, which asks for the cinema. */
  private fun listen() {
    val server =
        try {
          ServerSocket().apply { bind(InetSocketAddress(InetAddress.getLoopbackAddress(), CONTROL_PORT)) }
        } catch (_: IOException) {
          return
        }
    thread(name = "StormLight tray", isDaemon = true) {
      while (true) {
        val socket = try { server.accept() } catch (_: IOException) { break }
        thread(name = "StormLight request", isDaemon = true) {
          runCatching {
            socket.use {
              it.soTimeout = 2_000
              when (it.getInputStream().bufferedReader().readLine()) {
                "open" -> open()
                "play" -> {
                  // Started as a game: with the headset, and answered once the cinema closes.
                  val playing = openCinema(headset = true)
                  it.getOutputStream().write("started\n".toByteArray())
                  playing?.waitFor()
                  it.getOutputStream().write("done\n".toByteArray())
                }
              }
            }
          }
        }
      }
    }
  }

  /**
   * Opens the cinema from the menu, the icon or a shortcut. Where StormLight is a game in Steam,
   * Steam is running and the headset is in use, Steam starts it, so Steam knows it's running; if
   * Steam doesn't, the cinema opens anyway.
   */
  private fun open() {
    if (cinema?.isAlive != true && useHeadset && SteamGame.launch()) {
      thread(name = "StormLight via Steam", isDaemon = true) {
        Thread.sleep(15_000)
        if (cinema?.isAlive != true) openCinema()
      }
      return
    }
    openCinema()
  }

  /** Starts the cinema in its own process, unless it's open already. */
  @Synchronized
  private fun openCinema(headset: Boolean = useHeadset): Process? {
    cinema?.takeIf { it.isAlive }?.let { return it }
    val home = File(System.getProperty("java.home"))
    val javaw = File(home, "bin/javaw.exe").takeIf { it.exists() } ?: File(home, "bin/java")
    val command =
        listOfNotNull(
            javaw.path, "-Xmx1g", "--enable-native-access=ALL-UNNAMED", "-Dstormlight.native=native",
            // Where StormLight.exe is: for updating, and for putting it back in Steam.
            System.getProperty("stormlight.exe")?.let { "-Dstormlight.exe=$it" },
            "-Dstormlight.test=${TestBuild.on}",
            "-cp", "lib${File.separator}*", "app.stormlight.desktop.MainKt",
            "--tray", "true", "--vr", if (headset) "on" else "off", "--data", options.data.path, "--log", File(options.data, "log.txt").path,
        ) + (options.account?.let { listOf("--account", it) } ?: emptyList())
    cinema =
        try {
          ProcessBuilder(command).directory(File(System.getProperty("user.dir"))).start()
        } catch (e: IOException) {
          icon?.displayMessage(TestBuild.appName, "The cinema couldn't start: ${e.message}", TrayIcon.MessageType.ERROR)
          null
        }
    return cinema
  }

  private var shown = ""

  private fun show(text: String) {
    if (text == shown) return
    shown = text
    println(text)
    status.label = text
    icon?.toolTip = "${TestBuild.appName}\n$text"
  }

  private fun quit() {
    forwarder?.close()
    cinema?.destroy()
    icon?.let { SystemTray.getSystemTray().remove(it) }
    exitProcess(0)
  }

  private fun drawIcon(): BufferedImage {
    val size = 64
    return BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB).apply {
      createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        color = Color(0x1A, 0x14, 0x10)
        fillRoundRect(0, 0, size, size, 18, 18)
        color = Color(0xF2, 0xC1, 0x4E)
        font = Font(Font.SANS_SERIF, Font.BOLD, 46)
        val text = "M"
        drawString(text, (size - fontMetrics.stringWidth(text)) / 2, size / 2 + fontMetrics.ascent / 2 - 6)
        dispose()
      }
    }
  }

  companion object {
    /** Where the tray hears a second start, on this PC only. Tests use another. */
    val CONTROL_PORT: Int = Integer.getInteger("stormlight.control", if (TestBuild.on) 8794 else 8793)

    /**
     * Opens the cinema as a game, starting the tray first if it isn't running, and waits until the
     * cinema closes. Returns the exit code for Steam or Virtual Desktop.
     */
    fun play(options: Options): Int {
      repeat(2) { attempt ->
        val answered =
            runCatching {
                  Socket().use {
                    it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), CONTROL_PORT), 2_000)
                    it.getOutputStream().write("play\n".toByteArray())
                    val reply = it.getInputStream().bufferedReader()
                    if (reply.readLine() != "started") return@use false
                    reply.readLine() // Waits here while the film plays.
                    true
                  }
                }
                .getOrDefault(false)
        if (answered) return 0
        if (attempt == 0 && !startTray(options)) return 1
      }
      return 1
    }

    /** Starts the tray on its own, as Windows does at sign-in, and waits until it listens. */
    private fun startTray(options: Options): Boolean {
      val home = File(System.getProperty("java.home"))
      val javaw = File(home, "bin/javaw.exe").takeIf { it.exists() } ?: File(home, "bin/java")
      val command =
          listOfNotNull(
              javaw.path, "-Xmx128m", "--enable-native-access=ALL-UNNAMED",
              System.getProperty("stormlight.exe")?.let { "-Dstormlight.exe=$it" },
              "-Dstormlight.test=${TestBuild.on}",
              System.getProperty("stormlight.control")?.let { "-Dstormlight.control=$it" },
              "-cp", "lib${File.separator}*", "app.stormlight.desktop.RoomsKt",
              "--open", "false", "--data", options.data.path, "--log", File(options.data, "tray-log.txt").path,
          ) + (options.account?.let { listOf("--account", it) } ?: emptyList())
      runCatching { ProcessBuilder(command).directory(File(System.getProperty("user.dir"))).start() }
          .onFailure { return false }
      repeat(60) {
        Thread.sleep(250)
        val listening =
            runCatching {
                  Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), CONTROL_PORT), 500) }
                }
                .isSuccess
        if (listening) return true
      }
      return false
    }

    fun ask(command: String) {
      runCatching {
        Socket().use {
          it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), CONTROL_PORT), 2_000)
          it.getOutputStream().write("$command\n".toByteArray())
        }
      }
    }
  }
}

/** Windows' own "start when I sign in" list, for this user: the Run key in the registry. */
private object Startup {
  private const val KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
  private val NAME = TestBuild.appName

  /** StormLight.exe, which says where it is when it starts the tray. */
  private val exe: String? = System.getProperty("stormlight.exe")

  val on: Boolean
    get() = runCatching { reg("query", KEY, "/v", NAME) == 0 }.getOrDefault(false)

  fun set(on: Boolean) {
    if (on) {
      val exe = exe ?: return
      reg("add", KEY, "/v", NAME, "/t", "REG_SZ", "/d", "\"$exe\" --background", "/f")
    } else {
      reg("delete", KEY, "/v", NAME, "/f")
    }
  }

  private fun reg(vararg args: String): Int =
      ProcessBuilder(listOf("reg.exe") + args).redirectErrorStream(true).start().run {
        inputStream.readBytes()
        waitFor()
      }
}

/** StormLight as a game in Steam's library, as the setup adds it. */
private object SteamGame {
  private val TITLE = TestBuild.appName

  /** Asks Steam to start the game, if it's in the library and Steam is running. */
  fun launch(): Boolean {
    val exe = System.getProperty("stormlight.exe") ?: return false
    if (!steamRunning()) return false
    val steam = steamFolder() ?: return false
    val inLibrary =
        File(steam, "userdata").listFiles().orEmpty().any { account ->
          val file = File(account, "config/shortcuts.vdf")
          file.isFile && String(file.readBytes(), Charsets.UTF_8).let { it.contains(exe, ignoreCase = true) && it.contains("--play") }
        }
    if (!inLibrary) return false
    // The id Steam gives a non-Steam game, from its program and name.
    val crc = java.util.zip.CRC32().apply { update("\"$exe\"$TITLE".toByteArray(Charsets.UTF_8)) }.value
    val app = crc or 0x80000000L
    val game = java.lang.Long.toUnsignedString((app shl 32) or 0x02000000L)
    return runCatching { ProcessBuilder("cmd", "/c", "start", "", "steam://rungameid/$game").start() }.isSuccess
  }

  private fun steamRunning(): Boolean =
      ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("\\steam.exe", ignoreCase = true) }

  private fun steamFolder(): File? =
      runCatching {
            val output =
                ProcessBuilder("reg.exe", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath")
                    .redirectErrorStream(true).start().inputStream.bufferedReader().readText()
            output.lineSequence().firstOrNull { "SteamPath" in it }?.substringAfter("REG_SZ")?.trim()?.let(::File)
          }
          .getOrNull()
          ?.takeIf { it.isDirectory }
}

/** "Add to Steam again" in Settings: StormLight.exe redoes what the setup did, with its artwork. */
internal object SteamAgain {
  /** Null where there is nothing to offer: not started from StormLight.exe, or no Steam on this PC. */
  val action: (() -> Boolean)? by lazy {
    val exe = System.getProperty("stormlight.exe")?.let(::File)?.takeIf { it.isFile }
    val steam =
        runCatching {
              ProcessBuilder("reg.exe", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath")
                  .redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() == 0 }
            }
            .getOrDefault(false)
    if (exe == null || !steam) null
    else ({ runCatching { ProcessBuilder(exe.path, "--steam").directory(exe.parentFile).start() }.isSuccess })
  }
}
