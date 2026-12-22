package app.marqueevr.quest

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.marqueevr.stormamp.StormAmpLink
import app.marqueevr.ui.Label
import app.marqueevr.ui.Palette
import app.marqueevr.ui.Pill
import app.marqueevr.ui.VrKeyboard
import app.marqueevr.stormamp.scriptString
import app.marqueevr.stormamp.stormAmpPageScript

/** Sets or clears StormAmp's sign-in cookie in the Quest's browser part (StormAmpLink's setCookie). */
fun questStormAmpCookie(address: String, cookie: String?) {
  val cookies = CookieManager.getInstance()
  if (cookie != null) {
    cookies.setCookie(address, cookie)
  } else {
    // An expired copy of the same cookie takes it away.
    val name = "ppe_session"
    cookies.setCookie(address, "$name=; Path=/; Max-Age=0")
  }
  cookies.flush()
}

/**
 * StormAmp's own page, on the big screen. Its text boxes are typed into with the menu's keys, which show while one
 * is in use (the page says so through [Typing]); the strip along the bottom goes back to Marquee VR.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun StormAmpScreen(link: StormAmpLink) {
  val state by link.state.collectAsState()
  val address = state.showing ?: return
  var typing by remember { mutableStateOf(false) }
  var web by remember { mutableStateOf<WebView?>(null) }
  DisposableEffect(Unit) { onDispose { web?.destroy() } }
  // The sign-in put back (StormAmpLink.signedOut): the page again.
  androidx.compose.runtime.LaunchedEffect(state.reloads) { if (state.reloads > 0) web?.reload() }
  Column(Modifier.fillMaxSize().background(Palette.Background)) {
    AndroidView(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        factory = { context ->
          WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = settings.userAgentString + " MarqueeVR"
            CookieManager.getInstance().setAcceptCookie(true)
            addJavascriptInterface(Typing({ typing = it }) { link.signedOut(address) }, "MarqueeTyping")
            webChromeClient = WebChromeClient()
            webViewClient =
                object : WebViewClient() {
                  override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(stormAmpPageScript("(m) => MarqueeTyping.tell(m)"), null)
                  }

                  override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                      // StormAmp's own pages stay here; links elsewhere (Tidal, YouTube) aren't opened.
                      !request.url.toString().startsWith(address)
                }
            loadUrl("$address/")
            web = this
          }
        },
    )
    if (typing) {
      VrKeyboard({ text -> web?.evaluateJavascript("window.marqueeType(${scriptString(text)})", null) }) {
        web?.evaluateJavascript("window.marqueeErase()", null)
      }
    }
    Row(
        Modifier.fillMaxWidth().background(Palette.Raised).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Pill("Back to Marquee VR", selected = true) { link.hide() }
      Box(Modifier.weight(1f)) {
        Label("StormAmp · $address", size = 15, color = Palette.Muted)
      }
      if (typing) Pill("Hide Keys") { typing = false }
    }
  }
}

/** The page telling Marquee VR when one of its text boxes is in use. */
private class Typing(private val onChange: (Boolean) -> Unit, private val onSignedOut: () -> Unit) {
  private val main = Handler(Looper.getMainLooper())

  /** "typing" / "done": a text box in use or not; "signedout": StormAmp's owner signed this Marquee VR out, so
   * it asks again rather than show StormAmp's own sign-in. */
  @JavascriptInterface
  fun tell(word: String) =
      main.post {
            when (word) {
              "typing" -> onChange(true)
              "done" -> onChange(false)
              "signedout" -> onSignedOut()
            }
          }
          .let {}
}
