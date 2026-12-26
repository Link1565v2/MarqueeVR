package app.stormlight.quest

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.stormlight.stormamp.Music
import kotlinx.coroutines.delay

/** True when [url] is a page of the StormAmp at [address]: the same scheme, host and port, and nothing else. */
private fun isOf(url: String?, address: String): Boolean {
  // Browsers read a backslash as a slash, which Uri does not, so the two could disagree about the host.
  if (url == null || '\\' in url) return false
  val page = Uri.parse(url)
  val home = Uri.parse(address)
  val scheme = page.scheme?.lowercase()
  if (scheme != "http" && scheme != "https") return false
  if (page.encodedUserInfo != null) return false
  val host = page.host?.takeIf { it.isNotEmpty() } ?: return false
  fun port(uri: Uri) = uri.port.takeIf { it != -1 } ?: if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
  return scheme == home.scheme?.lowercase() && host.equals(home.host, ignoreCase = true) && port(page) == port(home)
}

/**
 * StormAmp's own visualiser, drawn by a page of its own that fills the big screen. The page is only looked at:
 * nothing reaches it but what plays and where it is up to ([Music.vizScript]) and a change of style
 * ([Music.vizCommands]). It makes no sound; the song is this app's to play. When the page can't be had,
 * [Music.vizFailed] leaves the song's cover there instead. It stands still while nobody sees it ([seen] false:
 * the headset is off).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VizPage(music: Music, seen: Boolean) {
  val url = music.vizUrl ?: return
  val (address, cookie) = music.vizCookie ?: return
  var web by remember { mutableStateOf<WebView?>(null) }
  DisposableEffect(Unit) {
    onDispose {
      web?.destroy()
      // The sign-in isn't left behind in the browser part once the page is gone.
      CookieManager.getInstance().apply {
        setCookie(address, "ppe_session=; Path=/; Max-Age=0")
        flush()
      }
    }
  }
  // What plays, about twice a second; the page runs on by its own clock between.
  LaunchedEffect(web, seen) {
    val page = web ?: return@LaunchedEffect
    if (!seen) return@LaunchedEffect page.onPause()
    page.onResume()
    while (true) {
      music.vizScript()?.let { page.evaluateJavascript(it, null) }
      delay(500)
    }
  }
  LaunchedEffect(web) {
    val page = web ?: return@LaunchedEffect
    music.vizCommands.collect { page.evaluateJavascript(it, null) }
  }
  AndroidView(
      modifier = Modifier.fillMaxSize(),
      factory = { context ->
        WebView(context).apply {
          layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
          setBackgroundColor(android.graphics.Color.BLACK)
          settings.javaScriptEnabled = true
          settings.domStorageEnabled = true
          settings.userAgentString = settings.userAgentString + " StormLight"
          // Nothing is pressed or typed here.
          isFocusable = false
          isClickable = false
          setOnTouchListener { _, _ -> true }
          CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setCookie(address, "$cookie; Path=/")
          }
          webChromeClient =
              object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView, title: String?) {
                  if (isOf(view.url, address)) music.vizTitle(title.orEmpty())
                }

                // How the page answers what it is asked about its menu (Music.vizMessage).
                override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                  val line = message.message().orEmpty()
                  if (line.startsWith(Music.VIZ_SAYS) && isOf(url, address)) music.vizMessage(line)
                  return true
                }
              }
          webViewClient =
              object : WebViewClient() {
                // Only StormAmp's own pages; a link to anywhere else isn't followed.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !isOf(request.url.toString(), address)

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                  if (request.isForMainFrame && response.statusCode >= 400) music.vizFailed()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                  if (request.isForMainFrame) music.vizFailed()
                }
              }
          loadUrl(url)
          web = this
        }
      },
  )
}
