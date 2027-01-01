package org.opendarts.engine

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private class Route(val p: Double, val path: List<Dart>)

/** Every distinct target on the board. */
val TARGETS: List<Dart> = (1..20).flatMap { s -> (1..3).map { Dart(s, it) } } + Dart(25, 1) + Dart(25, 2)

/** [out] is "double", "master" (double or treble) or "straight". */
fun finishes(d: Dart, out: String) = d.s > 0 && (out == "straight" || d.m == 2 || (out == "master" && d.m == 3))

private val cache = HashMap<Int, DoubleArray>()

/**
 * Chance of hitting each target for a player whose darts scatter with standard deviation [sigma] mm, in the order of TARGETS.
 * Worked out numerically once per sigma, then cached.
 */
@Synchronized fun hitChances(sigma: Double): DoubleArray {
    val k = floor(min(60.0, max(3.0, sigma)) + .5).toInt()
    return cache.getOrPut(k) {
        val n = 14
        DoubleArray(TARGETS.size) { q ->
            val t = TARGETS[q]
            val (x, y) = aimPoint(t.s, t.m)
            var ok = 0.0; var tot = 0.0
            for (i in 0 until n) { // equal-probability rings of a 2D Gaussian
                val r = k * sqrt(-2 * ln(1 - (i + .5) / n)); val na = 6 + i * 2
                for (j in 0 until na) {
                    val a = (j + (i % 2) / 2.0) / na * 2 * PI
                    val h = hit(x + r * cos(a), y + r * sin(a))
                    if (h.s == t.s && (if (t.m == 1) h.m == 1 || (t.s == 25 && h.m == 2) else h.m == t.m)) ok += 1.0 / na
                    tot += 1.0 / na
                }
            }
            ok / tot
        }
    }
}

private val routes = HashMap<String, List<Array<Route?>>>()

@Synchronized private fun table(out: String, sigma: Double): List<Array<Route?>> = routes.getOrPut("$out:${floor(sigma + .5).toInt()}") {
    val ch = hitChances(sigma)
    val all = mutableListOf(arrayOfNulls<Route>(181))
    for (k in 1..3) {
        val row = arrayOfNulls<Route>(181)
        for (rem in 1..180) {
            var best: Route? = null
            TARGETS.forEachIndexed { q, t ->
                val left = rem - t.points
                if (left < 0 || (left == 1 && out != "straight")) return@forEachIndexed
                val r = if (left == 0) { if (finishes(t, out)) Route(ch[q], listOf(t)) else null }
                else all[k - 1][left]?.let { Route(ch[q] * it.p, listOf(t) + it.path) }
                if (r == null) return@forEachIndexed
                // fewer darts is worth a lot: leftover darts are second chances
                val v = r.p * (1 + .55 * (k - r.path.size))
                val b = best?.let { it.p * (1 + .55 * (k - it.path.size)) } ?: -1.0
                if (v > b + 1e-9) best = r
            }
            row[rem] = best
        }
        all += row
    }
    all
}

/** Best way to finish [rem] with [darts] darts in hand, or null if it cannot be done. Pass the player's own scatter for tailored advice. */
fun checkout(rem: Int, darts: Int = 3, out: String = "double", sigma: Double = 14.0): List<Dart>? =
    if (rem < 1 || rem > 180 || darts < 1) null else table(out, sigma)[min(3, darts)][rem]?.path

/** What to throw at with no finish on: score heavily, but leave a finish. */
fun setup(rem: Int, darts: Int, out: String = "double"): Dart {
    val t20 = Dart(20, 3)
    if (rem > 230 || darts > 1) return if (rem - 60 > 1) t20 else Dart(1, 1)
    return listOf(t20, Dart(19, 3), Dart(18, 3), Dart(17, 3), Dart(20, 1), Dart(19, 1)).firstOrNull { checkout(rem - it.points, 3, out) != null } ?: t20
}

data class Spot(val x: Double, val y: Double, val mean: Double)

/** Where should this player aim for the highest average score? Follows Tibshirani, Price and Taylor, "A statistician plays darts" (2011). */
fun bestAim(sigma: Double): Spot {
    val step = min(5.0, max(1.5, sigma / 4)) // the beds are only 10 mm wide
    val n = ceil(R.D1 / step).toInt(); val m = ceil(2.6 * sigma / step).toInt(); val w = 2 * m + 1
    val g = DoubleArray(w) { exp(-((it - m) * (it - m) * step * step) / (2 * sigma * sigma)) }
    val sum = g.sum() * g.sum(); val size = 2 * (n + m) + 1
    val map = DoubleArray(size * size) { hit((it / size - n - m) * step, (it % size - n - m) * step).points.toDouble() }
    // the blur is the same in both directions, so do one and then the other
    val inner = 2 * n + 1; val half = DoubleArray(size * inner)
    for (i in 0 until size) for (j in 0 until inner) { var v = 0.0; for (b in 0 until w) v += g[b] * map[i * size + j + b]; half[i * inner + j] = v }
    var best = Spot(0.0, 0.0, -1.0)
    for (i in -n..n) for (j in -n..n) {
        if (i * i + j * j > n * n) continue
        var v = 0.0
        for (a in 0 until w) v += g[a] * half[(i + n + a) * inner + j + n]
        if (v / sum > best.mean) best = Spot(i * step, j * step, v / sum)
    }
    return best
}
