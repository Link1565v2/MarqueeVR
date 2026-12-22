package app.marqueevr.desktop

import androidx.compose.ui.input.pointer.PointerEventType
import app.marqueevr.stormamp.scriptString
import app.marqueevr.stormamp.stormAmpPageScript
import java.awt.event.MouseEvent
import java.io.File
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import me.friwi.jcefmaven.CefAppBuilder
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter
import org.cef.CefApp
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.network.CefCookieManager
import org.cef.browser.PixelBrowser
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.callback.CefCallback
import org.cef.callback.CefResourceReadCallback
import org.cef.misc.BoolRef
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefResponse
import org.cef.network.CefRequest
import org.lwjgl.system.MemoryUtil

/** What a panel in the scene shows: a Compose screen (UiPanel) or a web page (WebPanel). */
interface Surface {
  val width: Int
  val height: Int
  var visible: Boolean

  /** Passes the newest picture to the graphics card (the graphics thread). */
  fun upload(picture: Picture)

  /** [u] and [v] run from 0 to 1, starting at the top left. */
  fun pointer(type: PointerEventType, u: Float, v: Float, pressed: Boolean, scroll: Float = 0f)
}

/**
 * Chromium, started the first time a page is wanted, from the jcef folder beside the app (unpacked
 * there when it was built), keeping its own data (StormAmp's settings in the page, its sign-in) in
 * [data]/browser.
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
        builder.setInstallDir(File(System.getProperty("marquee.jcef") ?: "jcef"))
        builder.setProgressHandler { _, _ -> }
        builder.cefSettings.windowless_rendering_enabled = true
        builder.cefSettings.root_cache_path = File(data, "browser").absolutePath
        builder.cefSettings.cache_path = File(data, "browser/default").absolutePath
        builder.cefSettings.persist_session_cookies = true
        builder.cefSettings.locale = "en-US" // (the only language packed: see packageApp)
        builder.cefSettings.log_severity = org.cef.CefSettings.LogSeverity.LOGSEVERITY_DISABLE
        // Music starts when asked, from a click in the page (which Chromium sees as no click at all).
        builder.addJcefArgs("--autoplay-policy=no-user-gesture-required", "--disable-features=Translate")
        builder.setAppHandler(object : MavenCefAppHandlerAdapter() {})
        builder.build().also { app = it }
      }

  /** The sign-in for each StormAmp, as StormAmp gave it ("name=value; Path=/; HttpOnly..."). */
  private val signIns = HashMap<String, String>()

  /** Keeps StormAmp's sign-in for [address] (or with null forgets it), for [signIn] before its page opens. */
  fun cookie(address: String, cookie: String?) {
    synchronized(signIns) { if (cookie != null) signIns[address] = cookie else signIns.remove(address) }
    if (cookie == null && app != null) {
      thread(name = "chromium sign-out", isDaemon = true) {
        CefCookieManager.getGlobalManager()?.let {
          it.deleteCookies(address, "")
          it.flushStore(null)
        }
      }
    }
  }

  fun hasSignIn(address: String) = synchronized(signIns) { address in signIns }

  fun signInCookie(address: String) = synchronized(signIns) { signIns[address] }
}

/**
 * A web page on a panel: drawn by Chromium into memory at [width] by [height] (at [scale], so pages lay
 * out as on a screen [width]/[scale] wide), pointed at like the other panels. One page at a time:
 * [open] shows one, [close] puts it away and frees Chromium's part for it.
 */
/**
 * The address Marquee VR answers itself, inside Chromium, to give a page its sign-in (signInAnswer): on StormAmp's
 * own host, where its cookie belongs (a cookie is for a host on any port), but on another port, where StormAmp's
 * service worker, which takes its own site's requests before Marquee VR can, doesn't reach. Nothing is sent to
 * that port: Chromium never asks it.
 */
private fun signInAddress(home: String): String {
  val uri = java.net.URI(home)
  val port = if (uri.port == 47998) 47999 else 47998
  return "${uri.scheme}://${uri.host}:$port/__marquee/signin"
}

class WebPanel(
    override val width: Int,
    override val height: Int,
    private val scale: Double,
    private val data: File,
) : Surface {
  @Volatile override var visible = false

  /** A text box in the page is in use (its keys show), StormAmp signed out; on Chromium's threads. */
  var onTyping: (Boolean) -> Unit = {}
  var onSignedOut: () -> Unit = {}

  private val pixels = MemoryUtil.memAlloc(width * height * 4)
  private var changed = false
  @Volatile private var client: CefClient? = null
  @Volatile private var browser: PixelBrowser? = null
  @Volatile private var address: String? = null

  /** Shows [url]'s page; links away from [home] (the site itself) aren't followed. Starts Chromium, once. */
  fun open(url: String, home: String) {
    if (address == url && browser != null) return
    close()
    address = url
    thread(name = "chromium", isDaemon = true) {
      val cef = try {
        Chromium.get(data)
      } catch (e: Exception) {
        System.err.println("Chromium didn't start: $e")
        return@thread
      }
      if (address != url) return@thread
      val client = cef.createClient()
      val router = CefMessageRouter.create()
      router.addHandler(
          object : CefMessageRouterHandlerAdapter() {
            override fun onQuery(
                browser: CefBrowser,
                frame: CefFrame,
                queryId: Long,
                request: String,
                persistent: Boolean,
                callback: CefQueryCallback,
            ): Boolean {
              when (request) {
                "typing" -> onTyping(true)
                "done" -> onTyping(false)
                "signedout" -> onSignedOut()
                else -> return false
              }
              callback.success("")
              return true
            }
          },
          true,
      )
      client.addMessageRouter(router)
      client.addLoadHandler(
          object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(browser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
              if (frame.isMain) {
                browser.executeJavaScript(
                    stormAmpPageScript("(m) => window.cefQuery({ request: m, onSuccess() {}, onFailure() {} })"),
                    frame.url,
                    0,
                )
              }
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
            ) = !request.url.startsWith(home) && request.url != signInAddress(home) // (Tidal and the like: not opened here)

            override fun getResourceRequestHandler(
                browser: CefBrowser?,
                frame: CefFrame?,
                request: CefRequest,
                isNavigation: Boolean,
                isDownload: Boolean,
                requestInitiator: String?,
                disableDefaultHandling: BoolRef?,
            ) = if (request.url == signInAddress(home)) signInAnswer(home, url) else null
          })
      client.addLifeSpanHandler(
          object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(browser: CefBrowser, frame: CefFrame, url: String?, name: String?) = true
          })
      // With a sign-in to give it, the page opens through signInAddress, which gives it to Chromium.
      val first = if (Chromium.hasSignIn(home)) signInAddress(home) else url
      val page = PixelBrowser(client, first, null, width, height, scale, ::paint)
      page.createImmediately()
      page.setFocus(true)
      this.client = client
      browser = page
    }
  }

  /**
   * Marquee VR's own answer for [home]'s signInAddress (never sent anywhere): on to [url], with StormAmp's
   * sign-in as StormAmp itself would set it. Chromium keeps a cookie set this way, but not one set from here
   * through its cookie manager.
   */
  private fun signInAnswer(home: String, url: String) =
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
                Chromium.signInCookie(home)?.let { response.setHeaderByName("Set-Cookie", it, true) }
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

  fun close() {
    address = null
    val page = browser
    val old = client
    browser = null
    client = null
    page?.close(true)
    old?.dispose()
    synchronized(pixels) {
      MemoryUtil.memSet(pixels, 0)
      changed = true
    }
  }

  // ---- Typing (Marquee VR's keys, or the PC's own keyboard) ----

  fun type(text: String) = run("window.marqueeType(${scriptString(text)})")

  fun erase() = run("window.marqueeErase()")

  fun enter() = run("window.marqueeEnter()")

  private fun run(script: String) {
    browser?.let { it.executeJavaScript(script, it.url, 0) }
  }

  // ---- Pictures ----

  private fun paint(bgra: ByteBuffer, pictureWidth: Int, pictureHeight: Int) {
    synchronized(pixels) {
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

  override fun pointer(type: PointerEventType, u: Float, v: Float, pressed: Boolean, scroll: Float) {
    val page = browser ?: return
    val x = (u * page.viewWidth()).toInt()
    val y = (v * page.viewHeight()).toInt()
    when (type) {
      PointerEventType.Press -> page.mouse(MouseEvent.MOUSE_PRESSED, x, y, true)
      PointerEventType.Release -> page.mouse(MouseEvent.MOUSE_RELEASED, x, y, false)
      PointerEventType.Exit -> page.mouse(MouseEvent.MOUSE_EXITED, x, y, false)
      PointerEventType.Scroll -> page.wheel(x, y, if (scroll > 0) 1 else -1)
      else -> page.mouse(if (pressed) MouseEvent.MOUSE_DRAGGED else MouseEvent.MOUSE_MOVED, x, y, pressed)
    }
  }
}
