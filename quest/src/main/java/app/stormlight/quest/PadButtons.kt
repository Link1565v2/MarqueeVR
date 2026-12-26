package app.stormlight.quest

import android.util.Log
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Vector2
import com.meta.spatial.runtime.ButtonBits
import com.meta.spatial.runtime.HitInfo
import com.meta.spatial.runtime.InputListener
import com.meta.spatial.runtime.PanelInputListener
import com.meta.spatial.runtime.PanelSceneObject
import com.meta.spatial.runtime.SceneObject
import com.meta.spatial.toolkit.Controller
import com.meta.spatial.toolkit.ControllerType

/** Puts the viewer's own choice of buttons ([PadMap]) in place of the headset's. */
object PadButtons {
  /** The bits of the buttons in [PadButton]'s order, for the left hand and the right. */
  private val BITS =
      listOf(
          intArrayOf(
              ButtonBits.ButtonTriggerL, ButtonBits.ButtonSqueezeL, ButtonBits.ButtonX, ButtonBits.ButtonY,
              ButtonBits.ButtonThumbLClick),
          intArrayOf(
              ButtonBits.ButtonTriggerR, ButtonBits.ButtonSqueezeR, ButtonBits.ButtonA, ButtonBits.ButtonB,
              ButtonBits.ButtonThumbRClick),
      )
  private val ALL = BITS.sumOf { it.sum() }
  private val UP_DOWN =
      listOf(ButtonBits.ButtonThumbLU to ButtonBits.ButtonThumbRU, ButtonBits.ButtonThumbLD to ButtonBits.ButtonThumbRD)
  private val UP_DOWN_BITS = UP_DOWN.sumOf { it.first + it.second }

  /** The [PadAction.bit]s a controller's [buttons] ask for. */
  fun actions(pads: PadMap, buttons: Int): Int {
    var out = 0
    for (hand in 0..1) {
      var held = 0
      for (button in PadButton.entries) if (buttons and BITS[hand][button.ordinal] != 0) held = held or button.bit
      out = out or pads.actions(hand, held)
    }
    return out
  }

  /**
   * A controller's [buttons] as they would be if the usual ones had been used for the same things:
   * the trigger to select, the grip to grab, A for the player bar and B to go back.
   */
  fun usual(pads: PadMap, buttons: Int): Int {
    var out = buttons and ALL.inv()
    for (hand in 0..1) for (button in PadButton.entries) {
      if (buttons and BITS[hand][button.ordinal] == 0) continue
      val same = PadMap.DEFAULT.indexOf(pads.action(hand, button))
      if (same >= 0 && PadMap.DEFAULT[same] != PadAction.Nothing) out = out or BITS[hand][same]
    }
    if (pads.swapSticks) {
      out = out and UP_DOWN_BITS.inv()
      for ((left, right) in UP_DOWN) {
        if (buttons and left != 0) out = out or right
        if (buttons and right != 0) out = out or left
      }
    }
    return out
  }

  /**
   * Makes [panel] click with the buttons that select in [pads], where the SDK has a fixed set. A
   * bare hand's pinch is left as it is. The button that brings up the player bar clicks as well,
   * as it has nothing else to do while a panel shows.
   */
  fun follow(panel: PanelSceneObject, pads: () -> PadMap) {
    runCatching {
          val field = SceneObject::class.java.getDeclaredField("inputListeners").apply { isAccessible = true }
          @Suppress("UNCHECKED_CAST") val listeners = field.get(panel) as HashMap<Long, InputListener>
          for (entry in listeners.entries) {
            (entry.value as? PanelInputListener)?.let { entry.setValue(Clicks(it, pads)) }
          }
        }
        .onFailure { Log.w("StormLightInput", "panels keep the SDK's own click buttons", it) }
  }

  private class Clicks(private val panel: PanelInputListener, private val pads: () -> PadMap) : InputListener {
    private fun bits(source: Entity, buttons: Int): Int {
      if (source.tryGetComponent<Controller>()?.type == ControllerType.HAND) return buttons
      val clicks = actions(pads(), buttons) and (PadAction.Select.bit or PadAction.ShowBar.bit) != 0
      return (buttons and ALL.inv()) or if (clicks) ButtonBits.ButtonTriggerR else 0
    }

    override fun onInput(
        receiver: SceneObject, hitInfo: HitInfo, sourceOfInput: Entity, changed: Int, clicked: Int, downTime: Long,
    ) = panel.onInput(receiver, hitInfo, sourceOfInput, bits(sourceOfInput, changed), bits(sourceOfInput, clicked), downTime)

    override fun onPointerEvent(
        receiver: SceneObject, hitInfo: HitInfo, type: Int, sourceOfInput: Entity, scrollInfo: Vector2, semanticType: Int,
    ) = panel.onPointerEvent(receiver, hitInfo, type, sourceOfInput, scrollInfo, semanticType)

    override fun stopInput(receiver: SceneObject, sourceOfInput: Entity, downTime: Long) =
        panel.stopInput(receiver, sourceOfInput, downTime)
  }
}
