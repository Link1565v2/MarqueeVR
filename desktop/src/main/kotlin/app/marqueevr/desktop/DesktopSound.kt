package app.marqueevr.desktop

import app.marqueevr.SoundDevices
import app.marqueevr.SoundState
import app.marqueevr.Store
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Mixer
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The PC's speakers and microphones. Automatic means the headset's own while one is in use (found
 * by its name), otherwise Windows' default. A picked device is used whenever it's plugged in.
 * Devices are looked for again every few seconds, so a headset switched on later is found.
 */
class DesktopSound(private val store: Store, private val player: MpvPlayer, private val voice: DesktopVoice) : SoundDevices {
  private val _state =
      MutableStateFlow(SoundState(speaker = store.get(KEY_SPEAKER), microphone = store.get(KEY_MICROPHONE)))
  override val state: StateFlow<SoundState> = _state.asStateFlow()
  private var playerDevice: String? = "unset"

  init {
    thread(name = "sound devices", isDaemon = true) {
      while (true) {
        runCatching { refresh() }
        Thread.sleep(5000)
      }
    }
  }

  /** Whether a headset is in use. */
  var headset: Boolean = false
    set(value) {
      field = value
      thread(isDaemon = true) { refresh() }
    }

  override fun setSpeaker(name: String?) {
    store.set(KEY_SPEAKER, name)
    _state.value = _state.value.copy(speaker = name)
    refresh()
  }

  override fun setMicrophone(name: String?) {
    store.set(KEY_MICROPHONE, name)
    _state.value = _state.value.copy(microphone = name)
    refresh()
  }

  @Synchronized
  override fun refresh() {
    val mixers = AudioSystem.getMixerInfo().filter { it.description.startsWith("Direct Audio Device") }
    val speakers = mixers.filter { it.description.endsWith("Playback") && it.name != "Primary Sound Driver" }.map(Mixer.Info::getName)
    val microphones = mixers.filter { it.description.endsWith("Capture") && it.name != "Primary Sound Capture Driver" }.map(Mixer.Info::getName)
    val was = _state.value
    val speakerNow = was.speaker?.takeIf { it in speakers } ?: speakers.takeIf { headset }?.firstOrNull(::isHeadset)
    val microphoneNow = was.microphone?.takeIf { it in microphones } ?: microphones.takeIf { headset }?.firstOrNull(::isHeadset)
    _state.value = was.copy(speakers = speakers, microphones = microphones, speakerNow = speakerNow, microphoneNow = microphoneNow, headset = headset)
    if (speakerNow != playerDevice) {
      playerDevice = speakerNow
      player.setAudioDevice(speakerNow)
    }
    voice.devices(speakerNow, microphoneNow)
  }

  companion object {
    private const val KEY_SPEAKER = "speaker"
    private const val KEY_MICROPHONE = "microphone"

    /** Names the headsets' own sound devices go by. */
    private val HEADSET =
        Regex(
            "index|valve|oculus|quest|\\bmeta\\b|rift|virtual desktop|vive|htc|pico|reverb|mixed reality|\\bhmd\\b|varjo|pimax|bigscreen|steam ?link|alvr|vr ",
            RegexOption.IGNORE_CASE,
        )

    fun isHeadset(name: String) = HEADSET.containsMatchIn(name)
  }
}
