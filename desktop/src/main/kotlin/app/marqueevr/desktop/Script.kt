package app.marqueevr.desktop

import app.marqueevr.cinema.Hand
import app.marqueevr.cinema.CinemaSettings
import app.marqueevr.cinema.Environment
import app.marqueevr.cinema.Seat
import java.io.File
import org.joml.Vector3f

/**
 * Drives the window from a text file, one step per line, so the app can be tested without a person
 * or a headset. Steps: wait, click, type, key, scroll, look, walk, place, seat, chair, curve, shot, status, quit.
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
      "status" -> println("status: ${window.status()}")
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
      "room" -> println("room: ${window.room()}")
      "quit" -> window.close()
      else -> println("Unknown step: $line")
    }
  }

  private fun cinema(change: CinemaSettings.() -> CinemaSettings) =
      window.change { it.setCinema(change(it.cinema.value)) }
}

/** Script help: finds an adapter's system name by its address. */
private object RoomAddressAdapters {
  fun byAddress(address: String) =
      app.marqueevr.party.RoomAddress.adapters().find { it.address == address }?.name ?: address
}
