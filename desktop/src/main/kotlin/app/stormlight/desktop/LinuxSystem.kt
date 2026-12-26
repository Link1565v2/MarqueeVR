package app.stormlight.desktop

import app.stormlight.TestBuild
import app.stormlight.files.LocalRoot
import app.stormlight.update.UpdateKind
import com.sun.jna.Library
import com.sun.jna.Native
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.lwjgl.PointerBuffer
import org.lwjgl.glfw.GLFW.GLFW_PLATFORM
import org.lwjgl.glfw.GLFW.GLFW_PLATFORM_X11
import org.lwjgl.glfw.GLFW.glfwInitHint
import org.lwjgl.glfw.GLFW.glfwMakeContextCurrent
import org.lwjgl.glfw.GLFWNativeGLX.glfwGetGLXContext
import org.lwjgl.glfw.GLFWNativeGLX.glfwGetGLXFBConfig
import org.lwjgl.glfw.GLFWNativeGLX.glfwGetGLXWindow
import org.lwjgl.glfw.GLFWNativeX11.glfwGetX11Display
import org.lwjgl.opengl.GLX.glXGetCurrentContext
import org.lwjgl.opengl.GLX13.glXGetVisualFromFBConfig
import org.lwjgl.openxr.XrGraphicsBindingOpenGLXlibKHR
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.linux.X11

/**
 * Any Linux desktop with X11, or with XWayland, which every Wayland desktop brings: the VR software's OpenGL is
 * for X11's kind (GLX) and few of them take Wayland's. Folders are where the XDG rules put them.
 */
internal object LinuxSystem : PcSystem {
  override val name = "Linux"
  override val defaultSound = "the system's default"
  override val startupLabel = "Start when I sign in"

  /** The name of StormLight's own folders and files. */
  val id
    get() = if (TestBuild.on) "stormlight-test" else "stormlight"

  /** One of XDG's folders: from its variable where that holds a whole path, else its usual place. */
  fun xdg(variable: String, usual: String): File =
      System.getenv(variable)?.takeIf { it.startsWith("/") }?.let(::File) ?: File(System.getProperty("user.home"), usual)

  override val settingsFolder
    get() = File(xdg("XDG_CONFIG_HOME", ".config"), id)

  override fun prepare(options: Options) {
    // For this user only: sign-ins are in them.
    for (folder in setOf(options.data, options.cache, options.state)) privately(folder)
    System.setProperty("skiko.data.path", File(options.cache, "skiko").path) // (else ~/.skiko)
    System.setProperty("org.lwjgl.system.SharedLibraryExtractPath", File(options.cache, "lwjgl").apply { mkdirs() }.path)
  }

  private fun privately(folder: File) {
    folder.mkdirs()
    runCatching { Files.setPosixFilePermissions(folder.toPath(), PosixFilePermissions.fromString("rwx------")) }
  }

  // Else a new Chromium profile waits for a first-run screen that a page drawn into a panel has no place for, and
  // Chromium gives up (its exit code 28). Only on Linux, since Chromium 151.
  override val chromiumSwitches = listOf("--no-first-run")

  override fun prepareWindow() {
    glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_X11)
  }

  override fun vault(options: Options): PcSystem.Vault = KeyFile(File(options.state, "settings.key"))

  /**
   * Linux has nothing of Windows' kind that is always there (a key ring is a part of some desktops, and may be
   * locked when StormLight starts). So the settings are encrypted with a random key in a file of its own, which
   * only this user can read. That keeps out other users, and a copy of the settings alone says nothing; it
   * doesn't keep out somebody with this user's files or the whole disk.
   */
  class KeyFile(private val file: File) : PcSystem.Vault {
    private fun key(): SecretKeySpec {
      if (!file.exists()) {
        val fresh = File.createTempFile("key", null, file.parentFile.apply { mkdirs() }) // (made readable by its owner alone)
        runCatching { Files.setPosixFilePermissions(fresh.toPath(), PosixFilePermissions.fromString("rw-------")) }
        fresh.writeBytes(ByteArray(32).also(SecureRandom()::nextBytes))
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
      }
      return read()
    }

    private fun read() = SecretKeySpec(file.readBytes().also { if (it.size != 32) throw IOException("$file is damaged") }, "AES")

    override fun lock(plain: ByteArray): ByteArray {
      val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, nonce)) }
      return HEAD + nonce + cipher.doFinal(plain)
    }

    override fun unlock(locked: ByteArray): ByteArray {
      if (locked.size < HEAD.size + 12 || !locked.copyOf(HEAD.size).contentEquals(HEAD)) throw IllegalStateException("not StormLight's settings")
      if (!file.exists()) throw IllegalStateException("their key is gone")
      val nonce = locked.copyOfRange(HEAD.size, HEAD.size + 12)
      try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, read(), GCMParameterSpec(128, nonce)) }
        return cipher.doFinal(locked, HEAD.size + 12, locked.size - HEAD.size - 12)
      } catch (e: GeneralSecurityException) {
        throw IllegalStateException("the key doesn't fit", e)
      }
    }

    private companion object {
      val HEAD = "StormLight1\n".toByteArray()
    }
  }

  override fun places(): List<LocalRoot> {
    val home = System.getProperty("user.home")
    val names = runCatching { File(xdg("XDG_CONFIG_HOME", ".config"), "user-dirs.dirs").readLines() }.getOrDefault(emptyList())
    // Lines like XDG_VIDEOS_DIR="$HOME/Videos"; one set to the home folder itself is one the user hasn't got.
    fun own(name: String, key: String) =
        (names.firstOrNull { it.trim().startsWith("XDG_${key}_DIR=") }?.substringAfter('=')?.trim()?.trim('"')?.replace("\$HOME", home) ?: "$home/$name")
            .trimEnd('/')
            .takeIf { it != home && File(it).isDirectory }
            ?.let { LocalRoot(name, it) }
    val folders = listOfNotNull(own("Videos", "VIDEOS"), own("Downloads", "DOWNLOAD"), own("Desktop", "DESKTOP"), LocalRoot("Home", home))
    return folders + drives() + LocalRoot("Whole computer", "/")
  }

  /** What is mounted where desktops and people put drives, network ones included: named from the list, not looked into. */
  private fun drives(): List<LocalRoot> =
      runCatching { File("/proc/self/mounts").readLines() }.getOrDefault(emptyList())
          .mapNotNull { it.split(' ').getOrNull(1) }
          .map { it.replace("\\040", " ").replace("\\011", "\t").replace("\\134", "\\") }
          .filter { place -> listOf("/run/media/", "/media/", "/mnt/").any { place.startsWith(it) } }
          .distinct()
          .map { LocalRoot("Drive ${it.substringAfterLast('/')}", it) }

  @Suppress("FunctionName")
  private interface C : Library {
    fun setlocale(category: Int, locale: String): String?

    fun setenv(name: String, value: String, replace: Int): Int

    fun unsetenv(name: String): Int
  }

  /** The system's own libmpv, which goes with its graphics drivers and is kept up to date with it. */
  override fun loadMpv(): LibMpv {
    // Java takes on the user's language for numbers too, and libmpv won't start unless they are written 1.5.
    Native.load("c", C::class.java).setlocale(LC_NUMERIC, "C")
    for (name in listOf("libmpv.so.2", "libmpv.so.1")) {
      try {
        return LibMpv.load(name)
      } catch (e: UnsatisfiedLinkError) {
        System.err.println("$name: ${e.message?.lineSequence()?.firstOrNull()}")
      }
    }
    error("libmpv, which plays the films, isn't installed. On Debian, Ubuntu and Mint: sudo apt install libmpv2. On Arch and Manjaro: sudo pacman -S mpv.")
  }

  private const val LC_NUMERIC = 1

  override val voices: PcSystem.VoiceDevices = PulseVoices

  override val vr =
      object : PcSystem.VrWindow {
        /**
         * SteamVR while it runs, or when no VR software is set as the active one, so nobody has to set it by hand.
         * Only for this program: what other VR apps use stays as the user has it.
         */
        override fun chooseRuntime() {
          if (System.getenv(RUNTIME) != null) return // (the user's own choice)
          val c = Native.load("c", C::class.java)
          val steamVr = steamVr()?.takeIf { isRunning("vrserver") || !hasActiveRuntime() }
          if (steamVr == null) c.unsetenv(RUNTIME)
          else {
            System.err.println("VR software: SteamVR")
            c.setenv(RUNTIME, steamVr.path, 1)
          }
        }

        override fun binding(stack: MemoryStack, window: Long): Long {
          val display = glfwGetX11Display()
          val config: PointerBuffer = stack.mallocPointer(1)
          if (!glfwGetGLXFBConfig(window, config)) throw HeadsetException("The window's OpenGL isn't of the kind VR software takes.")
          val visual = glXGetVisualFromFBConfig(display, config[0])
          val id = visual?.visualid()?.toInt() ?: 0
          visual?.let { X11.nXFree(it.address()) }
          return XrGraphicsBindingOpenGLXlibKHR.calloc(stack)
              .`type$Default`()
              .xDisplay(display)
              .visualid(id)
              .glxFBConfig(config[0])
              .glxDrawable(glfwGetGLXWindow(window))
              .glxContext(glfwGetGLXContext(window))
              .address()
        }

        // SteamVR for Linux is known to leave another context, or none, after some calls.
        override fun keep(window: Long) {
          if (glXGetCurrentContext() != glfwGetGLXContext(window)) glfwMakeContextCurrent(window)
        }
      }

  /** The variable that says which VR software this one program uses. */
  private const val RUNTIME = "XR_RUNTIME_JSON"

  /** SteamVR's description of itself for OpenXR: in the folder it noted down when it last ran, else the usual one. */
  private fun steamVr(): File? {
    val noted = runCatching { File(xdg("XDG_CONFIG_HOME", ".config"), "openvr/openvrpaths.vrpath").readText() }.getOrDefault("")
    val list = Regex("\"runtime\"\\s*:\\s*\\[([^]]*)]").find(noted)?.groupValues?.get(1).orEmpty()
    val folders = Regex("\"([^\"]+)\"").findAll(list).map { File(it.groupValues[1]) } + listOfNotNull(steam.folder()?.let { File(it, "steamapps/common/SteamVR") })
    return folders.map { File(it, "steamxr_linux64.json") }.firstOrNull { it.isFile }
  }

  /** Whether some VR software is set as the active one, in any of the places OpenXR looks. */
  private fun hasActiveRuntime(): Boolean {
    val shared = System.getenv("XDG_CONFIG_DIRS")?.ifEmpty { null } ?: "/etc/xdg"
    val places = listOf(xdg("XDG_CONFIG_HOME", ".config")) + shared.split(':').map(::File) + File("/etc")
    return places.any { place -> listOf("active_runtime.json", "active_runtime.x86_64.json").any { File(place, "openxr/1/$it").isFile } }
  }

  /** A file in the desktop's autostart folder. */
  override val startup =
      object : PcSystem.Startup {
        private val file
          get() = File(xdg("XDG_CONFIG_HOME", ".config"), "autostart/$id.desktop")

        override val on
          get() = file.isFile

        override fun set(on: Boolean) {
          runCatching {
            if (!on) file.delete()
            else {
              val exe = System.getProperty("stormlight.exe") ?: return
              file.parentFile.mkdirs()
              file.writeText(
                  "[Desktop Entry]\nType=Application\nName=${TestBuild.appName}\nIcon=$id\nExec=${quoted(exe)} --background\nTerminal=false\n")
            }
          }.onFailure { System.err.println("Starting at sign-in couldn't be changed: ${it.message}") }
        }
      }

  /** A program's path as Exec= takes it. */
  internal fun quoted(path: String): String {
    val inside = path.replace("\\", "\\\\").replace("\"", "\\\"").replace("`", "\\`").replace("$", "\\$").replace("%", "%%")
    return "\"${inside.replace("\\", "\\\\")}\""
  }

  override val steam =
      object : PcSystem.Steam {
        override fun folder(): File? {
          val home = System.getProperty("user.home")
          return listOf(File(home, ".steam/steam"), File(xdg("XDG_DATA_HOME", ".local/share"), "Steam"))
              .firstOrNull { File(it, "userdata").isDirectory }
              ?.canonicalFile
        }

        override fun open(address: String) = runCatching { start("steam", address) }.isSuccess
      }

  /** Starts another program and leaves it to itself. */
  internal fun start(vararg command: String): Process =
      ProcessBuilder(*command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()

  override fun isRunning(program: String) = ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("/$program") }

  /** What this copy came as: the packages say so in a file beside the launcher, which passes it on. */
  private val packed = System.getProperty("stormlight.package")

  override val updateKind =
      when (packed) {
        "deb" -> UpdateKind.LinuxDeb
        "arch" -> UpdateKind.LinuxArch
        else -> UpdateKind.LinuxFolder
      }

  override fun updater(options: Options, quit: () -> Unit) =
      if (updateKind == UpdateKind.LinuxFolder) LinuxFolderUpdate(options.cache, quit) else LinuxPackageUpdate(options.cache, updateKind)
}
