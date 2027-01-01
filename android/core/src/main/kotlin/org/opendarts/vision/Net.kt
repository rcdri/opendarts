package org.opendarts.vision

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Tensor(val c: Int, val h: Int, val w: Int, val data: FloatArray)

/** A very small neural network runtime: loads .odn files (see vision/opendarts_vision/export.py) and runs them with the C kernels. */
class Net(file: ByteArray) {
    private class Op(val kind: String, val a: Int, val b: Int, val o: Int, val ci: Int, val co: Int, val k: Int, val s: Int, val p: Int, val g: Int, val relu: Int, val weights: Long, val bias: Long)
    private class Shape(val c: Int, val h: Int, val w: Int) { var at = 0L; val bytes get() = 4L * c * h * w }
    private class Block(val at: Long, val n: Long)
    private class Plan(val h: Int, val w: Int, val shapes: Array<Shape?>, val steps: List<() -> Unit>)

    private val ops: List<Op>
    private val outs: List<Int>
    private val channels: Int
    private var plan: Plan? = null

    init {
        val v = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        require(file.size > 8 && String(file, 0, 4, Charsets.US_ASCII) == "ODN1") { "Not an .odn model" }
        val n = v.getInt(4); val base = 8 + n
        val head = Json.parseToJsonElement(String(file, 8, n).trim()).jsonObject
        outs = head["outs"]!!.jsonArray.map { it.jsonPrimitive.int }
        channels = head["input"]!!.jsonArray[0].jsonPrimitive.int
        ops = head["ops"]!!.jsonArray.map { it.jsonObject }.map { o ->
            val conv = o.text("op") == "conv"; var w = 0L; var b = 0L
            if (conv) {
                val co = o.num("co"); val per = o.num("ci") / o.num("g") * o.num("k") * o.num("k"); val at = base + o.num("w"); val sc = base + o.num("sc")
                w = Native.alloc(4L * per * co); b = Native.alloc(4L * co)
                Native.put(w, FloatArray(per * co) { i -> file[at + i] * v.getFloat(sc + 4 * (i / per)) })
                Native.put(b, FloatArray(co) { v.getFloat(base + o.num("b") + 4 * it) })
            }
            Op(o.text("op"), o.num("a"), if (conv) -1 else o["b"]?.jsonPrimitive?.int ?: -1, o.num("o"), o.num("ci"), o.num("co"), o.num("k"), o.num("s"), o.num("p"), o.num("g"), o.num("relu"), w, b)
        }
    }
    private fun JsonObject.text(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.num(k: String) = this[k]?.jsonPrimitive?.int ?: 0

    /** Lay out memory for one input size, reusing buffers as soon as nobody needs them. */
    private fun build(h: Int, w: Int): Plan {
        val s = arrayOfNulls<Shape>(1 + ops.maxOf { it.o })
        s[0] = Shape(channels, h, w)
        var tmp = 0L
        for (o in ops) {
            val a = s[o.a]!!
            if (o.kind == "conv") {
                s[o.o] = Shape(o.co, (a.h + 2 * o.p - o.k) / o.s + 1, (a.w + 2 * o.p - o.k) / o.s + 1)
                if (o.g > 1) tmp = maxOf(tmp, 4L * (a.w + 2 * o.p + 8) * (a.h + 2 * o.p))
            } else if (o.kind == "copy") s[o.o] = Shape(a.c, a.h, a.w)
        }
        val lastUse = IntArray(s.size) { -1 }
        ops.forEachIndexed { i, o -> lastUse[o.a] = i; if (o.b >= 0) lastUse[o.b] = i; lastUse[o.o] = maxOf(lastUse[o.o], i) }
        outs.forEach { lastUse[it] = Int.MAX_VALUE }
        val free = mutableListOf<Block>(); val own = HashMap<Int, Block>()
        fun take(t: Int) {
            val n = s[t]!!.bytes + 64
            val m = free.filter { it.n >= n && it.n < n * 2.5 }.minByOrNull { it.n }?.also { free.remove(it) } ?: Block(Native.alloc(n), n)
            own[t] = m; s[t]!!.at = m.at
        }
        take(0)
        val one = (tmp + 127) / 64 * 64; val pad = Native.alloc(one * Native.cores()); val steps = mutableListOf<() -> Unit>()
        ops.forEachIndexed { i, o ->
            if (o.kind == "conv" || o.kind == "copy") take(o.o)
            val a = s[o.a]!!; val ap = a.at; val dp = s[o.o]!!.at; val b = if (o.b >= 0) s[o.b]!! else a; val bp = b.at; val n = a.c * a.h * a.w
            steps.add(when {
                o.kind == "conv" && o.g > 1 -> ({ Native.convdw(ap, dp, a.c, a.h, a.w, o.k, o.s, o.p, o.weights, o.bias, o.relu, pad, one / 4) })
                o.kind == "conv" && o.k == 1 -> ({ Native.conv1(ap, dp, a.c, o.co, a.h * a.w, o.weights, o.bias, o.relu) })
                o.kind == "conv" -> ({ Native.conv3s2(ap, dp, a.c, o.co, a.h, a.w, o.weights, o.bias, o.relu) })
                o.kind == "copy" -> ({ Native.copy(ap, dp, a.bytes) })
                o.kind == "add" -> ({ Native.add(ap, bp, n) })
                else -> ({ Native.upadd(ap, bp, b.c, b.h, b.w) })
            })
            own.keys.filter { lastUse[it] <= i }.forEach { free += own.remove(it)!! }
        }
        return Plan(h, w, s, steps)
    }

    /** [fill] writes the input picture (planar, -1 to 1) at the given address. */
    fun run(h: Int, w: Int, fill: (Long) -> Unit): List<Tensor> {
        val p = plan?.takeIf { it.h == h && it.w == w } ?: build(h, w).also { plan = it } // every network only ever sees one size
        fill(p.shapes[0]!!.at)
        p.steps.forEach { it() }
        return outs.map { t -> p.shapes[t]!!.let { s -> Tensor(s.c, s.h, s.w, FloatArray(s.c * s.h * s.w).also { Native.get(s.at, it) }) } }
    }
}
