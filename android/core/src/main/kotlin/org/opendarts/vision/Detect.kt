package org.opendarts.vision

import org.opendarts.engine.hit
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Photo to darts: find the board, flatten it, find the tips. Mirrors vision/opendarts_vision/pipeline.py.

/** A picture as RGBA bytes in a direct buffer. Rows are [stride] bytes apart. */
class Frame(val data: ByteBuffer, val w: Int, val h: Int, val stride: Int = 4 * w)

/** Board mm. [ax], [ay] point along the board from the tip towards the flight (0, 0 when unknown). [hidden] tips were inferred from the dart's body. */
data class Tip(val x: Double, val y: Double, val conf: Double, val ax: Double = 0.0, val ay: Double = 0.0, val hidden: Boolean = false) { val dart get() = hit(x, y) }
/** [agree] is the share of wires that were where they should be, [moved] how far the board slipped, in mm, [view] a small picture of it, and [turned] says the 20 is on a light sector. */
class Look(val tips: List<Tip>, val h: M3, val agree: Double, val moved: Double, val view: ByteArray? = null, val turned: Boolean = false)
/** [read] says whether the printed numbers had a say, or only the way the board hangs. */
class Found(val h: M3, val margin: Double, val read: Boolean, val agree: Double = 0.0)
/** Direction of the 20 in the picture. [sure] when a person confirmed it, [turned] when it is on a light sector. */
data class Up(val x: Double, val y: Double, val sure: Boolean = false, val turned: Boolean = false)
val UP = Up(0.0, -1.0)

/** The parts of [Detector] the tracker needs, so tests can stand in for it. */
interface Eyes {
    fun setFrame(f: Frame)
    fun thumb(w: Int, h: Int): ByteArray
    fun look(h: M3, thresh: Double = LOW, way: Int = 0): Look
    fun locate(up: Up? = null): Found?
}

private fun sig(x: Double) = 1 / (1 + exp(-x))
private fun sig(x: Float) = sig(x.toDouble())
private val TH = DoubleArray(240) { it * 1.5 * PI / 180 }
private val COS10 = DoubleArray(240) { cos(10 * TH[it]) }
private val SIN10 = DoubleArray(240) { sin(10 * TH[it]) }
private val RS = intArrayOf(44, 56, 68, 80, 118, 128, 138, 148, 102, 165)
/** The 256 x 256 view of a second look -> board mm. */
private val LOOK_INV: M3 = doubleArrayOf(520 / 256.0, 0.0, -260.0, 0.0, -520 / 256.0, 260.0, 0.0, 0.0, 1.0)
/** Equivalent ways to look at a board: turned by two numbers at a time, every other one in a mirror. */
private val WAYS: List<M3> = listOf(0 to 1, 0 to -1, 1 to 1, -1 to -1, 4 to 1, 5 to -1, -3 to 1, 3 to -1).map { (k, m) -> mul(rot(k * PI / 5), doubleArrayOf(m.toDouble(), 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)) }
/** Weakest peak worth a vote. */
const val LOW = .08
/** How sure they have to be together: in a single photo, and while watching, when the tracker knows where the picture changed. */
const val CLEAR = .3
const val FAINT = .1

/** Puts together what several looks at the same picture saw. Sure is what all of them see. */
fun vote(looks: List<List<Tip>>, thresh: Double = CLEAR): List<Tip> {
    class Sum(val t: Tip, i: Int) { var x = t.x; var y = t.y; var w = t.conf; val by = mutableSetOf(i); var seen = if (t.hidden) 0.0 else t.conf }
    val sum = mutableListOf<Sum>()
    for ((i, t) in looks.flatMapIndexed { i, l -> l.map { i to it } }.sortedByDescending { it.second.conf }) {
        val g = sum.filter { i !in it.by && hypot(it.x - t.x, it.y - t.y) < 7 }.minByOrNull { hypot(it.x - t.x, it.y - t.y) }
        if (g == null) { sum += Sum(t, i); continue }
        g.w += t.conf; g.by += i; if (!t.hidden) g.seen += t.conf
        g.x += (t.x - g.x) * t.conf / g.w; g.y += (t.y - g.y) * t.conf / g.w
    }
    return sum.map { it.t.copy(x = it.x, y = it.y, conf = it.w / looks.size, hidden = it.seen < it.w / 2) }.filter { it.conf > thresh }.sortedByDescending { it.conf }
}
/** Weight of votes needed to believe in a tip that is out of sight. */
private const val HIDDEN = 24.0
/** ... and only on the scoring part of the board, in flattened pixels, because anywhere else it scores nothing. */
private const val REACH = 196.0

/** Not safe to use from two threads at once. */
class Detector(board: ByteArray, tip: ByteArray, number: ByteArray) : Eyes {
    private val boardNet = Net(board)
    private val tipNet = Net(tip)
    private val numberNet = Net(number)
    private val ideal = template()
    private val flat = Native.alloc(3L * 4 * CROP * CROP)
    private val flatCopy = FloatArray(3 * CROP * CROP)
    private var mem = 0L
    private var size = 0L
    private var bytes: ByteBuffer = ByteBuffer.allocate(0)
    private var w = 0
    private var h = 0

    override fun setFrame(f: Frame) {
        val n = 4L * f.w * f.h
        if (n > size) { if (mem != 0L) Native.free(mem); mem = Native.alloc(n); size = n; bytes = Native.view(mem, n) }
        Native.frame(f.data, f.stride, f.w, f.h, mem)
        w = f.w; h = f.h
    }

    private fun warp(m: M3, out: Long, n: Int, ss: Int) = Native.warp(mem, w, h, FloatArray(9) { m[it].toFloat() }, out, n, n, ss)

    /** Small grey picture of the frame, for spotting movement. */
    override fun thumb(w: Int, h: Int): ByteArray = Native.thumb(mem, this.w, this.h, w, h)

    /** Rotation, up to a multiple of 36 degrees, from the dark/light and red/green pattern. */
    private fun phase(m: M3): Double {
        var re = 0.0; var im = 0.0; val v = DoubleArray(TH.size)
        RS.forEachIndexed { i, r ->
            var n = 0; var sum = 0.0
            for (j in TH.indices) {
                val p = at(m, r * sin(TH[j]), r * cos(TH[j])); val x = floor(p.x + .5); val y = floor(p.y + .5)
                v[j] = Double.NaN
                if (!(x >= 0 && y >= 0 && x < w && y < h)) continue
                val k = 4 * (y.toInt() * w + x.toInt()); val cr = bytes.get(k).toInt() and 255; val cg = bytes.get(k + 1).toInt() and 255; val cb = bytes.get(k + 2).toInt() and 255
                v[j] = if (i >= 8) (cr - cg) * 2.0 else -(cr + cg + cb) / 3.0
                n++; sum += v[j]
            }
            if (n < 60) return@forEachIndexed
            val mean = sum / n
            for (j in TH.indices) if (!v[j].isNaN()) { re += (v[j] - mean) * COS10[j] / n; im += (v[j] - mean) * SIN10[j] / n }
        }
        return atan2(im, re) / 10
    }

    /** [near]: a rough board position. The picture is flattened with it first, which turns a steep view into an easy one. */
    fun findBoard(near: M3? = null): M3? {
        val n = 256; val s = n.toDouble() / max(w, h)
        val li = if (near != null) mul(near, LOOK_INV) else doubleArrayOf(1 / s, 0.0, -(n - w * s) / 2 / s, 0.0, 1 / s, -(n - h * s) / 2 / s, 0.0, 0.0, 1.0)
        val t = boardNet.run(n, n) { warp(li, it, n, if (near != null) 1 else max(1, min(4, floor(1 / s + .5).toInt()))) }[0]
        val g = t.w; val mask = DoubleArray(g * g) { sig(t.data[it]) }
        val bi = (0 until g * g).maxByOrNull { t.data[g * g + it] }!!
        if (sig(t.data[g * g + bi]) < .15) return null
        val by = bi / g; val bx = bi % g; var sw = 0.0; var sx = 0.0; var sy = 0.0
        for (y in max(0, by - 2) until min(g, by + 3)) for (x in max(0, bx - 2) until min(g, bx + 3)) { val q = sig(t.data[g * g + y * g + x]); sw += q; sx += q * x; sy += q * y }
        val bull = P2((sx / sw + .5) * 4, (sy / sw + .5) * 4); val m = 6 / s
        fun ok(x: Int, y: Int): Boolean { // ignore outline points that touch the edge of the photo
            val u = (x + .5) * 4; val v = (y + .5) * 4; val z = li[6] * u + li[7] * v + li[8]; val px = (li[0] * u + li[1] * v + li[2]) / z; val py = (li[3] * u + li[4] * v + li[5]) / z
            return z * li[8] > 0 && px > m && px < w - m && py > m && py < h - m
        }
        val pts = mutableListOf<P2>()
        for (y in 0 until g) for (x in 0 until g) {
            if (!ok(x, y)) continue
            val a = mask[y * g + x]
            if (x + 1 < g && ok(x + 1, y)) { val b = mask[y * g + x + 1]; if (a > .5 != b > .5) pts += P2((x + (.5 - a) / (b - a) + .5) * 4, (y + .5) * 4) }
            if (y + 1 < g && ok(x, y + 1)) { val b = mask[(y + 1) * g + x]; if (a > .5 != b > .5) pts += P2((x + .5) * 4, (y + (.5 - a) / (b - a) + .5) * 4) }
        }
        if (pts.size < 12) return null
        val k = mul(li, discHomography(fitEllipse(pts) ?: return null, bull))
        return unit(upright(mul(k, rot(phase(k)))))
    }

    /**
     * One look at the board: tips in board mm, and its position with any small slip corrected. A board looks the same in a mirror and
     * turned by two numbers, so [way] picks one of the WAYS to look at it. What is seen every way is a dart.
     */
    override fun look(h: M3, thresh: Double, way: Int): Look {
        val n = CROP; val plane = n * n; var q: Alignment? = null; var small: ByteArray? = null; var turned = false; var turn = WAYS[way]
        val (t, body) = tipNet.run(n, n) { p ->
            warp(mul(h, RECT_INV), p, n, 1)
            Native.get(p, flatCopy)
            small = view(flatCopy)
            turned = ringTurned(flatCopy, ideal)
            if (turned) turn = mul(rot(PI / 10), turn) // the networks know boards with a dark 20, so look one number further and turn the answer back
            if (turned || way > 0) {
                warp(mul(mul(h, turn), RECT_INV), p, n, 1)
                Native.get(p, flatCopy)
            }
            q = Align.align(flatCopy, doubleArrayOf(4.0, 3.0))
            Native.put(p + 12L * plane, ideal)
        }
        val a = q!!; val ok = a.agree >= .25 // too much is covered to measure a slip, so trust what we had
        val toMm = mul(turn, if (ok) mul(inv(a.g), RECT_INV) else RECT_INV)
        val tips = decode(t, body, thresh).map { d ->
            val p = at(toMm, d.x, d.y); val e = at(toMm, d.x + d.ax * 20, d.y + d.ay * 20); val l = hypot(e.x - p.x, e.y - p.y)
            d.copy(x = p.x, y = p.y, ax = if (l > 1e-6) (e.x - p.x) / l else 0.0, ay = if (l > 1e-6) (e.y - p.y) / l else 0.0)
        }
        return Look(tips, if (ok) unit(mul(mul(h, turn), mul(a.g, inv(turn)))) else h, a.agree, if (ok) hypot(a.g[2], a.g[5]) else 0.0, small, turned)
    }

    /** Looks at one picture in several ways and lets them vote. */
    fun study(h: M3): Look { val all = WAYS.indices.map { look(h, LOW, it) }; return all[0].let { Look(vote(all.map { l -> l.tips }), it.h, it.agree, it.moved, it.view, it.turned) } }

    /**
     * Where is the 20? There are twenty options, and the colours leave ten: a 20 is dark. Two more clues decide: the printed
     * numbers, as far as they can be read, and how boards hang, with the 20 at the top. Missing or ruined numbers add nothing, so
     * the other clues take over. Some people turn the number ring to wear the board evenly, which can leave the 20 on a light
     * sector, so numbers that are clearly readable beat the colours too.
     */
    fun orient(h: M3, up: Up = UP): Found {
        val lp = List(20) { k ->
            val t = numberNet.run(32, 32) { warp(mul(h, numberPatch(k)), it, 32, 2) }[0].data
            val mx = t.max().toDouble(); val z = ln(t.sumOf { exp(it - mx) })
            DoubleArray(t.size) { max(-4.0, t[it] - mx - z) }
        }
        return choose(h, DoubleArray(20) { r -> (0 until 20).sumOf { k -> lp[k][sectorAt(k + r) - 1] } }, up)
    }

    /** From roughly right to exact. Tries a few starting points when the first does not settle. */
    fun refine(h: M3): Pair<M3, Double> {
        var best = h to -1.0
        for ((turn, size) in listOf(0.0 to 1.0, 0.0 to .94, 0.0 to 1.06, .1 to 1.0, -.1 to 1.0)) {
            var k = mul(mul(h, rot(turn)), scale(size)); var agree = 0.0
            for (reach in listOf(doubleArrayOf(13.0, 7.0, 4.0, 3.0), doubleArrayOf(5.0, 3.0))) { val q = Align.align(flatten(k), reach); k = mul(k, q.g); agree = q.agree }
            if (agree > best.second) best = unit(k) to agree
            if (agree > .55) break
        }
        return best
    }

    private fun flatten(h: M3): FloatArray { warp(mul(h, RECT_INV), flat, CROP, 1); Native.get(flat, flatCopy); return flatCopy }

    /** Everything needed to start scoring from this camera position. When lining up fails, flatten with what we have and look again. */
    override fun locate(up: Up?): Found? {
        var h = findBoard() ?: return null; var best = h to 0.0
        for (i in 0 until 3) {
            val q = refine(h)
            if (q.second > best.second) best = q
            if (q.second > .45) break
            h = findBoard(h) ?: break
        }
        return if (best.second < .2) null else orient(best.first, up ?: UP).let { Found(it.h, it.margin, it.read, best.second) }
    }
}

/** Is the 20 on a light sector? That happens when the number ring was turned by an odd number of sectors. */
private fun ringTurned(f: FloatArray, ideal: FloatArray): Boolean {
    val m = CROP * CROP; var s = 0.0
    for (y in 1 until CROP step 3) for (x in 1 until CROP step 3) { val i = y * CROP + x; s += ideal[i] * (if (ideal[m + i] < 0) (f[i] + f[m + i] + f[2 * m + i]) / 3 else f[m + i] - f[i]) }
    return s > 0
}

/** Picks one of the twenty rotations from the votes of the printed numbers, the colours and the direction the 20 should be in. */
fun choose(h: M3, votes: DoubleArray, up: Up = UP): Found {
    val v = DoubleArray(votes.size) { r ->
        val k = mul(h, rot(-18 * r * PI / 180)); val c = at(k, 0.0, 0.0); val t = at(k, 0.0, 100.0); val dx = t.x - c.x; val dy = t.y - c.y
        val a = acos(max(-1.0, min(1.0, (dx * up.x + dy * up.y) / hypot(dx, dy)))) * 180 / PI / if (up.sure) 6 else 10
        votes[r] - min(if (up.sure) 40.0 else 12.0, .5 * a * a) - (if (r % 2 == 1 == up.turned) 0 else if (up.sure) 30 else 14)
    }
    val r = v.indices.maxByOrNull { v[it] }!!; val s = v.sortedDescending()
    return Found(unit(mul(h, rot(-18 * r * PI / 180))), s[0] - s[1], votes[r] - median(votes) > 8)
}

/** Choose the rotation that puts the dark sector nearest the top of the picture in the 20 position. */
private fun upright(h: M3): M3 {
    val c = at(h, 0.0, 0.0)
    return (0 until 10).map { mul(h, rot(36 * it * PI / 180)) }.minByOrNull { val p = at(it, 0.0, 100.0); (p.y - c.y) / hypot(p.x - c.x, p.y - c.y) }!!
}

/** Tips from the score map, backed up by the votes of the dart bodies. Works in pixels of the flattened view. */
fun decode(t: Tensor, body: Tensor, thresh: Double): List<Tip> {
    // four sub-cells are packed into channels
    val g = t.w * t.h; val w = t.w * 2; val h = t.h * 2; val d = t.data; val lt = ln(LOW / (1 - LOW))
    fun cell(x: Int, y: Int) = ((y and 1) * 2 + (x and 1)) * g + (y shr 1) * t.w + (x shr 1)
    val raw = mutableListOf<Tip>()
    for (c in 0 until 4) for (i in 0 until g) {
        val v = d[c * g + i]
        if (v <= lt) continue
        val x = i % t.w * 2 + (c and 1); val y = i / t.w * 2 + (c shr 1)
        var peak = true
        for (q in 0 until 9) { val u = x + q % 3 - 1; val z = y + q / 3 - 1; if (q != 4 && u >= 0 && z >= 0 && u < w && z < h && d[cell(u, z)] > v) { peak = false; break } }
        if (!peak) continue
        val j = cell(x, y)
        raw += Tip((x + d[4 * g + j] + .5) * 2, (y + d[8 * g + j] + .5) * 2, sig(v))
    }
    // votes: where each body cell thinks its tip is
    class Vote(val cx: Double, val cy: Double, val x: Double, val y: Double, val far: Double) { val w = 1 / (1 + (far / 40) * (far / 40)); var free = true }
    val n = body.w * body.h; val b = body.data
    val votes = (0 until n).filter { b[it] > 0 }.map { i ->
        val cx = (i % body.w + .5) * 4; val cy = (i / body.w + .5) * 4; val dx = b[n + i] * 32.0; val dy = b[2 * n + i] * 32.0
        Vote(cx, cy, cx + dx, cy + dy, hypot(dx, dy))
    }
    fun mine(v: Vote, q: Tip) = hypot(v.x - q.x, v.y - q.y) < 7 + .12 * v.far
    val tips = mutableListOf<Tip>()
    for (q in raw.map { q -> q.copy(conf = q.conf * (.5 + .5 * min(1.0, votes.sumOf { if (mine(it, q)) it.w else 0.0 } / 3))) }.filter { it.conf > thresh }.sortedByDescending { it.conf })
        if (tips.none { hypot(it.x - q.x, it.y - q.y) <= 3.2 }) tips += q
    fun claim(q: Tip) { for (v in votes) if (hypot(v.x - q.x, v.y - q.y) <= 9 + .2 * v.far) v.free = false }
    tips.forEach(::claim)
    // bodies whose tip nobody saw: a tight bundle of votes with no tip nearby
    for (r in 0 until 3) {
        val f = votes.filter { it.free && hypot(it.x - CROP / 2, it.y - CROP / 2) < REACH }
        if (f.sumOf { it.w } < HIDDEN) break
        var best = 0.0; var c = f[0]
        for (i in f.indices step max(1, f.size / 80)) { val m = f.sumOf { if (hypot(it.x - f[i].x, it.y - f[i].y) < 7) it.w else 0.0 }; if (m > best) { best = m; c = f[i] } }
        if (best < HIDDEN) break
        val near = f.filter { hypot(it.x - c.x, it.y - c.y) < 7 }; val sw = near.sumOf { it.w }
        val q = Tip(near.sumOf { it.w * it.x } / sw, near.sumOf { it.w * it.y } / sw, .3, hidden = true)
        tips += q
        claim(q)
    }
    // the line each dart makes across the board: from the tip towards the flight
    return tips.map { q ->
        var x = 0.0; var y = 0.0; var m = 0
        for (v in votes) { val ex = v.cx - q.x; val ey = v.cy - q.y; val e = hypot(ex, ey); if (e > 6 && mine(v, q)) { x += ex / e; y += ey / e; m++ } }
        if (m < 3) q else { val e = max(1e-6, hypot(x, y)); q.copy(ax = x / e, ay = y / e) }
    }
}
