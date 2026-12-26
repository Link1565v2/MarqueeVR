package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.BrowseState

/** Ticks which of the server's film and TV libraries show in the menu, home rows and search. */
@Composable
internal fun LibrariesPage(state: BrowseState, model: AppModel) {
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp, 28.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Label("Libraries", size = 30, weight = FontWeight.Bold)
    Label(
        "Choose which libraries on ${state.serverName} show here. Hidden ones stay out of Home and " +
            "Search too. Photo libraries show photos, albums and videos; music libraries aren't listed.",
        Modifier.padding(bottom = 12.dp).widthIn(max = 620.dp),
        size = 15,
        color = Palette.Muted,
        lines = 4,
    )
    val shown = state.sections.map { it.key }.toSet()
    state.allSections.forEach { section ->
      val on = section.key in shown
      // The last one shown can't be hidden, or there'd be nothing to browse.
      val locked = on && shown.size == 1
      Row(
          Modifier.widthIn(max = 620.dp)
              .fillMaxWidth()
              .clip(CardShape)
              .background(Palette.Raised)
              .clickable(enabled = !locked) { model.showLibrary(section.key, !on) }
              .heightIn(min = 56.dp)
              .padding(horizontal = 16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Icon(
            if (on) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
            null,
            Modifier.size(26.dp),
            tint = if (on) Palette.Bulb else Palette.Muted,
        )
        Icon(
            libraryIcon(section.type),
            null,
            Modifier.size(22.dp),
            tint = Palette.Muted,
        )
        Label(section.title, Modifier.weight(1f), size = 17, weight = FontWeight.Medium)
        Label(
            when {
              locked -> "Keep at least one"
              section.type == "show" -> "TV"
              section.type == "photo" -> "Photos"
              else -> "Films"
            },
            size = 14,
            color = Palette.Muted,
        )
      }
    }
  }
}

internal fun libraryIcon(type: String): ImageVector =
    when (type) {
      "show" -> Icons.Default.Tv
      "photo" -> Icons.Default.PhotoLibrary
      else -> Icons.Default.Movie
    }
