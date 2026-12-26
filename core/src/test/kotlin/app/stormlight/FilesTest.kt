package app.stormlight

import app.stormlight.cinema.Projection
import app.stormlight.cinema.Stereo
import app.stormlight.files.Entry
import app.stormlight.files.FileException
import app.stormlight.files.FileServer
import app.stormlight.files.FileSort
import app.stormlight.files.FileSource
import app.stormlight.files.Files
import app.stormlight.files.FilesPage
import app.stormlight.files.FindServers
import app.stormlight.files.FoundServer
import app.stormlight.files.LocalFiles
import app.stormlight.files.LocalRoot
import app.stormlight.files.OpenFile
import app.stormlight.files.ServerField
import app.stormlight.files.ServerKind
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Files part of the menu, with no Plex sign-in at all and a player that only keeps count. */
@OptIn(ExperimentalCoroutinesApi::class)
class FilesTest {
  private class Memory : Store {
    val map = HashMap<String, String>()

    override fun get(key: String) = map[key]

    override fun set(key: String, value: String?) {
      if (value == null) map.remove(key) else map[key] = value
    }
  }

  private class Screen : Player {
    val loads = ArrayList<PlaybackPlan>()
    override var positionMs = 0L
    override var durationMs = 0L

    override fun load(plan: PlaybackPlan) {
      loads += plan
      positionMs = plan.startMs
      durationMs = 600_000
    }

    override fun setPlaying(playing: Boolean) {}

    override fun seekTo(positionMs: Long) {
      this.positionMs = positionMs
    }

    override fun stop() {
      positionMs = 0
      durationMs = 0
    }

    override fun setBoost(boost: VolumeBoost) {}
  }

  private object Anything : DeviceCapabilities {
    override val maxAudioChannels = 6

    override fun canOpen(container: String) = true

    override fun canDecodeVideo(stream: MediaStream) = true

    override fun canDecodeAudio(stream: MediaStream) = true

    override fun canRenderSubtitle(stream: MediaStream) = true
  }

  private class Nas(val folders: Map<String, List<Entry>>, val problem: String? = null) : FileSource {
    override fun list(path: String) = problem?.let { throw FileException(it) } ?: folders[path] ?: throw FileException("Gone.")

    override fun open(path: String): OpenFile = throw FileException("Not now.")
  }

  private val folder = File.createTempFile("mine", "").let { it.delete(); it.mkdirs(); it.canonicalFile }
  private val clock = StandardTestDispatcher()
  private val scope = TestScope(clock)
  private val store = Memory()
  private val screen = Screen()
  private var nas: FileSource = Nas(emptyMap())
  private val asked = ArrayList<FileServer>()

  private val device =
      object : LocalFiles {
        override val label = "This PC"

        override fun roots() = listOf(LocalRoot("Videos", folder.path))
      }

  private val finder =
      object : FindServers() {
        override suspend fun look() =
            listOf(FoundServer(ServerKind.Smb, "TOWER", "10.0.0.9"), FoundServer(ServerKind.Dlna, "TV", "http://10.0.0.8/d.xml"))
      }

  private val model = AppModel(CoroutineScope(scope.backgroundScope.coroutineContext), store, Anything, "Test", "Test", "1", screen)

  private fun files() =
      Files(CoroutineScope(scope.backgroundScope.coroutineContext), model, store, device, finder, clock) { asked += it; nas }

  @After
  fun tidy() {
    folder.deleteRecursively()
  }

  private fun put(vararg names: String) = names.forEach { File(folder, it).apply { parentFile.mkdirs() }.writeText(it) }

  private fun Files.openMine() = apply {
    open()
    scope.runCurrent()
    openRoot(state.value.roots.single())
    scope.runCurrent()
  }

  private fun Files.video(name: String) = state.value.rows.first { it.entry.name == name }.entry

  private fun Files.start(name: String) {
    play(video(name))
    scope.runCurrent()
  }

  @Test
  fun aFolderShowsFoldersThenVideosAndNothingElse() {
    put("Film 10.mkv", "Film 2.mp4", "notes.txt", "Film 2.srt", ".thing.mkv", "Zoo/x.mkv", "alps/y.mkv")
    File(folder, "Film 10.mkv").setLastModified(2_000_000_000_000)
    val files = files().openMine()
    assertEquals(listOf("alps", "Zoo", "Film 2.mp4", "Film 10.mkv"), files.state.value.rows.map { it.entry.name })
    files.setSort(FileSort.Newest)
    scope.runCurrent()
    assertEquals("Film 10.mkv", files.state.value.rows.first { !it.entry.folder }.entry.name)
    assertEquals(FileSort.Newest, files().state.value.sort)
    files.openFolder(files.video("Zoo"))
    scope.runCurrent()
    assertEquals(listOf("x.mkv"), files.state.value.rows.map { it.entry.name })
    assertTrue(files.back())
    assertTrue(files.back())
    assertEquals(FilesPage.Start, files.state.value.page)
    assertFalse(files.back())
  }

  @Test
  fun aFilePlaysWithoutPlexAndIsPickedUpWhereItWasLeft() {
    put("Trip_180_SBS_VR.mp4", "b.mkv")
    val files = files().openMine()
    files.start("Trip_180_SBS_VR.mp4")
    val plan = screen.loads.single()
    assertEquals(File(folder, "Trip_180_SBS_VR.mp4").path, plan.url)
    assertEquals(0L, plan.startMs)
    assertEquals("Trip_180_SBS_VR", model.playing.value!!.item.title)
    assertEquals(Projection.Dome180, model.playing.value!!.format.projection)
    assertEquals(Stereo.SideBySide, model.playing.value!!.format.stereo)
    screen.positionMs = 120_000
    scope.testScheduler.advanceTimeBy(600)
    model.closePlayer()
    scope.runCurrent()
    assertNull(model.playing.value)
    assertEquals(120_000L, files.state.value.rows.first { it.entry.name.startsWith("Trip") }.positionMs)
    // In another run of the app too.
    val again = files().openMine()
    again.start("Trip_180_SBS_VR.mp4")
    assertEquals(120_000L, screen.loads.last().startMs)
    again.play(again.video("Trip_180_SBS_VR.mp4"), fromStart = true)
    scope.runCurrent()
    assertEquals(0L, screen.loads.last().startMs)
  }

  @Test
  fun aFilmWatchedToTheEndStartsOver() {
    put("a.mkv", "b.mkv")
    val files = files().openMine()
    files.start("a.mkv")
    screen.positionMs = 598_000
    scope.testScheduler.advanceTimeBy(600)
    model.onEnded()
    scope.runCurrent()
    // The next film is offered, not started.
    assertNull(model.playing.value)
    val row = files.state.value.rows.first { it.entry.name == "a.mkv" }
    assertTrue(row.watched)
    assertEquals(0L, row.positionMs)
    files.start("a.mkv")
    assertEquals(0L, screen.loads.last().startMs)
    assertEquals("b", model.playing.value!!.next!!.title)
    model.playNext()
    scope.runCurrent()
    assertEquals("b", model.playing.value!!.item.title)
    assertNull(model.playing.value!!.next)
  }

  @Test
  fun theNextEpisodeFollowsOn() {
    put("Show S01E09.mkv", "Show S01E10.mkv")
    val files = files().openMine()
    files.start("Show S01E09.mkv")
    screen.positionMs = 600_000
    scope.testScheduler.advanceTimeBy(600)
    model.onEnded()
    scope.runCurrent()
    assertEquals("Show S01E10", model.playing.value!!.item.title)
  }

  @Test
  fun subtitlesBesideAFilmAndTracksInsideItCanBePicked() {
    put("Film.mkv", "Film.en.srt", "Film.de.srt", "Other.srt", "Subs/3_French.srt")
    val files = files().openMine()
    files.start("Film.mkv")
    val first = screen.loads.single()
    assertEquals(
        listOf("German · file", "English · file", "French · file"), first.part.subtitles.map { it.label })
    assertEquals(File(folder, "Film.de.srt").path, first.subtitleUrl)
    fun track(id: Long, type: Int, selected: Boolean = false) = MediaStream(id = id, streamType = type, codec = "x", selected = selected)
    val inside = listOf(track(1, MediaStream.AUDIO, true), track(2, MediaStream.AUDIO), track(11, MediaStream.SUBTITLE))
    model.onTracks(inside)
    assertEquals(1L, model.playing.value!!.plan!!.audio!!.id)
    assertEquals(4, model.playing.value!!.plan!!.part.subtitles.size)
    screen.positionMs = 50_000
    scope.testScheduler.advanceTimeBy(600)
    model.selectAudio(2)
    assertEquals(2L, screen.loads.last().audio!!.id)
    assertEquals(50_000L, screen.loads.last().startMs)
    // The reload reports the tracks again; the choice stays.
    model.onTracks(inside)
    assertEquals(2L, model.playing.value!!.plan!!.audio!!.id)
    model.selectSubtitle(0)
    assertNull(screen.loads.last().subtitleUrl)
    assertEquals(2L, screen.loads.last().audio!!.id)
    // Off stays off for the next one.
    files.start("Film.mkv")
    assertNull(screen.loads.last().subtitle)
  }

  @Test
  fun aServerIsSavedOnceItAnswers() {
    val files = files()
    files.open()
    files.add(ServerKind.Smb)
    assertTrue(files.typing)
    "smb://sam:oops@nas/Films".forEach { files.type("$it") }
    files.pick(ServerField.User)
    files.type("samx")
    files.erase()
    files.nextField()
    files.type("s3cret!")
    nas = Nas(emptyMap(), "NAS didn't accept that name and password.")
    files.saveForm()
    scope.runCurrent()
    assertEquals("NAS didn't accept that name and password.", files.state.value.form!!.error)
    assertNull(store.map["file_servers"])
    nas = Nas(mapOf("" to listOf(Entry("Film.mkv", "Film.mkv", false, 5))))
    files.saveForm()
    scope.runCurrent()
    val saved = files.state.value.servers.single()
    assertEquals("smb://nas/Films", saved.address)
    assertEquals("sam" to "s3cret!", saved.user to saved.password)
    assertEquals(listOf("Film.mkv"), files.state.value.rows.map { it.entry.name })
    assertEquals(listOf(saved), files().state.value.servers)
    // The players get an address on this device with no sign-in in it.
    files.start("Film.mkv")
    val url = screen.loads.last().url
    assertTrue(url, url.startsWith("http://127.0.0.1:"))
    assertFalse("s3cret" in url || "sam" in url || "nas" in url)
    files.remove(saved)
    assertNull(store.map["file_servers"])
    files.close()
  }

  @Test
  fun aLookRoundOffersWhatIsNotSaved() {
    nas = Nas(mapOf("" to emptyList()))
    val files = files()
    files.open()
    files.find()
    scope.runCurrent()
    assertEquals(listOf("TOWER", "TV"), files.state.value.found!!.map { it.name })
    // A media server needs no sign-in, so it is added and opened at once.
    files.add(files.state.value.found!!.last())
    scope.runCurrent()
    assertEquals(listOf("TV"), files.state.value.servers.map { it.title })
    assertEquals(listOf("TOWER"), files.state.value.found!!.map { it.name })
    files.home()
    files.add(files.state.value.found!!.single())
    assertEquals(ServerField.User, files.state.value.form!!.field)
  }

  @Test
  fun aGuestInARoomIsToldWhyNothingPlays() {
    put("a.mkv")
    val files = files().openMine()
    model.setRoomGuest(true)
    files.start("a.mkv")
    assertTrue(screen.loads.isEmpty())
    assertNotNull(files.state.value.error)
  }

  @Test
  fun aLostServerIsNotTakenForTheEndOfTheFilm() {
    nas = Nas(mapOf("" to listOf(Entry("Film.mkv", "Film.mkv", false, 5))))
    val files = files()
    files.open()
    files.add(ServerKind.Ftp)
    files.type("box")
    files.saveForm()
    scope.runCurrent()
    files.start("Film.mkv")
    scope.testScheduler.advanceTimeBy(600)
    // The player asks for the file and gets nothing, which it may take for a very short film.
    java.net.URL(screen.loads.last().url).openConnection().runCatching { getInputStream() }
    model.onEnded()
    assertEquals("Not now.", model.playing.value!!.error)
    files.close()
  }

  @Test
  fun photosAreShownOneAfterAnother() {
    put("a.jpg", "b.HEIC", "clip.mp4", "c.png", "notes.txt")
    val files = files().openMine()
    assertEquals(listOf("a.jpg", "b.HEIC", "c.png", "clip.mp4"), files.state.value.rows.map { it.entry.name })
    files.start("b.HEIC")
    assertEquals(File(folder, "b.HEIC").path, screen.loads.last().url)
    assertTrue(model.playing.value!!.isPhoto)
    assertEquals(1, model.photos.place.value.index)
    assertEquals(3, model.photos.place.value.count)
    // The skip keys and buttons go to the next, never to a video, and stop at the end.
    model.seekBy(30_000)
    scope.runCurrent()
    model.seekBy(30_000)
    scope.runCurrent()
    assertEquals(listOf("b", "c"), screen.loads.map { it.item.title })
    model.seekBy(-10_000)
    scope.runCurrent()
    assertEquals("b", model.playing.value!!.item.title)
    model.closePlayer()
    scope.runCurrent()
    assertNull(model.playing.value)
    // A video's next one is never a photo.
    files.start("clip.mp4")
    assertNull(model.playing.value!!.next)
    assertFalse(model.playing.value!!.isPhoto)
  }

  @Test
  fun aSlideshowGoesOnByItselfAndRoundAgain() {
    put("a.jpg", "b.jpg")
    files().openMine().start("a.jpg")
    model.onBuffering(false)
    model.photos.setSeconds(3)
    model.togglePlaying()
    assertTrue(model.photos.place.value.slideshow)
    fun wait(ms: Long) {
      scope.testScheduler.advanceTimeBy(ms)
      scope.runCurrent()
    }
    wait(3_100)
    assertEquals("b", model.playing.value!!.item.title)
    // One that is slow to arrive is still seen for its whole time.
    wait(10_000)
    assertEquals("b", model.playing.value!!.item.title)
    model.onBuffering(false)
    wait(3_200)
    assertEquals("a", model.playing.value!!.item.title)
    // The headset is taken off.
    model.setPlaying(false)
    model.onBuffering(false)
    wait(20_000)
    assertEquals("a", model.playing.value!!.item.title)
    assertEquals("3", store.map["slideshow_seconds"])
  }

  @Test
  fun aBrokenPhotoSaysSoAndTheNextStillShows() {
    put("a.jpg", "b.jpg")
    files().openMine().start("a.jpg")
    model.onPlayerError("whatever")
    assertTrue(model.playing.value!!.error!!.startsWith("This photo couldn't be shown."))
    model.photos.step(1)
    scope.runCurrent()
    assertNull(model.playing.value!!.error)
    assertEquals("b", screen.loads.last().item.title)
  }

  @Test
  fun filmPostersAreNotPhotos() {
    put("Heat.mkv", "Heat-poster.jpg", "poster.jpg", "fanart2.jpg", "season01-poster.jpg", "Beach.jpg", "Heat-wave.jpg", "p/poster.jpg")
    val files = files().openMine()
    assertEquals(listOf("p", "Beach.jpg", "Heat-wave.jpg", "Heat.mkv"), files.state.value.rows.map { it.entry.name })
    files.openFolder(files.video("p"))
    scope.runCurrent()
    assertEquals(listOf("poster.jpg"), files.state.value.rows.map { it.entry.name })
  }

  @Test
  fun aPhotoOnAShareIsHandedToThePlayerAndTheNextReplacesIt() {
    val bytes = ByteArray(300_000) { (it * 7).toByte() }
    nas =
        object : FileSource {
          override fun list(path: String) = listOf("x.jpg", "y.jpg").map { Entry(it, it, false, bytes.size.toLong()) }

          override fun open(path: String) =
              object : OpenFile {
                override val size = bytes.size.toLong()

                override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                  if (position >= size) return -1
                  val n = minOf(length.toLong(), size - position).toInt()
                  bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
                  return n
                }

                override fun close() {}
              }
        }
    val files = files()
    files.open()
    files.add(ServerKind.Smb)
    "smb://nas/Photos".forEach { files.type("$it") }
    files.saveForm()
    scope.runCurrent()
    files.start("x.jpg")
    val first = screen.loads.last().url
    assertTrue(first, first.startsWith("http://127.0.0.1:"))
    assertTrue(bytes.contentEquals(java.net.URI(first).toURL().readBytes()))
    model.photos.step(1)
    scope.runCurrent()
    assertTrue(bytes.contentEquals(java.net.URI(screen.loads.last().url).toURL().readBytes()))
    assertTrue(runCatching { java.net.URI(first).toURL().readBytes() }.isFailure)
    model.closePlayer()
    assertTrue(runCatching { java.net.URI(screen.loads.last().url).toURL().readBytes() }.isFailure)
    files.close()
  }

  @Test
  fun `clearing history forgets places but not servers, and incognito leaves none`() {
    put("a.wmv", "b.mp4")
    val files = files().openMine()
    files.start("a.wmv")
    screen.positionMs = 120_000
    scope.testScheduler.advanceTimeBy(600)
    model.closePlayer()
    scope.runCurrent()
    assertEquals(120_000L, files.state.value.rows.first().positionMs)
    assertNotNull(store.get("file_places"))
    store.set("file_servers", "kept")

    // Incognito goes on from the place there was, and leaves it as it was.
    model.setIncognito(true)
    files.start("a.wmv")
    assertEquals(120_000L, screen.loads.last().startMs)
    screen.positionMs = 300_000
    scope.testScheduler.advanceTimeBy(600)
    model.setIncognito(false)
    model.closePlayer()
    scope.runCurrent()
    assertEquals(120_000L, files.state.value.rows.first().positionMs)
    model.setIncognito(true)
    files.start("b.mp4")
    screen.positionMs = 300_000
    scope.testScheduler.advanceTimeBy(600)
    model.closePlayer()
    scope.runCurrent()
    assertEquals(0L, files.state.value.rows.last().positionMs)
    model.setIncognito(false)

    model.clearHistory()
    scope.runCurrent()
    assertEquals(0L, files.state.value.rows.first().positionMs)
    assertNull(store.get("file_places"))
    assertEquals("kept", store.get("file_servers"))
  }

  @Test
  fun `mpv's track list becomes sounds and subtitles`() {
    val list = """[{"id":1,"type":"video","codec":"wmv2"},{"id":1,"type":"audio","codec":"wmav2","selected":true,"demux-channel-count":2},
        {"id":1,"type":"sub","codec":"subrip","external":true}]"""
    val tracks = app.stormlight.files.MpvTracks.read(list)
    assertEquals(listOf("1. Track (WMAV2 stereo)"), tracks.map { it.displayTitle })
    assertTrue(tracks.single().selected)
    assertTrue(app.stormlight.files.MpvTracks.hasPicture(list))
    assertFalse(app.stormlight.files.MpvTracks.hasPicture(null))
  }
}
