package org.opendarts.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.opendarts.app.ui.Theme
import org.opendarts.app.ui.Zoom
import org.opendarts.app.ui.fit
import org.opendarts.engine.Dart
import org.opendarts.engine.R
import org.opendarts.engine.aimPoint
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The real app on a pretend phone. Every screen is also saved as a picture in build/shots, to look at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h869dp-xhdpi")
class AppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = (ui.activity.application as OpendartsApp).model

    private fun shot(name: String) {
        ui.waitForIdle()
        val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val f = File(System.getProperty("shots")!!, "$name.png"); f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun tap(t: String) { ui.onNodeWithText(t).performClick(); ui.waitForIdle() }
    /** Touches the board so that the dart lands in the middle of a bed. */
    private fun dart(s: Int, m: Int) {
        ui.onNodeWithContentDescription("Dartboard").performTouchInput {
            val k = min(width, height) / 451f; val (x, y) = aimPoint(s, m)
            down(Offset(width / 2f + x.toFloat() * k, height / 2f - (y.toFloat() - 34) * k)); up()
        }
        ui.waitForIdle()
    }

    @Test fun aGameFromStartToFinish() {
        shot("home")
        tap("Play 501")
        for (n in listOf("Ana", "Ben")) { ui.onNodeWithContentDescription("Add a player").performTextInput(n); tap("Add") }
        shot("setup")
        ui.onNodeWithText("301").performScrollTo().performClick()
        ui.onNode(hasText("Start") and hasClickAction()).performClick()
        dart(20, 3); dart(20, 3); dart(19, 3)
        assertEquals(301 - 177, model.live.game!!.p[0].rem)
        shot("play")
        tap("Next"); dart(20, 1); tap("Undo"); dart(5, 1); dart(1, 1); dart(20, 1); tap("Next")
        ui.onNodeWithText("124").assertIsDisplayed()
        dart(20, 3); dart(14, 3); dart(11, 2)
        ui.onNodeWithText("Ana wins").assertIsDisplayed()
        shot("over")
        tap("Stats"); ui.waitUntil(5000) { model.store.history != null }; ui.waitForIdle(); Thread.sleep(300)
        ui.waitUntil(5000) { ui.onAllNodes(hasText("Average")).fetchSemanticsNodes().isNotEmpty() }
        shot("stats")
        assertEquals(1, model.store.history!!.size)
    }

    @Test @Config(qualifiers = "+land") fun sideways() { model.live.begin("cricket", emptyMap(), listOf(org.opendarts.engine.Player("a", "Ana", COLORS[1]), org.opendarts.engine.Player("b", "Ben", COLORS[2]))); ui.onNodeWithText("Resume Cricket").performScrollTo(); shot("home-land"); tap("Resume Cricket"); dart(20, 3); dart(19, 2); dart(18, 1); shot("cricket-land") }
    @Test @Config(qualifiers = "+w360dp-h592dp-night-hdpi") fun smallAndDark() {
        shot("home-small-dark")
        model.live.begin("x01", mapOf("start" to 501), (1..4).map { org.opendarts.engine.Player("$it", "Player $it", COLORS[it]) }); tap("Resume X01"); dart(20, 3); shot("play-small-dark")
        ui.runOnUiThread { model.live.settings = model.live.settings.copy(pad = true) }; shot("pad-small-dark")
    }
    @Test fun otherScreens() {
        ui.onNodeWithText("Settings").performScrollTo().performClick(); shot("settings"); ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Second screen").performScrollTo().performClick(); shot("room"); ui.onNodeWithContentDescription("Back").performClick()
        tap("Set up camera"); shot("camera")
    }

    /** Rendered pictures of a real turn go through the same code as the camera: find the board, find the darts, keep score. */
    @Test fun theDemoKeepsScoreByItself() {
        tap("No board handy? Watch it score")
        val t0 = System.currentTimeMillis()
        var was = ""
        while (System.currentTimeMillis() - t0 < 30000 && (model.live.game?.round ?: 0) < 2) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(25)); Thread.sleep(20); val w = "${model.scorer.status} ${model.scorer.darts.size} ${model.live.game?.turn?.map { it.label }} ${model.scorer.ms}"; if (w != was) println("${System.currentTimeMillis() - t0} $w"); was = w }
        val g = model.live.game!!; shot("demo")
        println("demo: " + model.live.match!!.ev.joinToString(" ") { it.d?.label ?: "|" } + " after ${System.currentTimeMillis() - t0} ms, error '${model.scorer.error}'")
        assertTrue(g.round >= 2, "round ${g.round}")
        assertTrue(model.live.match!!.ev.none { it.d?.label == "Miss" })
    }

    @Test fun zoomsInSmallSteps() {
        var z by mutableStateOf(Triple(1f, 10f, 1f)); val seen = mutableListOf<Float>()
        ui.activity.setContent { Theme { Column(Modifier.padding(16.dp)) { Zoom(z) { seen += it; z = z.copy(third = it) } } } }
        repeat(50) { ui.onNodeWithContentDescription("Closer").performClick() }
        assertTrue(seen.zipWithNext().all { (a, b) -> b / a in 1.02f..1.04f }, "$seen")
        shot("zoom")
        ui.onNodeWithContentDescription("Zoom").performTouchInput { down(Offset(width - 1f, height / 2f)); up() }
        assertEquals(10f, z.third)
        repeat(3) { ui.onNodeWithContentDescription("Closer").performClick() }
        assertEquals(10f, z.third)
        ui.onNodeWithContentDescription("Zoom").performTouchInput { down(Offset(1f, height / 2f)); up() }
        assertEquals(1f, z.third)
    }
    @Test fun knowsHowFarToZoom() {
        fun board(x: Double, y: Double, r: Double) = doubleArrayOf(r / R.BOARD, 0.0, x, 0.0, -r / R.BOARD, y, 0.0, 0.0, 1.0)
        assertEquals(1.92, fit(board(640.0, 360.0, 180.0), 1280, 720), .01) // half as high as the picture
        assertEquals(.96, fit(board(640.0, 360.0, 360.0), 1280, 720), .01)
        assertTrue(fit(board(640.0, 300.0, 180.0), 1280, 720) < 1.5) // not in the middle, so there is less room above it
    }
}
