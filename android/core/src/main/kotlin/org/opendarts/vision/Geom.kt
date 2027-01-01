package org.opendarts.vision

import org.opendarts.engine.R
import org.opendarts.engine.SECTORS
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Geometry used by the vision pipeline. Mirrors vision/opendarts_vision/pipeline.py.

/** A 3 x 3 matrix, row by row. Usually board mm -> picture pixels. */
typealias M3 = DoubleArray
data class P2(val x: Double, val y: Double)

const val CROP = 480
const val EXTENT = 208
private const val K = CROP / (2.0 * EXTENT)
/** Board mm -> flattened view pixels, and back. */
val RECT: M3 = doubleArrayOf(K, 0.0, CROP / 2.0, 0.0, -K, CROP / 2.0, 0.0, 0.0, 1.0)
val RECT_INV: M3 = inv(RECT)
val EYE: M3 get() = scale(1.0)

fun scale(s: Double): M3 = doubleArrayOf(s, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, 1.0)
fun mul(a: M3, b: M3): M3 = DoubleArray(9) { val i = it / 3 * 3; val j = it % 3; a[i] * b[j] + a[i + 1] * b[3 + j] + a[i + 2] * b[6 + j] }
fun inv(m: M3): M3 {
    val a = m[4] * m[8] - m[5] * m[7]; val b = m[5] * m[6] - m[3] * m[8]; val c = m[3] * m[7] - m[4] * m[6]; val d = m[0] * a + m[1] * b + m[2] * c
    return doubleArrayOf(a / d, (m[2] * m[7] - m[1] * m[8]) / d, (m[1] * m[5] - m[2] * m[4]) / d, b / d, (m[0] * m[8] - m[2] * m[6]) / d, (m[2] * m[3] - m[0] * m[5]) / d, c / d, (m[1] * m[6] - m[0] * m[7]) / d, (m[0] * m[4] - m[1] * m[3]) / d)
}
fun unit(m: M3): M3 = DoubleArray(9) { m[it] / m[8] }
fun at(m: M3, x: Double, y: Double): P2 { val w = m[6] * x + m[7] * y + m[8]; return P2((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w) }
/** Turn board coordinates clockwise by [a] radians. */
fun rot(a: Double): M3 = doubleArrayOf(cos(a), sin(a), 0.0, -sin(a), cos(a), 0.0, 0.0, 0.0, 1.0)

/** Where the board should be in the flattened view: dark against light sectors, then the coloured rings. Planar, -1 to 1. Mirrors board.template() in Python. */
fun template(): FloatArray {
    val n = CROP * CROP; val out = FloatArray(2 * n)
    fun soft(d: Double) = max(0.0, min(1.0, d / 1.2 + .5))
    for (y in 0 until CROP) for (x in 0 until CROP) {
        val u = x / K - EXTENT; val v = EXTENT - y / K; val r = hypot(u, v); val i = y * CROP + x
        out[i] = (max(-1.0, min(1.0, cos(10 * atan2(u, v)) * r / 12)) * soft(R.D1 - r) * soft(r - R.OUTER)).toFloat()
        val ring = min(1.0, soft(R.BULL - r) + soft((R.T1 - R.T0) / 2 - abs(r - (R.T0 + R.T1) / 2)) + soft((R.D1 - R.D0) / 2 - abs(r - (R.D0 + R.D1) / 2)))
        out[n + i] = (2 * ring - 1).toFloat()
    }
    return out
}

/** Solve a x = b in place by Gaussian elimination with pivoting. */
fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
    val n = b.size
    for (c in 0 until n) {
        var p = c
        for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[p][c])) p = r
        a[c].let { a[c] = a[p]; a[p] = it }
        b[c].let { b[c] = b[p]; b[p] = it }
        for (r in c + 1 until n) {
            val f = a[r][c] / a[c][c]
            if (f == 0.0) continue
            for (k in c until n) a[r][k] -= f * a[c][k]
            b[r] -= f * b[c]
        }
    }
    for (c in n - 1 downTo 0) { for (k in c + 1 until n) b[c] -= a[c][k] * b[k]; b[c] /= a[c][c] }
    return b
}

fun median(a: DoubleArray): Double { val s = a.sortedArray(); val n = s.size; return if (n == 0) Double.NaN else if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2 }

/** Centre [c] and shape matrix [[a, b], [b, d]] of an ellipse. */
class Ellipse(val c: P2, val a: Double, val b: Double, val d: Double)

/** The ellipse through the points. Points that do not fit are voted down. */
fun fitEllipse(p: List<P2>): Ellipse? {
    val n = p.size; val mx = p.sumOf { it.x / n }; val my = p.sumOf { it.y / n }; val all = (mx + my) / 2
    val s = max(1e-6, sqrt(p.sumOf { ((it.x - all) * (it.x - all) + (it.y - all) * (it.y - all)) / (2 * n) }))
    val q = p.map { P2((it.x - mx) / s, (it.y - my) / s) }
    val w = DoubleArray(n) { 1.0 }; var v = DoubleArray(5)
    repeat(12) {
        val a = Array(5) { DoubleArray(5) }; val b = DoubleArray(5)
        q.forEachIndexed { i, (x, y) ->
            val r = doubleArrayOf(x * x, x * y, y * y, x, y)
            for (j in 0 until 5) { b[j] += r[j] * w[i]; for (k in 0 until 5) a[j][k] += r[j] * r[k] * w[i] }
        }
        for (j in 0 until 5) a[j][j] += 1e-9
        v = solve(a, b)
        val g = DoubleArray(n) { val (x, y) = q[it]; max(1e-6, hypot(2 * v[0] * x + v[1] * y + v[3], v[1] * x + 2 * v[2] * y + v[4])) }
        val r = DoubleArray(n) { val (x, y) = q[it]; abs(v[0] * x * x + v[1] * x * y + v[2] * y * y + v[3] * x + v[4] * y - 1) / g[it] }
        val k = max(.012, median(r) * 1.5)
        for (i in 0 until n) w[i] = 1 / (1 + (r[i] / k) * (r[i] / k)) / (g[i] * g[i])
    }
    val (a, b, c, d, e) = v; val det = 4 * a * c - b * b
    if (!(det > 0)) return null
    val cx = (b * e - 2 * c * d) / det; val cy = (b * d - 2 * a * e) / det; val f = 1 + a * cx * cx + b * cx * cy + c * cy * cy
    val m0 = a / f; val m1 = b / 2 / f; val m2 = c / f
    if (m0 + m2 <= 0 || m0 * m2 - m1 * m1 <= 0) return null
    return Ellipse(P2(cx * s + mx, cy * s + my), m0 / (s * s), m1 / (s * s), m2 / (s * s))
}

/** A disc's outline plus the image of its centre fix the homography up to turning the disc. */
fun discHomography(e: Ellipse, bull: P2, radius: Double = 170.0): M3 {
    val det = sqrt(e.a * e.d - e.b * e.b); val t = sqrt(e.a + e.d + 2 * det)
    val w0 = (e.a + det) / t; val w1 = e.b / t; val w3 = (e.d + det) / t
    val dx = bull.x - e.c.x; val dy = bull.y - e.c.y
    var bx = w0 * dx + w1 * dy; var by = w1 * dx + w3 * dy; var n = hypot(bx, by)
    if (n > .85) { bx *= .85 / n; by *= .85 / n; n = .85 }
    val ux = if (n > 1e-6) bx / n else 1.0; val uy = if (n > 1e-6) by / n else 0.0
    val b = doubleArrayOf(ux, uy, 0.0, -uy, ux, 0.0, 0.0, 0.0, 1.0); val bt = doubleArrayOf(ux, -uy, 0.0, uy, ux, 0.0, 0.0, 0.0, 1.0)
    val k = doubleArrayOf(1.0, 0.0, n, 0.0, sqrt(1 - n * n), 0.0, n, 0.0, 1.0); val dw = w0 * w3 - w1 * w1
    val wi = doubleArrayOf(w3 / dw, -w1 / dw, e.c.x, -w1 / dw, w0 / dw, e.c.y, 0.0, 0.0, 1.0)
    return unit(mul(mul(mul(mul(wi, bt), k), b), doubleArrayOf(1 / radius, 0.0, 0.0, 0.0, -1 / radius, 0.0, 0.0, 0.0, 1.0)))
}

/** Exact homography from four points. Used when the player lines the board up by hand. */
fun fromFour(src: List<P2>, dst: List<P2>): M3 {
    val a = Array(8) { DoubleArray(8) }; val b = DoubleArray(8)
    src.forEachIndexed { i, (x, y) ->
        val (u, v) = dst[i]
        a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -x * u, -y * u); b[2 * i] = u
        a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -x * v, -y * v); b[2 * i + 1] = v
    }
    return solve(a, b) + 1.0
}

/** 32 x 32 patch pixel -> board mm, for the printed number of sector [k]. */
fun numberPatch(k: Int): M3 {
    val half = 26.0; val r = 201.0; val a = 18 * k * PI / 180; val s = 2 * half / 32; val sn = sin(a); val cs = cos(a)
    return doubleArrayOf(cs * s, -sn * s, sn * (r + half) - cs * half, -sn * s, -cs * s, cs * (r + half) + sn * half, 0.0, 0.0, 1.0)
}

fun sectorAt(k: Int) = SECTORS[((k % 20) + 20) % 20]
