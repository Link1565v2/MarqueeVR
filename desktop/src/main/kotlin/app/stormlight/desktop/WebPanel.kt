package app.stormlight.desktop

import app.stormlight.scene.*

import java.io.File
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import me.friwi.jcefmaven.CefAppBuilder
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.cef.CefApp
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.PixelBrowser
import org.cef.callback.CefCallback
import org.cef.callback.CefResourceReadCallback
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefCookieManager
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import org.lwjgl.system.MemoryUtil

/**
 * Chromium, started the first time a page is wanted, from the jcef folder beside the app (unpacked
 * there when it was built), keeping its own data in [data]/browser.
 */
object Chromium {
  @Volatile private var app: CefApp? = null
  private val lock = Object()

  fun get(data: File): CefApp =
      synchronized(lock) {
        app?.let {
          return it
        }
        val builder = CefAppBuilder()
        builder.setInstallDir(File(System.getProperty("stormlight.jcef") ?: "jcef"))
        builder.setProgressHandler { _, _ -> }
        builder.cefSettings.windowless_rendering_enabled = true
        builder.cefSettings.root_cache_path = File(data, "browser").absolutePath
        builder.cefSettings.cache_path = File(data, "browser/default").absolutePath
        // StormAmp's sign-in is given to each page as it opens (WebPanel.open) and isn't kept after it.
        builder.cefSettings.persist_session_cookies = false
        builder.cefSettings.locale = "en-US" // (the only language packed: see packageApp)
        builder.cefSettings.log_severity = org.cef.CefSettings.LogSeverity.LOGSEVERITY_DISABLE
        // The page only draws: the song itself is played by StormLight's own player, so the page is silent.
        builder.addJcefArgs("--mute-audio", "--autoplay-policy=no-user-gesture-required", "--disable-features=Translate", *PcSystem.current.chromiumSwitches.toTypedArray())
        builder.setAppHandler(object : MavenCefAppHandlerAdapter() {})
        builder.build().also { app = it }
      }

  /** Forgets the cookies Chromium has for [address] (StormAmp's sign-in), if it was ever started. */
  fun forget(address: String) {
    if (app == null) return
    thread(name = "chromium sign-out", isDaemon = true) {
      CefCookieManager.getGlobalManager()?.let {
        it.deleteCookies(address, "")
        it.flushStore(null)
      }
    }
  }
}

/**
 * The address StormLight answers itself, inside Chromium, to give a page its sign-in (signInAnswer): on StormAmp's
 * own host, where its cookie belongs (a cookie is for a host on any port), but on another port, where StormAmp's
 * service worker, which takes its own site's requests before StormLight can, doesn't reach. Nothing is sent to
 * that port: Chromium never asks it.
 */
private fun signInAddress(home: String): String {
  val uri = java.net.URI(home)
  val port = if (uri.port == 47998) 47999 else 47998
  return "${uri.scheme}://${uri.host}:$port/__stormlight/signin"
}

/**
 * Whether [url] is a page of [site] itself: the same scheme, host and port (the usual one where
 * none is written). The start of the text isn't enough: "https://music.example.com.evil.net/" and
 * "https://music.example.com@evil.net/" both begin with StormAmp's address and are somewhere else.
 * An address with a user name or password in it is never the site.
 */
private fun onSite(url: String?, site: HttpUrl?): Boolean {
  val there = url?.toHttpUrlOrNull() ?: return false
  if (site == null || there.username.isNotEmpty() || there.password.isNotEmpty()) return false
  return there.scheme == site.scheme && there.host == site.host && there.port == site.port
}

/**
 * A web page on a panel, only to look at: drawn by Chromium into memory at [width] by [height] (at [scale], so
 * pages lay out as on a screen [width]/[scale] wide). Nothing in it is pointed at or typed into. One page at a
 * time: [open] shows one, [close] puts it away and frees Chromium's part for it.
 */
class WebPanel(
    override val width: Int,
    override val height: Int,
    private val scale: Double,
    private val data: File,
) : Surface {
  @Volatile override var visible = false

  /** The page's title changed; the page (or Chromium itself) couldn't be loaded. Both on Chromium's threads. */
  var onTitle: (String) -> Unit = {}
  /** A line the page wrote on its console (how it answers what [run] asks it). */
  var onConsole: (String) -> Unit = {}
  var onFailed: () -> Unit = {}

  private val pixels = MemoryUtil.memAlloc(width * height * 4)
  private var changed = false
  @Volatile private var client: CefClient? = null
  @Volatile private var browser: PixelBrowser? = null
  @Volatile private var address: String? = null

  /**
   * Counts every [open] and [close]. A page takes seconds to start, on its own thread: it's kept
   * only if this still reads what it did when the page was asked for, so a page that was closed
   * or replaced meanwhile is shut the moment it's made, and there is never more than one.
   * Changed only while holding [lock], as are [browser], [client] and [address].
   */
  @Volatile private var generation = 0
  private val lock = Any()

  /**
   * Shows [url]'s page, signed in with [cookie] ("name=value", as a request carries it) where there is one.
   * Links away from [url]'s own site aren't followed. Starts Chromium, once.
   */
  fun open(url: String, cookie: String?) {
    // Already showing, or still starting: asking again must not start a second one.
    if (synchronized(lock) { address == url }) return
    val mine = replace(url)
    val site = url.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    thread(name = "chromium", isDaemon = true) {
      val cef = try {
        Chromium.get(data)
      } catch (e: Throwable) {
        System.err.println("Chromium didn't start: $e")
        // Forgotten, so that opening it again tries again.
        val wanted = synchronized(lock) { (generation == mine).also { if (it) address = null } }
        if (wanted) onFailed()
        return@thread
      }
      if (generation != mine) return@thread
      val client = cef.createClient()
      client.addLoadHandler(
          object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(browser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
              if (frame.isMain && httpStatusCode >= 400 && generation == mine) onFailed()
            }

            override fun onLoadError(
                browser: CefBrowser,
                frame: CefFrame,
                errorCode: CefLoadHandler.ErrorCode,
                errorText: String?,
                failedUrl: String?,
            ) {
              // (Aborted is a page put away or replaced while it loaded, not one that can't be had.)
              if (frame.isMain && errorCode != CefLoadHandler.ErrorCode.ERR_ABORTED && generation == mine) onFailed()
            }
          })
      client.addDisplayHandler(
          object : CefDisplayHandlerAdapter() {
            override fun onTitleChange(browser: CefBrowser, title: String?) {
              if (title != null && generation == mine) onTitle(title)
            }

            override fun onConsoleMessage(
                browser: CefBrowser,
                level: org.cef.CefSettings.LogSeverity,
                message: String?,
                source: String?,
                line: Int,
            ): Boolean {
              if (message != null && generation == mine) onConsole(message)
              return true
            }
          })
      client.addRequestHandler(
          object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(
                browser: CefBrowser,
                frame: CefFrame,
                request: CefRequest,
                userGesture: Boolean,
                isRedirect: Boolean,
            ) = !onSite(request.url, site) && request.url != signInAddress(url) // (anywhere else: not opened here)

            override fun getResourceRequestHandler(
                browser: CefBrowser?,
                frame: CefFrame?,
                request: CefRequest,
                isNavigation: Boolean,
                isDownload: Boolean,
                requestInitiator: String?,
                disableDefaultHandling: BoolRef?,
            ) = if (cookie != null && request.url == signInAddress(url)) signInAnswer(url, cookie) else null
          })
      client.addLifeSpanHandler(
          object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(browser: CefBrowser, frame: CefFrame, url: String?, name: String?) = true
          })
      // With a sign-in to give it, the page opens through signInAddress, which gives it to Chromium.
      val first = if (cookie != null) signInAddress(url) else url
      val page = PixelBrowser(client, first, null, width, height, scale) { bgra, w, h -> paint(mine, bgra, w, h) }
      page.createImmediately()
      val wanted =
          synchronized(lock) {
            if (generation == mine) {
              this.client = client
              browser = page
              if (!seen) page.setWindowlessFrameRate(1)
            }
            generation == mine
          }
      if (!wanted) {
        // Closed, or another page asked for, while this one was starting.
        page.close(true)
        client.dispose()
      }
    }
  }

  /**
   * StormLight's own answer for [url]'s signInAddress (never sent anywhere): on to [url], with StormAmp's
   * sign-in set as StormAmp itself would set it. Chromium keeps a cookie set this way, but not one set from
   * here through its cookie manager.
   */
  private fun signInAnswer(url: String, cookie: String) =
      object : CefResourceRequestHandlerAdapter() {
        override fun getResourceHandler(browser: CefBrowser?, frame: CefFrame?, request: CefRequest) =
            object : CefResourceHandlerAdapter() {
              override fun open(request: CefRequest, handleRequest: BoolRef, callback: CefCallback): Boolean {
                handleRequest.set(true)
                return true
              }

              override fun getResponseHeaders(response: CefResponse, responseLength: IntRef, redirectUrl: StringRef) {
                response.status = 302
                response.statusText = "Found"
                response.mimeType = "text/html"
                // (overwrite false: one Set-Cookie for each, should there be more than one)
                for (one in cookie.split(';').map { it.trim() }.filter { '=' in it }) {
                  response.setHeaderByName("Set-Cookie", "$one; Path=/; HttpOnly", false)
                }
                response.setHeaderByName("Cache-Control", "no-store", true)
                response.setHeaderByName("Location", url, true)
                responseLength.set(0)
                redirectUrl.set(url)
              }

              override fun read(
                  dataOut: ByteArray,
                  bytesToRead: Int,
                  bytesRead: IntRef,
                  callback: CefResourceReadCallback,
              ): Boolean {
                bytesRead.set(0)
                return false
              }
            }
      }

  /**
   * Whether anyone can see the panel: false with the window minimised or the headset off. The page then
   * all but stands still: one picture a second, the fewest Chromium takes. (Its call for hiding a page
   * does nothing on Windows.)
   */
  @Volatile var seen = true
    set(value) {
      if (field == value) return
      synchronized(lock) {
        field = value
        browser?.setWindowlessFrameRate(if (value) RATE else 1)
      }
    }

  /** Runs [script] in the page, if one is open (before it is, nothing happens). */
  fun run(script: String) {
    browser?.let { it.executeJavaScript(script, it.url, 0) }
  }

  /** Puts the page away, and StormAmp's sign-in with it: Chromium has it only while the page shows. */
  fun close() {
    val was = synchronized(lock) { address }
    replace(null)
    was?.toHttpUrlOrNull()?.let { Chromium.forget("${it.scheme}://${it.host}:${it.port}/") }
  }

  /**
   * Puts the page away and notes [next] as the address now wanted (null for none). Returns the
   * count the next page must still find when it's ready, to be the one that's kept.
   */
  private fun replace(next: String?): Int {
    var page: PixelBrowser? = null
    var old: CefClient? = null
    val mine =
        synchronized(lock) {
          page = browser
          old = client
          browser = null
          client = null
          address = next
          ++generation
        }
    page?.close(true)
    old?.dispose()
    synchronized(pixels) {
      MemoryUtil.memSet(pixels, 0)
      changed = true
    }
    return mine
  }

  // ---- Pictures ----

  private fun paint(from: Int, bgra: ByteBuffer, pictureWidth: Int, pictureHeight: Int) {
    synchronized(pixels) {
      // A page that has been closed or replaced may still be drawing: not onto this panel.
      if (from != generation) return
      if (pictureWidth == width && pictureHeight == height) {
        MemoryUtil.memCopy(MemoryUtil.memAddress(bgra), MemoryUtil.memAddress(pixels), width * height * 4L)
      } else {
        // (a picture of another size, while Chromium catches up: what fits)
        val rows = minOf(height, pictureHeight)
        val bytes = minOf(width, pictureWidth) * 4L
        for (row in 0 until rows) {
          MemoryUtil.memCopy(
              MemoryUtil.memAddress(bgra) + row * pictureWidth * 4L,
              MemoryUtil.memAddress(pixels) + row * width * 4L,
              bytes,
          )
        }
      }
      changed = true
    }
  }

  override fun upload(picture: Picture) {
    synchronized(pixels) {
      if (!changed) return
      changed = false
      picture.upload(MemoryUtil.memAddress(pixels))
    }
  }

  /** Only looked at: a pointer does nothing here. */
  override fun pointer(type: PointerKind, u: Float, v: Float, pressed: Boolean, scroll: Float) {}

  private companion object {
    /** Pictures a second, Chromium's usual for a page drawn into memory. */
    const val RATE = 30
  }
}
