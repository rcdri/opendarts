package org.opendarts.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.opendarts.app.Model
import org.opendarts.app.Nav
import org.opendarts.app.Role
import org.opendarts.app.Screen

@Composable
fun RoomScreen(model: Model, nav: Nav, camera: () -> Unit) = Page("Second screen", nav::back) {
    val r = model.rooms; val m = model.live.match; val s = model.live.settings; var code by rememberSaveable { mutableStateOf("") }; val wide = Modifier.widthIn(max = 560.dp)
    when (r.role) {
        Role.NONE -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Head("On the phone watching the board")
                Txt("Open a room, then use another phone, tablet, laptop or TV on the same Wi-Fi as the scoreboard. Scores show up there straight away.", wide)
                Btn("Open a room", { r.open(false) }, kind = Kind.BIG)
                if (s.relay.isNotBlank()) Btn("Open a room for people elsewhere", { r.open(true) })
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Head("On the other device")
                Txt("Use it as a scoreboard, play from another place, or lend its camera as a second angle.", wide)
                Row(Modifier.widthIn(max = 380.dp), Arrangement.spacedBy(8.dp)) { Field(code, { code = it.uppercase() }, "Code", Modifier.weight(1f), 8, Type.figure, caps = true) { r.join(code) }; Btn("Join", { r.join(code) }, enabled = code.trim().length > 3) }
            }
            if (r.error.isNotEmpty()) Txt(r.error, wide.semantics { liveRegion = LiveRegionMode.Assertive }, Type.strong, LocalColors.current.accent)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Head("Playing from different places")
                Dim("That needs a small relay server to pass messages between the phones. It is part of this project and stores nothing. If you run one, put its address here.", wide)
                Field(s.relay, { model.live.settings = s.copy(relay = it) }, "https://", Modifier.widthIn(max = 420.dp).fillMaxWidth(), type = KeyboardType.Uri)
            }
        }
        else -> {
            Txt(r.code, Modifier.semantics { contentDescription = "Room code ${r.code.toList().joinToString(" ")}" }, Type.figure.copy(fontSize = 64.sp, lineHeight = 64.sp, letterSpacing = 2.sp), lines = 1)
            Txt(if (r.connected) "Connected" else r.error.ifEmpty { "Connecting" }, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Type.strong)
            if (r.role == Role.HOST) {
                if (r.page.isNotEmpty()) Txt("Other phones: open opendarts, go to Second screen and type this code.\n\nAnything with a browser, such as a TV, laptop or iPhone: open ${r.page} and type the same code there.", wide)
                Dim(if (r.seats.isEmpty()) "Anyone with this code can see the score and take a seat." else "Playing from elsewhere: ${m?.players.orEmpty().filter { it.id in r.seats }.joinToString(", ") { it.name }}", wide)
            } else {
                Head("Use this device as")
                Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    Btn("Scoreboard", { nav.to(Screen.Play) }, Modifier.fillMaxWidth(), Kind.BIG, icon = "screen")
                    for (p in m?.players.orEmpty().filter { it.bot == 0 }) Btn("Play as ${p.name}", { r.take(if (r.seat == p.id) "" else p.id) }, Modifier.fillMaxWidth(), on = r.seat == p.id, enabled = r.seat == p.id || p.id !in r.seats)
                    Btn("Second camera for the same board", { r.lending = !r.lending; if (r.lending && !model.scorer.on) camera() }, Modifier.fillMaxWidth(), on = r.lending, icon = "cam")
                }
            }
            Flow { Btn(if (m != null) "Go to the game" else "Pick a game", { if (m != null) nav.to(Screen.Play) else nav.home() }, kind = Kind.BIG); Btn("Leave room", r::leave) }
        }
    }
}

@Composable
fun SettingsScreen(model: Model, nav: Nav) = Page("Settings", nav::back) {
    val live = model.live; val s = live.settings
    Column {
        Toggle("Caller", s.voice, { live.settings = s.copy(voice = it); model.caller.on = it }, "Reads out scores and what you need to finish")
        Toggle("Move on by itself", s.autoNext, { live.settings = s.copy(autoNext = it) }, "Fetching your darts starts the next turn. Darts that never reached the board count as 0")
        Toggle("Keypad", s.pad, { live.settings = s.copy(pad = it) }, "Type scores in place of tapping the board")
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Head("About")
        Txt("opendarts was made by rcdri and Claude. It is free and open source under the MIT licence. The caller is Kasane Teto, made with her voice library by Mayo Oyamano and TWINDRILL. That voice is free for non-commercial use only. Scoring runs on this phone, and matches are saved only here. You can save a backup from the Stats page.", Modifier.widthIn(max = 560.dp))
    }
}
