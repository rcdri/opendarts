package org.opendarts.engine

/** Small random number generator with the same numbers on every device. */
fun mulberry(seed: Long): () -> Double {
    var a = seed.toInt()
    return {
        a += 0x6d2b79f5
        var t = (a xor (a ushr 15)) * (1 or a)
        t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
        (t xor (t ushr 14)).toUInt().toDouble() / 4294967296.0
    }
}

fun rulesOf(id: String): Rules = GAMES.firstOrNull { it.id == id } ?: error("Unknown game $id")

const val PER_TURN = 3

fun begin(m: Match): Game {
    val r = rulesOf(m.game)
    val g = Game(r.opts.associate { it.key to it.def } + m.opts, m.players.size)
    g.p = r.setup(g, mulberry(m.seed))
    r.startTurn(g)
    return g
}

private fun finish(r: Rules, g: Game, v: Verdict?) {
    if (v == Verdict.WIN) { g.over = true; g.winner = g.cur }
    else if (v == Verdict.OVER) {
        g.over = true
        val vals = g.p.indices.map { r.rank(g, it) }; val best = vals.max()
        g.winner = if (g.n > 1 && vals.count { it == best } > 1) null else vals.indexOf(best)
    }
}

private fun endTurn(r: Rules, g: Game) {
    if (g.turnDone) return
    g.turnDone = true
    val v = r.turnEnd(g)
    if (!g.over) finish(r, g, v)
}

/** Changes g. */
fun apply(r: Rules, g: Game, e: Ev) {
    if (g.over) return
    val d = e.d
    if (d != null) {
        if (g.turnDone) return
        g.turn += d
        val v = r.dart(g, d)
        finish(r, g, v)
        if (g.over) g.turnDone = true
        else if (v == Verdict.END || g.turn.size >= PER_TURN) endTurn(r, g)
        return
    }
    // "next": darts that never made it onto the board count as misses
    while (!g.turnDone && !g.over) apply(r, g, Ev(MISS))
    if (g.over) return
    val to = g.shared.nextFirst
    if (to != null) { g.cur = to; g.shared.nextFirst = null }
    else for (k in 0 until g.n) {
        g.cur = (g.cur + 1) % g.n
        if (g.cur == g.first) g.round++
        if (!g.outs[g.cur]) break
    }
    g.turn.clear()
    g.turnDone = false
    g.note = ""
    r.startTurn(g)
}

fun replay(m: Match, upTo: Int = m.ev.size): Game {
    val r = rulesOf(m.game); val g = begin(m)
    for (i in 0 until upTo) apply(r, g, m.ev[i])
    return g
}

/** Take back the last dart, stepping back over a player change if needed. A turn that was ended early is only reopened. */
fun undo(m: Match): List<Ev> {
    if (m.ev.isNotEmpty() && m.ev.last().d == null && !replay(m, m.ev.size - 1).turnDone) return m.ev.dropLast(1)
    return m.ev.dropLastWhile { it.d == null }.dropLast(1)
}

/** Position in the event list of dart k of the current turn. */
fun turnIndex(ev: List<Ev>, k: Int): Int = ev.indexOfLast { it.d == null } + 1 + k

fun correct(ev: List<Ev>, index: Int, d: Dart): List<Ev> = if (ev.getOrNull(index)?.d != null) ev.toMutableList().also { it[index] = Ev(d) } else ev
