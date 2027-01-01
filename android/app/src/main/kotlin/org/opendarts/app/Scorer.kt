package org.opendarts.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.LifecycleOwner
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.opendarts.engine.Codec
import org.opendarts.engine.Dart
import org.opendarts.play.Expected
import org.opendarts.vision.Detector
import org.opendarts.vision.Frame
import org.opendarts.vision.M3
import org.opendarts.vision.Native
import org.opendarts.vision.P2
import org.opendarts.vision.Status
import org.opendarts.vision.Step
import org.opendarts.vision.Tip
import org.opendarts.vision.Tracker
import org.opendarts.vision.Up
import org.opendarts.vision.fuse
import org.opendarts.vision.mul
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

class Lens(val id: String, val name: String)
/** What was found in a photo. [h] is null when there was no board. */
class Shot(val picture: ImageBitmap, val h: M3?, val darts: List<Dart>, val sure: Boolean, val ms: Long)

/** A picture in memory that C code can read. */
private class Pixels(val w: Int, val h: Int) {
    val at = Native.alloc(4L * w * h)
    val bytes = Native.view(at, 4L * w * h)
    val frame get() = Frame(bytes, w, h)
    private var row = IntArray(0)
    /** Goes through packed colours, because the byte order inside a bitmap is not the same everywhere. */
    fun take(b: Bitmap) {
        val out = bytes.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer(); if (row.size != w) row = IntArray(w)
        for (y in 0 until h) { b.getPixels(row, 0, w, 0, y, w, 1); for (x in 0 until w) { val c = row[x]; row[x] = (c and 0xFF00FF00.toInt()) or (c shr 16 and 255) or (c and 255 shl 16) }; out.put(row) }
    }
    fun free() = Native.free(at)
}

/** The camera session: grabs pictures, runs the vision code on its own thread, and hands what it saw to the match. */
class Scorer(private val app: Application, private val live: Live, private val rooms: Rooms) : SensorEventListener {
    var on by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf("")
    var status by mutableStateOf(Status.OFF); private set
    /** Where the board is in the picture. */
    var h by mutableStateOf<M3?>(null); private set
    /** False when the numbers on the board could not be read. */
    var read by mutableStateOf(true); private set
    var size by mutableStateOf(Size(1280, 720)); private set
    /** Darts on the board, in board mm. */
    var darts by mutableStateOf(listOf<P2>()); private set
    /** True while darts that were already scored are still in the board. */
    var occupied by mutableStateOf(false); private set
    var ms by mutableStateOf(0L); private set
    /** What the camera sees, or the picture shown in demo mode. */
    var picture by mutableStateOf<ImageBitmap?>(null); private set
    var demo by mutableStateOf(false); private set
    var lenses by mutableStateOf(listOf<Lens>()); private set
    /** Widest zoom, strongest zoom, current zoom. */
    var zoom by mutableStateOf(Triple(1f, 1f, 1f)); private set
    /** The camera screen sets this, because only it needs a smooth picture. */
    @Volatile var watched = false

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { Thread(it, "vision").apply { priority = Thread.NORM_PRIORITY } }
    private val grab = Executors.newSingleThreadExecutor { Thread(it, "camera") }

    // ---- on the vision thread ----
    private val detector by lazy { Detector(model("board"), model("tip"), model("number")) }
    private val tracker by lazy { Tracker(detector).apply { merge = { t -> if (now() - otherAt < 1500) fuse(t, other) else t } } }
    private var other = listOf<Tip>()
    private var otherAt = 0L
    private var seenSize = 0 to 0

    // ---- shared ----
    /** True when the last picture has been dealt with completely, including what it changed in the match. */
    @Volatile private var idle = true
    /** True when the next picture should not wait, because something just happened at the board. */
    @Volatile private var soon = false
    /** Goes up when the camera stops, so that late answers are ignored. */
    @Volatile private var session = 0
    private var spare: Pixels? = null

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var owner: LifecycleOwner? = null
    private val sensors = app.getSystemService(SensorManager::class.java)
    private var asked: Expected? = null

    private fun now() = SystemClock.elapsedRealtime()
    private fun model(n: String) = app.assets.open("models/$n.odn").use { it.readBytes() }

    init {
        live.listeners += ::expect
        rooms.onTips = { t -> if (on) work.execute { other = t; otherAt = now() } }
    }

    /** Tell the tracker how many darts the current turn still expects. */
    private fun expect() {
        if (!on) return
        val e = live.table.expected() ?: return
        if (e == asked) return
        val fresh = e.turn != asked?.turn
        asked = e
        work.execute { tracker.room = e.n; if (fresh) tracker.reset(keepDarts = true) }
    }

    /** Looks at the picture in [spare]. Call it only while [idle]. */
    private fun score(p: Pixels) {
        idle = false
        val s = session; val t0 = now()
        work.execute {
            try {
                if (seenSize != p.w to p.h) { seenSize = p.w to p.h; tracker.forget() } // the phone was turned
                val step = tracker.push(p.frame, t0.toDouble())
                soon = tracker.soon
                val h = tracker.h; val read = tracker.read; val d = tracker.darts.filter { !it.fell }; val at = d.map { P2(it.x, it.y) }; val told = d.any { it.told }; val ms = now() - t0
                main.post { if (s == session) { size = Size(p.w, p.h); show(step, h, read, at, told, ms) }; idle = true }
            } catch (e: Throwable) {
                main.post { if (s == session) { error = "Scoring stopped: ${e.message ?: e.javaClass.simpleName}"; stop() }; idle = true }
            }
        }
    }

    private fun show(step: Step, h: M3?, read: Boolean, at: List<P2>, told: Boolean, ms: Long) {
        // Android forgets the zoom every time the camera starts, also when the app comes back from the background
        camera?.cameraInfo?.zoomState?.value?.let { if (abs(it.zoomRatio - zoom.third) > .01f) applyZoom() }
        status = step.status; this.h = h; this.read = read; darts = at; occupied = told
        if (step.looked) { this.ms = ms; rooms.shareTips(step.tips) }
        live.table.seen(step.events)
    }

    // ---- camera ----------------------------------------------------------------------------------------------------

    /** The permission has to be granted before this. */
    fun start(owner: LifecycleOwner) {
        if (demo) stop()
        if (on || busy) return
        busy = true; error = ""; this.owner = owner
        val f = ProcessCameraProvider.getInstance(app)
        f.addListener({
            try {
                provider = f.get()
                bind(live.settings.lens)
                on = true; status = Status.SEARCHING; asked = null
                live.settings = live.settings.copy(camera = true)
                sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI, main) }
                expect()
            } catch (e: Exception) {
                error = if (e is IllegalArgumentException) "No camera was found on this device." else "The camera could not be started: ${(e.cause ?: e).message}"
            }
            busy = false
        }, { main.post(it) })
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun id(i: CameraInfo) = Camera2CameraInfo.from(i).cameraId

    private fun bind(want: String) {
        val p = provider!!; val all = p.availableCameraInfos
        lenses = all.mapIndexed { i, c -> Lens(id(c), when (c.lensFacing) { CameraSelector.LENS_FACING_BACK -> "Back"; CameraSelector.LENS_FACING_FRONT -> "Front"; else -> "Plugged in" } + if (all.take(i).any { it.lensFacing == c.lensFacing }) " ${i + 1}" else "") }
        val pick = all.firstOrNull { id(it) == want } ?: all.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_BACK } ?: all.firstOrNull() ?: throw IllegalArgumentException()
        front = pick.lensFacing == CameraSelector.LENS_FACING_FRONT
        val a = ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setOutputImageRotationEnabled(true)
            .setTargetRotation(rotation)
            .build()
        a.setAnalyzer(grab, ::frame)
        p.unbindAll()
        val c = p.bindToLifecycle(owner!!, CameraSelector.Builder().addCameraFilter { l -> l.filter { id(it) == id(pick) } }.build(), a)
        analysis = a; camera = c
        c.cameraInfo.zoomState.value?.let { val most = minOf(it.maxZoomRatio, 10f); zoom = Triple(it.minZoomRatio, most, live.settings.zoom.coerceIn(it.minZoomRatio, most)) }
        seenZoom = 1f
    }

    fun useLens(id: String) {
        live.settings = live.settings.copy(lens = id, zoom = 1f)
        if (on && !demo) try { relock(null); bind(id) } catch (e: Exception) { error = "That camera could not be started."; stop() }
    }
    /** The zoom at which the board was last placed. */
    private var seenZoom = 1f
    fun setZoom(z: Float) {
        val v = z.coerceIn(zoom.first, zoom.second)
        if (v == zoom.third) return
        zoom = zoom.copy(third = v)
        applyZoom()
        main.removeCallbacks(saveZoom); main.postDelayed(saveZoom, 800)
    }
    private fun applyZoom() {
        val v = zoom.third; val f = camera?.cameraControl?.setZoomRatio(v) ?: return
        f.addListener({
            // a newer wish cancels this one, and then that one tells where the board went
            if (camera == null || runCatching { f.get() }.isFailure) return@addListener
            val k = (v / seenZoom).toDouble(); val w = size.width / 2.0; val t = size.height / 2.0
            seenZoom = v
            val m = doubleArrayOf(k, 0.0, w - k * w, 0.0, k, t - k * t, 0.0, 0.0, 1.0)
            h = h?.let { mul(m, it) }
            // everything moves away from the middle of the picture, so the board doesn't have to be searched for
            work.execute { tracker.shift(m) }
        }, { main.post(it) })
    }
    private val saveZoom = Runnable { live.settings = live.settings.copy(zoom = zoom.third) }

    private val views = arrayOfNulls<Bitmap>(3)
    private var view = 0
    private var shown: Pixels? = null
    /** Runs on the camera thread. While it holds on to a picture, CameraX skips new ones without spending any work on them. */
    private fun frame(im: ImageProxy) {
        val t0 = now(); val s = session
        im.use {
            val plane = im.planes[0]; val w = im.width; val h = im.height
            if (watched) {
                val q = shown?.takeIf { it.w == w && it.h == h } ?: Pixels(w, h).also { shown?.free(); shown = it }
                Native.frame(plane.buffer, plane.rowStride, w, h, q.at)
                view = (view + 1) % views.size
                val b = views[view]?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { views[view] = it }
                q.bytes.rewind(); b.copyPixelsFromBuffer(q.bytes)
                main.post { if (s == session && on) { picture = b.asImageBitmap(); if (this.h == null) size = Size(w, h) } }
            }
            if (idle && s == session && on) {
                val q = spare?.takeIf { it.w == w && it.h == h } ?: Pixels(w, h).also { spare?.free(); spare = it }
                Native.frame(plane.buffer, plane.rowStride, w, h, q.at)
                score(q)
            }
            val rest = (if (watched || soon) 50 else 130) - (now() - t0)
            if (rest > 0) SystemClock.sleep(rest)
        }
    }

    fun stop() {
        session++
        provider?.unbindAll()
        sensors?.unregisterListener(this)
        main.removeCallbacks(demoTick)
        analysis = null; camera = null; on = false; demo = false; status = Status.OFF; h = null; darts = emptyList(); occupied = false; picture = null; asked = null
        work.execute { tracker.forget(); tracker.level = null }
    }

    /** Puts the board where a person says it is, or looks for it again when [m] is null. */
    fun relock(m: M3?) {
        h = m
        work.execute { if (m != null) { tracker.lock(m, sure = true); tracker.read = true } else tracker.forget() }
    }
    fun preview(m: M3) { h = m }

    // ---- which way is up -------------------------------------------------------------------------------------------

    private var rotation = Surface.ROTATION_0
    private var front = false
    private var turned = 0L
    /** A phone on a shelf is often sideways or crooked. Gravity tells how, so the picture is turned upright and the 20 is looked for at the real top. */
    override fun onSensorChanged(e: SensorEvent) {
        val (x, y) = e.values
        // how much of "up" points to the top of the screen, for each way the phone can stand
        fun top(r: Int) = when (r) { Surface.ROTATION_90 -> x; Surface.ROTATION_180 -> -y; Surface.ROTATION_270 -> -x; else -> y }
        val best = (0..3).maxByOrNull(::top)!!
        if (best == rotation || top(best) < top(rotation) + 3) turned = now() // well past the halfway point, for a second
        else if (now() - turned > 1000) { rotation = best; analysis?.targetRotation = best; work.execute { tracker.forget() } }
        val up = top(rotation); val right = when (rotation) { Surface.ROTATION_90 -> -y; Surface.ROTATION_180 -> -x; Surface.ROTATION_270 -> y; else -> x }; val n = hypot(up, right)
        val level = if (n < 3) null else Up((if (front) -right else right) / n.toDouble(), -up / n.toDouble())
        work.execute { tracker.level = level }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---- demo ------------------------------------------------------------------------------------------------------

    private var slides = listOf<Bitmap>()
    private var slide = 0
    private var slideAt = 0L
    private val demoTick = object : Runnable {
        override fun run() {
            main.postDelayed(this, 140)
            val g = live.game; val n = slide % 4
            // the next dart is only thrown once the last one has been scored and the game is ready for it
            if (status != Status.SEARCHING && g != null && !g.over && now() - slideAt > (if (n == 3) 3200 else 1900) && (if (n == 3) g.turnDone else g.turn.size == n || now() - slideAt > 6000)) {
                slide = (slide + 1) % slides.size; slideAt = now(); picture = slides[slide].asImageBitmap()
            }
            if (!idle) return
            val b = slides[slide]; val q = spare?.takeIf { it.w == b.width && it.h == b.height } ?: Pixels(b.width, b.height).also { spare?.free(); spare = it }
            q.take(b)
            score(q)
        }
    }
    /** Plays rendered pictures through the real scoring code, for people without a board at hand. */
    fun startDemo(ready: () -> Unit) {
        if (busy) return
        stop()
        busy = true; error = ""
        grab.execute {
            val all = try {
                Codec.parse(app.assets.open("demo/list.json").bufferedReader().use { it.readText() }).jsonArray.map { it.jsonPrimitive.content }.let { names -> val seen = HashMap<String, Bitmap>(); names.map { n -> seen.getOrPut(n) { app.assets.open("demo/$n").use { s -> BitmapFactory.decodeStream(s)!! } } } }
            } catch (_: Exception) { null }
            main.post {
                busy = false
                if (all == null) { error = "The demo could not be loaded."; return@post }
                slides = all; slide = 0; slideAt = now(); picture = all[0].asImageBitmap()
                on = true; demo = true; status = Status.SEARCHING; asked = null
                ready()
                expect()
                demoTick.run()
            }
        }
    }

    // ---- photos ----------------------------------------------------------------------------------------------------

    /** Finds the darts in one photo. */
    fun readPhoto(uri: Uri, done: (Shot?) -> Unit) = work.execute {
        val r = try {
            val b = photo(uri); val t0 = now(); val p = Pixels(b.width, b.height)
            p.take(b); detector.setFrame(p.frame); p.free()
            val q = detector.locate(); val l = q?.let { detector.study(it.h) }
            Shot(b.asImageBitmap(), l?.h, l?.tips.orEmpty().map { it.dart }, q?.read == true, now() - t0)
        } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
        main.post { done(r) }
    }
    private fun photo(uri: Uri): Bitmap {
        fun open() = app.contentResolver.openInputStream(uri)!!
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, o) }
        val long = max(o.outWidth, o.outHeight); var half = 1
        while (long / (half * 2) >= 1600) half *= 2
        val raw = open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = half; inPreferredConfig = Bitmap.Config.ARGB_8888 }) }!!
        val turn = if (Build.VERSION.SDK_INT >= 24) open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } else 1
        val s = minOf(1f, 1600f / max(raw.width, raw.height))
        val m = Matrix().apply { postScale(s, s); when (turn) { 3 -> postRotate(180f); 6 -> postRotate(90f); 8 -> postRotate(270f) } }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
    }
}
