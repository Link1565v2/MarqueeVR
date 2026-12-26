package app.stormlight.desktop

import app.stormlight.TestBuild
import app.stormlight.files.LocalRoot
import app.stormlight.update.UpdateKind
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import java.io.File
import org.lwjgl.glfw.GLFWNativeWGL.glfwGetWGLContext
import org.lwjgl.glfw.GLFWNativeWin32.glfwGetWin32Window
import org.lwjgl.openxr.XrGraphicsBindingOpenGLWin32KHR
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.windows.User32.GetDC

internal object WindowsSystem : PcSystem {
  override val name = "Windows"
  override val defaultSound = "Windows' default"
  override val startupLabel = "Start with Windows"

  override val settingsFolder
    get() = File("${System.getenv("APPDATA")}/${TestBuild.appName}")

  /** Windows encrypts for the current user. */
  override fun vault(options: Options) =
      object : PcSystem.Vault {
        override fun lock(plain: ByteArray): ByteArray = Crypt32Util.cryptProtectData(plain)

        override fun unlock(locked: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(locked)
      }

  override fun places(): List<LocalRoot> {
    val folders =
        listOf("Videos" to KnownFolders.FOLDERID_Videos, "Downloads" to KnownFolders.FOLDERID_Downloads, "Desktop" to KnownFolders.FOLDERID_Desktop)
            .mapNotNull { (name, id) -> runCatching { LocalRoot(name, Shell32Util.getKnownFolderPath(id)) }.getOrNull() }
    // (only named here, not looked into: a network drive that is away can take half a minute to say so)
    val drives = File.listRoots().orEmpty().map { LocalRoot("Drive ${it.path.trimEnd('\\')}", it.path) }
    return folders + drives
  }

  override fun loadMpv(): LibMpv {
    val folder = File(System.getProperty("stormlight.native") ?: "native")
    val file = File(folder, "libmpv-2.dll")
    check(file.exists()) { "libmpv-2.dll is missing from ${folder.absolutePath}. See the README." }
    return LibMpv.load(file.absolutePath)
  }

  override val voices = JavaVoices

  override val vr =
      object : PcSystem.VrWindow {
        override fun binding(stack: MemoryStack, window: Long) =
            XrGraphicsBindingOpenGLWin32KHR.calloc(stack)
                .`type$Default`()
                .hDC(GetDC(glfwGetWin32Window(window)))
                .hGLRC(glfwGetWGLContext(window))
                .address()
      }

  /** Windows' own "start when I sign in" list, for this user: the Run key in the registry. */
  override val startup =
      object : PcSystem.Startup {
        private val key = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        private val name = TestBuild.appName

        /** StormLight.exe, which says where it is when it starts the tray. */
        private val exe: String? = System.getProperty("stormlight.exe")

        override val on: Boolean
          get() = runCatching { reg("query", key, "/v", name) == 0 }.getOrDefault(false)

        override fun set(on: Boolean) {
          if (on) {
            val exe = exe ?: return
            reg("add", key, "/v", name, "/t", "REG_SZ", "/d", "\"$exe\" --background", "/f")
          } else {
            reg("delete", key, "/v", name, "/f")
          }
        }

        private fun reg(vararg args: String): Int =
            ProcessBuilder(listOf("reg.exe") + args).redirectErrorStream(true).start().run {
              inputStream.readBytes()
              waitFor()
            }
      }

  override val steam =
      object : PcSystem.Steam {
        override fun folder(): File? =
            runCatching {
                  val output =
                      ProcessBuilder("reg.exe", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath")
                          .redirectErrorStream(true).start().inputStream.bufferedReader().readText()
                  output.lineSequence().firstOrNull { "SteamPath" in it }?.substringAfter("REG_SZ")?.trim()?.let(::File)
                }
                .getOrNull()
                ?.takeIf { it.isDirectory }

        override fun open(address: String) = runCatching { ProcessBuilder("cmd", "/c", "start", "", address).start() }.isSuccess
      }

  override fun isRunning(program: String) =
      ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("\\$program.exe", ignoreCase = true) }

  override val updateKind = UpdateKind.Pc

  override fun updater(options: Options, quit: () -> Unit) = PcUpdate(options.data, quit)
}
