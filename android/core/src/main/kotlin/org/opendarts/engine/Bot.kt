package org.opendarts.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/** Scatter in millimetres for bot levels 1 to 10. Roughly a 25 average up to a 100 average in 501. */
val BOT_SIGMA = doubleArrayOf(0.0, 62.0, 48.0, 38.0, 31.0, 25.5, 21.0, 17.5, 14.5, 11.5, 9.0)
val BOT_NAMES = listOf("", "First timer", "Pub guest", "Casual", "Regular", "League", "County", "Semi-pro", "Tour card", "Top 16", "World champion")

private fun gauss(rnd: () -> Double) = sqrt(-2 * ln(1 - rnd())) * cos(2 * PI * rnd())

fun throwAt(t: Aim, sigma: Double, rnd: () -> Double = Random::nextDouble): Dart {
    val (x, y) = aimPoint(t.s, t.m)
    val d = hit(x + gauss(rnd) * sigma, y + gauss(rnd) * sigma)
    // darts that sail past the board land at the rim so they can still be drawn
    val r = hypot(d.x!!, d.y!!)
    return if (r > 215) Dart(0, 0, d.x * 215 / r, d.y * 215 / r) else d
}

/** Bots play every game, because every game says what is worth aiming at. */
fun botDart(r: Rules, g: Game, level: Int, rnd: () -> Double = Random::nextDouble): Dart {
    val sigma = BOT_SIGMA[level.coerceIn(1, 10)]
    var t = r.aim(g).firstOrNull() ?: Aim(20, 3)
    // weak players are better off at the big part of the board than at treble 20
    if (r.id == "x01" && t == Aim(20, 3)) t = if (sigma > 40) Aim(25, 2) else if (sigma > 17) Aim(19, 3) else t
    return throwAt(t, sigma, rnd)
}
