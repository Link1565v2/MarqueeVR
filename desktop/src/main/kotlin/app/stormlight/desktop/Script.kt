package app.stormlight.desktop

import app.stormlight.cinema.Hand
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Seat
import app.stormlight.stormamp.Music
import app.stormlight.stormamp.MusicPage
import java.io.File
import org.joml.Vector3f

/**
 * Drives the window from a text file, one step per line, so the app can be tested without a person
 * or a headset. Steps: wait, click, type, key, scroll, look, walk, place, seat, chair, curve, window, shot, status, menu, who, quit.
 */
class Script(file: File, private val window: MainWindow) {
  private val steps = ArrayDeque(file.readLines().filter { it.isNotBlank() })
  private var until = 0L
  private var release = false

  fun step() {
    val now = System.nanoTime()
    if (now < until) return
    until = now + 150_000_000
    if (release) {
      window.scriptDown = false
      release = false
      return
    }
    val line = steps.removeFirstOrNull() ?: return
    val rest = line.substringAfter(' ', "")
    val numbers = rest.split(' ').mapNotNull(String::toFloatOrNull)
    when (line.substringBefore(' ')) {
      "wait" -> until = now + (numbers[0] * 1e9).toLong()
      "click" -> {
        window.scriptMouse = numbers[0] to numbers[1]
        steps.addFirst("press")
      }
      "press" -> {
        window.scriptDown = true
        release = true
      }
      "bar" -> window.scriptHandle = numbers[0].toInt()
      "mouse" -> window.scriptMouse = numbers[0] to numbers[1]
      "hold" -> window.scriptDown = true
      "letgo" -> window.scriptDown = false
      "type" -> rest.forEach { window.typed("$it") }
      "key" -> window.key(numbers[0].toInt())
      "scroll" -> window.scrollBy(numbers[0])
      "look" -> window.look(numbers[0], numbers[1])
      "walk" -> window.scriptStep = Vector3f(numbers[0], numbers[1], numbers[2])
      "place" -> cinema { copy(environment = Environment.valueOf(rest)) }
      "seat" -> cinema { copy(seat = Seat.valueOf(rest), chair = -1) }
      "chair" -> cinema { copy(chair = rest.toInt()) }
      "hand" -> window.scriptHands = listOf(Hand(0, window.nearEye(numbers[0], numbers[1], numbers[2]), numbers[3] > 0))
      "fling" -> window.scriptFling = window.nearEye(numbers[0], numbers[1], numbers[2]) to now
      "size" -> cinema { copy(screenScale = numbers[0]) }
      "drag" -> {
        window.scriptMouse = numbers[0] to numbers[1]
        window.scriptDrag = true
      }
      "front" -> cinema { copy(yaw = 0f, pitch = 0f) }
      "drop" -> window.scriptDrag = false
      "curve" -> cinema { copy(curve = numbers[0]) }
      "shot" -> window.screenshot(File(rest))
      "window" -> window.resizeWindow(numbers[0].toInt(), numbers[1].toInt())
      "status" -> println("status: ${window.status()}")
      "menu" -> println("menu: ${window.menu()}")
      "who" -> window.change { it.whoIsWatching() }
      "host" -> window.together { it.host() }
      "join" -> {
        // A code of @file reads it from a file another copy of the app saved.
        val given = rest.substringAfter(' ')
        val file = File(given.drop(1)).takeIf { given.startsWith("@") }
        if (file != null && !file.exists()) {
          steps.addFirst(line) // Not saved yet: try again shortly.
        } else {
          val code = file?.readText()?.trim() ?: given
          window.together { it.join(rest.substringBefore(' '), code) }
        }
      }
      "savecode" -> File(rest).writeText(window.roomCode())
      "film" -> window.change { model ->
        model.browse.value.hubs.flatMap { it.metadata }.filter { it.isPlayable }.getOrNull(numbers[0].toInt())
            ?.let { model.play(it, fromStart = true) }
      }
      "leave" -> window.together { it.leave() }
      "close" -> window.change { it.closePlayer() }
      "together" -> window.change { it.openTogether() }
      "forward" -> window.together { it.setForwarding(rest == "on") }
      "invite" -> window.together { it.invite(rest, true) }
      "accept" -> window.together { it.acceptInvite() }
      "adapter" -> window.together { t ->
        t.chooseAdapter(if (rest == "auto") "" else RoomAddressAdapters.byAddress(rest))
      }
      // StormAmp at one address, without looking round the network for it: the question, then "yes" to it.
      "stormamp" -> window.stormAmp {
        if (rest == "yes") it.connect()
        else {
          it.type(rest)
          it.tryTyped()
        }
      }
      "music" -> window.music { music(it, rest.substringBefore(' '), rest.substringAfter(' ', "")) }
      "room" -> println("room: ${window.room()}")
      "quit" -> window.close()
      else -> println("Unknown step: $line")
    }
  }

  private fun cinema(change: CinemaSettings.() -> CinemaSettings) =
      window.change { it.setCinema(change(it.cinema.value)) }

  /**
   * StormAmp's part of the menu, without clicking through it: "music artists", "music artist 3", "music album 0",
   * "music play 2", "music status" and so on. A number picks from the list the page shows, counted from 0.
   */
  private fun music(music: Music, what: String, rest: String) {
    val state = music.state.value
    val n = rest.toIntOrNull() ?: 0
    fun tab(page: MusicPage) {
      music.open()
      music.tab(page)
    }
    when (what) {
      "home" -> tab(MusicPage.Home)
      "artists" -> tab(MusicPage.Artists)
      "videos" -> tab(MusicPage.Videos)
      "books" -> tab(MusicPage.Books)
      "search" -> tab(MusicPage.Search)
      "artist" -> state.artists.getOrNull(n)?.let { music.go(MusicPage.ArtistOf(it.key, it.title)) }
      "playlist" -> state.playlists.getOrNull(n)?.let { music.go(MusicPage.PlaylistOf(it.id, it.title)) }
      "mix" -> state.mixes.getOrNull(n)?.let { music.go(MusicPage.MixOf(it.id, it.title)) }
      "album" ->
          state.artist?.sections?.firstOrNull { it.albums.isNotEmpty() }?.albums?.getOrNull(n)
              ?.let { music.go(MusicPage.AlbumOf(it.key, it.title)) }
      "book" -> state.books.getOrNull(n)?.let { music.go(MusicPage.BookOf(it.id, it.title)) }
      "play" ->
          when (state.page) {
            is MusicPage.AlbumOf -> state.album?.let { music.play(it.tracks, n, it.album.title) }
            is MusicPage.PlaylistOf -> state.playlist?.let { music.play(it.items, n, it.playlist.title) }
            is MusicPage.MixOf -> state.mix?.let { music.play(it.tracks, n, it.mix.title) }
            else -> println("music: nothing to play on ${state.page}")
          }
      "video" -> {
        // On an artist's page, that artist's; otherwise the list of them all, where StormAmp has one.
        val list = if (state.page is MusicPage.ArtistOf) state.artistVideos else state.videos ?: state.artistVideos
        list.getOrNull(n)?.let { music.playVideo(it, list) }
      }
      "playbook" -> state.book?.let(music::playBook)
      "toggle" -> music.toggle()
      "viz" -> music.setVisualiser(music.state.value.visualiser == app.stormlight.stormamp.Visualiser.Off)
      "menu" -> music.vizMenu()
      "hide" -> music.hideMenu()
      "big" -> window.change { it.showMenu(true) }
      "mback" -> music.vizMenuBack()
      "mpick" -> music.state.value.vizMenu?.rows?.getOrNull(n)?.let(music::vizPick)
      "mmore" -> music.state.value.vizMenu?.rows?.getOrNull(n)?.let(music::vizMore)
      "vnext" -> music.vizNext()
      "vprev" -> music.vizPrevious()
      "watch" -> music.watchVideo()
      "next" -> music.next()
      "stop" -> music.stop()
      "back" -> music.back()
      "type" -> music.type(rest)
      "status" -> {
        val now = state.now
        val song =
            now?.let {
              "title=${it.track.title} index=${it.index} playing=${it.playing} positionMs=${it.positionMs} video=${it.video?.title} viz=${state.visualiser} vizName=${state.vizName} " +
                  "durationMs=${it.durationMs} error=${it.error}"
            }
        println(
            "music: page=${state.page} loading=${state.loading} error=${state.error} mixes=${state.mixes.size} " +
                "playlists=${state.playlists.size} artists=${state.artists.size} now: $song")
      }
      else -> println("Unknown step: music $what $rest")
    }
  }
}

/** Script help: finds an adapter's system name by its address. */
private object RoomAddressAdapters {
  fun byAddress(address: String) =
      app.stormlight.party.RoomAddress.adapters().find { it.address == address }?.name ?: address
}
