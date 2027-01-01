package org.opendarts.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Recorded matches in every game with every kind of setting, and what the scoreboard said after each dart. Both versions of the app have to agree on all of it. */
class EngineTest {
    private val data: JsonObject by lazy { Codec.parse(GZIPInputStream(javaClass.getResourceAsStream("/engine.json.gz")!!).bufferedReader().readText()).jsonObject }

    private fun js(v: Any?): JsonElement = when (v) {
        null -> JsonNull; is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v)
        is BooleanArray -> JsonArray(v.map(::JsonPrimitive)); is List<*> -> JsonArray(v.map(::js)); else -> JsonPrimitive(v.toString())
    }
    private fun snap(r: Rules, g: Game) = js(listOf(
        g.cur, g.round, g.first, g.turnDone, g.note, g.over, g.winner, g.outs, r.headline(g), r.aim(g).map { listOf(it.s, it.m) },
        g.p.indices.map { i -> r.col(g, i).let { c -> listOf(c.main, c.sub, c.out, c.cells.map { listOf(it.label, it.value, it.tone?.name?.lowercase()) }) } }, g.p.indices.map { r.rank(g, it) },
    ))
    private fun near(a: Double, b: JsonElement?, by: Double = 1e-9) = assertTrue(abs(a - b!!.jsonPrimitive.double) <= by * maxOf(1.0, abs(a)), "$a is not $b")

    @Test fun everyGameAgreesWithTheRecording() {
        var steps = 0
        for (o in data["out"]!!.jsonArray) {
            val q = o.jsonObject; val m = Codec.match(q["m"]!!.jsonObject); val want = q["s"]!!.jsonArray; val r = rulesOf(m.game); val g = begin(m)
            assertEquals(want[0], snap(r, g), "${m.game} ${m.opts} at the start")
            m.ev.forEachIndexed { i, e -> apply(r, g, e); assertEquals(want[i + 1], snap(r, g), "${m.game} ${m.opts} after event $i"); steps++ }
            for (c in q["cuts"]!!.jsonArray) {
                val (cut, left, at) = c.jsonArray.map { it.jsonPrimitive.int }; val short = m.copy(ev = m.ev.dropLast(cut))
                assertEquals(left, undo(short).size, "${m.game}: undo"); assertEquals(at, turnIndex(short.ev, 1))
            }
            (q["group"] as? JsonObject)?.let { w ->
                val turns = mutableListOf<List<Dart>>(); val h = begin(m); for (e in m.ev) { apply(r, h, e); if (h.turnDone) turns += h.turn.toList() }
                val k = assertNotNull(grouping(turns)); near(k.sx, w["sx"]); near(k.sy, w["sy"]); near(k.sigma, w["sigma"]); assertEquals(w["n"]!!.jsonPrimitive.int, k.n)
            }
            (q["x01"] as? JsonArray)?.forEachIndexed { i, w ->
                val s = X01Stats(g.p[i].visits); val x = w.jsonObject
                near(s.avg, x["avg"]); near(s.first9, x["first9"])
                for ((k, v) in mapOf("darts" to s.darts, "legs" to s.legs, "high" to s.high, "bestLeg" to s.bestLeg, "outHit" to s.outHit, "outTry" to s.outTry, "highOut" to s.highOut, "t100" to s.t100, "t140" to s.t140, "t180" to s.t180)) assertEquals(x[k]!!.jsonPrimitive.int, v, k)
            }
            assertEquals(q["m"], Codec.match(m).let { Codec.parse(it.toString()) }.let { a -> // numbers may be written differently, so compare by reading both
                assertEquals(m, Codec.match(a.jsonObject)); q["m"] })
        }
        assertTrue(steps > 20000, "$steps steps")
    }

    @Test fun sameGamesAndSettings() {
        val meta = data["meta"]!!.jsonArray
        assertEquals(meta.size, GAMES.size)
        for ((w, r) in meta.map { it.jsonObject }.zip(GAMES)) {
            fun t(k: String) = w[k]!!.jsonPrimitive.content
            assertEquals(listOf(t("id"), t("name"), t("group"), t("blurb"), t("how"), t("min"), t("max")), listOf(r.id, r.name, r.group.name.lowercase(), r.blurb, r.how, "${r.min}", "${r.max}"))
            assertEquals(w["opts"]!!.jsonArray.map { o -> o.jsonObject.let { listOf(it["key"], it["label"], it["def"], (it["choices"] as? JsonArray)?.map { c -> listOf(c.jsonObject["v"], c.jsonObject["label"]) }) } },
                r.opts.map { o -> listOf(js(o.key), js(o.label), js(o.def), o.choices?.map { listOf(js(it.first), js(it.second)) }) }, r.id)
        }
    }

    @Test fun sameCheckouts() {
        for ((k, v) in data["co"]!!.jsonObject) {
            val (out, sigma) = k.split(":")
            v.jsonArray.forEachIndexed { rem, w ->
                val got = (1..3).map { checkout(rem, it, out, sigma.toDouble()).orEmpty() } + listOf(listOf(setup(rem, 1, out), setup(rem, 2, out)))
                assertEquals(w, js(got.map { l -> l.map { it.s + 100 * it.m } }), "$k from $rem")
            }
        }
    }

    @Test fun sameBoard() {
        for (h in data["hits"]!!.jsonArray.map { it.jsonArray }) hit(h[0].jsonPrimitive.double, h[1].jsonPrimitive.double).let { assertEquals(h[2].jsonPrimitive.int to h[3].jsonPrimitive.int, it.s to it.m) }
        for (c in data["chances"]!!.jsonArray.map { it.jsonArray }) hitChances(c[0].jsonPrimitive.double).forEachIndexed { i, p -> near(p, c[1].jsonArray[i]) }
        for (a in data["aims"]!!.jsonArray.map { it.jsonArray }) bestAim(a[0].jsonPrimitive.double).let { near(it.mean, a[1].jsonObject["mean"], 1e-6) }
    }

    @Test fun undoReopensATurnThatWasEndedEarly() {
        val m = Match("a", "x01", emptyMap(), listOf(Player("1", "A", ""), Player("2", "B", "")), 1, 1, listOf(Ev(Dart(20, 3)), NEXT))
        assertEquals(1, replay(m).cur)
        val back = replay(m.copy(ev = undo(m)))
        assertEquals(0 to 1, back.cur to back.turn.size)
        assertEquals(listOf(Ev(Dart(5, 1)), NEXT), correct(m.ev, 0, Dart(5, 1)))
        assertEquals(m.ev, correct(m.ev, 1, Dart(5, 1)))
        assertNull(checkout(169))
    }
}
