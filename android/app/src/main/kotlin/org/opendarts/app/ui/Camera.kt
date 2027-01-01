package org.opendarts.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.opendarts.app.Model
import org.opendarts.app.Nav
import org.opendarts.app.Screen
import org.opendarts.app.Shot
import org.opendarts.engine.Dart
import org.opendarts.engine.R
import org.opendarts.engine.SECTORS
import org.opendarts.vision.M3
import org.opendarts.vision.P2
import org.opendarts.vision.at
import org.opendarts.vision.fromFour
import org.opendarts.vision.mul
import org.opendarts.vision.rot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private fun polar(r: Double, deg: Double) = P2(r * sin(deg * PI / 180), r * cos(deg * PI / 180))
private val GRIPS = listOf(0.0, 90.0, 180.0, 270.0).map { polar(R.D1, it) }

/** The scoring wires, bent to sit on top of the picture. [k] is screen pixels per picture pixel. */
private fun DrawScope.wires(h: M3, k: Float, text: TextMeasurer) {
    fun on(p: P2) = at(h, p.x, p.y).let { Offset(it.x.toFloat() * k, it.y.toFloat() * k) }
    val w = Path()
    for (r in doubleArrayOf(R.BULL, R.OUTER, R.T0, R.T1, R.D0, R.D1)) for (i in 0..72) { val p = on(polar(r, i * 5.0)); if (i == 0) w.moveTo(p.x, p.y) else w.lineTo(p.x, p.y) }
    for (i in 0 until 20) { val p = on(polar(R.OUTER, i * 18.0 + 9)); val q = on(polar(R.D1, i * 18.0 + 9)); w.moveTo(p.x, p.y); w.lineTo(q.x, q.y) }
    drawPath(w, Color(0xFF4DFFB0), style = Stroke(1.2.dp.toPx()))
    SECTORS.forEachIndexed { i, s -> write(text, "$s", on(polar(190.0, i * 18.0)), if (s == 20) YELLOW else Color.White, 13f) }
}
private fun DrawScope.write(text: TextMeasurer, t: String, p: Offset, c: Color, size: Float) {
    val q = text.measure(t, Type.strong.copy(fontSize = size.sp, color = c, shadow = Shadow(Color.Black, blurRadius = 6f)))
    if (p.x > 0 && p.y > 0 && p.x < this.size.width && p.y < this.size.height) drawText(q, topLeft = Offset(p.x - q.size.width / 2f, p.y - q.size.height / 2f))
}

@Composable
private fun Picture(im: ImageBitmap?, w: Int, h: Int, board: M3?, tips: List<P2>, names: List<Dart>? = null, edit: ((M3) -> Unit)? = null, pinch: ((Float) -> Unit)? = null) = BoxWithConstraints(Modifier.fillMaxWidth(), Alignment.Center) {
    val text = rememberTextMeasurer(60); val most = LocalConfiguration.current.screenHeightDp.dp * .58f; val now by rememberUpdatedState(board); val send by rememberUpdatedState(edit); val zoom by rememberUpdatedState(pinch)
    Box(Modifier.width(minOf(maxWidth, most * (w.toFloat() / h))).aspectRatio(w.toFloat() / h).clip(RoundedCornerShape(14.dp)).background(Color.Black).then(if (pinch == null) Modifier else Modifier.pointerInput(Unit) {
        // one finger still scrolls the page
        awaitEachGesture { do { val e = awaitPointerEvent(); if (e.changes.count { it.pressed } > 1) { val k = e.calculateZoom(); if (k != 1f) zoom?.invoke(k); e.changes.forEach { it.consume() } } } while (e.changes.any { it.pressed }) }
    })) {
        if (im != null) Image(im, "What the camera sees", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        if (board != null) Canvas(Modifier.fillMaxSize().then(if (edit == null) Modifier else Modifier.pointerInput(w, h) {
            awaitEachGesture {
                val d = awaitFirstDown(); val k = size.width.toFloat() / w; val m = now ?: return@awaitEachGesture
                val i = GRIPS.indices.minByOrNull { j -> at(m, GRIPS[j].x, GRIPS[j].y).let { hypot(it.x * k - d.position.x, it.y * k - d.position.y) } }!!
                val start = at(m, GRIPS[i].x, GRIPS[i].y); if (hypot(start.x * k - d.position.x, start.y * k - d.position.y) > 48.dp.toPx()) return@awaitEachGesture
                d.consume(); var p = start
                drag(d.id) { c -> val s = c.position - c.previousPosition; c.consume(); p = P2(p.x + s.x / k, p.y + s.y / k); now?.let { q -> send?.invoke(fromFour(GRIPS, GRIPS.mapIndexed { j, g -> if (j == i) p else at(q, g.x, g.y) })) } }
            }
        })) {
            val k = size.width / w
            wires(board, k, text)
            if (edit != null) for (g in GRIPS) { val p = at(board, g.x, g.y).let { Offset(it.x.toFloat() * k, it.y.toFloat() * k) }; drawCircle(YELLOW, 13.dp.toPx(), p, .85f); drawCircle(Color.Black, 13.dp.toPx(), p, style = Stroke(2.dp.toPx())) }
            tips.forEachIndexed { i, t ->
                val p = at(board, t.x, t.y).let { Offset(it.x.toFloat() * k, it.y.toFloat() * k) }
                drawCircle(Color(0xFFFF3D55), 5.dp.toPx(), p); drawCircle(Color.White, 5.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                if (names != null) write(text, names[i].label, p - Offset(0f, 17.dp.toPx()), Color.White, 19f)
            }
        }
    }
}

/** What the player should know about how the board was found. */
fun verdict(h: M3?, read: Boolean): String {
    if (h == null) return "Looking for the board. Get the whole board in the picture."
    val c = at(h, 0.0, 0.0); val a = at(h, 0.0, 100.0); val b = at(h, 100.0, 0.0)
    val a0 = a.x - c.x; val a1 = a.y - c.y; val b0 = b.x - c.x; val b1 = b.y - c.y
    // the board is an ellipse in the picture: how round, and how big
    val s = a0 * a0 + a1 * a1 + b0 * b0 + b1 * b1; val d = a0 * b1 - a1 * b0; val q = sqrt(max(0.0, s * s - 4 * d * d)); val big = sqrt((s + q) / 2); val small = sqrt(max(0.0, (s - q) / 2))
    return when {
        3.4 * big < 260 -> "Board found, but it is small in the picture. Zoom in or move closer for better accuracy."
        small / big < .35 -> "Board found. This is a very steep angle, so darts can hide each other."
        !read -> "Board found, but I can't read its numbers, so I took the top as 20. Turn it below if that is wrong."
        else -> "Board found. Check that the 20 sits on the 20."
    }
}

/** How much further the camera can zoom in, towards the middle of the picture, until the board fills it. Below 1 when it has to zoom out. */
fun fit(m: M3, w: Int, h: Int): Double {
    val far = (0 until 24).maxOf { val p = polar(R.BOARD, it * 15.0).let { q -> at(m, q.x, q.y) }; max(abs(p.x / w - .5), abs(p.y / h - .5)) }
    return .48 / far
}

/** One small step of zoom. */
private const val TICK = 1.03f
private fun ticks(k: Float) = (ln(k) / ln(TICK)).roundToInt()

/** [z] holds the widest zoom, the strongest one and the one in use. */
@Composable
fun Zoom(z: Triple<Float, Float, Float>, set: (Float) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    val top = ticks(z.second / z.first); val i = ticks(z.third / z.first).coerceIn(0, top); fun go(t: Int) = set(if (t >= top) z.second else z.first * TICK.pow(t))
    Btn({ go(i - 1) }, enabled = z.third > z.first, label = "Wider") { Txt("−", style = Type.head) }
    Box(Modifier.weight(1f)) { Slider(i, 0, top, "Zoom", ::go) }
    Btn({ go(i + 1) }, enabled = z.third < z.second, label = "Closer") { Txt("+", style = Type.head) }
    Txt("%.1f×".format(z.third), Modifier.widthIn(min = 44.dp), Type.strong)
}

@Composable
private fun Live(model: Model, nav: Nav) {
    val cam = model.scorer; var edit by remember { mutableStateOf(false) }; val h = cam.h; val z = cam.zoom; val running = model.live.match != null
    DisposableEffect(Unit) { cam.watched = true; onDispose { cam.watched = false } }
    Picture(cam.picture, cam.size.width, cam.size.height, h, cam.darts, edit = if (edit) cam::preview else null, pinch = if (cam.demo) null else { k -> cam.setZoom(cam.zoom.third * k) })
    Txt(verdict(h, cam.read), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Type.strong)
    Btn(if (running) "Back to the game" else "Done", { if (running) nav.play() else nav.home() }, Modifier.fillMaxWidth(), Kind.BIG)
    if (h != null && !cam.demo) Flow {
        // one number at a time
        Btn("Turn left", { cam.relock(mul(h, rot(-18 * PI / 180))) }, icon = "turn")
        Btn({ cam.relock(mul(h, rot(18 * PI / 180))) }) { Icon("turn", flip = true); Txt("Turn right", style = Type.strong) }
        Btn(if (edit) "Save position" else "Adjust by hand", { if (edit) cam.relock(cam.h); edit = !edit }, on = edit)
        Btn("Find again", { edit = false; cam.relock(null) })
        val k = fit(h, cam.size.width, cam.size.height).toFloat().coerceAtMost(z.second / z.third)
        if (k > 1.05f || (k < .97f && z.third > z.first)) Btn("Zoom to fit", { cam.setZoom(z.third * k) })
    }
    if (!cam.demo && z.second > z.first + .1f) Zoom(z, cam::setZoom)
    if (!cam.demo && cam.lenses.size > 1) Pick("Camera", model.live.settings.lens.ifEmpty { cam.lenses.first().id }, cam.lenses.map { it.id to it.name }) { cam.useLens(it) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Btn("Turn camera off", { cam.stop(); model.live.settings = model.live.settings.copy(camera = false) })
        if (cam.ms > 0) Dim("Each look takes ${cam.ms} ms on this phone.", Modifier.weight(1f))
    }
}

@Composable
fun CameraScreen(model: Model, nav: Nav, start: () -> Unit) = Page("Camera", nav::back) {
    val cam = model.scorer; var shot by remember { mutableStateOf<Shot?>(null) }; var reading by remember { mutableStateOf(false) }; var bad by remember { mutableStateOf("") }; val c = LocalColors.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { reading = true; bad = ""; cam.readPhoto(uri) { shot = it; reading = false; if (it == null) bad = "That picture could not be read." } }
    }
    if (cam.on) Live(model, nav) else {
        listOf("Stand the phone near the board" to "Anywhere with a clear view works, even well off to one side. Straight in front is most accurate.", "Keep the whole board in the picture" to "The app finds it by itself, then watches for darts.", "Throw" to "Each dart is scored as it lands. Taking the darts out moves on to the next player.").forEachIndexed { i, (a, b) ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { Txt("${i + 1}", Modifier.width(26.dp), Type.score.copy(fontSize = 42.sp, lineHeight = 38.sp), c.accent); Column(Modifier.widthIn(max = 560.dp)) { Txt(a, style = Type.strong); Dim(b) } }
        }
        Btn(if (cam.busy) "Starting" else "Start camera", start, Modifier.fillMaxWidth(), Kind.BIG, enabled = !cam.busy)
        Btn(if (reading) "Reading the photo" else "Try a photo", { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.fillMaxWidth(), enabled = !reading, icon = "photo")
        val e = cam.error.ifEmpty { bad }
        if (e.isNotEmpty()) Txt(e, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, Type.strong, c.accent)
        shot?.let { s ->
            Picture(s.picture, s.picture.width, s.picture.height, s.h, s.darts.map { P2(it.x!!, it.y!!) }, s.darts)
            Txt(result(s), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Type.strong)
        }
        Dim("Pictures stay on this phone. Nothing is uploaded.")
    }
}

fun result(s: Shot): String {
    if (s.h == null) return "No board found in this photo."
    val t = if (s.darts.isEmpty()) "Board found, no darts on it." else "${s.darts.joinToString(", ") { it.label }}. Total ${s.darts.sumOf { it.points }}."
    return t + (if (s.sure) "" else " The numbers could not be read, so the top of the board was taken as 20.") + " Took ${s.ms} ms."
}
