package app.stormlight

import kotlinx.coroutines.flow.StateFlow

/** The speakers and microphones to pick from, on a platform that has a choice (the PC). */
data class SoundState(
    val speakers: List<String> = emptyList(),
    val microphones: List<String> = emptyList(),
    /** The speaker picked, or null for automatic. */
    val speaker: String? = null,
    /** The microphone picked, or null for automatic. */
    val microphone: String? = null,
    /** The speaker in use now, or null for [systemDefault]. */
    val speakerNow: String? = null,
    /** The microphone in use now, or null for [systemDefault]. */
    val microphoneNow: String? = null,
    /** Whether a headset is in use, so that automatic means its own speaker and microphone. */
    val headset: Boolean = false,
    /** What the system uses when nothing is picked, in a word or two. */
    val systemDefault: String = "Windows' default",
)

interface SoundDevices {
  val state: StateFlow<SoundState>

  /** Picks a speaker by name, or null for automatic. */
  fun setSpeaker(name: String?)

  /** Picks a microphone by name, or null for automatic. */
  fun setMicrophone(name: String?)

  /** Looks again for plugged in and unplugged devices. */
  fun refresh()
}
