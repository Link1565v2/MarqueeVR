package app.stormlight

import app.stormlight.cinema.VideoFormat
import app.stormlight.plex.MediaItem
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A photo to show, from Plex or the viewer's own files. */
class Photo(
    /** Tells it from every other photo. */
    val key: String,
    val title: String,
    /** When it was taken, say. */
    val detail: String = "",
    val format: VideoFormat = VideoFormat(),
    /** Where the player gets it: asked for only when it is to be shown. Fails with an [IOException]. */
    val address: suspend () -> Address,
) {
  class Address(val url: String, val headers: Map<String, String> = emptyMap())
}

/** Where the viewer is among the photos. */
data class PhotoPlace(val index: Int = 0, val count: Int = 0, val slideshow: Boolean = false, val seconds: Int = 5)

/**
 * Photos on the big screen: one at a time, with the ones around it a press away, or following by themselves.
 * To the rest of the app a photo is something in [AppModel.playing] whose item is of type "photo".
 */
class PhotoShow(private val scope: CoroutineScope, private val model: AppModel, private val store: Store) : Outside {
  private val _place =
      MutableStateFlow(PhotoPlace(seconds = store.get(KEY_SECONDS)?.toIntOrNull()?.takeIf { it in SECONDS } ?: 5))
  val place: StateFlow<PhotoPlace> = _place.asStateFlow()

  private val photos = ArrayList<Photo>()
  private var more: (suspend (from: Int) -> List<Photo>)? = null
  private var whenClosed: () -> Unit = {}
  private var reason: () -> String? = { null }
  private var showJob: Job? = null
  private var slideJob: Job? = null

  /**
   * Shows the photo at [index] of [list]. A long album may have only its beginning in [list]: [count] is how many
   * there are, and [more] fetches those from a place on. [reason] may know why one couldn't be loaded.
   */
  fun open(
      list: List<Photo>,
      index: Int,
      count: Int = list.size,
      more: (suspend (from: Int) -> List<Photo>)? = null,
      reason: () -> String? = { null },
      closed: () -> Unit = {},
  ) {
    if (index !in list.indices) return
    setSlideshow(false)
    photos.clear()
    photos += list
    this.more = more
    this.reason = reason
    whenClosed = closed
    _place.update { it.copy(count = maxOf(count, list.size)) }
    show(index)
  }

  /** To the photo [by] places on, or back. */
  fun step(by: Int) {
    val to = _place.value.index + by
    if (to !in 0 until _place.value.count) return
    show(to)
    // One picked by hand is looked at for the whole time too.
    if (_place.value.slideshow) startSlides()
  }

  /** The same one again, after it failed. */
  fun again() = show(_place.value.index)

  fun toggleSlideshow() = setSlideshow(!_place.value.slideshow)

  fun setSlideshow(on: Boolean) {
    _place.update { it.copy(slideshow = on) }
    slideJob?.cancel()
    if (on) startSlides()
  }

  fun setSeconds(seconds: Int) {
    _place.update { it.copy(seconds = seconds) }
    store.set(KEY_SECONDS, "$seconds")
    if (_place.value.slideshow) startSlides()
  }

  private fun startSlides() {
    slideJob?.cancel()
    slideJob = scope.launch {
      while (true) {
        // (counted from when a photo shows, not from when a slow server was asked for it)
        showJob?.join()
        while (model.playing.value?.let { it.isPhoto && it.buffering && it.error == null } == true) delay(100)
        delay(_place.value.seconds * 1000L)
        if (model.playing.value?.isPhoto != true) {
          _place.update { it.copy(slideshow = false) }
          return@launch
        }
        val place = _place.value
        if (place.count < 2) continue
        show(if (place.index + 1 < place.count) place.index + 1 else 0)
      }
    }
  }

  private fun show(index: Int) {
    showJob?.cancel()
    _place.update { it.copy(index = index) }
    showJob = scope.launch {
      var title = photos.getOrNull(index)?.title.orEmpty()
      try {
        while (index >= photos.size) {
          val next = more?.invoke(photos.size).orEmpty()
          if (next.isEmpty()) {
            // Fewer than was said: the album ends here.
            _place.update { it.copy(count = photos.size, index = photos.size - 1) }
            return@launch
          }
          photos += next
        }
        val photo = photos[index]
        title = photo.title
        val item = item(photo.key, photo.title, photo.detail)
        model.photoComing(item, this@PhotoShow)
        val address = photo.address()
        model.showPhoto(item, address.url, address.headers, photo.format)
      } catch (e: IOException) {
        model.photoFailed(item("", title, ""), reason() ?: e.message?.takeIf { it.endsWith('.') } ?: FAILED, this@PhotoShow)
      }
    }
  }

  private fun item(key: String, title: String, detail: String) =
      MediaItem(ratingKey = AppModel.OUTSIDE + "photo/" + key, type = "photo", title = title, summary = detail)

  // ---- Told by the player ----

  /** (A photo never ends by itself.) */
  override fun ended() {}

  override fun failed(message: String) {}

  override fun nextWanted() = step(1)

  override fun explain(message: String) = reason() ?: FAILED

  override fun closed() {
    showJob?.cancel()
    setSlideshow(false)
    photos.clear()
    more = null
    whenClosed()
  }

  companion object {
    /** How long a photo may stay in a slideshow. */
    val SECONDS = listOf(3, 5, 10, 30)
    private const val KEY_SECONDS = "slideshow_seconds"
    private const val FAILED =
        "This photo couldn't be shown. The connection may have dropped, or it is damaged or of a kind StormLight can't read here."
  }
}
