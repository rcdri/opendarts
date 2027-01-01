package org.opendarts.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opendarts.app.Model
import org.opendarts.app.Nav
import org.opendarts.app.Screen
import org.opendarts.engine.Match
import org.opendarts.engine.Report
import org.opendarts.engine.hit
import org.opendarts.engine.replay
import org.opendarts.engine.report
import org.opendarts.engine.rulesOf
import org.opendarts.engine.tenth
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

private fun day(t: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(t))

@Composable
fun StatsScreen(model: Model, nav: Nav) = Page("Stats", nav::back) {
    val store = model.store; val ms = store.history; val app = LocalContext.current
    LaunchedEffect(Unit) { store.loadHistory() }
    var said by remember { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) said = try { app.contentResolver.openOutputStream(uri)!!.use { it.write(store.backup().toByteArray()) }; "Backup saved." } catch (_: java.io.IOException) { "The backup could not be saved there." } }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { val n = try { app.contentResolver.openInputStream(uri)!!.use { store.restore(it.readBytes().decodeToString()) } } catch (_: java.io.IOException) { null }; said = if (n == null) "That file is not an opendarts backup." else "$n ${if (n == 1) "match" else "matches"} restored." } }
    val restore: @Composable () -> Unit = { Btn("Restore backup", { load.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) }
    if (ms == null) return@Page
    val people = remember(ms, store.players) { val m = LinkedHashMap<String, String>(); ms.asReversed().forEach { x -> x.players.forEach { if (it.bot == 0) m[it.id] = it.name } }; store.players.forEach { if (it.id in m) m[it.id] = it.name }; m.toList() }
    var sel by remember { mutableStateOf("") }; val id = people.firstOrNull { it.first == sel }?.first ?: people.firstOrNull()?.first
    if (id == null) {
        Txt("Finish a game and your numbers show up here.", Modifier.padding(top = 60.dp), Type.body.copy(fontSize = 20.sp))
        Flow { Btn("Play 501", { nav.to(Screen.Setup("x01")) }, kind = Kind.BIG); restore() }
        if (said.isNotEmpty()) Dim(said)
        return@Page
    }
    // replaying hundreds of matches takes a moment on an old phone, so it happens in the background
    val q by produceState<Report?>(null, ms, id) { value = withContext(Dispatchers.Default) { report(ms, id) } }
    if (people.size > 1) Flow(gap = 6.dp) { people.forEach { (k, n) -> Btn(n, { sel = k }, on = k == id) } }
    val r = q ?: return@Page
    r.x01?.let { s ->
        val tiles = buildList {
            add(Triple("Average", tenth(s.avg), "")); add(Triple("First nine", tenth(s.first9), ""))
            add(Triple("Checkouts", if (s.outTry > 0) "${(100.0 * s.outHit / s.outTry).roundToInt()}%" else "0%", "${s.outHit} of ${s.outTry} darts at a finish"))
            add(Triple("Best finish", if (s.highOut > 0) "${s.highOut}" else "None yet", "")); add(Triple("Best leg", if (s.bestLeg > 0) "${s.bestLeg} darts" else "None yet", ""))
            add(Triple("180s", "${s.t180}", "${s.t140} over 140, ${s.t100} over 100"))
            if (r.played > 0) add(Triple("Matches won", "${r.won} of ${r.played}", ""))
        }
        BoxWithConstraints { val n = (maxWidth / 160.dp).toInt().coerceIn(2, 7); Column(verticalArrangement = Arrangement.spacedBy(20.dp)) { tiles.chunked(n).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { for (i in 0 until n) Box(Modifier.weight(1f)) { row.getOrNull(i)?.let { Tile(it) } } } } } }
    }
    if (r.trend.size > 1) Trend(r.trend)
    if (r.where.isNotEmpty()) {
        val best = r.best; val g = r.group
        val board: @Composable (Modifier) -> Unit = { m -> Board(m.aspectRatio(1f), label = "Your last ${r.where.size} darts", extra = {
            r.where.forEach { d -> val p = Offset(d.x!!.toFloat(), -d.y!!.toFloat()); drawCircle(YELLOW, 3.4f, p, .75f); drawCircle(Color(0xFF1C201D), 3.4f, p, style = Stroke(.6f)) }
            if (best != null && g != null) { val p = Offset(best.x.toFloat(), -best.y.toFloat()); drawCircle(Color.White, g.sigma.toFloat(), p, style = Stroke(3f)); drawCircle(Color.White, 3f, p) }
        }) }
        val text: @Composable (Modifier) -> Unit = { m -> Column(m, Arrangement.spacedBy(10.dp)) {
            Head(if (best != null) "Aim at ${hit(best.x, best.y).label}" else "Where your darts land")
            Txt(if (best != null && g != null) "Your darts land about ${g.sigma.roundToInt()} mm from where you aim. With that spread, the ringed spot scores the most over time, about ${(best.mean * 3).roundToInt()} a turn." else "A few more turns with the camera on, or tapped on the board, and this will work out the best place for you to aim.")
            Dim("Last ${r.where.size} darts with a known position.")
        } }
        BoxWithConstraints { if (maxWidth > 640.dp) Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) { board(Modifier.weight(1f)); text(Modifier.weight(1f)) } else Column(verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.CenterHorizontally) { board(Modifier.widthIn(max = 440.dp).fillMaxWidth()); text(Modifier.fillMaxWidth()) } }
    }
    Head("Matches")
    Column { ms.take(50).forEach { Past(it) { store.forget(it.id) } } }
    Flow { Btn("Save backup", { save.launch("opendarts-matches.json") }); restore() }
    if (said.isNotEmpty()) Dim(said)
}

@Composable
private fun Tile(t: Triple<String, String, String>) = Column {
    Txt(t.first, style = Type.small, color = LocalColors.current.dim)
    Txt(t.second, style = Type.figure.copy(fontSize = 36.sp, lineHeight = 40.sp), lines = 1)
    if (t.third.isNotEmpty()) Dim(t.third)
}

@Composable
private fun Past(m: Match, forget: () -> Unit) {
    val who = remember(m) { replay(m).winner?.takeIf { m.players.size > 1 }?.let { "${m.players[it].name} won. " } ?: "" }
    Line()
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Txt(rulesOf(m.game).name, style = Type.strong); Txt(m.players.joinToString(", ") { it.name }, lines = 2); Dim(who + day(m.at)) }
        IconBtn("x", "Delete match", forget)
    }
}

/** One line: the three-dart average over the last matches. Touch it to read a value. */
@Composable
private fun Trend(pts: List<Pair<Long, Double>>) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val c = LocalColors.current; val text = rememberTextMeasurer(); var pick by remember(pts) { mutableStateOf<Int?>(null) }; val last = pts.lastIndex
    Txt("Three-dart average", style = Type.strong); Dim(pick?.let { "${tenth(pts[it].second)} on ${day(pts[it].first)}" } ?: "Last ${pts.size} X01 matches")
    val hi = ceil((pts.maxOf { it.second } + 5) / 20).toInt() * 20; val lo = max(0, floor((pts.minOf { it.second } - 5) / 20).toInt() * 20)
    Canvas(Modifier.fillMaxWidth().height(190.dp).semantics { contentDescription = "Average by match, most recent ${tenth(pts[last].second)}" }.pointerInput(pts) {
        val l = 34.dp.toPx(); val r = 48.dp.toPx()
        fun near(x: Float) { pick = ((x - l) * last / (size.width - l - r)).roundToInt().coerceIn(0, last) }
        awaitEachGesture { val d = awaitFirstDown(); near(d.position.x); horizontalDrag(d.id) { near(it.position.x); it.consume() }; pick = null }
    }) {
        val l = 34.dp.toPx(); val r = 48.dp.toPx(); val t = 12.dp.toPx(); val b = 26.dp.toPx(); val small = Type.small.copy(fontSize = 13.sp, color = c.dim)
        fun x(i: Int) = l + i * (size.width - l - r) / last
        fun y(v: Double) = size.height - b - ((v - lo) * (size.height - t - b) / max(1, hi - lo)).toFloat()
        fun put(s: String, at: Offset, side: Float, st: TextStyle) { val q = text.measure(s, st); drawText(q, topLeft = Offset(at.x - side * q.size.width, at.y - q.size.height / 2f)) }
        for (v in lo..hi step 20) { drawLine(c.line, Offset(l, y(v.toDouble())), Offset(size.width - r, y(v.toDouble())), 1.dp.toPx()); put("$v", Offset(l - 8.dp.toPx(), y(v.toDouble())), 1f, small) }
        put(day(pts[0].first), Offset(l, size.height - 8.dp.toPx()), 0f, small); put(day(pts[last].first), Offset(size.width - r, size.height - 8.dp.toPx()), 1f, small)
        val line = Path().apply { pts.forEachIndexed { i, p -> if (i == 0) moveTo(x(0), y(p.second)) else lineTo(x(i), y(p.second)) } }
        drawPath(line, c.mark, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        fun dot(i: Int) { val p = Offset(x(i), y(pts[i].second)); drawCircle(c.bg, 7.dp.toPx(), p); drawCircle(c.mark, 5.dp.toPx(), p) }
        dot(last); put("${pts[last].second.roundToInt()}", Offset(x(last) + 11.dp.toPx(), y(pts[last].second)), 0f, Type.strong.copy(fontSize = 16.sp, color = c.ink))
        pick?.let { drawLine(c.dim, Offset(x(it), t), Offset(x(it), size.height - b), 1.dp.toPx()); dot(it) }
    }
}
