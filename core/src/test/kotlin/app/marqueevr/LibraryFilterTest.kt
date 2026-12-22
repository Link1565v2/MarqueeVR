package app.marqueevr.plex

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.Json

class LibraryFilterTest {
  private val shown = setOf("1", "2")

  @Test
  fun keepsOnlyShownLibraries() {
    assertTrue(MediaItem(type = "movie", librarySectionID = "1").belongsTo(shown))
    assertFalse(MediaItem(type = "movie", librarySectionID = "3").belongsTo(shown))
  }

  @Test
  fun leavesOutPhotoLibraryVideos() {
    assertFalse(MediaItem(type = "clip", librarySectionID = "9").belongsTo(shown))
    assertFalse(MediaItem(type = "clip").belongsTo(shown))
    // A photo library that's ticked shows its videos.
    assertTrue(MediaItem(type = "clip", librarySectionID = "2").belongsTo(shown))
    assertFalse(MediaItem(type = "photo", librarySectionID = "1").belongsTo(shown))
    assertTrue(MediaItem(type = "episode").belongsTo(shown))
  }

  @Test
  fun readsTheLibraryAsNumberOrText() {
    val json = Json { ignoreUnknownKeys = true }
    assertEquals("4", json.decodeFromString<MediaItem>("""{"librarySectionID":4}""").librarySectionID)
    assertEquals("5", json.decodeFromString<MediaItem>("""{"librarySectionID":"5"}""").librarySectionID)
  }
}
