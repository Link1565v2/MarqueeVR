package app.stormlight.update

import app.stormlight.TestBuild
import app.stormlight.Store
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Puts a downloaded and checked update in, in the platform's own way. Called on the main thread. */
interface UpdateInstaller {
  /** The app's own folder for downloads. Everything in it is the updater's to delete. */
  val folder: File

  /** What the viewer should expect after pressing Update, in a sentence. */
  val after: String

  /**
   * Whether installing can go ahead, asked before anything is downloaded. If not, what the viewer has to do first
   * (having opened the page for it, where there is one).
   */
  fun obstacle(): String? = null

  /**
   * Installs [file]. Usually this app is closed before it returns, or soon after. Returns what went wrong, or null
   * if nothing did.
   */
  suspend fun install(file: File, offer: UpdateOffer): String?
}

enum class UpdateStep {
  Idle,
  Checking,
  Downloading,
  /** Downloaded and checked, and waiting for the film or the room to be over. */
  Ready,
  Installing,
}

data class UpdateState(
    val version: String,
    val automatic: Boolean,
    val step: UpdateStep = UpdateStep.Idle,
    /** The newer version there is. */
    val offer: UpdateOffer? = null,
    val percent: Int = 0,
    /** What the last thing the viewer asked for came to. */
    val message: String? = null,
    /** The viewer said "Not now" to this version: only Settings mentions it. */
    val dismissed: Boolean = false,
    val after: String = "",
    /** This is a test build, which doesn't update. */
    val test: Boolean = false,
) {
  /** Whether the menu shows its notice. */
  val notice
    get() = offer != null && !dismissed
}

/**
 * Keeps the app up to date from its GitHub releases: looks about once a day, says so quietly when there is a newer
 * version, and fetches and installs it when the viewer asks. A look nobody asked for never reports a failure.
 */
class Updates(
    private val scope: CoroutineScope,
    private val store: Store,
    version: String,
    private val kind: UpdateKind,
    private val installer: UpdateInstaller,
    source: UpdateSource = UpdateSource.GitHub,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    /** A test build never asks GitHub anything, by itself or when told to. */
    private val test: Boolean = TestBuild.on,
    /** A film, music or a room is on: a finished download waits rather than closing the app under it. */
    private val busy: () -> Boolean,
) {
  private val current = AppVersion.parse(version)
  private val http = UpdateHttp(source, io)
  private val _state =
      MutableStateFlow(UpdateState(version, test = test, automatic = store.get(KEY_AUTOMATIC) != "false", after = installer.after))
  val state: StateFlow<UpdateState> = _state.asStateFlow()

  private var job: Job? = null
  private var ready: File? = null
  /** The offer came from the settings, not from GitHub in this run, so it's looked at again before use. */
  private var remembered = false

  fun start() {
    if (test) return
    val known = UpdateOffer.load(store.get(KEY_FOUND), kind)
    if (known != null && current != null && known.version > current) {
      remembered = true
      offer(known)
    } else if (known != null) store.set(KEY_FOUND, null)
    scope.launch { tidy() }
    scope.launch {
      while (true) {
        if (_state.value.automatic && due() && job?.isActive != true) check(quiet = true)
        delay(1.hours)
      }
    }
  }

  fun setAutomatic(on: Boolean) {
    store.set(KEY_AUTOMATIC, if (on) null else "false")
    _state.update { it.copy(automatic = on) }
    if (on && !test && due() && job?.isActive != true) check(quiet = true)
  }

  /** The viewer's own "Check for updates". */
  fun check() {
    if (!test) check(quiet = false)
  }

  fun dismiss() {
    val offer = _state.value.offer ?: return
    store.set(KEY_DISMISSED, offer.version.toString())
    _state.update { it.copy(dismissed = true, message = null) }
  }

  /** Fetches the offered version and installs it, or installs the one already fetched. */
  fun update() {
    if (_state.value.offer == null || job?.isActive == true) return
    job = scope.launch {
      try {
        // Pressed again once it's ready, the viewer means now, whatever is on.
        val waited = ready != null
        val offer = if (waited) _state.value.offer ?: return@launch else fetch() ?: return@launch
        if (!waited && busy()) step(UpdateStep.Ready) else install(offer)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        step(UpdateStep.Idle, e.words("The update couldn't be downloaded. Check the internet connection and try again."))
      }
    }
  }

  /** Stops a download. */
  fun stop() {
    if (_state.value.step != UpdateStep.Downloading) return
    job?.cancel()
    step(UpdateStep.Idle)
  }

  /** The file for [UpdateState.offer], checked, or null if the viewer has something to do first. */
  private suspend fun fetch(): UpdateOffer? {
    installer.obstacle()?.let {
      step(UpdateStep.Idle, it)
      return null
    }
    _state.update { it.copy(step = UpdateStep.Downloading, percent = 0, message = null) }
    if (remembered) {
      // It may have been replaced or taken down since.
      if (!take(http.latest(kind, current ?: return null))) {
        step(UpdateStep.Idle, "That version isn't there any more.")
        return null
      }
    }
    val offer = _state.value.offer ?: return null
    ready = http.download(offer, installer.folder) { percent -> _state.update { it.copy(percent = percent) } }
    return offer
  }

  private suspend fun install(offer: UpdateOffer) {
    step(UpdateStep.Installing)
    val file = ready ?: return
    val problem = if (http.verify(file, offer)) installer.install(file, offer) else UpdateHttp.NOT_IT
    // Still here, so it isn't installed; or it is, and this app is about to close.
    if (problem == null) return
    ready = null
    withContext(io) { file.delete() }
    step(UpdateStep.Idle, problem)
  }

  private fun check(quiet: Boolean) {
    if (job?.isActive == true || ready != null) return
    if (current == null) {
      if (!quiet) step(UpdateStep.Idle, "This is a test build, which doesn't update itself.")
      return
    }
    job = scope.launch {
      if (!quiet) step(UpdateStep.Checking)
      // Written down first, so that a look that fails, or ends the app, isn't tried again at every start.
      next(RETRY)
      try {
        val latest = http.latest(kind, current)
        next(DAY)
        take(latest)
        if (!quiet) {
          step(
              UpdateStep.Idle,
              when (latest) {
                is Latest.UpToDate -> "This is the newest version."
                is Latest.Unusable -> "Version ${latest.version} is out, but not for this device yet."
                is Latest.Newer -> null
              })
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (!quiet) step(UpdateStep.Idle, e.words("GitHub couldn't be reached. Check the internet connection and try again."))
      }
    }
  }

  /** Notes what GitHub said. True if there is something to update to. */
  private fun take(latest: Latest): Boolean {
    remembered = false
    val offer = (latest as? Latest.Newer)?.offer
    store.set(KEY_FOUND, offer?.save())
    if (offer != null) offer(offer) else _state.update { it.copy(offer = null, dismissed = false) }
    return offer != null
  }

  private fun offer(offer: UpdateOffer) =
      _state.update { it.copy(offer = offer, dismissed = store.get(KEY_DISMISSED) == offer.version.toString()) }

  private fun step(step: UpdateStep, message: String? = null) = _state.update { it.copy(step = step, message = message) }

  private fun Exception.words(otherwise: String) = if (this is UpdateException) message ?: otherwise else otherwise

  private fun next(wait: Long) = store.set(KEY_NEXT, (now() + wait).toString())

  /** (A time further off than a day is from a clock that was wrong, and doesn't hold.) */
  private fun due(): Boolean = (store.get(KEY_NEXT)?.toLongOrNull() ?: 0).let { it <= now() || it > now() + DAY }

  /**
   * Clears what an earlier update or an interrupted download left. Just after an update the setup may still be
   * closing, and can't be deleted yet: it's tried again for a while.
   */
  private suspend fun tidy() {
    repeat(5) {
      val left = withContext(io) {
        installer.folder.listFiles().orEmpty().filterNot { it.deleteRecursively() }
      }
      if (left.isEmpty()) return
      delay(1.minutes)
      if (job?.isActive == true || ready != null) return
    }
  }

  companion object {
    const val KEY_AUTOMATIC = "update_automatic"
    const val KEY_NEXT = "update_next"
    const val KEY_FOUND = "update_found"
    const val KEY_DISMISSED = "update_dismissed"
    private val DAY = 24.hours.inWholeMilliseconds
    private val RETRY = 2.hours.inWholeMilliseconds
  }
}
