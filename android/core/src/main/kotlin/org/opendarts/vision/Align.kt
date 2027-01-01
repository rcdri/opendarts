package org.opendarts.vision

import org.opendarts.engine.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** [g] takes true board mm to believed board mm, [agree] is the share of wires found in place, [res] the typical miss in mm. */
class Alignment(val g: M3, val agree: Double, val res: Double)

/**
 * Exact board alignment without a network. Every wire's place on a real board is known, so look for each one near where
 * it should be and fit the camera position to all of them at once. Wires hidden by darts, glare or damage are voted
 * down. Mirrors vision/opendarts_vision/align.py.
 */
object Align {
    private const val STEP = .5
    private const val GAP = 2
    private class Probe(val x: Double, val y: Double, val nx: Double, val ny: Double, val red: Boolean, val sign: Int, val lim: Double) {
        val b = (x / 170).let { u -> val v = y / 170; val q = u * nx + v * ny; doubleArrayOf(nx, ny, u * nx, v * nx, u * ny, v * ny, u * q, v * q) }
    }

    private val MODEL: List<Probe> = buildList {
        val rad = PI / 180
        for (k in 0 until 20) {
            val a = (18 * k + 9) * rad; val s = if (k % 2 == 1) -1 else 1
            for ((r0, r1, st) in listOf(Triple(30, 93, 5), Triple(112, 157, 4))) for (r in r0 until r1 step st) add(Probe(r * sin(a), r * cos(a), cos(a), -sin(a), false, s, r * .26))
            for (da in intArrayOf(-6, -2, 2, 6)) {
                val c = (18 * k + da) * rad
                for ((r, e) in listOf(R.T0 to 1, R.T1 to -1, R.D0 to 1, R.D1 to -1)) add(Probe(r * sin(c), r * cos(c), sin(c), cos(c), true, s * e, 8.0))
            }
            if (k % 2 == 0) { val c = 18 * k * rad; add(Probe(R.OUTER * sin(c), R.OUTER * cos(c), sin(c), cos(c), true, 1, 4.5)); add(Probe(R.BULL * sin(c), R.BULL * cos(c), sin(c), cos(c), true, -1, 4.0)) }
        }
    }

    /** [rgb]: the flattened view, planar, -1 to 1. [reach]: how far to search, in mm, for each round. */
    fun align(rgb: FloatArray, reach: DoubleArray): Alignment {
        val n = CROP * CROP; val m = MODEL.size
        var g = EYE; val x = DoubleArray(m); val v = DoubleArray(m); val ok = BooleanArray(m); var base = DoubleArray(m); var res = DoubleArray(m)
        reach.forEachIndexed { round, far ->
            val w = if (round > 0) 2.5 else 3.5; val half = floor((far + w + 1) / STEP + .5).toInt(); val len = 2 * half + 1; val wid = (w / STEP).toInt()
            val a = mul(RECT, g); val c = DoubleArray(len + 1)
            for (k in 0 until m) {
                val q = MODEL[k]
                for (i in 0 until len) {
                    val o = (i - half) * STEP; val px = q.x + q.nx * o; val py = q.y + q.ny * o; val z = a[6] * px + a[7] * py + a[8]
                    val fx = max(0.0, min(CROP - 1.001, (a[0] * px + a[1] * py + a[2]) / z)); val fy = max(0.0, min(CROP - 1.001, (a[3] * px + a[4] * py + a[5]) / z))
                    val ix = fx.toInt(); val iy = fy.toInt(); val ax = fx - ix; val ay = fy - iy; val j = iy * CROP + ix
                    val w0 = (1 - ay) * (1 - ax); val w1 = (1 - ay) * ax; val w2 = ay * (1 - ax); val w3 = ay * ax; val gr = j + n; val bl = gr + n
                    val red = w0 * rgb[j] + w1 * rgb[j + 1] + w2 * rgb[j + CROP] + w3 * rgb[j + CROP + 1]
                    val green = w0 * rgb[gr] + w1 * rgb[gr + 1] + w2 * rgb[gr + CROP] + w3 * rgb[gr + CROP + 1]
                    c[i + 1] = c[i] + 127.5 * if (q.red) red - green else (red + green + w0 * rgb[bl] + w1 * rgb[bl + 1] + w2 * rgb[bl + CROP] + w3 * rgb[bl + CROP + 1]) / 3
                }
                val lim = min(far, q.lim); val i0 = GAP + wid; val i1 = len - GAP - wid
                fun edge(i: Int) = if (i < i0 || i >= i1 || abs((i - half) * STEP) > lim) -1e9 else (c[i + GAP + wid + 1] - c[i + GAP + 1] - c[i - GAP] + c[i - GAP - wid]) / wid * q.sign
                var b = -1e10; var bi = i0
                for (i in i0 until i1) { val e = edge(i); if (e > b) { b = e; bi = i } }
                val l = edge(bi - 1); val r = edge(bi + 1); val den = l - 2 * b + r
                v[k] = b
                ok[k] = l > -1e8 && r > -1e8
                x[k] = (bi - half) * STEP + if (ok[k] && den < -1e-6) .5 * (l - r) / den * STEP else 0.0
            }
            val sc = listOf(false, true).map { f -> median((0 until m).filter { MODEL[it].red == f }.map { max(0.0, v[it]) }.toDoubleArray()) + 2 }
            base = DoubleArray(m) { if (ok[it]) max(0.0, min(1.5, v[it] / sc[if (MODEL[it].red) 1 else 0])) else 0.0 }
            val h = DoubleArray(m) { 1.0 }; var p = DoubleArray(8)
            repeat(8) {
                val s = Array(8) { DoubleArray(8) }; val y = DoubleArray(8)
                for (k in 0 until m) {
                    val q = base[k] * h[k]; val b = MODEL[k].b
                    if (q < 1e-9) continue
                    for (i in 0 until 8) { val t = q * b[i]; y[i] += t * x[k]; for (j in i until 8) s[i][j] += t * b[j] }
                }
                for (i in 0 until 8) { for (j in 0 until i) s[i][j] = s[j][i]; s[i][i] += if (i < 6) 1e-3 else .5 }
                p = solve(s, y)
                for (k in 0 until m) { var t = -x[k]; val b = MODEL[k].b; for (i in 0 until 8) t += b[i] * p[i]; res[k] = abs(t) }
                val good = res.filterIndexed { k, _ -> base[k] > .3 }; val t = max(.35, if (good.isNotEmpty()) 1.5 * median(good.toDoubleArray()) else 9.0)
                for (k in 0 until m) { val u = 1 + (res[k] / t) * (res[k] / t); h[k] = 1 / (u * u) }
            }
            val s = 170.0
            g = unit(mul(g, doubleArrayOf(1 + p[2] / s, p[3] / s, p[0], p[4] / s, 1 + p[5] / s, p[1], -p[6] / (s * s), -p[7] / (s * s), 1.0)))
        }
        return Alignment(g, (0 until m).count { res[it] < 1 && base[it] > .25 }.toDouble() / m, median(res))
    }
}
