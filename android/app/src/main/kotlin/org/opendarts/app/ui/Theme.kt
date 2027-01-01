package org.opendarts.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import org.opendarts.app.R as Res

class Colors(val bg: Color, val ink: Color, val dim: Color, val line: Color, val panel: Color, val accent: Color, val mark: Color)

private val LIGHT = Colors(Color.White, Color(0xFF0D1F18), Color(0xFF52635B), Color(0xFFD3DBD6), Color(0xFFEEF2EF), Color(0xFFC21F32), Color(0xFF0E754C))
private val DARK = Colors(Color(0xFF0C1713), Color(0xFFEEF4F0), Color(0xFF9DB0A6), Color(0xFF2A3B33), Color(0xFF15241E), Color(0xFFDD3347), Color(0xFF3FAE7F))
val FIELD = Color(0xFF0B3D2E)
val YELLOW = Color(0xFFFFD94A)

val LocalColors = staticCompositionLocalOf { LIGHT }
/** Colour of text and icons on whatever they sit on. */
val LocalInk = staticCompositionLocalOf { Color.Black }

private val TIGHT = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both)
private fun style(font: Int, size: Int, line: Float) = TextStyle(fontFamily = FontFamily(Font(font, FontWeight.Normal)), fontSize = size.sp, lineHeight = (size * line).sp, lineHeightStyle = TIGHT)

object Type {
    val body = style(Res.font.archivo_regular, 17, 1.45f)
    val small = style(Res.font.archivo_regular, 15, 1.35f)
    val strong = style(Res.font.archivo_semibold, 17, 1.3f)
    val title = style(Res.font.archivo_bold, 28, 1.1f)
    val head = style(Res.font.archivo_bold, 22, 1.2f)
    /** Slightly narrow, for figures in rows. */
    val figure = style(Res.font.archivo_narrow, 25, 1.1f)
    /** Very narrow and heavy, for scores that have to be read from the oche. */
    val score = style(Res.font.archivo_tight, 120, .84f)
}

@Composable
fun Theme(content: @Composable () -> Unit) {
    val c = if (isSystemInDarkTheme()) DARK else LIGHT
    CompositionLocalProvider(LocalColors provides c, LocalInk provides c.ink, content = content)
}

@Composable
fun Txt(t: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, color: Color = LocalInk.current, align: TextAlign = TextAlign.Start, lines: Int = Int.MAX_VALUE) =
    BasicText(t, modifier, style.copy(color = color, textAlign = align), overflow = TextOverflow.Ellipsis, maxLines = lines)
