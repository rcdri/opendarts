package org.opendarts.vision

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.opendarts.engine.Codec
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private fun JsonElement?.m3(): M3 = this!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
private fun JsonObject.num(k: String) = this[k]!!.jsonPrimitive.double
private fun JsonObject.yes(k: String) = this[k]?.let { it !is JsonNull && it.jsonPrimitive.booleanOrNull == true } == true
private fun JsonObject.text(k: String) = this[k]!!.jsonPrimitive.content

/** Recorded sessions: what the camera saw in every frame, and what the tracker made of it. Both versions of the app have to agree. */
class TrackerTest {
    private val none = ByteBuffer.allocateDirect(0)

    @Test fun sessionsAgreeWithTheRecording() {
        val sessions = Codec.parse(GZIPInputStream(javaClass.getResourceAsStream("/tracker.json.gz")!!).bufferedReader().readText()).jsonArray
        var frames = 0; var events = 0
        sessions.forEachIndexed { s, ops ->
            var now = JsonObject(emptyMap()); var tries = 0
            val tr = Tracker(object : Eyes {
                override fun setFrame(f: Frame) {}
                override fun thumb(w: Int, h: Int): ByteArray = Base64.getDecoder().decode(now.text("thumb"))
                override fun look(h: M3, thresh: Double, way: Int): Look = now["look"]!!.jsonObject.let { q -> Look(q["tips"]!!.jsonArray.map { it.jsonObject }.map { Tip(it.num("x"), it.num("y"), it.num("conf"), it.num("ax"), it.num("ay"), it.yes("hidden")) }, q["H"].m3(), q.num("agree"), q.num("moved"), q["view"]?.jsonPrimitive?.content?.let { Base64.getDecoder().decode(it) }) }
                override fun locate(up: Up?): Found? = (now["locate"]!!.jsonArray[tries++] as? JsonObject)?.let { Found(it["H"].m3(), it.num("margin"), it.yes("read"), it.num("agree")) }
            })
            ops.jsonArray.forEachIndexed { i, o ->
                val q = o.jsonObject; val a = q["a"]?.jsonArray
                when (q.text("op")) {
                    "lock" -> tr.lock(a!![0].m3(), a.getOrNull(1)?.jsonPrimitive?.booleanOrNull ?: false)
                    "forget" -> tr.forget()
                    "reset" -> tr.reset(a!!.getOrNull(0)?.jsonPrimitive?.booleanOrNull ?: false)
                    else -> {
                        now = q; tries = 0; tr.room = q["room"]!!.jsonPrimitive.int
                        val got = tr.push(Frame(none, q["w"]!!.jsonPrimitive.int, q["h"]!!.jsonPrimitive.int), q.num("now")); val want = q["out"]!!.jsonObject; val at = "session $s, step $i"
                        assertEquals(want.text("status"), got.status.name.lowercase(), at)
                        assertEquals(want["looked"]!!.jsonPrimitive.boolean, got.looked, at)
                        assertEquals(want["events"]!!.jsonArray.map { e -> e.jsonObject.let { it.text("t") + ((it["dart"] as? JsonObject)?.let { d -> " ${d.text("s")}x${d.text("m")} #${it.text("id")}" } ?: "") } }, got.events.map { e ->
                            when (e) {
                                is Event.Landed -> "dart ${e.dart.s}x${e.dart.m} #${e.id}"; is Event.Moved -> "moved ${e.dart.s}x${e.dart.m} #${e.id}"; is Event.Fell -> "fell ${e.dart.s}x${e.dart.m} #${e.id}"; is Event.Back -> "back ${e.dart.s}x${e.dart.m} #${e.id}"
                                Event.Cleared -> "cleared"; Event.Visit -> "visit"; Event.Lost -> "lost"; Event.BoardFound -> "found"
                            }
                        }, at)
                        assertEquals(want["room"]!!.jsonPrimitive.int, tr.room, at)
                        val darts = want["darts"]!!.jsonArray.map { it.jsonArray }
                        assertEquals(darts.size, tr.darts.size, at)
                        for ((w, d) in darts.zip(tr.darts)) {
                            assertTrue(abs(w[1].jsonPrimitive.double - d.x) < 1e-9 && abs(w[2].jsonPrimitive.double - d.y) < 1e-9, at)
                            assertEquals(listOf(w[0], w[3], w[4]).map { it.jsonPrimitive.int } + w.drop(5).map { it.jsonPrimitive.boolean }, listOf(d.id, d.n, d.missed, d.told, d.hidden, d.fell, d.under), at)
                        }
                        frames++; events += got.events.size
                    }
                }
            }
        }
        assertTrue(sessions.size > 15 && frames > 500 && events > 50, "${sessions.size} sessions, $frames frames, $events events")
    }

    @Test fun twoCamerasCrossWhereTheDartIs() {
        val (t, miss) = combine(Tip(3.0, 0.0, .9, 1.0, 0.0), Tip(0.0, -4.0, .9, 0.0, 1.0))
        assertTrue(hypot(t.x, t.y) < 1.6 && miss < 14, "$t $miss")
        assertEquals(2, fuse(listOf(Tip(0.0, 0.0, .9)), listOf(Tip(80.0, 0.0, .9))).size)
        assertEquals(0, fuse(listOf(Tip(0.0, 0.0, .4)), emptyList()).size)
    }
}

class GeomTest {
    private val cam: M3 = doubleArrayOf(2.1, -.3, 640.0, .2, -1.7, 380.0, .0006, -.0011, 1.0)

    @Test fun discAndBullGiveBackTheCamera() {
        val pts = List(90) { val a = it * 4 * PI / 180; at(cam, 170 * sin(a), 170 * cos(a)) }
        val h = discHomography(assertNotNull(fitEllipse(pts)), at(cam, 0.0, 0.0)); val turn = mul(inv(cam), h)
        for (i in 0 until 20) { val a = i * 18 * PI / 180; val p = at(turn, 100 * sin(a), 100 * cos(a)); assertEquals(100.0, hypot(p.x, p.y), .01) }
    }
    @Test fun fourPointsAreExact() {
        val s = listOf(P2(0.0, 170.0), P2(170.0, 0.0), P2(0.0, -170.0), P2(-170.0, 0.0)); val h = fromFour(s, s.map { at(cam, it.x, it.y) })
        val p = at(h, 50.0, 60.0); val q = at(cam, 50.0, 60.0)
        assertEquals(q.x, p.x, 1e-6); assertEquals(q.y, p.y, 1e-6)
    }
    @Test fun alignmentFindsASmallSlip() { // the drawing of the ideal board, moved
        val t = template(); val n = CROP * CROP; val slip = doubleArrayOf(1.01, .012, 2.5, -.008, .99, -3.0, 0.0, 0.0, 1.0); val m = mul(mul(RECT, inv(slip)), RECT_INV); val rgb = FloatArray(3 * n)
        for (y in 0 until CROP) for (x in 0 until CROP) {
            val p = at(m, x.toDouble(), y.toDouble()); val i = y * CROP + x; val u = (p.x + .5).toInt(); val v = (p.y + .5).toInt()
            if (p.x < 0 || p.y < 0 || u >= CROP || v >= CROP) continue
            val b = mul(inv(slip), RECT_INV).let { at(it, x.toDouble(), y.toDouble()) }; val k = v * CROP + u; val ring = (t[n + k] + 1) / 2; val red = ((Math.toDegrees(kotlin.math.atan2(b.x, b.y)) + 369) % 360 / 18).toInt() % 2 == 0
            val base = -.1f - .7f * t[k]
            rgb[i] = base * (1 - ring) + ring * if (red) .6f else -.7f; rgb[n + i] = base * (1 - ring) + ring * if (red) -.7f else .3f; rgb[2 * n + i] = base * (1 - ring) - .5f * ring
        }
        val q = Align.align(rgb, doubleArrayOf(13.0, 7.0, 4.0, 3.0)); val d = mul(inv(slip), q.g)
        for (p in listOf(P2(0.0, 165.0), P2(165.0, 0.0), P2(-110.0, -110.0))) { val r = at(mul(slip, d), p.x, p.y); val w = at(slip, p.x, p.y); assertTrue(hypot(r.x - w.x, r.y - w.y) < .6, "$r should be $w, agree ${q.agree}") }
    }
}

/** The phone has to give the same answers as the Python version the networks were trained and measured with. */
class DetectorTest {
    private val root = File(System.getProperty("shared")); private val dir = File(root, "app/test/fixtures")
    private fun model(n: String) = File(root, "app/public/models/$n.odn").readBytes()
    private val eyes by lazy { Detector(model("board"), model("tip"), model("number")) }
    private val cases by lazy { Codec.parse(File(dir, "expected.json").readText()).jsonArray.map { it.jsonObject } }
    private fun frame(f: File): Frame {
        val im = ImageIO.read(f); val stride = im.width * 4 + 12; val b = ByteBuffer.allocateDirect(stride * im.height) // rows with padding, as some phones send them
        for (y in 0 until im.height) for (x in 0 until im.width) { val c = im.getRGB(x, y); val i = y * stride + 4 * x; b.put(i, (c shr 16).toByte()).put(i + 1, (c shr 8).toByte()).put(i + 2, c.toByte()).put(i + 3, -1) }
        return Frame(b, im.width, im.height, stride)
    }

    @Test fun scoresByTheNumbersWhenTheRingWasTurned() {
        eyes.setFrame(frame(File(dir, "scene0.jpg"))); val h = eyes.locate()!!.h; val p = eyes.study(h); val q = eyes.study(mul(h, rot(Math.PI / 10)))
        assertEquals(listOf(false, true, true), listOf(p.turned, q.turned, p.tips.isNotEmpty())); assertEquals(p.tips.size, q.tips.size)
        for (a in p.tips) { val t = at(rot(-Math.PI / 10), a.x, a.y); assertTrue(q.tips.minOf { hypot(it.x - t.x, it.y - t.y) } < 1) }
    }

    @Test fun agreesWithPython() {
        val wrong = mutableListOf<String>()
        for (c in cases) {
            val f = c.text("file"); eyes.setFrame(frame(File(dir, f))); val t0 = System.nanoTime(); val q = eyes.locate(); val t1 = System.nanoTime()
            if ((q != null) != c["found"]!!.jsonPrimitive.boolean) { wrong += "$f: found ${q != null}"; continue }
            if (q == null) continue
            val off = listOf(P2(0.0, 160.0), P2(160.0, 0.0), P2(-110.0, -110.0)).maxOf { p -> at(c["got"].m3(), p.x, p.y).let { at(inv(q.h), it.x, it.y) }.let { hypot(it.x - p.x, it.y - p.y) } }
            val tips = eyes.study(q.h).tips; val want = c["mm"]!!.jsonArray.map { it.jsonArray.map { v -> v.jsonPrimitive.double } }
            val far = want.maxOfOrNull { (x, y) -> tips.minOfOrNull { hypot(it.x - x, it.y - y) } ?: 99.0 } ?: 0.0
            println("$f board off by %.3f mm, %d darts (Python %d), furthest %.3f mm, locate %d ms, look %d ms".format(off, tips.size, want.size, far, (t1 - t0) / 1000000, (System.nanoTime() - t1) / 1000000))
            if (off > 1 || tips.size != want.size || far > .8) wrong += "$f: board $off mm, ${tips.size} darts for ${want.size}, furthest $far mm"
        }
        assertEquals(emptyList(), wrong)
    }
}
