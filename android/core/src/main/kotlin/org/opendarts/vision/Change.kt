package org.opendarts.vision

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// Did anything change on the board? A dart that landed changes the picture where it sits. A worn patch, a loose wire or
// a printed logo that looks like a dart has always been there.

/** Cells along each side of a view. */
const val VIEW = 96
private const val C = CROP / VIEW
private const val MM = 480 / 416.0 // flattened pixels per mm

/** A small colour picture (RGB) of the flattened board, from three planes of -1..1. */
fun view(p: FloatArray): ByteArray {
    val n = CROP * CROP; val out = ByteArray(3 * VIEW * VIEW)
    for (ch in 0 until 3) for (y in 0 until VIEW) for (x in 0 until VIEW) {
        var s = 0f
        for (v in 0 until C) { val o = ch * n + (y * C + v) * CROP + x * C; for (u in 0 until C) s += p[o + u] }
        out[3 * (y * VIEW + x) + ch] = ((s / (C * C) + 1) * 127.5f + .5f).toInt().coerceIn(0, 255).toByte()
    }
    return out
}

private fun inside(i: Int) = hypot((i % VIEW + .5) * C - CROP / 2, (i / VIEW + .5) * C - CROP / 2) < 185 * MM

/** The difference between two views of the same board, on a scale of 0 to 255. */
class Change(now: ByteArray, base: ByteArray) {
    private val d = FloatArray(VIEW * VIEW)
    /** What changes everywhere, because of noise or the light. */
    val usual: Double
    init {
        val n = VIEW * VIEW; val diff = FloatArray(3 * n); val edge = FloatArray(3 * n); val mix = DoubleArray(3 * n); var m = 0
        for (ch in 0 until 3) {
            var a = 0; var b = 0
            for (i in ch until now.size step 3) { a += now[i].toInt() and 255; b += base[i].toInt() and 255 }
            val k = a.toDouble() / max(1, b) // brightness and colour drift of cheap cameras
            for (i in 0 until n) {
                val x = i % VIEW; val y = i / VIEW; var lo = 255; var hi = 0; var l = 255; var h = 0 // darkest and lightest of the spots around it, in both pictures
                for (v in max(0, y - 1)..min(VIEW - 1, y + 1)) for (u in max(0, x - 1)..min(VIEW - 1, x + 1)) {
                    val j = 3 * (v * VIEW + u) + ch; val p = now[j].toInt() and 255; val q = base[j].toInt() and 255
                    if (p < lo) lo = p; if (p > hi) hi = p; if (q < l) l = q; if (q > h) h = q
                }
                val e = max((hi - lo).toDouble(), k * (h - l)); val g = abs((now[3 * i + ch].toInt() and 255) - k * (base[3 * i + ch].toInt() and 255))
                diff[3 * i + ch] = g.toFloat(); edge[3 * i + ch] = e.toFloat()
                if (e > 60 && inside(i)) mix[m++] = g / e
            }
        }
        // When the board wobbled, every edge on it is a little off, and how much says what to forgive. A dart is too small to matter for that.
        mix.sort(0, m)
        val w = if (m > 200) mix[floor(m * .75).toInt()] else 0.0; val off = 2 * w * max(0.0, min(1.0, (w - .025) / .02))
        for (i in diff.indices) d[i / 3] = max(d[i / 3], (diff[i] - off * edge[i]).toFloat())
        usual = d.sortedArray()[n / 2].toDouble()
    }
    /** How much the picture changed around a point in board mm: the average of the five cells that changed most. */
    fun at(x: Double, y: Double, far: Double = 16.0): Double {
        val near = mutableListOf<Double>(); val r = far * MM; val cx = CROP / 2 + x * MM; val cy = CROP / 2 - y * MM
        for (v in max(0, floor((cy - r) / C).toInt()) until VIEW) for (u in max(0, floor((cx - r) / C).toInt()) until VIEW)
            if (hypot((u + .5) * C - cx, (v + .5) * C - cy) < r) near += d[v * VIEW + u].toDouble()
        return near.sortedDescending().take(5).sum() / 5
    }
    /** The same right behind the tip of a dart. A grey point on a grey field hardly shows, but the barrel does. */
    fun body(t: Tip) = if (t.ax != 0.0 || t.ay != 0.0) at(t.x + 28 * t.ax, t.y + 28 * t.ay, 12.0) else 0.0
    /** Is there anything new that could be a dart? */
    fun any() = count() >= 4
    /** How much of the board looks different, from 0 to 1. */
    fun share() = count().toDouble() / d.indices.count(::inside)
    private fun count(): Int { val lim = max(24.0, 5 * usual); return d.indices.count { d[it] > lim && inside(it) } }
}
