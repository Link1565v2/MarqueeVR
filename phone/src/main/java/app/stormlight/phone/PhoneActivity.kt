package app.stormlight.phone

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import app.stormlight.AppModel
import app.stormlight.TestBuild
import app.stormlight.BuildConfig
import app.stormlight.PlayingState
import app.stormlight.cinema.V3
import app.stormlight.party.Head
import app.stormlight.party.RoomMode
import app.stormlight.party.Together
import app.stormlight.plex.PlexAccount
import app.stormlight.android.AppInstaller
import app.stormlight.update.UpdateKind
import app.stormlight.update.UpdateSource
import app.stormlight.update.Updates
import app.stormlight.ui.BrowsePanel
import app.stormlight.ui.ControlsPanel
import app.stormlight.xr.QuestPlayer
import app.stormlight.xr.PreferenceStore
import app.stormlight.xr.QuestUi
import app.stormlight.xr.VoiceIo
import app.stormlight.xr.createModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * StormLight on a phone or tablet, for people with no headset and no PC. The menus are the shared ones,
 * laid out for a small screen; a film fills the screen, turned sideways, with the shared player bar
 * over it. A tap shows or hides the bar.
 *
 * In a room the film follows the host's and the others are heard, not seen: there is no cinema here.
 * To them this viewer sits in a seat, looking at the screen.
 */
class PhoneActivity : ComponentActivity() {
  init {
    TestBuild.on = BuildConfig.TEST_BUILD // Before anything below asks.
  }

  private val player by lazy { QuestPlayer(applicationContext) }
  private lateinit var model: AppModel
  private lateinit var together: Together
  private lateinit var voice: VoiceIo
  private lateinit var files: app.stormlight.files.Files
  private lateinit var updates: Updates
  private var shown = false
  /** This guest's film was closed because the app was left, not because they closed it. */
  private var steppedOut = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // For tools/fake_plex.py, in a build for development only. The Plex sign-in goes to this address,
    // so only one on this machine (or the computer an emulator runs on) is taken.
    val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val api =
        intent.getStringExtra("account")?.takeIf { debuggable }?.toHttpUrlOrNull()?.takeIf { it.host in LOCAL_HOSTS }
    model =
        createModel(applicationContext, lifecycleScope, player) { http ->
          if (api != null) PlexAccount(http, api) else PlexAccount(http)
        }
    together = Together(model, lifecycleScope, PreferenceStore(applicationContext), model.http.client)
    voice = VoiceIo(together) { runOnUiThread { together.setMic(false) } }
    files =
        app.stormlight.files.Files(
            lifecycleScope, model, PreferenceStore(applicationContext), app.stormlight.xr.DeviceFiles(this, "This device"))
    // For tools/fake_releases.py, on the same terms as the account above.
    val releases =
        intent.getStringExtra("updates")?.takeIf { debuggable && it.toHttpUrlOrNull()?.host in LOCAL_HOSTS }
    updates =
        Updates(
            lifecycleScope, PreferenceStore(applicationContext), BuildConfig.VERSION_NAME, UpdateKind.Phone, AppInstaller(this),
            releases?.let(UpdateSource::local) ?: UpdateSource.GitHub,
            busy = { model.playing.value != null || together.active },
        )
    // Signing out of Plex leaves nothing of that person's behind.
    model.onSignOut { together.leave() }
    lifecycleScope.launch { together.state.collect { updateVoice() } }
    // Asked for only when the viewer turns the microphone on, in a room.
    lifecycleScope.launch {
      together.state.map { it.mic && together.active }.distinctUntilChanged().drop(1).collect { wanted ->
        if (wanted && !micAllowed()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
      }
    }
    // There's no head to follow, which the room takes as someone sitting still in their seat.
    lifecycleScope.launch {
      while (true) {
        if (shown && together.active) together.update(model.cinema.value, NO_HEAD, emptyList())
        delay(500)
      }
    }
    setContent {
      QuestUi(model) {
        val playing by model.playing.collectAsState()
        val browse by model.browse.collectAsState()
        val own by files.state.collectAsState()
        val inFiles = own.shown && own.page != app.stormlight.files.FilesPage.Start
        val film = playing
        BackHandler(enabled = film != null || inFiles || (browse.route != null && model.canGoBack)) {
          if (film != null) model.closePlayer() else if (!files.back()) model.back()
        }
        FilmWindow(film != null)
        Box(Modifier.fillMaxSize().background(Color.Black)) {
          if (film == null) BrowsePanel(model, environments = emptyList(), together = together, files = files, updates = updates) else Film(film)
        }
      }
    }
    model.start()
    updates.start()
  }

  private fun micAllowed() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  /** Listens in a room, and talks while the microphone is on and allowed. Neither while the app is out of sight. */
  private fun updateVoice() =
      voice.set(
          listening = shown && together.active,
          talking = shown && together.active && together.state.value.mic && micAllowed())

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != MIC_REQUEST || grantResults.isEmpty()) return
    // Said no: the microphone shows as off, which it is.
    if (!micAllowed()) together.setMic(false)
    updateVoice()
  }

  override fun onStart() {
    super.onStart()
    shown = true
    if (!::together.isInitialized) return
    // Back in the app, a guest carries on with the room's film.
    if (steppedOut && together.state.value.apart) together.watchAlong()
    steppedOut = false
    updateVoice()
  }

  /** Away from the app, the film waits and nothing is heard or sent. */
  override fun onStop() {
    super.onStop()
    shown = false
    if (!::model.isInitialized) return
    updateVoice()
    if (together.state.value.mode == RoomMode.Guest) {
      // A guest can't pause the room's film, so theirs closes; the others carry on.
      if (model.playing.value != null && !together.state.value.apart) {
        steppedOut = true
        model.closePlayer()
      }
    } else if (model.playing.value?.playing == true) {
      model.setPlaying(false)
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    if (::together.isInitialized) {
      voice.set(listening = false, talking = false)
      together.leave()
    }
    if (::model.isInitialized && model.playing.value != null) model.closePlayer()
    if (::files.isInitialized) files.close()
    player.release()
  }

  /** During a film: sideways, the screen stays on, and the system's bars are out of the way. */
  @Composable
  private fun FilmWindow(film: Boolean) {
    DisposableEffect(film) {
      val bars = WindowCompat.getInsetsController(window, window.decorView)
      if (film) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
      }
      onDispose {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bars.show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  @OptIn(UnstableApi::class)
  @Composable
  private fun Film(film: PlayingState) {
    val cues by player.cues.collectAsState()
    val cinema by model.cinema.collectAsState()
    val hide by model.barHide.collectAsState()
    var bar by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf(false) }
    var filled by remember { mutableFloatStateOf(1f) }
    var touches by remember { mutableIntStateOf(0) }
    // A photo that can't be shown says so on the bar.
    LaunchedEffect(film.error) { if (film.isPhoto && film.error != null) bar = true }
    // The bar puts itself away as in the other versions, unless a sheet is open or the film is paused.
    LaunchedEffect(bar, touches, hide, film.playing, sheet, film.error) {
      if (bar && hide.on && film.playing && !sheet && film.error == null) {
        delay(hide.seconds * 1000L)
        bar = false
      }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
              awaitPointerEventScope {
                while (true) {
                  awaitPointerEvent(PointerEventPass.Initial)
                  touches++
                }
              }
            }
            .pointerInput(Unit) {
              // A tap on the film shows the bar, or hides it; a tap on the bar itself is the bar's.
              detectTapGestures { at -> if (!bar) bar = true else if (at.y < size.height * (1 - filled)) bar = false }
            },
    ) {
      val shape =
          if (film.videoWidth > 0 && film.videoHeight > 0) film.videoWidth.toFloat() / film.videoHeight else 16f / 9f
      Box(Modifier.align(Alignment.Center).aspectRatio(shape)) {
        AndroidView({ context -> SurfaceView(context).apply { holder.addCallback(SurfaceLink()) } }, Modifier.fillMaxSize())
        AndroidView(
            { SubtitleView(it) },
            Modifier.fillMaxSize(),
            update = {
              it.setCues(cues)
              it.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * cinema.subtitleScale)
            },
        )
        // The surface keeps the last thing drawn on it: the photo before one that can't be shown.
        if (film.isPhoto && film.plan == null) Box(Modifier.fillMaxSize().background(Color.Black))
      }
      if (bar) {
        // The bar was drawn for a panel 650dp high: on a lower screen everything on it shrinks to fit.
        val scale = (maxHeight / 520.dp).coerceIn(0.6f, 1f)
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
          Box(Modifier.align(Alignment.BottomCenter).widthIn(max = 1056.dp).padding(12.dp, 8.dp, 12.dp, 8.dp)) {
            ControlsPanel(
                model,
                environments = emptyList(),
                onSheet = { sheet = it },
                onFilled = { filled = it },
                together = together,
                cinema = false,
                menuButton = false,
            ) {
              bar = false
            }
          }
        }
      }
    }
  }

  private inner class SurfaceLink : SurfaceHolder.Callback {
    override fun surfaceCreated(holder: SurfaceHolder) = player.setSurface(holder.surface)

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = player.redrawPhoto()

    override fun surfaceDestroyed(holder: SurfaceHolder) = player.setSurface(null)
  }

  private companion object {
    /** This machine, and the computer an emulator runs on. */
    val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")
    const val MIC_REQUEST = 1

    /** Too far from any seat to be a head, as a headset that has lost tracking reports. */
    val NO_HEAD = Head(V3(0f, 1000f, 0f), V3(0f, 0f, 1f), V3(0f, 1f, 0f))
  }
}
