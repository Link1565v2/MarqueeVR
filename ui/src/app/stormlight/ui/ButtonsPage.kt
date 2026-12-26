package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap

@Composable
private fun Page(title: String, content: @Composable ColumnScope.() -> Unit) =
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp).widthIn(max = 680.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Label(title, size = 30, weight = FontWeight.Bold)
      content()
    }

/** When the player bar puts itself away. */
@Composable
internal fun PlayerBarPage(model: AppModel) =
    Page("Player bar") {
      Label("During a film, the player bar and any settings open on it go away once you leave them alone for a while. The bar stays while the film is paused.",
          size = 15, color = Palette.Muted, lines = 3)
      BarHideChoices(model)
    }

/** What each button of the controllers does, for each hand. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ButtonsPage(model: AppModel) =
    Page("Controller buttons") {
      val pads by model.pads.collectAsState()
      var picking by remember { mutableStateOf<Pair<Int, PadButton>?>(null) }
      Label("Press one to change it. One button always selects.", size = 15, color = Palette.Muted, lines = 2)
      Label("Bare hands: pinch to select, or with the middle finger for the player bar. To turn, pinch at nothing " +
          "and pull sideways, or swipe your thumb left or right along your index finger. Hold a middle-finger pinch " +
          "for a second to lock your hands, and again to unlock them. Locked hands press nothing on the menus: they " +
          "only pick up and throw popcorn and tomatoes.", size = 15, color = Palette.Muted, lines = 4)
      HandLockChoice(model)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f))
        for (hand in listOf("Left hand", "Right hand")) Label(hand, Modifier.weight(1f), size = 14, color = Palette.Muted)
      }
      for (button in PadButton.entries) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Label(button.label, Modifier.weight(1f), size = 16, lines = 2)
          for (hand in 0..1) {
            val open = picking == hand to button
            Box(
                Modifier.weight(1f)
                    .clip(CardShape)
                    .background(if (open) Palette.Bulb else Palette.Raised2)
                    .clickable { picking = if (open) null else hand to button }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
              Label(pads.action(hand, button).label, color = if (open) Palette.OnBulb else Palette.Text)
            }
          }
        }
        val (hand, _) = picking?.takeIf { it.second == button } ?: continue
        if (!pads.canChange(hand, button)) {
          Label("This is the only button that selects. Set another one to Select first.", size = 15, color = Palette.Bulb, lines = 2)
        } else {
          FlowRow(
              Modifier.fillMaxWidth().clip(CardShape).background(Palette.Raised).padding(12.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            for (action in PadAction.entries) {
              Pill(action.label, selected = action == pads.action(hand, button)) {
                model.setPads(pads.with(hand, button, action))
                picking = null
              }
            }
          }
        }
      }
      Choices("Stick up and down", listOf(false, true), pads.swapSticks,
          { if (it) "Left raises, right tilts" else "Left tilts, right raises" }) {
        model.setPads(pads.copy(swapSticks = it))
      }
      if (pads != PadMap()) Pill("Reset buttons") { model.setPads(PadMap()); picking = null }
    }
