package org.opendarts.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val PATHS = mapOf(
    "back" to "M15 5l-7 7 7 7", "cam" to "M3 8h4l2-3h6l2 3h4v11H3zM12 17a4 4 0 1 0 0-8 4 4 0 0 0 0 8", "undo" to "M8 5L3 10l5 5M3 10h11a6 6 0 0 1 0 12h-3", "next" to "M5 12h14M13 6l6 6-6 6",
    "x" to "M6 6l12 12M18 6L6 18", "chart" to "M4 20V10M10 20V4M16 20v-7M22 20H2", "gear" to "M12 15.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7zM12 2v3M12 19v3M2 12h3M19 12h3M5 5l2 2M17 17l2 2M19 5l-2 2M7 17l-2 2",
    "screen" to "M3 5h18v11H3zM8 20h8M12 16v4", "sound" to "M4 9v6h4l5 4V5L8 9zM17 9a4 4 0 0 1 0 6", "mute" to "M4 9v6h4l5 4V5L8 9zM17 9l5 6M22 9l-5 6", "pad" to "M5 5h3v3H5zM10.5 5h3v3h-3zM16 5h3v3h-3zM5 10.5h3v3H5zM10.5 10.5h3v3h-3zM16 10.5h3v3h-3zM5 16h3v3H5zM10.5 16h3v3h-3zM16 16h3v3h-3z",
    "board" to "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 14.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5zM12 3v6.5M12 14.5V21M3 12h6.5M14.5 12H21", "turn" to "M20 11a8 8 0 1 0-2 6M20 5v6h-6", "photo" to "M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 6M16 9.5h.01", "bot" to "M5 9h14v10H5zM12 9V5M9 13.5v1M15 13.5v1M12 5h.01",
)

@Composable
fun Icon(name: String, modifier: Modifier = Modifier, color: Color = LocalInk.current, size: Dp = 24.dp, flip: Boolean = false) {
    val p = remember(name) { PathParser().parsePathString(PATHS.getValue(name)).toPath() }
    Canvas(if (flip) modifier.size(size).scale(-1f, 1f) else modifier.size(size)) { scale(this.size.minDimension / 24, Offset.Zero) { drawPath(p, color, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) } }
}

val ROUND = RoundedCornerShape(10.dp)

enum class Kind { PLAIN, BIG, CLEAR }

/** A button. [on] marks a choice that is picked. */
@Composable
fun Btn(click: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.PLAIN, on: Boolean? = null, enabled: Boolean = true, fill: Color? = null, label: String? = null, pad: PaddingValues = PaddingValues(horizontal = if (kind == Kind.BIG) 24.dp else 16.dp, vertical = 8.dp), content: @Composable RowScope.() -> Unit) {
    val c = LocalColors.current
    val back = fill ?: when { on == true -> FIELD; kind == Kind.BIG -> c.accent; kind == Kind.CLEAR -> Color.Transparent; else -> c.panel }
    val ink = when { fill == YELLOW -> Color(0xFF1C201D); fill == Color.White -> Color(0xFF0D1F18); fill != null || on == true || kind == Kind.BIG -> Color.White; kind == Kind.CLEAR -> LocalInk.current; else -> c.ink }
    CompositionLocalProvider(LocalInk provides ink) {
        Row(modifier.alpha(if (enabled) 1f else .45f).clip(ROUND).background(back).clickable(enabled, role = Role.Button, onClick = click).semantics { if (label != null) contentDescription = label; if (on != null) selected = on }
            .defaultMinSize(48.dp, if (kind == Kind.BIG) 56.dp else 48.dp).padding(pad), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically, content)
    }
}
@Composable
fun Btn(text: String, click: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.PLAIN, on: Boolean? = null, enabled: Boolean = true, fill: Color? = null, icon: String? = null) =
    Btn(click, modifier, kind, on, enabled, fill) { if (icon != null) Icon(icon); Txt(text, style = if (kind == Kind.BIG) Type.strong.copy(fontSize = Type.body.fontSize * 1.1f) else Type.strong) }

@Composable
fun IconBtn(name: String, label: String, click: () -> Unit, modifier: Modifier = Modifier) =
    Box(modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = click).semantics { contentDescription = label }, Alignment.Center) { Icon(name) }

/** A page with a title and a back button. [foot] stays at the bottom. */
@Composable
fun Page(title: String, back: () -> Unit, foot: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(LocalColors.current.bg).windowInsetsPadding(WindowInsets.safeDrawing), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 980.dp).fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("back", "Back", back); Txt(title, Modifier.semantics { heading() }, Type.title, lines = 1)
        }
        Column(Modifier.weight(1f).widthIn(max = 980.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp), Arrangement.spacedBy(22.dp), content = content)
        if (foot != null) Box(Modifier.widthIn(max = 980.dp).fillMaxWidth().padding(16.dp, 10.dp)) { foot() }
    }
}

@Composable
fun Head(t: String, modifier: Modifier = Modifier) = Txt(t, modifier.semantics { heading() }, Type.head)
@Composable
fun Dim(t: String, modifier: Modifier = Modifier) = Txt(t, modifier, Type.small, LocalColors.current.dim)
@Composable
fun Line(modifier: Modifier = Modifier) = Spacer(modifier.fillMaxWidth().height(1.dp).background(LocalColors.current.line))

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Flow(modifier: Modifier = Modifier, gap: Dp = 10.dp, content: @Composable () -> Unit) = FlowRow(modifier, Arrangement.spacedBy(gap), Arrangement.spacedBy(gap)) { content() }

@Composable
fun Toggle(title: String, on: Boolean, set: (Boolean) -> Unit, hint: String? = null) {
    val c = LocalColors.current; val x by animateFloatAsState(if (on) 1f else 0f, label = "toggle")
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set).padding(vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Txt(title, style = Type.strong); if (hint != null) Dim(hint, Modifier.padding(top = 2.dp)) }
        Box(Modifier.size(52.dp, 30.dp).clip(CircleShape).background(if (on) c.mark else c.line)) { Box(Modifier.offset(3.dp + 22.dp * x, 3.dp).size(24.dp).background(Color.White, CircleShape)) }
    }
}

@Composable
fun <T> Pick(label: String, value: T, choices: List<Pair<T, String>>, set: (T) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Txt(label, style = Type.strong)
    Flow(gap = 6.dp) { choices.forEach { (v, t) -> Btn(t, { set(v) }, on = v == value) } }
}

@Composable
fun Field(value: String, set: (String) -> Unit, hint: String, modifier: Modifier = Modifier, max: Int = 200, style: TextStyle = Type.body, caps: Boolean = false, type: KeyboardType = KeyboardType.Text, done: () -> Unit = {}) {
    val c = LocalColors.current
    BasicTextField(value, { set(it.take(max)) }, modifier.semantics { contentDescription = hint }, textStyle = style.copy(color = c.ink), singleLine = true, cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(if (caps) KeyboardCapitalization.Characters else if (type == KeyboardType.Text) KeyboardCapitalization.Words else KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { done() },
        decorationBox = { inner -> Box(Modifier.border(1.5.dp, c.line, ROUND).defaultMinSize(minHeight = 48.dp).padding(14.dp, 10.dp), Alignment.CenterStart) { if (value.isEmpty()) Txt(hint, style = style, color = c.dim, lines = 1); inner() } })
}
/** Keeps clear of the notch on the sides and the bottom. */
@Composable
fun Modifier.sides() = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

fun Modifier.press(click: () -> Unit) = clickable(role = Role.Button, onClick = click)

@Composable
fun Slider(value: Int, from: Int, to: Int, label: String, set: (Int) -> Unit) {
    val c = LocalColors.current; val now by rememberUpdatedState(set)
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = label; progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), from.toFloat()..to.toFloat(), to - from - 1); setProgress { now(it.roundToInt().coerceIn(from, to)); true } }
        .pointerInput(from, to) {
            val r = 14.dp.toPx()
            fun pick(x: Float) = now((from + (x - r) / (size.width - 2 * r) * (to - from)).roundToInt().coerceIn(from, to))
            awaitEachGesture { val d = awaitFirstDown(); pick(d.position.x); horizontalDrag(d.id) { pick(it.position.x); it.consume() } }
        }) {
        val r = 14.dp.toPx(); val y = size.height / 2; val x = r + (size.width - 2 * r) * (value - from) / (to - from)
        drawLine(c.line, Offset(r, y), Offset(size.width - r, y), 6.dp.toPx(), StrokeCap.Round); drawLine(c.accent, Offset(r, y), Offset(x, y), 6.dp.toPx(), StrokeCap.Round); drawCircle(c.accent, r, Offset(x, y))
    }
}
