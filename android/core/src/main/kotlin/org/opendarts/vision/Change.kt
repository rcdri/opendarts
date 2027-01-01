package org.opendarts.vision

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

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

/** The difference between two views of the same board, on a scale of 0 to 255. */
class Change(now: ByteArray, base: ByteArray) {
    private val d = FloatArray(VIEW * VIEW)
    /** What changes everywhere, because of noise or the light. */
    val usual: Double
    init {
        for (ch in 0 until 3) {
            var a = 0; var b = 0
            for (i in ch until now.size step 3) { a += now[i].toInt() and 255; b += base[i].toInt() and 255 }
            val k = a.toDouble() / max(1, b) // brightness and colour drift of cheap cameras
            for (i in d.indices) d[i] = max(d[i], abs((now[3 * i + ch].toInt() and 255) - k * (base[3 * i + ch].toInt() and 255)).toFloat())
        }
        usual = d.sortedArray()[d.size / 2].toDouble()
    }
    /** How much the picture changed around a point in board mm: the average of the five cells that changed most. */
    fun at(x: Double, y: Double): Double {
        val near = mutableListOf<Double>(); val r = 16 * MM; val cx = CROP / 2 + x * MM; val cy = CROP / 2 - y * MM
        for (v in max(0, floor((cy - r) / C).toInt()) until VIEW) for (u in max(0, floor((cx - r) / C).toInt()) until VIEW)
            if (hypot((u + .5) * C - cx, (v + .5) * C - cy) < r) near += d[v * VIEW + u].toDouble()
        return near.sortedDescending().take(5).sum() / 5
    }
    /** Is there anything new that could be a dart? */
    fun any() = count() >= 4
    /** How much of the board looks different, from 0 to 1. */
    fun share() = count().toDouble() / d.indices.count(::inside)
    private fun count(): Int { val lim = max(24.0, 5 * usual); return d.indices.count { d[it] > lim && inside(it) } }
    private fun inside(i: Int) = hypot((i % VIEW + .5) * C - CROP / 2, (i / VIEW + .5) * C - CROP / 2) < 185 * MM
}
