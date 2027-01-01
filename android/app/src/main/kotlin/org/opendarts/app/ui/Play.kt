package org.opendarts.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.opendarts.app.Model
import org.opendarts.app.Nav
import org.opendarts.app.Screen
import org.opendarts.engine.BOT_NAMES
import org.opendarts.engine.Col
import org.opendarts.engine.Dart
import org.opendarts.engine.Game
import org.opendarts.engine.Match
import org.opendarts.engine.PER_TURN
import org.opendarts.engine.botDart
import org.opendarts.vision.Status
import org.opendarts.app.Role as Part

fun words(s: Status) = when (s) { Status.OFF -> "Camera"; Status.SEARCHING -> "Looking for the board"; Status.MOVING -> "Watching"; Status.WATCHING -> "Ready"; Status.FULL -> "Take your darts out" }

/** How often a number was hit: a slash, a cross, then a ring around it. */
@Composable
private fun Mark(n: Int, size: Dp) { val c = LocalInk.current
    Canvas(Modifier.size(size).semantics { contentDescription = "$n of 3" }) {
        val u = this.size.width / 24; val w = 3.2f * u
        if (n > 0) drawLine(c, Offset(5 * u, 19 * u), Offset(19 * u, 5 * u), w, StrokeCap.Round)
        if (n > 1) drawLine(c, Offset(5 * u, 5 * u), Offset(19 * u, 19 * u), w, StrokeCap.Round)
        if (n > 2) drawCircle(c, 10.5f * u, style = Stroke(2.2f * u))
    }
}
@Composable
private fun Cells(col: Col, marks: Boolean, big: Boolean, modifier: Modifier = Modifier) {
    if (col.cells.isEmpty()) return
    val many = col.cells.size > 4; val small = if (big) Type.body else Type.small
    Row(modifier, Arrangement.spacedBy(if (many) (if (big) 4.dp else 3.dp) else if (big) 20.dp else 12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        for (x in col.cells) if (many) Column(Modifier.width(if (big) 42.dp else 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(x.label, Modifier.alpha(.85f), small.copy(fontSize = if (big) 16.sp else 12.sp), lines = 1)
            Box(Modifier.height(if (big) 28.dp else 18.dp), Alignment.Center) { if (marks) Mark(x.value.toIntOrNull() ?: 0, if (big) 26.dp else 16.dp) else Txt(x.value, style = small, lines = 1) }
        } else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Txt(x.label, Modifier.alpha(.85f), small); Txt(x.value, style = if (big) Type.strong else Type.strong.copy(fontSize = 15.sp)) }
    }
}

@Composable
fun PlayScreen(model: Model, nav: Nav, camera: () -> Unit, leave: () -> Unit) {
    val live = model.live; val cam = model.scorer; val rooms = model.rooms; val m = live.match; val g = live.game; val r = live.rules
    LaunchedEffect(Unit) { if (live.settings.camera && !cam.on && m != null && rooms.role != Part.GUEST) camera() }
    if (m == null || g == null || r == null) return Page("Game", leave) {
        Txt(if (rooms.role == Part.GUEST) "Waiting for the host to start a game." else "No game is running.")
        Btn("Home", nav::home, kind = Kind.BIG)
    }
    // bots throw by themselves, one dart at a time, once the board has been cleared
    val waiting = cam.on && cam.occupied
    LaunchedEffect(m, waiting, live.editing, rooms.role) {
        val bot = m.players[g.cur].bot
        if (g.over || bot == 0 || live.editing != null || rooms.role == Part.GUEST || (waiting && g.turn.isEmpty())) return@LaunchedEffect
        delay(if (g.turnDone) 1500 else 850)
        if (g.turnDone) live.table.next() else live.throwDart(botDart(r, g, bot))
    }
    LaunchedEffect(live.note) { if (live.note.isNotEmpty()) { delay(9000); live.table.clearNote() } }

    val who = m.players[g.cur]; val color by animateColorAsState(paint(who.color), label = "player"); val safe = WindowInsets.safeDrawing.asPaddingValues(); val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val left = safe.calculateLeftPadding(dir); val right = safe.calculateRightPadding(dir); val top = safe.calculateTopPadding(); val bottom = safe.calculateBottomPadding()
    BoxWithConstraints(Modifier.fillMaxSize().background(LocalColors.current.bg)) {
        val w = maxWidth; val h = maxHeight; val far = cam.on
        if (w > h && w >= 600.dp) Row(Modifier.fillMaxSize()) {
            Hero(model, nav, m, g, leave, Modifier.weight(1.15f).fillMaxHeight().background(color).padding(start = left + 16.dp, end = 16.dp, top = top + 4.dp, bottom = bottom + 12.dp), min(h * (if (far) .6f else .52f), w * .29f), true)
            Column(Modifier.weight(1f).fillMaxHeight().padding(end = right, top = top + 4.dp, bottom = bottom)) { Turn(model, m, g); Others(model, m, g, if (h < 440.dp) 0.dp else h * .26f); Input(model, nav, m, g, color, Modifier.weight(1f).fillMaxWidth()); Tools(model, nav, m, g, h < 520.dp) }
        } else Column(Modifier.fillMaxSize()) {
            Hero(model, nav, m, g, leave, Modifier.fillMaxWidth().background(color).padding(start = left + 16.dp, end = right + 16.dp, top = top + 4.dp, bottom = 12.dp), min(h * (if (far) .36f else if (h < 700.dp) .2f else .25f), w * (if (far) .56f else .48f)), false)
            Turn(model, m, g); Others(model, m, g, if (h < 700.dp && m.players.size > 2) 0.dp else h * .22f); Input(model, nav, m, g, color, Modifier.weight(1f).fillMaxWidth()); Tools(model, nav, m, g, false)
            Spacer(Modifier.height(bottom))
        }
    }
}

/** The player's colour fills the top, and the score is readable from the oche. */
@Composable
private fun Hero(model: Model, nav: Nav, m: Match, g: Game, leave: () -> Unit, modifier: Modifier, size: Dp, tall: Boolean) = CompositionLocalProvider(LocalInk provides Color.White) {
    val live = model.live; val who = m.players[g.cur]; val r = live.rules!!; val col = r.col(g, g.cur); val s = live.settings; val rooms = model.rooms; val far = model.scorer.on
    Column(modifier, if (tall) Arrangement.SpaceBetween else Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("back", "Leave game", leave)
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Txt(who.name, Modifier.weight(1f, fill = false).semantics { heading() }, Type.head, lines = 1)
                if (who.bot > 0) Txt(BOT_NAMES[who.bot], style = Type.small, lines = 1)
            }
            if (rooms.role != Part.NONE) Txt(if (rooms.connected) rooms.code else "Offline", Modifier.clickable { nav.to(Screen.Room) }.padding(10.dp), Type.strong)
            IconBtn(if (s.voice) "sound" else "mute", if (s.voice) "Turn the caller off" else "Turn the caller on", { live.settings = s.copy(voice = !s.voice); model.caller.on = !s.voice })
        }
        val most = with(LocalDensity.current) { (size * if (col.main.length > 3) .8f else 1f).toSp() }
        BasicText(col.main, Modifier.fillMaxWidth().height(size * .86f).semantics { liveRegion = LiveRegionMode.Polite }, Type.score.copy(color = Color.White, textAlign = TextAlign.Center, letterSpacing = (.008f * most.value).sp, lineHeight = most * .86f), maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(20.sp, most, 2.sp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt(r.headline(g), style = Type.strong.copy(fontSize = if (far) 26.sp else 21.sp, lineHeight = if (far) 31.sp else 25.sp), align = TextAlign.Center)
            Cells(col, m.game == "cricket", true)
        }
    }
}

@Composable
private fun Turn(model: Model, m: Match, g: Game) {
    val live = model.live; val shift = ((g.turn.size + 2) / 3 * 3 - 3).coerceAtLeast(0); val can = mine(model, m, g)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        for (i in 0 until PER_TURN) {
            val k = i + shift; val d = g.turn.getOrNull(k); val edit = live.editing == k
            Btn({ live.edit(if (edit) null else k) }, Modifier.weight(1f).then(if (edit) Modifier.border(3.dp, LocalColors.current.accent, ROUND) else Modifier), enabled = d != null && (can || model.rooms.role != Part.GUEST), pad = androidx.compose.foundation.layout.PaddingValues(0.dp),
                label = if (d == null) "Dart ${i + 1}" else "Dart ${i + 1}: ${if (d.fell) "fell out" else d.label}. Tap to change") { Txt(if (d == null) "" else if (d.fell) "Out" else d.label, style = Type.figure) }
        }
        Txt(if (g.turn.isEmpty()) "" else "${g.turn.sumOf { it.points }}", Modifier.width(62.dp), Type.figure.copy(fontSize = 28.sp), align = TextAlign.Center)
    }
}
private fun mine(model: Model, m: Match, g: Game) = m.players[g.cur].let { it.bot == 0 && model.rooms.mine(it.id) }

/** The other players, in at most [most] of height. With no height to spare they share one line. */
@Composable
private fun Others(model: Model, m: Match, g: Game, most: Dp) {
    if (m.players.size < 2) return
    val r = model.live.rules!!; val c = LocalColors.current; val marks = m.game == "cricket"
    if (most < 76.dp) return Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 2.dp), Arrangement.spacedBy(18.dp)) {
        m.players.forEachIndexed { i, p -> if (i != g.cur) Row(Modifier.alpha(if (g.outs[i]) .45f else 1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Spacer(Modifier.size(10.dp, 24.dp).background(paint(p.color), RoundedCornerShape(3.dp)))
            Txt(p.name, Modifier.widthIn(max = 110.dp), Type.small, lines = 1)
            if (marks) Cells(r.col(g, i), true, false)
            Txt(r.col(g, i).main, style = Type.figure.copy(fontSize = 22.sp))
        } }
    }
    Column(Modifier.fillMaxWidth().heightIn(max = most).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        m.players.forEachIndexed { i, p -> if (i != g.cur) {
            val col = r.col(g, i)
            Row(Modifier.fillMaxWidth().alpha(if (g.outs[i]) .45f else 1f).heightIn(min = 38.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Spacer(Modifier.size(12.dp, 26.dp).background(paint(p.color), RoundedCornerShape(3.dp)))
                Txt(p.name, Modifier.weight(1f), if (g.outs[i]) Type.body.copy(textDecoration = TextDecoration.LineThrough) else Type.body, lines = 1)
                Cells(col, m.game == "cricket", false)
                Txt(col.main, Modifier.widthIn(min = 54.dp), Type.figure, align = TextAlign.End)
            }
            Line(Modifier.background(c.line))
        } }
    }
}

@Composable
private fun Input(model: Model, nav: Nav, m: Match, g: Game, color: Color, modifier: Modifier) = Box(modifier.padding(10.dp, 6.dp), Alignment.Center) {
    val live = model.live; val cam = model.scorer; val buzz = LocalHapticFeedback.current; val can = mine(model, m, g); val slot = live.editing; val c = LocalColors.current
    val throwing: (Dart) -> Unit = { if (can || live.editing != null) { buzz.performHapticFeedback(HapticFeedbackType.LongPress); live.throwDart(it) } }
    val shift = ((g.turn.size + 2) / 3 * 3 - 3).coerceAtLeast(0); val aims = remember(g) { if (g.turnDone || g.over) emptyList() else live.rules!!.aim(g) }; val shot = cam.picture
    when {
        g.over -> Over(model, nav, m, g)
        cam.demo && shot != null -> Image(shot, "Rendered picture of the board", Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit)
        live.settings.pad && !cam.on -> Pad(Modifier.widthIn(max = 560.dp).fillMaxSize(), throwing)
        else -> Board(Modifier.fillMaxSize(), aims, g.turn.drop(shift), color, onDart = if (can || slot != null) throwing else null)
    }
    val note = if (cam.error.isNotEmpty()) cam.error else if (slot != null) "Tap where dart ${slot - shift + 1} really landed" else live.note
    if (note.isNotEmpty() && !g.over) Txt(note, Modifier.align(Alignment.BottomCenter).padding(8.dp).background(c.ink, ROUND).padding(14.dp, 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, Type.strong, c.bg, TextAlign.Center)
}

@Composable
private fun Over(model: Model, nav: Nav, m: Match, g: Game) = Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(18.dp), Alignment.CenterHorizontally) {
    val live = model.live; val w = g.winner?.let { m.players[it] }
    Txt(if (w == null) "A draw" else if (m.players.size > 1) "${w.name} wins" else "Finished", Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, Type.figure.copy(fontSize = 42.sp, lineHeight = 44.sp), align = TextAlign.Center)
    if (model.rooms.role != Part.GUEST) Btn("Play again", { if (model.scorer.demo) { model.scorer.startDemo { live.beginDemo() } } else live.begin(m.game, m.opts, if (m.players.size > 1) m.players.drop(1) + m.players.first() else m.players) }, kind = Kind.BIG)
    Flow { Btn("Stats", { nav.to(Screen.Stats) }); Btn("Undo last dart", live.table::undoLast); Btn("Done", { if (model.scorer.demo) model.scorer.stop(); if (model.rooms.role != Part.GUEST) live.end(); nav.home() }) }
}

@Composable
private fun Tools(model: Model, nav: Nav, m: Match, g: Game, low: Boolean) {
    val live = model.live; val cam = model.scorer; val s = live.settings; val c = LocalColors.current
    @Composable fun tool(icon: String, text: String, mod: Modifier, fill: Color? = null, enabled: Boolean = true, click: () -> Unit) =
        Btn(click, mod.heightIn(min = if (low) 48.dp else 60.dp), fill = fill, enabled = enabled, label = text, pad = androidx.compose.foundation.layout.PaddingValues(3.dp, 5.dp)) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon); Txt(text, style = Type.strong.copy(fontSize = 13.sp, lineHeight = 15.sp), align = TextAlign.Center, lines = 2) } }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 8.dp), Arrangement.spacedBy(6.dp)) {
        tool("undo", "Undo", Modifier.weight(1f), enabled = m.ev.isNotEmpty()) { live.table.undoLast() }
        tool(if (s.pad) "board" else "pad", if (s.pad) "Board" else "Keypad", Modifier.weight(1f), enabled = !cam.on) { live.settings = s.copy(pad = !s.pad) }
        tool("cam", words(cam.status), Modifier.weight(1.3f), when (cam.status) { Status.SEARCHING, Status.FULL -> YELLOW; Status.WATCHING, Status.MOVING -> c.mark; else -> null }) { nav.to(Screen.Camera) }
        tool("next", if (g.turn.isNotEmpty()) "Next" else "Skip", Modifier.weight(1.3f), c.accent, !g.over && mine(model, m, g)) { live.table.next() }
    }
}
