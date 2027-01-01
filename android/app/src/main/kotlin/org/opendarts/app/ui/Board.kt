package org.opendarts.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.opendarts.engine.Aim
import org.opendarts.engine.Dart
import org.opendarts.engine.R
import org.opendarts.engine.SECTORS
import org.opendarts.engine.aimPoint
import org.opendarts.engine.hit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// Everything here is drawn in board millimetres, with the bull at 0,0 and y pointing down.

private const val EDGE = 451f
private val RIM = Color(0xFF171A18); private val DARK = Color(0xFF1C201D); private val LIGHT = Color(0xFFE9DCBD); private val RED = Color(0xFFC5283A); private val GREEN = Color(0xFF12804F); private val WIRE = Color(0xFFC9CCC6)

private fun at(r: Double, deg: Double) = Offset((r * sin(deg * PI / 180)).toFloat(), (-r * cos(deg * PI / 180)).toFloat())
private fun ring(r: Double) = Rect(Offset.Zero, r.toFloat())
private fun Path.bed(r0: Double, r1: Double, k: Int) {
    val a = k * 18f - 99
    arcTo(ring(r1), a, 18f, true); arcTo(ring(r0), a + 18, -18f, false); close()
}

/** The printed board: a few shapes that never change, so they are only worked out once. */
private object Face {
    private fun beds(odd: Int, f: Path.(Int) -> Unit) = Path().apply { for (k in odd until 20 step 2) f(k) }
    val dark = beds(0) { bed(R.OUTER, R.T0, it); bed(R.T1, R.D0, it) }
    val light = beds(1) { bed(R.OUTER, R.T0, it); bed(R.T1, R.D0, it) }
    val red = beds(0) { bed(R.T0, R.T1, it); bed(R.D0, R.D1, it) }
    val green = beds(1) { bed(R.T0, R.T1, it); bed(R.D0, R.D1, it) }
    val wires = Path().apply {
        for (r in doubleArrayOf(R.BULL, R.OUTER, R.T0, R.T1, R.D0, R.D1)) addOval(ring(r))
        for (k in 0 until 20) { val p = at(R.OUTER, k * 18.0 + 9); val q = at(R.D1 + 6, k * 18.0 + 9); moveTo(p.x, p.y); lineTo(q.x, q.y) }
    }
}
private fun DrawScope.face(numbers: List<TextLayoutResult>) {
    drawCircle(RIM, 225.5f, Offset.Zero)
    drawPath(Face.dark, DARK); drawPath(Face.light, LIGHT); drawPath(Face.red, RED); drawPath(Face.green, GREEN)
    drawCircle(GREEN, R.OUTER.toFloat(), Offset.Zero); drawCircle(RED, R.BULL.toFloat(), Offset.Zero)
    drawPath(Face.wires, WIRE, style = Stroke(1f))
    numbers.forEachIndexed { k, t -> val p = at(198.0, k * 18.0); drawText(t, topLeft = Offset(p.x - t.size.width / 2f, p.y - t.size.height / 2f)) }
}
private fun shape(a: Aim) = Path().apply {
    val k = SECTORS.indexOf(a.s)
    when { a.s == 25 -> addOval(ring(if (a.m == 2) R.BULL else R.OUTER)); k < 0 -> {}; a.m == 3 -> bed(R.T0, R.T1, k); a.m == 2 -> bed(R.D0, R.D1, k); else -> { bed(R.OUTER, R.T0, k); bed(R.T1, R.D0, k) } }
}
/** Draws in board mm, with [x], [y] in the middle and [wide] mm across. */
private fun DrawScope.mm(wide: Float, x: Float = 0f, y: Float = 0f, f: DrawScope.() -> Unit) {
    val k = size.minDimension / wide
    withTransform({ translate(size.width / 2, size.height / 2); scale(k, k, Offset.Zero); translate(-x, -y) }, f)
}

/** Where to draw a dart: its real position, or the middle of the bed when it was typed in. */
fun spot(d: Dart, i: Int = 0): Offset? {
    val x = d.x; val y = d.y
    if (x != null && y != null) return Offset(x.toFloat(), -y.toFloat())
    return if (d.s == 0) null else aimPoint(d.s, d.m).let { (u, v) -> Offset((u + i % 3 * 5 - 5).toFloat(), -v.toFloat()) }
}

@Composable
private fun numbers(): List<TextLayoutResult> {
    val m = rememberTextMeasurer(20)
    // measured at one pixel per mm, because the drawing is scaled up as a whole
    return remember(m) { SECTORS.map { m.measure("$it", Type.figure.copy(fontSize = 24.sp, lineHeight = 24.sp, color = Color(0xFFF3F1EA)), density = Density(1f, 1f)) } }
}

@Composable
fun Board(modifier: Modifier = Modifier, aims: List<Aim> = emptyList(), darts: List<Dart> = emptyList(), color: Color = Color(0xFFC21F32), label: String = "Dartboard", onDart: ((Dart) -> Unit)? = null, extra: (DrawScope.() -> Unit)? = null) {
    val n = numbers(); var finger by remember { mutableStateOf<Offset?>(null) }; val send by rememberUpdatedState(onDart)
    val lit = remember(aims) { aims.map(::shape) }
    BoxWithConstraints(modifier.semantics { contentDescription = label }, Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { mm(EDGE) { face(n) } } // on its own, so that moving a finger does not redraw the whole board
        val touch = if (onDart == null) Modifier else Modifier.pointerInput(Unit) {
            fun where(p: Offset, touch: Boolean): Offset { val k = EDGE / min(size.width, size.height); return Offset((p.x - size.width / 2f) * k, (p.y - size.height / 2f) * k - if (touch) 34 else 0) } // a finger hides what it points at, so aim a little above it
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume(); val t = down.type == PointerType.Touch
                finger = where(down.position, t)
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (e == null) { finger = null; break }
                    if (!e.pressed) { finger?.let { val d = hit(it.x.toDouble(), -it.y.toDouble()); send?.invoke(d) }; finger = null; break }
                    finger = where(e.position, t); e.consume()
                }
            }
        }
        Canvas(Modifier.fillMaxSize().then(touch)) {
            mm(EDGE) {
                lit.forEachIndexed { i, p -> drawPath(p, YELLOW, if (i == 0) .95f else .5f); if (i == 0) drawPath(p, Color.White, style = Stroke(1.5f)) }
                extra?.invoke(this)
                darts.forEachIndexed { i, d -> spot(d, i)?.let { drawCircle(color, 8.5f, it); drawCircle(Color.White, 8.5f, it, style = Stroke(2.5f)); drawCircle(Color.White, 2.2f, it) } }
                finger?.let { drawCircle(Color.White, 3f, it); drawCircle(Color.Black, 3f, it, style = Stroke(.8f)) }
            }
        }
        finger?.let { p ->
            val w = (min(maxWidth.value, maxHeight.value) * .36f).coerceAtMost(170f).dp; val c = LocalColors.current
            Column(Modifier.align(if (p.y < -60) (if (p.x > 0) Alignment.BottomStart else Alignment.BottomEnd) else if (p.x > 0) Alignment.TopStart else Alignment.TopEnd).shadow(8.dp, RoundedCornerShape(14.dp)).background(c.bg).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.size(w).clip(ROUND).background(RIM)) { mm(64f, p.x, p.y) { face(n); drawCircle(Color.White, 1.6f, p); drawCircle(Color.Black, 1.6f, p, style = Stroke(.6f)) } }
                Txt(hit(p.x.toDouble(), -p.y.toDouble()).label, Modifier.padding(top = 4.dp), Type.figure)
            }
        }
    }
}

/** Buttons for people who would rather type. */
@Composable
fun Pad(modifier: Modifier = Modifier, onDart: (Dart) -> Unit) {
    var m by remember { mutableIntStateOf(1) }
    fun go(s: Int) { onDart(if (s == 0) Dart(0, 0) else Dart(s, if (s == 25) min(2, m) else m)); m = 1 }
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) { listOf("Single", "Double", "Treble").forEachIndexed { i, t -> Btn(t, { m = i + 1 }, Modifier.weight(1f), on = m == i + 1) } }
        @Composable fun key(t: String, mod: Modifier, s: Int) = Box(mod.clip(ROUND).background(LocalColors.current.panel).then(Modifier.press { go(s) }), Alignment.Center) { Txt(t, style = Type.figure) }
        for (r in 0 until 4) Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            for (c in 0 until 6) { val i = r * 6 + c + 1; if (i <= 20) key("$i", Modifier.weight(1f).fillMaxSize(), i) else if (i == 21) key(if (m == 1) "25" else "Bull", Modifier.weight(2f).fillMaxSize(), 25) else if (i == 22) key("Miss", Modifier.weight(2f).fillMaxSize(), 0) }
        }
    }
}
