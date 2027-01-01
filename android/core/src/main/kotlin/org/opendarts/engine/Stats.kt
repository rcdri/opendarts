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

/** One player's numbers over all saved matches. [trend] is the average of each X01 match with its date, oldest first. */
class Report(val x01: X01Stats?, val trend: List<Pair<Long, Double>>, val where: List<Dart>, val group: Grouping?, val best: Spot?, val won: Int, val played: Int)

/** [matches] are newest first, as they are kept. */
fun report(matches: List<Match>, id: String): Report {
    val visits = mutableListOf<Visit>(); val trend = mutableListOf<Pair<Long, Double>>(); val darts = mutableListOf<Dart>(); val turns = mutableListOf<List<Dart>>(); var won = 0; var played = 0
    for (m in matches.asReversed()) {
        val i = m.players.indexOfFirst { it.id == id }
        if (i < 0) continue
        val g = replay(m)
        if (m.players.size > 1) { played++; if (g.winner == i) won++ }
        if (m.game == "x01") { val v = g.p[i].visits; val off = (visits.maxOfOrNull { it.leg } ?: -1) + 1; visits += v.map { it.copy(leg = it.leg + off) }; if (v.isNotEmpty()) trend += m.at to X01Stats(v).avg }
        // darts thrown at the same target in the same turn tell how close together this player throws
        var key: Any? = null; var t = mutableListOf<Dart>()
        for (d in dartsOf(m)) { if (d.p != i) continue; darts += d.d; val k = d.round to d.aim; if (k != key) { if (t.isNotEmpty()) turns += t; t = mutableListOf(); key = k }; t += d.d }
        if (t.isNotEmpty()) turns += t
    }
    val g = grouping(turns.takeLast(150))
    return Report(if (visits.isEmpty()) null else X01Stats(visits), trend.takeLast(30), darts.filter { it.x != null }.takeLast(400), g, g?.let { bestAim(it.sigma) }, won, played)
}
