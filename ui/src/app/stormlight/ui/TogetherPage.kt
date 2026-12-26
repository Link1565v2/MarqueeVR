package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stormlight.cinema.AvatarModels
import app.stormlight.party.Person
import app.stormlight.party.RoomMode
import app.stormlight.party.RoomState
import app.stormlight.party.Together

/** Hosting a room, joining one, and who is in it. */
@Composable
fun TogetherPage(together: Together) {
  val state by together.state.collectAsState()
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState())
          .padding(if (LocalNarrow.current) 16.dp else 32.dp, if (LocalCompact.current) 16.dp else 28.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Label("Watch together", size = 30, weight = FontWeight.SemiBold)
    state.notice?.let { Label(it, Modifier.widthIn(max = 760.dp), color = Palette.Alert, lines = 4) }
    when (state.mode) {
      RoomMode.Off -> Start(state, together)
      RoomMode.Connecting -> {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
          CircularProgressIndicator(Modifier.size(28.dp))
          Label("Connecting to the room…", color = Palette.Muted)
        }
        Pill("Cancel") { together.leave() }
      }
      RoomMode.Hosting -> Hosting(state, together)
      RoomMode.Guest -> Guest(state, together)
    }
  }
}

@Composable
private fun Start(state: RoomState, together: Together) {
  if (state.openRooms.isNotEmpty()) {
    Label("Open now", size = 20, weight = FontWeight.SemiBold)
    for (room in state.openRooms) {
      Row(
          Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(CardShape).background(Palette.Raised).padding(18.dp, 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Column(Modifier.weight(1f)) {
          Label(
              "${room.host.ifBlank { "Someone" }}'s room" + if (room.invited) "  ·  you're invited" else "",
              size = 19, weight = FontWeight.SemiBold,
          )
          Label(roomLine(room), color = Palette.Muted, size = 16)
        }
        Pill("Join", selected = true) { together.joinOpen(room) }
      }
    }
    Spacer(Modifier.height(8.dp))
  }
  val phone = LocalCompact.current
  Label(
      "Watch with friends: everyone sits in the same cinema, sees each other, talks, and the film " +
          "plays at the same moment for all. Guests need their own Plex account with access to the " +
          "host's library." +
          if (phone) " On a phone there's no cinema: you watch the film and hear the others, and they see you in a seat." else "",
      Modifier.widthIn(max = 760.dp),
      color = Palette.Muted,
      lines = if (phone) 9 else 4,
  )
  Spacer(Modifier.height(4.dp))
  Label("Host a room", size = 20, weight = FontWeight.SemiBold)
  Label(
      if (phone) "This phone runs the room while you're in it, so keep StormLight open." else "This headset or PC runs the room while you're in it.",
      color = Palette.Muted,
      lines = 2,
  )
  Pill("Start a room", selected = true) { together.host() }
  Adapters(state, together)
  if (state.canForward) PassingOn(state, together)
  Spacer(Modifier.height(8.dp))
  Label("Join a room", size = 20, weight = FontWeight.SemiBold)
  val address = state.address
  val code = state.code6
  val hint = if (LocalNarrow.current) "Address, like 203.0.113.5:8790" else "Address, like stormlight.example.com or 203.0.113.5:8790"
  Field(address, hint, state.typingAddress, { together.typeInto(true) }) {
    together.editAddress(it)
  }
  Field(code, "Room code", !state.typingAddress, { together.typeInto(false) }) { together.editCode(it) }
  val ready = address.isNotBlank() && code.length == 6
  Pill("Join", selected = ready, enabled = ready) { together.join(address, code) }
}

/** The PC passes rooms on from its own address to whichever device in the house is hosting. */
@Composable
private fun PassingOn(state: RoomState, together: Together) {
  Spacer(Modifier.height(4.dp))
  Label("Rooms from your other devices", size = 20, weight = FontWeight.SemiBold)
  Label(
      "When your Quest hosts, it tells this PC, and friends who reach this PC on port ${state.port} " +
          "are passed on to it. Point nginx or your router at this PC only. StormLight has to be open here.",
      Modifier.widthIn(max = 760.dp),
      color = Palette.Muted,
      lines = 3,
  )
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Pill("Pass rooms on", selected = state.forwarding) { together.setForwarding(true) }
    Pill("Off", selected = !state.forwarding) { together.setForwarding(false) }
  }
  val status =
      when {
        !state.forwarding -> null
        state.forwardProblem != null -> state.forwardProblem
        state.passingTo != null -> "Passing friends on to the room at ${state.passingTo}."
        else -> "Waiting: no other device is hosting a room."
      }
  status?.let { Label(it, Modifier.widthIn(max = 760.dp), color = Palette.Muted, size = 16, lines = 2) }
}

/** Which network adapter the room listens on: Auto, or one the viewer picks. */
@Composable
private fun Adapters(state: RoomState, together: Together) {
  LaunchedEffect(Unit) { together.refreshAdapters() }
  Label("Network adapter", Modifier.padding(top = 4.dp), size = 17, color = Palette.Muted)
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val chosen = state.adapter.takeIf { name -> state.adapters.any { it.name == name } } ?: ""
    Pill("Auto: every adapter", selected = chosen.isEmpty()) { together.chooseAdapter("") }
    for (adapter in state.adapters) {
      Pill("${adapter.label}  ·  ${adapter.address}", selected = chosen == adapter.name) {
        together.chooseAdapter(adapter.name)
      }
    }
    if (state.adapter.isNotEmpty() && chosen.isEmpty()) {
      Label("The adapter you chose isn't connected now, so Auto is used.", color = Palette.Muted, size = 15)
    }
  }
}

@Composable
private fun Field(value: String, hint: String, chosen: Boolean, onChoose: () -> Unit, onChange: (String) -> Unit) {
  OutlinedTextField(
      value = value,
      onValueChange = onChange,
      modifier =
          Modifier.widthIn(max = 620.dp).fillMaxWidth().onFocusChanged { if (it.isFocused) onChoose() }
              .border(if (chosen) 2.dp else 0.dp, if (chosen) Palette.Bulb.copy(alpha = 0.5f) else Color.Transparent, CircleShape),
      placeholder = { Text(hint, fontSize = 18.sp) },
      textStyle = TextStyle(fontSize = 19.sp, color = Palette.Text),
      singleLine = true,
      readOnly = LocalPointerKeyboard.current,
      shape = CircleShape,
  )
}

/** Hosting: the people the Plex server is shared with, to invite with a press. */
@Composable
private fun Invite(state: RoomState, together: Together) {
  Label("Invite", Modifier.padding(top = 6.dp), size = 20, weight = FontWeight.SemiBold)
  val people = state.invitable
  when {
    people == null -> Label("Asking Plex who your library is shared with…", color = Palette.Muted, size = 16)
    people.isEmpty() ->
        Label(
            "Plex didn't list anyone your library is shared with. Share it in Plex first; friends can still " +
                "join with the code.",
            Modifier.widthIn(max = 760.dp), color = Palette.Muted, size = 16, lines = 2,
        )
    else -> {
      Label(
          "Friends with StormLight open hear about it at once, if they've joined you here before.",
          Modifier.widthIn(max = 760.dp), color = Palette.Muted, size = 16, lines = 2,
      )
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (person in people) {
          val invited = person in state.invited
          Pill(if (invited) "$person  ·  invited" else "Invite $person", selected = invited) { together.invite(person) }
        }
      }
    }
  }
}

@Composable
private fun Hosting(state: RoomState, together: Together) {
  Label("Your room is open. Friends join with your address and this code:", color = Palette.Muted, lines = 2)
  val narrow = LocalNarrow.current
  Row(horizontalArrangement = Arrangement.spacedBy(if (narrow) 6.dp else 10.dp)) {
    state.code.forEach { letter ->
      Box(
          Modifier.size(if (narrow) 44.dp else 64.dp, if (narrow) 58.dp else 80.dp).clip(CardShape).background(Palette.Raised2),
          contentAlignment = Alignment.Center,
      ) {
        Label("$letter", size = if (narrow) 30 else 42, weight = FontWeight.Bold, color = Palette.Bulb)
      }
    }
  }
  Label(
      if (state.addresses.isEmpty()) "In this house: no network found."
      else "In this house: ${state.addresses.joinToString("  or  ")}",
      lines = 2,
  )
  Label(
      "From elsewhere: the web address your nginx or Cloudflare sends to port ${state.port} here, " +
          "or your internet address with port ${state.port} forwarded.",
      Modifier.widthIn(max = 760.dp),
      color = Palette.Muted,
      lines = 3,
  )
  People(state)
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    MicButton(state, together)
    Pill("End the room") { together.leave() }
  }
  Invite(state, together)
}

@Composable
private fun Guest(state: RoomState, together: Together) {
  val host = state.people.firstOrNull { it.host }
  Label("In ${host?.name ?: "the"}'s room. The host picks the film; anyone can pause or skip.", color = Palette.Muted, lines = 2)
  People(state)
  if (state.apart) {
    Label("You closed the film. The others are still watching.", color = Palette.Muted)
    Pill("Watch along again", selected = true) { together.watchAlong() }
  }
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    MicButton(state, together)
    Pill("Leave the room") { together.leave() }
  }
}

@Composable
private fun MicButton(state: RoomState, together: Together) {
  Pill(
      if (state.mic) "Microphone on" else "Microphone off",
      icon = if (state.mic) Icons.Default.Mic else Icons.Default.MicOff,
      selected = state.mic,
  ) {
    together.setMic(!state.mic)
  }
}

@Composable
private fun People(state: RoomState) {
  Label("In the room (${state.people.size})", size = 18, weight = FontWeight.SemiBold)
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    state.people.forEach { Person(it) }
  }
}

@Composable
private fun Person(person: Person) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Box(
        Modifier.size(22.dp).clip(CircleShape)
            .background(Color(AvatarModels.swatches[person.colour.mod(AvatarModels.swatches.size)])),
    )
    Label(
        person.name + listOfNotNull(
            "host".takeIf { person.host }, "you".takeIf { person.me },
        ).joinToString(", ").let { if (it.isEmpty()) "" else "  ($it)" },
        size = 18,
    )
    if (person.talking) Icon(Icons.Default.Mic, null, Modifier.size(20.dp), tint = Palette.Bulb)
  }
}

@Composable
private fun Icon(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String?, modifier: Modifier, tint: Color) =
    androidx.compose.material3.Icon(icon, description, modifier, tint = tint)
