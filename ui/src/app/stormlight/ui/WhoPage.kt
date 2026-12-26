package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.stormlight.AppModel
import app.stormlight.Route
import app.stormlight.plex.HomeUser

/** "Who's watching?": everyone in the Plex Home, then the PIN of the one picked, if they have one. */
@Composable
internal fun WhoPage(route: Route.Who, model: AppModel, onFiles: (() -> Unit)?) {
  val asking = route.asking
  if (asking != null) PinPage(asking, route, model) else PeoplePage(route, model, onFiles)
}

/** In the middle where it fits, and scrolling where it doesn't. */
@Composable
private fun Middle(content: @Composable () -> Unit) =
    BoxWithConstraints(Modifier.fillMaxSize()) {
      Column(
          Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp),
          verticalArrangement = Arrangement.Center,
          horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        content()
      }
    }

@Composable
private fun PeoplePage(route: Route.Who, model: AppModel, onFiles: (() -> Unit)?) = Middle {
  val home by model.home.collectAsState()
  val narrow = LocalNarrow.current
  Label("Who's watching?", size = if (LocalCompact.current) 26 else 34, weight = FontWeight.SemiBold)
  Spacer(Modifier.height(16.dp))
  route.error?.let {
    Label(it, Modifier.widthIn(max = 620.dp), color = Palette.Alert, lines = 3)
    Spacer(Modifier.height(16.dp))
  }
  route.people.chunked(if (narrow) 2 else 5).forEach { row ->
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      row.forEach { user ->
        // (shown as watching only while they are: at the start, nobody is yet)
        Person(user, now = route.canLeave && user.key == home.watching?.key, enabled = !route.busy) { model.chooseUser(user) }
      }
    }
    Spacer(Modifier.height(12.dp))
  }
  if (route.busy) CircularProgressIndicator(Modifier.padding(8.dp).size(36.dp))
  if (route.people.isNotEmpty()) {
    Spacer(Modifier.height(4.dp))
    AskChoice(route.ask, enabled = !route.busy) { model.askOnPage(it) }
  }
  Spacer(Modifier.height(12.dp))
  val ways: @Composable () -> Unit = {
    if (route.canLeave) Pill("Back", icon = Icons.AutoMirrored.Filled.ArrowBack) { model.leaveWho() }
    if (!route.busy && (route.error != null || route.people.isEmpty())) Pill("Try again") { model.whoIsWatching() }
    if (!route.canLeave) {
      if (onFiles != null) Pill("Play my own files, without Plex") { onFiles() }
      Pill("Sign out") { model.signOut() }
    }
  }
  if (narrow) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) { ways() }
  } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { ways() }
}

/** What StormLight does the next times it opens: carries on as the same person, or asks. */
@Composable
internal fun AskChoice(ask: Boolean, enabled: Boolean = true, onPick: (Boolean) -> Unit) {
  val choices: @Composable () -> Unit = {
    Pill("Always use this user", icon = if (ask) null else Icons.Default.Check, selected = !ask, enabled = enabled) { onPick(false) }
    Pill("Always ask", icon = if (ask) Icons.Default.Check else null, selected = ask, enabled = enabled) { onPick(true) }
  }
  if (LocalNarrow.current) Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) { choices() }
  else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { choices() }
}

@Composable
private fun Person(user: HomeUser, now: Boolean, enabled: Boolean, onClick: () -> Unit) {
  // Large enough to read and point at from a seat, where there is room.
  val roomy = !LocalCompact.current && !LocalNarrow.current
  Column(
      Modifier.width(if (roomy) 190.dp else 140.dp)
          .alpha(if (enabled) 1f else 0.5f)
          .clip(CardShape)
          .background(Palette.Raised)
          .clickable(enabled = enabled, onClick = onClick)
          .padding(horizontal = 8.dp, vertical = 14.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box {
      Face(user, if (roomy) 128.dp else 88.dp, now)
      if (user.admin) {
        Box(
            Modifier.align(Alignment.BottomEnd).size(28.dp).clip(CircleShape).background(Palette.Background),
            contentAlignment = Alignment.Center,
        ) {
          Icon(Crown, "Owner", Modifier.size(18.dp), tint = Palette.Bulb)
        }
      }
    }
    Spacer(Modifier.height(10.dp))
    Label(user.name, size = if (roomy) 21 else 17, weight = FontWeight.Medium)
    Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically) {
      if (user.hasPin && !now) Icon(Icons.Default.Lock, null, Modifier.padding(end = 4.dp).size(14.dp), tint = Palette.Muted)
      Label(
          if (now) "Watching now" else if (user.restricted) "Managed Account" else if (user.hasPin) "PIN" else "",
          size = if (roomy) 15 else 12, color = if (now) Palette.Bulb else Palette.Muted)
    }
  }
}

/** Their picture from Plex, over their initial, which shows until it comes and when there is none. */
@Composable
private fun Face(user: HomeUser, size: Dp, now: Boolean = false) {
  Box(
      Modifier.size(size)
          .clip(CircleShape)
          .background(Palette.Raised2)
          .then(if (now) Modifier.border(3.dp, Palette.Bulb, CircleShape) else Modifier),
      contentAlignment = Alignment.Center,
  ) {
    Label(user.name.take(1).uppercase(), size = (size.value * 0.42f).toInt(), weight = FontWeight.Bold, color = Palette.Muted)
    if (user.thumb.startsWith("http")) {
      LocalPoster.current(user.thumb, Modifier.padding(if (now) 3.dp else 0.dp).fillMaxSize().clip(CircleShape))
    }
  }
}

@Composable
private fun PinPage(user: HomeUser, route: Route.Who, model: AppModel) = Middle {
  val who: @Composable () -> Unit = {
    Column(Modifier.width(300.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      if (!LocalNarrow.current) {
        Face(user, 80.dp)
        Spacer(Modifier.height(12.dp))
      }
      Label("PIN for ${user.name}", size = 26, weight = FontWeight.SemiBold)
      Spacer(Modifier.height(18.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(AppModel.PIN_LENGTH) { at ->
          Box(
              Modifier.size(20.dp)
                  .clip(CircleShape)
                  .background(if (at < route.digits) Palette.Bulb else Color.Transparent)
                  .border(2.dp, if (at < route.digits) Palette.Bulb else Palette.Muted, CircleShape))
        }
      }
      // (room kept for what is said here, so the keys don't move under the pointer)
      Box(Modifier.heightIn(min = 72.dp).padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        val error = route.error
        if (route.busy) CircularProgressIndicator(Modifier.size(32.dp))
        else if (error != null) Label(error, color = Palette.Alert, lines = 3)
      }
      Pill("Back", icon = Icons.AutoMirrored.Filled.ArrowBack) { model.leaveWho() }
    }
  }
  val keys: @Composable () -> Unit = {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      for (row in listOf("123", "456", "789")) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          for (digit in row) PinKey(!route.busy, { model.typePin("$digit") }) { Label("$digit", size = 28, weight = FontWeight.Medium) }
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.width(KEY_WIDTH))
        PinKey(!route.busy, { model.typePin("0") }) { Label("0", size = 28, weight = FontWeight.Medium) }
        PinKey(!route.busy && route.digits > 0, { model.erasePin() }) {
          Icon(Icons.AutoMirrored.Filled.Backspace, "Delete", Modifier.size(26.dp), tint = Palette.Text)
        }
      }
    }
  }
  if (LocalNarrow.current) {
    who()
    Spacer(Modifier.height(20.dp))
    keys()
  } else {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(40.dp)) {
      who()
      keys()
    }
  }
}

/** Plex's sign for the Home's owner. */
private val Crown =
    ImageVector.Builder("Crown", 24.dp, 24.dp, 24f, 24f)
        .addPath(PathParser().parsePathString("M5 16L3 6l5.5 4L12 4l3.500 6L21 6l-2 10zM5 18h14v2H5z").toNodes(), fill = SolidColor(Color.Black))
        .build()

private val KEY_WIDTH = 92.dp

@Composable
private fun PinKey(enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
  Box(
      Modifier.size(KEY_WIDTH, 68.dp)
          .alpha(if (enabled) 1f else 0.4f)
          .clip(CardShape)
          .background(Palette.Raised2)
          .clickable(enabled = enabled, onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    content()
  }
}
