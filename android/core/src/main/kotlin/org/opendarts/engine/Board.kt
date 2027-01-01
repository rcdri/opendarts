package org.opendarts.engine

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Dartboard geometry. Millimetres, x to the right, y up, bull at 0,0. Matches vision/opendarts_vision/board.py. */
val SECTORS = intArrayOf(20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5)

object R {
    const val BULL = 6.35
    const val OUTER = 15.9
    const val T0 = 97.0
    const val T1 = 107.0
    const val D0 = 160.0
    const val D1 = 170.0
    const val BOARD = 225.5
}

/**
 * One dart. [s] is the sector (25 for the bull, 0 for a miss) and [m] the multiplier. [x] and [y] are known when the camera saw it.
 * [fell] means it hit the board and dropped out again, so it scores nothing.
 */
data class Dart(val s: Int, val m: Int, val x: Double? = null, val y: Double? = null, val fell: Boolean = false) {
    val points get() = s * m
    val label get() = when {
        s == 0 || m == 0 -> "Miss"
        s == 25 -> if (m == 2) "Bull" else "25"
        else -> (if (m == 3) "T" else if (m == 2) "D" else "") + s
    }
}

val MISS = Dart(0, 0)

fun hit(x: Double, y: Double): Dart {
    val r = hypot(x, y)
    if (r <= R.BULL) return Dart(25, 2, x, y)
    if (r <= R.OUTER) return Dart(25, 1, x, y)
    if (r > R.D1) return Dart(0, 0, x, y)
    val deg = (atan2(x, y) * 180 / PI + 369) % 360
    val m = if (r >= R.T0 && r <= R.T1) 3 else if (r >= R.D0) 2 else 1
    return Dart(SECTORS[(deg / 18).toInt()], m, x, y)
}

/** Centre of a target, where a player would aim. Singles aim at the fat part outside the treble. */
fun aimPoint(s: Int, m: Int): Pair<Double, Double> {
    if (s == 25 || s == 0) return 0.0 to 0.0
    val a = SECTORS.indexOf(s) * 18 * PI / 180
    val r = if (m == 3) (R.T0 + R.T1) / 2 else if (m == 2) (R.D0 + R.D1) / 2 else 133.0
    return r * sin(a) to r * cos(a)
}
