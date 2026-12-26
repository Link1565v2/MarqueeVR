package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.Nightlife
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Weekend
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.cinema.Environment

/**
 * Where to watch: every place this device offers as a tile, the current one marked. A page of its own beside the
 * sidebar, so choosing a place never takes the room of the libraries. Picking one goes back to the page before.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CinemaPage(model: AppModel, environments: List<Environment>, onPick: () -> Unit) {
  val cinema by model.cinema.collectAsState()
  val narrow = LocalNarrow.current
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Label("Cinema", size = 30, weight = FontWeight.Bold)
    Label("Choose where to watch", Modifier.padding(bottom = 8.dp), color = Palette.Muted)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        maxItemsInEachRow = if (narrow) 2 else 3,
    ) {
      environments.forEach { environment ->
        val selected = environment == cinema.environment
        Column(
            Modifier.weight(1f)
                .clip(CardShape)
                .background(Palette.Raised2)
                .border(2.dp, if (selected) Palette.Bulb else Color.Transparent, CardShape)
                .clickable {
                  if (!selected) model.setCinema(cinema.copy(environment = environment))
                  onPick()
                }
                .heightIn(min = 136.dp)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                environment.icon,
                null,
                Modifier.size(26.dp),
                tint = if (selected) Palette.Bulb else Palette.Text,
            )
            Spacer(Modifier.weight(1f))
            if (selected) {
              Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Palette.Bulb)
              Label("Now", Modifier.padding(start = 4.dp), size = 14, color = Palette.Bulb, weight = FontWeight.Medium)
            }
          }
          Label(
              environment.label,
              size = 19,
              color = if (selected) Palette.Bulb else Palette.Text,
              weight = FontWeight.SemiBold,
          )
          Label(environment.about, size = 14, color = Palette.Muted, lines = 2)
        }
      }
      // Keeps a last, shorter row's tiles the width of the others.
      val columns = if (narrow) 2 else 3
      repeat((columns - environments.size % columns) % columns) { Spacer(Modifier.weight(1f)) }
    }
  }
}

private val Environment.icon
  get() =
      when (this) {
        Environment.Lounge -> Icons.Default.Weekend
        Environment.DriveIn -> Icons.Default.DirectionsCar
        Environment.Club -> Icons.Default.Nightlife
        Environment.Rooftop -> Icons.Default.LocationCity
        Environment.LivingRoom -> Icons.Default.Tv
        Environment.Starlight -> Icons.Default.NightsStay
        Environment.Void -> Icons.Default.DarkMode
        Environment.Room -> Icons.Default.Visibility
        else -> Icons.Default.Theaters
      }

private val Environment.about
  get() =
      when (this) {
        Environment.Theatre -> "A cinema hall with rows of seats"
        Environment.Palace -> "A grand old picture palace"
        Environment.Giant -> "A hall with a screen that fills your view"
        Environment.Lounge -> "A private screening room with recliners"
        Environment.DriveIn -> "Outdoors among the cars, at night"
        Environment.Club -> "Standing room at a small gig, by the stage"
        Environment.Rooftop -> "Sofas and deckchairs high above the city lights"
        Environment.LivingRoom -> "At home on the couch, with a 100-inch TV"
        Environment.Starlight -> "A screen under the night sky"
        Environment.Void -> "Just the screen, in the dark"
        Environment.Room -> "The screen in your own room"
      }
