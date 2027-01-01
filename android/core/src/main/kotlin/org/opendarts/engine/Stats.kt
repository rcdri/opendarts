package org.opendarts.engine

import kotlin.math.hypot
import kotlin.math.sqrt

class X01Stats(v: List<Visit>) {
    private val byLeg = v.groupBy { it.leg }.values
    private val won = byLeg.filter { it.last().to == 0 }
    private val first = byLeg.flatMap { it.take(3) }
    private val outs = v.filter { it.to == 0 && !it.bust }
    val darts = v.sumOf { it.darts }
    val legs = won.size
    val avg = if (darts > 0) 3.0 * v.sumOf { it.scored } / darts else 0.0
    val first9 = first.sumOf { it.darts }.let { d -> if (d > 0) 3.0 * first.sumOf { it.scored } / d else 0.0 }
    val high = v.maxOfOrNull { it.scored } ?: 0
    val bestLeg = won.minOfOrNull { l -> l.sumOf { it.darts } } ?: 0
    val outHit = outs.size
    val outTry = v.sumOf { it.dbl }
    val highOut = outs.maxOfOrNull { it.from } ?: 0
    val t100 = v.count { it.scored in 100..139 }
    val t140 = v.count { it.scored in 140..179 }
    val t180 = v.count { it.scored == 180 }
}

data class Thrown(val p: Int, val d: Dart, val aim: Aim?, val round: Int)

/** Every dart in a match with who threw it and what the game suggested aiming at. */
fun dartsOf(m: Match): List<Thrown> {
    val r = rulesOf(m.game); val g = begin(m); val out = mutableListOf<Thrown>()
    for (e in m.ev) {
        if (e.d != null && !g.turnDone && !g.over) out += Thrown(g.cur, e.d, r.aim(g).firstOrNull(), g.round)
        apply(r, g, e)
    }
    return out
}

data class Grouping(val n: Int, val sx: Double, val sy: Double) { val sigma get() = sqrt((sx * sx + sy * sy) / 2) }

/**
 * How tightly a player groups, from camera positions. Uses the spread inside each turn at the same target,
 * so it does not need to know exactly where they were aiming.
 */
fun grouping(turns: List<List<Dart>>): Grouping? {
    var sx = 0.0; var sy = 0.0; var dof = 0; var n = 0
    for (t in turns) {
        val q = t.filter { it.x != null }
        if (q.size < 2) continue
        val mx = q.sumOf { it.x!! } / q.size; val my = q.sumOf { it.y!! } / q.size
        if (q.any { hypot(it.x!! - mx, it.y!! - my) > 75 }) continue // changed target
        for (d in q) { sx += (d.x!! - mx).let { it * it }; sy += (d.y!! - my).let { it * it } }
        dof += q.size - 1; n += q.size
    }
    return if (dof < 6) null else Grouping(n, sqrt(sx / dof), sqrt(sy / dof))
}
