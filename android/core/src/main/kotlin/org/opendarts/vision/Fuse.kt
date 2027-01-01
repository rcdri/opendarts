package org.opendarts.vision

import kotlin.math.hypot

/**
 * Combining two cameras. From one viewpoint a dart is a line across the board: the tip is somewhere on that line,
 * and how far along it is the uncertain part. Two viewpoints give two lines, and the tip is where they cross.
 * Each camera's opinion is an ellipse that is narrow across the dart and long along it; multiplying the two
 * ellipses gives the crossing point, weighted by how sure each camera is.
 */
private class Info(t: Tip) {
    private val line = t.ax != 0.0 || t.ay != 0.0
    private val spread = if (t.hidden) 12.0 else if (line) 2.2 + 2.5 * (1 - t.conf) else 2.0
    private val al = 1 / (spread * spread)
    private val ac = (if (line) 1.4 else spread).let { 1 / (it * it) }
    val a = al * t.ax * t.ax + ac * (1 - t.ax * t.ax)
    val b = (al - ac) * t.ax * t.ay
    val d = al * t.ay * t.ay + ac * (1 - t.ay * t.ay)
    fun miss(t: Tip, x: Double, y: Double) = a * (t.x - x) * (t.x - x) + 2 * b * (t.x - x) * (t.y - y) + d * (t.y - y) * (t.y - y)
}

/** The dart both cameras saw, and how badly they disagree about it. */
fun combine(p: Tip, q: Tip): Pair<Tip, Double> {
    val i = Info(p); val j = Info(q); val a = i.a + j.a; val b = i.b + j.b; val d = i.d + j.d; val det = a * d - b * b
    val u = i.a * p.x + i.b * p.y + j.a * q.x + j.b * q.y; val v = i.b * p.x + i.d * p.y + j.b * q.x + j.d * q.y
    val x = (d * u - b * v) / det; val y = (a * v - b * u) / det; val best = if (p.conf >= q.conf) p else q
    return Tip(x, y, 1 - (1 - p.conf) * (1 - q.conf), best.ax, best.ay, p.hidden && q.hidden) to i.miss(p, x, y) + j.miss(q, x, y)
}

/** Pair up what two cameras saw. A dart only one of them saw is kept if that camera was reasonably sure. */
fun fuse(a: List<Tip>, b: List<Tip>): List<Tip> {
    class Pair2(val i: Int, val j: Int, val tip: Tip, val miss: Double)
    val pairs = a.flatMapIndexed { i, p -> b.mapIndexedNotNull { j, q -> combine(p, q).let { (t, miss) -> if (miss < 14 && hypot(p.x - q.x, p.y - q.y) < 40) Pair2(i, j, t, miss) else null } } }.sortedBy { it.miss }
    val ua = HashSet<Int>(); val ub = HashSet<Int>(); val out = mutableListOf<Tip>()
    for (p in pairs) if (p.i !in ua && p.j !in ub) { ua += p.i; ub += p.j; out += p.tip }
    a.forEachIndexed { i, t -> if (i !in ua && t.conf > .5) out += t }
    b.forEachIndexed { j, t -> if (j !in ub && t.conf > .5) out += t }
    return out
}
