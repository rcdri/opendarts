package org.opendarts.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.opendarts.app.COLORS
import org.opendarts.app.Model
import org.opendarts.app.Nav
import org.opendarts.app.Screen
import org.opendarts.app.uid
import org.opendarts.engine.Aim
import org.opendarts.engine.BOT_NAMES
import org.opendarts.engine.BOT_SIGMA
import org.opendarts.engine.Dart
import org.opendarts.engine.GAMES
import org.opendarts.engine.Group
import org.opendarts.engine.Opts
import org.opendarts.engine.Player
import org.opendarts.engine.rulesOf
import kotlin.math.roundToInt

fun paint(c: String) = Color(android.graphics.Color.parseColor(c))

private val GROUPS = listOf(Group.MATCH to "Matches", Group.PRACTICE to "Practice", Group.PARTY to "Party games")
private val THREE = listOf(Dart(20, 3, -3.0, 103.0), Dart(20, 3, 7.0, 100.0), Dart(20, 3, 2.0, 106.0))

@Composable
fun Home(model: Model, nav: Nav) {
    val c = LocalColors.current; val safe = WindowInsets.safeDrawing.asPaddingValues(); val dir = LocalLayoutDirection.current
    val side = PaddingValues(start = 18.dp + safe.calculateStartPadding(dir), end = 18.dp + safe.calculateEndPadding(dir))
    LazyVerticalGrid(GridCells.Adaptive(290.dp), Modifier.fillMaxSize().background(c.bg), contentPadding = PaddingValues(bottom = 30.dp + safe.calculateBottomPadding())) {
        item(span = { GridItemSpan(maxLineSpan) }) { Cover(model, nav, side, safe.calculateTopPadding()) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().background(c.panel).horizontalScroll(rememberScrollState()).padding(side).padding(vertical = 4.dp), Arrangement.spacedBy(20.dp)) {
                for ((i, t, s) in listOf(Triple("chart", "Stats", Screen.Stats), Triple("screen", "Second screen", Screen.Room), Triple("gear", "Settings", Screen.Settings)))
                    Row(Modifier.clickable(role = Role.Button) { nav.to(s) }.heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Icon(i); Txt(t, style = Type.strong) }
            }
        }
        for ((g, title) in GROUPS) {
            item(span = { GridItemSpan(maxLineSpan) }) { Head(title, Modifier.padding(side).padding(top = 28.dp, bottom = 8.dp)) }
            items(GAMES.filter { it.group == g }, { it.id }) { r ->
                Column(Modifier.clickable(role = Role.Button) { nav.to(Screen.Setup(r.id)) }.padding(side)) {
                    Line()
                    Txt(r.name, Modifier.padding(top = 12.dp, bottom = 2.dp), Type.strong.copy(fontSize = 19.sp))
                    Dim(r.blurb, Modifier.padding(bottom = 13.dp))
                }
            }
        }
    }
}

@Composable
private fun Cover(model: Model, nav: Nav, side: PaddingValues, top: androidx.compose.ui.unit.Dp) = BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds().background(FIELD)) {
    val live = model.live; val s = model.scorer; val wide = maxWidth >= 720.dp; val tall = LocalConfiguration.current.screenHeightDp; val art = if (wide) (tall * 1.15f).coerceIn(400f, 620f).dp else maxWidth * 1.04f
    Board(Modifier.align(Alignment.TopEnd).offset(if (wide) (-16).dp else maxWidth * .36f, if (wide) (-20).dp else top - 10.dp).size(art), listOf(Aim(20, 3)), THREE, Color(0xFFF4F1E8), "Three darts in treble 20")
    CompositionLocalProvider(LocalInk provides Color.White) {
        Column(Modifier.align(Alignment.BottomStart).padding(side).padding(top = if (wide) (tall - 300).coerceIn(56, 250).dp else art * .86f + top, bottom = 24.dp).widthIn(max = 440.dp), Arrangement.spacedBy(14.dp)) {
            Txt("opendarts", Modifier.semantics { heading() }, Type.score.copy(fontSize = if (wide) 84.sp else 62.sp, lineHeight = 62.sp))
            Txt("Point your phone at the board and throw. It keeps score.", Modifier.widthIn(max = 290.dp), Type.body.copy(fontSize = 19.sp, lineHeight = 25.sp))
            val running = live.match != null && live.game?.over == false
            Flow {
                val last = rulesOf(model.store.lastGame)
                if (running) Btn("Resume ${live.rules!!.name}", { nav.to(Screen.Play) }, kind = Kind.BIG) else Btn("Play ${if (last.id == "x01") "501" else last.name}", { nav.to(Screen.Setup(last.id)) }, kind = Kind.BIG)
                Btn({ nav.to(Screen.Camera) }, Modifier.heightIn(min = 56.dp), fill = Color.White) { Icon("cam"); Txt("Set up camera", style = Type.strong) }
            }
            if (!running) Txt(if (s.busy) "Loading the demo" else "No board handy? Watch it score", Modifier.clickable(!s.busy, role = Role.Button) { s.startDemo { live.beginDemo(); nav.play() } }.padding(vertical = 11.dp), Type.strong.copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
            if (s.error.isNotEmpty()) Txt(s.error, style = Type.small)
        }
    }
}

@Composable
private fun People(model: Model, min: Int, max: Int, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(12.dp)) {
    val store = model.store; val all = store.players; val on = store.lineup.filter { id -> all.any { it.id == id } }; val c = LocalColors.current
    var name by rememberSaveable { mutableStateOf("") }; var level by rememberSaveable { mutableIntStateOf(4) }
    fun add(n: String, bot: Int) { val used = all.map { it.color }; val p = Player(uid(), n, COLORS.firstOrNull { it !in used } ?: COLORS[all.size % COLORS.size], bot); store.players = all + p; store.lineup = (on + p.id).takeLast(max) }
    fun typed() { if (name.isNotBlank()) { add(name.trim(), 0); name = "" } }
    Head("Who is throwing?")
    Dim("${if (min > 1) "Pick at least $min. " else ""}Tap in the order you throw.")
    Column {
        for (p in all) Row(verticalAlignment = Alignment.CenterVertically) {
            val k = on.indexOf(p.id)
            Row(Modifier.weight(1f).clip(ROUND).clickable(role = Role.Checkbox) { store.lineup = if (k >= 0) on - p.id else (on + p.id).takeLast(max) }.semantics { selected = k >= 0 }.heightIn(min = 50.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                val circle = androidx.compose.foundation.shape.CircleShape
                Box(Modifier.size(34.dp).background(paint(p.color), circle).padding(2.5.dp).background(if (k >= 0) paint(p.color) else c.bg, circle), Alignment.Center) { if (k >= 0) Txt("${k + 1}", style = Type.strong, color = Color.White) }
                Txt(p.name, Modifier.weight(1f, fill = false), Type.strong.copy(fontSize = 18.sp), lines = 1)
                if (p.bot > 0) Dim(BOT_NAMES[p.bot])
            }
            IconBtn("x", "Remove ${p.name}", { store.players = all - p })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field(name, { name = it }, "Add a player", Modifier.weight(1f), 16, done = ::typed); Btn("Add", ::typed, enabled = name.isNotBlank()) }
    Line(Modifier.padding(top = 4.dp))
    Txt("Or play against a bot", style = Type.strong)
    Slider(level, 1, 10, "Bot level") { level = it }
    Btn("Add ${BOT_NAMES[level].lowercase()}", { add("Bot $level", level) }, Modifier.fillMaxWidth(), icon = "bot")
    Dim("Its darts land about ${BOT_SIGMA[level].roundToInt()} mm from where it aims")
}

@Composable
fun Setup(model: Model, nav: Nav, id: String) {
    val r = rulesOf(id); val store = model.store
    var o by remember(id) { mutableStateOf<Opts>(r.opts.associate { it.key to it.def } + model.store.optsOf(id)) }
    val who = store.lineup.mapNotNull { x -> store.players.firstOrNull { it.id == x } }.takeLast(r.max); val short = (r.min - who.size).coerceAtLeast(0)
    Page(r.name, nav::back, foot = {
        Btn(if (short > 0) "Add $short more player${if (short > 1) "s" else ""}" else "Start", { model.live.begin(id, o, who); nav.play() }, Modifier.fillMaxWidth(), Kind.BIG, enabled = short == 0)
    }) {
        Txt(r.how, Modifier.widthIn(max = 620.dp))
        BoxWithConstraints {
            val rules: @Composable (Modifier) -> Unit = { m ->
                Column(m, Arrangement.spacedBy(14.dp)) {
                    Head("Rules")
                    for (x in r.opts) { val ch = x.choices; if (ch != null) Pick(x.label, o.getValue(x.key), ch) { o = o + (x.key to it) } else Toggle(x.label, o[x.key] == true, { o = o + (x.key to it) }) }
                }
            }
            if (maxWidth > 700.dp && r.opts.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) { People(model, r.min, r.max, Modifier.weight(1f)); rules(Modifier.weight(1f)) }
            else Column(verticalArrangement = Arrangement.spacedBy(30.dp)) { People(model, r.min, r.max, Modifier.fillMaxWidth()); if (r.opts.isNotEmpty()) rules(Modifier.fillMaxWidth()) }
        }
    }
}
