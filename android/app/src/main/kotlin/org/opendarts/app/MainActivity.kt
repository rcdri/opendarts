package org.opendarts.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.LifecycleOwner
import org.opendarts.app.ui.CameraScreen
import org.opendarts.app.ui.Home
import org.opendarts.app.ui.PlayScreen
import org.opendarts.app.ui.RoomScreen
import org.opendarts.app.ui.SettingsScreen
import org.opendarts.app.ui.Setup
import org.opendarts.app.ui.StatsScreen
import org.opendarts.app.ui.Theme

sealed interface Screen {
    data object Home : Screen
    data object Play : Screen
    data object Camera : Screen
    data object Stats : Screen
    data object Room : Screen
    data object Settings : Screen
    data class Setup(val game: String) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = (application as OpendartsApp).model
        setContent { Theme { App(model, this) } }
    }
}

/** Which screen is open, and how to get to another one. */
class Nav {
    private var stack by mutableStateOf(listOf<Screen>(Screen.Home))
    val now get() = stack.last()
    val deep get() = stack.size > 1
    /** Going somewhere that is already open steps back to it. */
    fun to(s: Screen) { val i = stack.indexOf(s); stack = if (i >= 0) stack.take(i + 1) else stack + s }
    fun back() { if (deep) stack = stack.dropLast(1) }
    fun home() { stack = listOf(Screen.Home) }
    /** From setting a game up to playing it: going back leads home from there. */
    fun play() { stack = listOf(Screen.Home, Screen.Play) }
}

@Composable
fun App(model: Model, owner: LifecycleOwner, nav: Nav = remember { Nav() }) {
    val view = LocalView.current; val dark = isSystemInDarkTheme(); val s = nav.now
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) model.scorer.start(owner) else model.scorer.error = "The camera is not allowed yet. Turn it on for opendarts in your phone's settings, under Apps."
    }
    val camera = { if (view.context.checkCallingOrSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) model.scorer.start(owner) else ask.launch(Manifest.permission.CAMERA) }
    (view.context as? ComponentActivity)?.window?.let { w ->
        LaunchedEffect(s, dark) { WindowCompat.getInsetsController(w, view).isAppearanceLightStatusBars = !dark && s != Screen.Home && s != Screen.Play }
        LaunchedEffect(model.scorer.on) { if (model.scorer.on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val leave = { if (model.scorer.demo) { model.scorer.stop(); model.live.end() }; nav.back() }
    BackHandler(nav.deep) { leave() }
    when (s) {
        Screen.Home -> Home(model, nav)
        Screen.Play -> PlayScreen(model, nav, camera, leave)
        Screen.Camera -> CameraScreen(model, nav, camera)
        Screen.Stats -> StatsScreen(model, nav)
        Screen.Room -> RoomScreen(model, nav, camera)
        Screen.Settings -> SettingsScreen(model, nav)
        is Screen.Setup -> Setup(model, nav, s.game)
    }
}
