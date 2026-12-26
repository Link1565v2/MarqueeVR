package app.stormlight.quest

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import app.stormlight.plex.PlexAccount
import app.stormlight.ui.BrowsePanel
import app.stormlight.ui.ControlsPanel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Debug builds only. Shows the same panels and player on a flat screen, so everything except the 3D
 * scene can be tested on an ordinary emulator. Pass `--es account <url>` to use tools/fake_plex.py.
 */
class PreviewActivity : ComponentActivity() {
  private val player by lazy { QuestPlayer(applicationContext) }

  @OptIn(UnstableApi::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // The Plex sign-in goes to this address, so only one on this machine (or the emulator's host) is
    // taken. Anything else, or something that isn't an address, is ignored.
    val api = intent.getStringExtra("account")?.toHttpUrlOrNull()?.takeIf { it.host in LOCAL_HOSTS }
    val model =
        createModel(applicationContext, lifecycleScope, player) { http ->
          if (api != null) PlexAccount(http, api) else PlexAccount(http)
        }
    setContent {
      QuestUi(model) {
        val playing by model.playing.collectAsState()
        val cues by player.cues.collectAsState()
        BackHandler { model.back() }
        Box(Modifier.fillMaxSize()) {
          if (playing == null) BrowsePanel(model)
          else {
            AndroidView({ context ->
              SurfaceView(context).apply { holder.addCallback(SurfaceLink()) }
            })
            AndroidView({ SubtitleView(it).apply { setBottomPaddingFraction(0.75f) } }, update = { it.setCues(cues) })
            Box(Modifier.padding(120.dp, 60.dp, 120.dp, 20.dp)) {
              // The flat preview has nowhere to put the bar away to, so its hide button does nothing.
              ControlsPanel(model) {}
            }
          }
        }
      }
    }
    model.start()
  }

  override fun onDestroy() {
    super.onDestroy()
    player.release()
  }

  private inner class SurfaceLink : SurfaceHolder.Callback {
    override fun surfaceCreated(holder: SurfaceHolder) = player.setSurface(holder.surface)

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = player.setSurface(null)
  }

  private companion object {
    /** This machine, and the computer an emulator runs on. */
    val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")
  }
}
