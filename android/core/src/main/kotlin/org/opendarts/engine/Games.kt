package org.opendarts.engine

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private fun pick(key: String, label: String, def: Any, vararg choices: Any) = OptSpec(key, label, def, choices.map { c -> if (c is Pair<*, *>) c.first!! to c.second as String else c to c.toString() })
private fun flag(key: String, label: String, def: Boolean) = OptSpec(key, label, def)
private fun last(g: Game) = (0 until g.n).all { i -> g.outs[i] || (i - g.first + g.n) % g.n <= (g.cur - g.first + g.n) % g.n }
private fun endAfter(g: Game, rounds: Int) = if (g.round >= rounds && last(g)) Verdict.OVER else null
private fun sum(t: List<Dart>) = t.sumOf { it.points }
private inline fun each(g: Game, f: State.(Int) -> Unit = {}) = List(g.n) { i -> State().apply { f(i) } }
private fun name(s: Int, m: Int) = if (s == 25) (if (m == 2) "Bull" else "Bull or 25") else (if (m == 3) "T" else if (m == 2) "D" else "") + s
private fun labels(d: List<Dart>) = d.joinToString("  ") { it.label }
private fun aims(d: List<Dart>) = d.map { Aim(it.s, it.m) }
private fun lives(n: Int, none: String) = Cell("Lives", if (n > 0) "●".repeat(n) else none, if (n > 1) null else Tone.BAD)
/** One decimal, rounded the way people expect. */
fun tenth(v: Double): String = BigDecimal(v).setScale(1, RoundingMode.HALF_UP).toPlainString()
private val List<Dart>.shanghai get() = { s: Int -> (1..3).all { m -> any { it.s == s && it.m == m } } }

// ---- X01 -------------------------------------------------------------------------------------

private object X01 : Rules(
    "x01", "X01", Group.MATCH, "501, 301 and friends, with legs and sets",
    "Count down from the starting score to exactly zero. With double out, the last dart has to land in a double or the bull. Go below zero, or leave 1, and the turn does not count.",
    opts = listOf(
        pick("start", "Start", 501, 101, 170, 201, 301, 401, 501, 601, 701, 901, 1001, 1501),
        pick("out", "Finish", "double", "double" to "Double", "master" to "Double or treble", "straight" to "Anything"),
        pick("in", "Start on", "straight", "straight" to "Anything", "double" to "Double", "master" to "Double or treble"),
        pick("legs", "Legs to win a set", 1, 1, 2, 3, 4, 5, 6, 7),
        pick("sets", "Sets to win", 1, 1, 2, 3, 4, 5, 6, 7),
    ),
) {
    override fun setup(g: Game, rnd: () -> Double) = each(g) { rem = g.int("start"); from = rem; open = g.str("in") == "straight" }
    override fun startTurn(g: Game) {
        if (g.shared.newLeg) {
            g.shared.newLeg = false
            g.shared.leg++
            g.round = 1
            for (p in g.p) { p.rem = g.int("start"); p.open = g.str("in") == "straight"; p.legDarts = 0 }
        }
        g.me.from = g.me.rem
        g.me.wasOpen = g.me.open
    }
    private fun log(g: Game, bust: Boolean) {
        val p = g.me
        // darts thrown at a finish that one dart could have completed
        var r = p.from; var dbl = 0
        for (t in g.turn) { if (r > 0 && checkout(r, 1, g.str("out")) != null) dbl++; r -= t.points }
        p.visits += Visit(if (bust) 0 else p.from - p.rem, g.turn.size, p.from, p.rem, g.shared.leg, bust, dbl)
        p.legDarts += g.turn.size
    }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val out = g.str("out")
        if (!p.open) {
            if (!finishes(d, g.str("in"))) { if (g.turn.size == 3) log(g, false); return null }
            p.open = true
        }
        val left = p.rem - d.points
        if (left < 0 || (left == 1 && out != "straight") || (left == 0 && !finishes(d, out))) {
            p.rem = p.from
            p.open = p.wasOpen
            g.note = "Bust"
            log(g, true)
            return Verdict.END
        }
        p.rem = left
        if (left > 0) { if (g.turn.size == 3) log(g, false); return null }
        log(g, false)
        p.legs++
        g.shared.newLeg = true
        g.first = (g.shared.leg + 1) % g.n
        g.shared.nextFirst = g.first
        g.note = "Leg won"
        if (p.legs >= g.int("legs")) {
            p.sets++
            if (p.sets >= g.int("sets")) { g.note = ""; return Verdict.WIN }
            for (q in g.p) q.legs = 0
            g.note = "Set won"
        }
        return Verdict.END
    }
    override fun aim(g: Game): List<Aim> {
        val p = g.me; val out = g.str("out"); val k = 3 - g.turn.size
        if (g.turnDone || k < 1) return emptyList()
        if (!p.open) return listOf(Aim(20, 2))
        return aims(checkout(p.rem, k, out) ?: listOf(setup(p.rem, k, out)))
    }
    override fun headline(g: Game): String {
        val p = g.me; val k = 3 - g.turn.size
        if (g.turnDone) return g.note.ifEmpty { "${p.from - p.rem} scored" }
        if (!p.open) return "Needs a double to start"
        return checkout(p.rem, k, g.str("out"))?.let(::labels) ?: if (k == 1) "One dart left" else "$k darts to throw"
    }
    override fun col(g: Game, i: Int): Col {
        val p = g.p[i]; val d = p.visits.sumOf { it.darts }
        return Col(p.rem.toString(), buildList {
            if (g.int("sets") > 1) add(Cell("Sets", "${p.sets}"))
            if (g.int("legs") > 1) add(Cell("Legs", "${p.legs}"))
            add(Cell("Average", if (d > 0) tenth(3.0 * p.visits.sumOf { it.scored } / d) else "0.0"))
            add(Cell("Last", "${p.visits.lastOrNull()?.scored ?: 0}"))
            add(Cell("Darts", "${p.legDarts}"))
        })
    }
}

// ---- Cricket ---------------------------------------------------------------------------------

private object Cricket : Rules(
    "cricket", "Cricket", Group.MATCH, "Close 15 to 20 and the bull. Five versions",
    "Hit a number three times to close it. Doubles count twice and trebles three times. Once you have closed a number, extra hits score until everyone else closes it too. Close everything and be ahead on points to win.",
    max = 6,
    opts = listOf(pick("kind", "Version", "standard", "standard" to "Standard", "cut" to "Cut-throat", "none" to "No score", "tactics" to "Tactics (10 to 20)", "random" to "Random numbers")),
) {
    override fun setup(g: Game, rnd: () -> Double): List<State> {
        val nums = when (g.str("kind")) {
            "tactics" -> (20 downTo 10).toList()
            "random" -> { val bag = SECTORS.toMutableList(); List(6) { bag.removeAt(floor(rnd() * bag.size).toInt()) }.sortedDescending() }
            else -> (20 downTo 15).toList()
        }
        g.shared.nums = (nums + 25).toIntArray()
        return each(g) { marks = IntArray(g.shared.nums.size) }
    }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val k = g.shared.nums.indexOf(d.s); val kind = g.str("kind")
        if (k >= 0) repeat(d.m) {
            if (p.marks[k] < 3) p.marks[k]++
            else if (kind != "none") {
                val openTo = g.p.filter { it !== p && it.marks[k] < 3 }
                if (kind == "cut") openTo.forEach { it.pts += d.s } else if (openTo.isNotEmpty()) p.pts += d.s
            }
        }
        return if (p.marks.all { it >= 3 } && (kind == "none" || g.p.all { if (kind == "cut") p.pts <= it.pts else p.pts >= it.pts })) Verdict.WIN else null
    }
    override fun aim(g: Game): List<Aim> {
        if (g.turnDone) return emptyList()
        val p = g.me; val nums = g.shared.nums; val others = g.p.filter { it !== p }; val kind = g.str("kind")
        val behind = kind != "none" && kind != "cut" && others.any { it.pts > p.pts }
        val scoring = nums.indices.firstOrNull { k -> p.marks[k] >= 3 && others.any { it.marks[k] < 3 } }?.let { nums[it] }?.let { Aim(it, if (it == 25) 2 else 3) }
        return buildList {
            if (behind && scoring != null) add(scoring)
            nums.forEachIndexed { k, s -> if (p.marks[k] < 3) add(Aim(s, if (p.marks[k] == 2) 1 else if (s == 25) 2 else 3)) }
            if (isEmpty() && scoring != null) add(scoring)
        }
    }
    override fun headline(g: Game): String {
        val open = g.shared.nums.filterIndexed { k, _ -> g.me.marks[k] < 3 }
        return if (open.isEmpty()) "All closed. Score to win" else "Open: " + open.joinToString(" ") { if (it == 25) "Bull" else "$it" }
    }
    override fun col(g: Game, i: Int): Col {
        val p = g.p[i]
        return Col(if (g.str("kind") == "none") "${p.marks.count { it >= 3 }}/${p.marks.size}" else "${p.pts}", g.shared.nums.mapIndexed { k, s -> Cell(if (s == 25) "B" else "$s", "${p.marks[k]}", if (p.marks[k] >= 3) Tone.GOOD else null) })
    }
    override fun rank(g: Game, i: Int) = if (g.str("kind") == "cut") -g.p[i].pts else g.p[i].pts
}

// ---- target lists: halve-it, Bermuda, Shanghai, round the world and so on ----------------------

private class Goal(val name: String, val aim: Aim, val hit: (Dart) -> Boolean)
private val anyDouble = Goal("Any double", Aim(20, 2)) { it.m == 2 }
private val anyTreble = Goal("Any treble", Aim(20, 3)) { it.m == 3 }
private val eitherBull = Goal("Bull or 25", Aim(25, 2)) { it.s == 25 }
private val outerBull = Goal("25", Aim(25, 1)) { it.s == 25 && it.m == 1 }
private val innerBull = Goal("Bull", Aim(25, 2)) { it.s == 25 && it.m == 2 }
private fun goals(vararg g: Any) = g.map { if (it is Int) Goal("$it", Aim(it, 3)) { d -> d.s == it } else it as Goal }

private class Halving(id: String, name: String, blurb: String, val goals: (Game) -> List<Goal>, opts: List<OptSpec> = emptyList()) :
    Rules(id, name, Group.PARTY, blurb, "Each round has a target. Hits score their value. Miss with all three darts and your total is cut in half.", opts = opts) {
    private fun goal(g: Game) = goals(g)[g.round - 1]
    override fun setup(g: Game, rnd: () -> Double) = each(g) { pts = g.opts["start"] as Int? ?: 0 }
    override fun startTurn(g: Game) { g.me.got = 0 }
    override fun dart(g: Game, d: Dart): Verdict? { if (d.m > 0 && goal(g).hit(d)) { g.me.pts += d.points; g.me.got++ }; return null }
    override fun turnEnd(g: Game): Verdict? {
        if (g.me.got == 0) { g.me.pts = ceil(g.me.pts / 2.0).toInt(); g.note = "Halved" }
        return endAfter(g, goals(g).size)
    }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(goal(g).aim)
    override fun headline(g: Game) = goal(g).name
    override fun col(g: Game, i: Int) = Col("${g.p[i].pts}", if (i == g.cur) listOf(Cell("Round", "${g.round}/${goals(g).size}"), Cell("Target", goal(g).name, Tone.NOW)) else emptyList())
    override fun rank(g: Game, i: Int) = g.p[i].pts
}

private val shortList = goals(20, 19, anyDouble, 18, 17, anyTreble, 16, 15, eitherBull)
private val longList = goals(20, 19, 18, anyDouble, 17, 16, 15, anyTreble, 14, 13, eitherBull)
private val triangle = goals(12, 13, 14, anyDouble, 15, 16, 17, anyTreble, 18, 19, 20, outerBull, innerBull)
private val halve = Halving("halve", "Halve-It", "Hit the target or lose half your points", { if (it.flag("long")) longList else shortList }, listOf(pick("start", "Starting points", 40, 0, 40, 100), flag("long", "Long version", false)))
private val bermuda = Halving("bermuda", "Bermuda Triangle", "Thirteen rounds from 12 up to the bull", { triangle })

private object Shanghai : Rules(
    "shanghai", "Shanghai", Group.PARTY, "Single, double and treble in one turn wins on the spot",
    "Round 1 is played on 1, round 2 on 2 and so on. Only hits on that number score. Hit its single, double and treble in one turn and you win right away.",
    opts = listOf(pick("rounds", "Rounds", 7, 7, 10, 20), pick("from", "First number", 1, 1, 10, 11, 14, 15)),
) {
    private fun target(g: Game) = g.int("from") + g.round - 1
    override fun setup(g: Game, rnd: () -> Double) = each(g)
    override fun dart(g: Game, d: Dart): Verdict? {
        if (d.s == target(g)) g.me.pts += d.points
        if (g.turn.size == 3 && g.turn.shanghai(target(g))) { g.note = "Shanghai!"; return Verdict.WIN }
        return null
    }
    override fun turnEnd(g: Game) = endAfter(g, min(g.int("rounds"), 21 - g.int("from")))
    override fun aim(g: Game): List<Aim> {
        val t = target(g); val miss = listOf(3, 2, 1).filter { m -> g.turn.none { it.s == t && it.m == m } }
        return if (g.turnDone) emptyList() else listOf(Aim(t, if (miss.size in 1..2) miss[0] else 3))
    }
    override fun headline(g: Game) = "On ${target(g)}"
    override fun col(g: Game, i: Int) = Col("${g.p[i].pts}", if (i == g.cur) listOf(Cell("Target", "${target(g)}", Tone.NOW)) else emptyList())
    override fun rank(g: Game, i: Int) = g.p[i].pts
}

// ---- round the board ---------------------------------------------------------------------------

private class Around(id: String, name: String, blurb: String, how: String, val list: (Game) -> List<Aim>, opts: List<OptSpec> = emptyList()) : Rules(id, name, Group.PRACTICE, blurb, how, opts = opts) {
    private fun goal(g: Game, i: Int) = g.shared.list[min(g.p[i].k, g.shared.list.size - 1)]
    override fun setup(g: Game, rnd: () -> Double): List<State> { g.shared.list = list(g); return each(g) }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val l = g.shared.list; val t = l[p.k]
        p.darts++
        if (d.s == t.s && d.m > 0 && (t.m == 1 || d.m == t.m || (t.s == 25 && t.m == 3))) p.k = min(l.size, p.k + if (g.flag("skip") && t.s != 25) d.m else 1)
        return if (p.k >= l.size) Verdict.WIN else null
    }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(g.shared.list[g.me.k])
    override fun headline(g: Game) = goal(g, g.cur).let { "Hit ${name(it.s, it.m)}" }
    override fun col(g: Game, i: Int): Col {
        val p = g.p[i]; val n = g.shared.list.size; val t = goal(g, i)
        return Col(if (p.k >= n) "Done" else name(t.s, t.m).replace("Bull or 25", "25"), listOf(Cell("Progress", "${p.k}/$n"), Cell("Darts", "${p.darts}")))
    }
    override fun rank(g: Game, i: Int) = g.p[i].k
}

private val clock = Around("clock", "Around the Clock", "Hit 1 to 20 in order, then the bull", "Hit every number in order. First to finish wins. On your own, try to beat your lowest number of darts.", { g ->
    val m = g.int("ring"); val l = (1..20).map { Aim(it, m) }
    (if (g.flag("down")) l.reversed() else l) + if (g.flag("bull")) listOf(Aim(25, if (m == 1) 1 else 2)) else emptyList()
}, listOf(pick("ring", "Counts", 1, 1 to "Anywhere", 2 to "Doubles only", 3 to "Trebles only"), flag("bull", "Finish on the bull", true), flag("skip", "Doubles and trebles skip ahead", false), flag("down", "Start from 20", false)))

private val dragon = Around("dragon", "Chase the Dragon", "Trebles 10 to 20, then 25 and the bull", "Hit the trebles from 10 to 20 in order, then the 25, then the bull. It is much harder than it sounds.", { (10..20).map { Aim(it, 3) } + Aim(25, 1) + Aim(25, 2) })

// ---- scoring practice ----------------------------------------------------------------------------

private class Rounds(
    id: String, name: String, group: Group, blurb: String, how: String, val count: (Game) -> Int, val at: (Game) -> Aim, val worth: (Game, Dart) -> Int,
    val line: (Game) -> String, val unit: String = "Hits", opts: List<OptSpec> = emptyList(),
) : Rules(id, name, group, blurb, how, opts = opts) {
    override fun setup(g: Game, rnd: () -> Double) = each(g)
    override fun startTurn(g: Game) { g.me.from = g.me.pts }
    override fun dart(g: Game, d: Dart): Verdict? { val p = g.me; val w = worth(g, d); p.darts++; p.pts += w; if (w > 0) p.hits++; return null }
    override fun turnEnd(g: Game): Verdict? { val p = g.me; p.best = max(p.best, p.pts - p.from); return endAfter(g, count(g)) }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(at(g))
    override fun headline(g: Game) = line(g)
    override fun col(g: Game, i: Int): Col {
        val p = g.p[i]
        return Col("${p.pts}", listOf(Cell("Round", "${min(g.round, count(g))}/${count(g)}"), Cell(unit, if (p.darts > 0) "${floor(100.0 * p.hits / p.darts + .5).toInt()}%" else "0%"), Cell("Best turn", "${p.best}")))
    }
    override fun rank(g: Game, i: Int) = g.p[i].pts
}

private val countup = Rounds("countup", "Count Up", Group.PRACTICE, "Score as much as you can in 8 rounds", "Every dart scores its value. Highest total after the last round wins.",
    { it.int("rounds") }, { Aim(20, 3) }, { _, d -> d.points }, { "${sum(it.turn)} this turn" }, "On the board", listOf(pick("rounds", "Rounds", 8, 5, 8, 10, 20)))
private val marksup = Rounds("marksup", "Cricket Count Up", Group.PRACTICE, "Eight rounds, one cricket number each", "Rounds go 20, 19, 18, 17, 16, 15, bull, and then any of them. A single is one mark, a double two and a treble three.",
    { 8 }, { if (it.round == 7) Aim(25, 2) else Aim(if (it.round > 7) 20 else 21 - it.round, 3) }, { g, d -> if (if (g.round < 7) d.s == 21 - g.round else if (g.round == 7) d.s == 25 else d.s >= 15) d.m else 0 },
    { if (it.round < 7) "On ${21 - it.round}" else if (it.round == 7) "On the bull" else "Any cricket number" })
private val world = Rounds("world", "Round the World", Group.PRACTICE, "Three darts at every number", "Three darts at each number from 1 to 20, then the bull. A single scores 1, a double 2 and a treble 3.",
    { 21 }, { if (it.round > 20) Aim(25, 2) else Aim(it.round, 3) }, { g, d -> if (d.s == (if (g.round > 20) 25 else g.round)) d.m else 0 }, { if (it.round > 20) "On the bull" else "On ${it.round}" })
private val ninetynine = Rounds("ninetynine", "99 Darts", Group.PRACTICE, "99 darts at one number", "Pick a number and throw 99 darts at it. A single scores 1, a double 2 and a treble 3.",
    { 33 }, { Aim(it.int("num"), if (it.int("num") == 25) 2 else 3) }, { g, d -> if (d.s == g.int("num")) d.m else 0 }, { if (it.int("num") == 25) "On the bull" else "On ${it.int("num")}" },
    opts = listOf(pick("num", "Number", 20, *(20 downTo 1).toList().toTypedArray(), 25 to "Bull")))
private val baseball = Rounds("baseball", "Baseball", Group.PARTY, "Nine innings, one number each", "Inning 1 is played on 1, inning 2 on 2 and so on. A single is one run, a double two and a treble three. Most runs wins.",
    { 9 }, { Aim(it.round, 3) }, { g, d -> if (d.s == g.round) d.m else 0 }, { "Inning ${it.round}: hit ${it.round}" })

private object Golf : Rules(
    "golf", "Golf", Group.PARTY, "Lowest score over 9 or 18 holes",
    "Hole 1 is played on 1, hole 2 on 2 and so on. Your best dart counts: a double is 1 stroke, a treble 2, a single 3. Missing with all three is 5. Lowest total wins.",
    opts = listOf(pick("holes", "Holes", 9, 9, 18)),
) {
    private fun strokes(hole: Int, d: Dart) = if (d.s != hole || d.m == 0) 5 else if (d.m == 2) 1 else if (d.m == 3) 2 else 3
    override fun setup(g: Game, rnd: () -> Double) = each(g)
    override fun dart(g: Game, d: Dart): Verdict? { g.me.darts++; return null }
    override fun turnEnd(g: Game): Verdict? { val s = g.turn.minOf { strokes(g.round, it) }; g.me.pts += s; g.note = if (s == 1) "Hole in one!" else "$s strokes"; return endAfter(g, g.int("holes")) }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(Aim(g.round, 2))
    override fun headline(g: Game) = if (g.turnDone) g.note else "Hole ${g.round}: D${g.round} is best"
    override fun col(g: Game, i: Int) = Col("${g.p[i].pts}", listOf(Cell("Hole", "${min(g.round, g.int("holes"))}/${g.int("holes")}")))
    override fun rank(g: Game, i: Int) = -g.p[i].pts
}

private object Bobs : Rules(
    "bobs27", "Bob's 27", Group.PRACTICE, "The classic doubles drill",
    "Start with 27 points. Throw three darts at double 1, then double 2, all the way to the bull. Every hit adds the double's value. Miss with all three and you lose it once. Drop to zero and you are out.",
    opts = listOf(flag("safe", "Keep going below zero", false)),
) {
    private fun goal(g: Game) = if (g.round > 20) 25 else g.round
    override fun setup(g: Game, rnd: () -> Double) = each(g) { pts = 27 }
    override fun dart(g: Game, d: Dart): Verdict? { g.me.darts++; if (d.s == goal(g) && d.m == 2) { g.me.hits++; g.me.pts += 2 * d.s }; return null }
    override fun turnEnd(g: Game): Verdict? {
        val p = g.me; val s = goal(g)
        if (g.turn.none { it.s == s && it.m == 2 }) p.pts -= 2 * s
        p.best = g.round
        if (p.pts <= 0 && !g.flag("safe")) {
            val end = g.round >= 21 && last(g)
            g.outs[g.cur] = true; g.note = "Out"
            return if (end || g.outs.all { it }) Verdict.OVER else null
        }
        return endAfter(g, 21)
    }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(Aim(goal(g), 2))
    override fun headline(g: Game) = if (g.round > 20) "Aim for the bull" else "Aim for D${g.round}"
    override fun col(g: Game, i: Int) = Col("${g.p[i].pts}", listOf(Cell("Double", if (g.round > 20) "Bull" else "D${g.round}", Tone.NOW), Cell("Hits", "${g.p[i].hits}")), out = g.outs[i])
    override fun rank(g: Game, i: Int) = g.p[i].best * 10000 + g.p[i].pts
}

private object Jdc : Rules(
    "jdc", "JDC Challenge", Group.PRACTICE, "The junior circuit routine: numbers, doubles, numbers",
    "Part 1: three darts each at 10 to 15. Part 2: one dart at every double and the bull, 50 points a hit. Part 3: three darts each at 15 to 20. Single, double and treble in one turn is a Shanghai and adds 100.",
) {
    private fun goal(g: Game, k: Int) = if (g.round <= 6) Aim(9 + g.round, 3) else if (g.round <= 13) ((g.round - 7) * 3 + k + 1).let { if (it > 20) Aim(25, 2) else Aim(it, 2) } else Aim(g.round + 1, 3)
    override fun setup(g: Game, rnd: () -> Double) = each(g)
    override fun startTurn(g: Game) { g.me.from = g.me.pts }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val t = goal(g, g.turn.size - 1); p.darts++
        if (g.round in 7..13) { if (d.s == t.s && d.m == 2) { p.pts += 50; p.hits++ } } else if (d.s == t.s && d.m > 0) { p.pts += d.points; p.hits++ }
        return null
    }
    override fun turnEnd(g: Game): Verdict? {
        if (g.round !in 7..13 && g.turn.shanghai(goal(g, 0).s)) { g.me.pts += 100; g.note = "Shanghai! +100" }
        return endAfter(g, 19)
    }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(goal(g, g.turn.size))
    override fun headline(g: Game): String { val t = goal(g, min(2, g.turn.size)); return "Part ${if (g.round <= 6) 1 else if (g.round <= 13) 2 else 3}: ${if (t.m == 2) name(t.s, 2) else t.s}" }
    override fun col(g: Game, i: Int) = Col("${g.p[i].pts}", listOf(Cell("Round", "${min(g.round, 19)}/19"), Cell("Hits", "${g.p[i].hits}")))
    override fun rank(g: Game, i: Int) = g.p[i].pts
}

// ---- finishing practice ---------------------------------------------------------------------------

private class Finishing(
    id: String, name: String, blurb: String, how: String, val count: (Game) -> Int, val darts: (Game) -> Int, val goal: (Game, State) -> Int, val worth: (Int) -> Int,
    opts: List<OptSpec> = emptyList(), val after: (Game, State, Boolean) -> Unit = { _, _, _ -> },
) : Rules(id, name, Group.PRACTICE, blurb, how, opts = opts) {
    override fun setup(g: Game, rnd: () -> Double): List<State> { g.shared.seeds = DoubleArray(200) { rnd() }; return each(g) { next = true } }
    override fun startTurn(g: Game) {
        val p = g.me
        if (p.next) { p.target = goal(g, p); p.rem = p.target; p.used = 0; p.next = false }
        p.from = p.rem
    }
    private fun close(g: Game, ok: Boolean): Verdict {
        val p = g.me
        p.tries++; p.k++
        if (ok) { p.ok++; p.pts += worth(p.used) }
        p.next = true
        after(g, p, ok)
        g.note = if (ok) "${p.target} out!" else "${p.target} missed"
        return Verdict.END
    }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val left = p.rem - d.points
        p.used++
        if (left == 0 && finishes(d, "double")) { p.rem = 0; return close(g, true) }
        if (left <= 1) { p.used += 3 - g.turn.size; p.rem = p.from; g.note = "Bust"; return if (p.used >= darts(g)) close(g, false) else Verdict.END }
        p.rem = left
        return if (p.used >= darts(g)) close(g, false) else null
    }
    override fun turnEnd(g: Game): Verdict? {
        if (g.me.k >= count(g)) g.outs[g.cur] = true
        return if (g.outs.all { it }) Verdict.OVER else null
    }
    override fun aim(g: Game): List<Aim> { val p = g.me; val k = 3 - g.turn.size; return if (g.turnDone || k < 1) emptyList() else aims(checkout(p.rem, min(k, darts(g) - p.used)) ?: listOf(setup(p.rem, k))) }
    override fun headline(g: Game): String {
        val p = g.me; val c = checkout(p.rem, 3 - g.turn.size)
        return if (g.turnDone) g.note.ifEmpty { "${p.rem} left" } else if (c != null) "${p.rem}:  ${labels(c)}" else "${p.rem} left"
    }
    override fun col(g: Game, i: Int): Col {
        val p = g.p[i]; val f = if (p.rem != 0) p.rem else p.target
        return Col("${p.pts}", listOf(Cell("Finish", if (f != 0) "$f" else "...", Tone.NOW), Cell("Try", "${min(p.k + if (g.outs[i]) 0 else 1, count(g))}/${count(g)}"), Cell("Hit", "${p.ok}"), Cell("Darts left", "${max(0, darts(g) - if (p.next) 0 else p.used)}")), out = g.outs[i])
    }
    override fun rank(g: Game, i: Int) = g.p[i].pts
}

/** Scores nobody can finish with three darts. */
private val NO_FINISH = setOf(159, 162, 163, 165, 166, 168, 169)
private fun possible(t: Int) = generateSequence(t) { it + 1 }.first { it !in NO_FINISH }

private val catch40 = Finishing("catch40", "Catch 40", "Finish everything from 61 to 100", "Six darts at each finish from 61 to 100. Out in two darts is 3 points, in three darts 2 points, in four to six darts 1 point. The most you can score is 120.",
    { 40 }, { 6 }, { _, p -> 61 + p.k }, { if (it <= 2) 3 else if (it == 3) 2 else 1 })
private val f4160 = Finishing("f4160", "41 to 60", "Three darts at each small finish", "Three darts at each finish from 41 to 60. One point for every one you hit.", { 20 }, { 3 }, { _, p -> 41 + p.k }, { 1 })
private val randout = Finishing("randout", "Random Checkout", "A surprise finish every time", "You get a random finish and a set number of darts to take it out. One point for each success.",
    { it.int("count") }, { it.int("darts") }, { g, p ->
        val (a, b) = when (g.str("range")) { "low" -> 2 to 40; "mid" -> 41 to 100; "high" -> 101 to 170; else -> 2 to 170 }
        possible(a + floor(g.shared.seeds[p.k % 200] * (b - a + 1)).toInt())
    }, { 1 }, listOf(pick("range", "Finishes", "mid", "low" to "2 to 40", "mid" to "41 to 100", "high" to "101 to 170", "all" to "All"), pick("darts", "Darts for each", 6, 3, 6, 9), pick("count", "How many", 10, 5, 10, 20, 40)))
private val ladder = Finishing("ladder", "Checkout Ladder", "Climb one finish at a time from 121 or 81", "Nine darts to take out the finish. Make it and the next one is one higher. Miss and you drop back by one, but never below the start. Your score is the highest finish you made.",
    { it.int("count") }, { 9 }, { g, p -> p.step ?: g.int("start") }, { 0 }, listOf(pick("start", "Start", 121, 41, 81, 121), pick("count", "Tries", 10, 5, 10, 20)),
    { g, p, ok -> if (ok) p.pts = max(p.pts, p.target); p.step = possible(min(170, max(g.int("start"), p.target + if (ok) 1 else -1))) })

// ---- party -----------------------------------------------------------------------------------------

private object Killer : Rules(
    "killer", "Killer", Group.PARTY, "Arm yourself, then take out your friends",
    "Everyone gets a random number. Hit your own double to become a killer. Killers take a life every time they hit another player's double. Last one standing wins.",
    min = 2, opts = listOf(pick("lives", "Lives", 3, 1, 3, 5), pick("ring", "Counts", 2, 2 to "Doubles", 3 to "Trebles", 1 to "Anywhere"), flag("oops", "Hitting your own double as a killer costs a life", false)),
) {
    override fun setup(g: Game, rnd: () -> Double): List<State> { val bag = SECTORS.toMutableList(); return each(g) { num = bag.removeAt(floor(rnd() * bag.size).toInt()); lives = g.int("lives") } }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val ring = g.int("ring")
        if (d.m == 0 || (ring != 1 && d.m != ring)) return null
        val j = g.p.indices.firstOrNull { g.p[it].num == d.s && !g.outs[it] } ?: return null
        if (j == g.cur) {
            if (!p.armed) { p.armed = true; g.note = "Armed"; return null }
            if (!g.flag("oops")) return null
        } else if (!p.armed) return null
        if (--g.p[j].lives <= 0) g.outs[j] = true
        val alive = g.p.indices.filter { !g.outs[it] }
        if (alive.size == 1) return if (alive[0] == g.cur) Verdict.WIN else Verdict.OVER
        return if (g.outs[g.cur]) Verdict.END else null
    }
    override fun aim(g: Game): List<Aim> {
        val p = g.me; val m = g.int("ring")
        if (g.turnDone) return emptyList()
        return if (p.armed) g.p.indices.filter { it != g.cur && !g.outs[it] }.sortedBy { g.p[it].lives }.map { Aim(g.p[it].num, m) } else listOf(Aim(p.num, m))
    }
    override fun headline(g: Game) = if (g.me.armed) "Killer! Take a life" else "Hit ${name(g.me.num, g.int("ring"))} to arm"
    override fun col(g: Game, i: Int) = Col("${g.p[i].num}", listOf(lives(g.p[i].lives, "Out")), if (g.p[i].armed) "Killer" else null, g.outs[i])
    override fun rank(g: Game, i: Int) = if (g.outs[i]) 0 else 1
}

private object Gotcha : Rules(
    "gotcha", "Gotcha", Group.PARTY, "Race to the target and knock others back to zero",
    "Count up to exactly the target. Land on another player's score and they go back to zero. Go over and the turn does not count.",
    min = 2, opts = listOf(pick("goal", "Target", 301, 101, 201, 301, 501)),
) {
    override fun setup(g: Game, rnd: () -> Double) = each(g)
    override fun startTurn(g: Game) { g.me.from = g.me.pts }
    override fun dart(g: Game, d: Dart): Verdict? {
        val p = g.me; val t = g.int("goal")
        if (p.pts + d.points > t) { p.pts = p.from; g.note = "Too many"; return Verdict.END }
        p.pts += d.points; p.darts++
        if (p.pts == t) return Verdict.WIN
        if (d.points > 0) for (q in g.p) if (q !== p && q.pts == p.pts) { q.pts = 0; g.note = "Gotcha!" }
        return null
    }
    override fun aim(g: Game): List<Aim> {
        if (g.turnDone) return emptyList()
        val p = g.me; val k = 3 - g.turn.size
        val gaps = listOf(g.int("goal") - p.pts) + g.p.filter { it !== p }.map { it.pts - p.pts }.filter { it > 0 }.sortedDescending()
        return gaps.firstNotNullOfOrNull { checkout(it, min(k, 2), "straight") }?.let(::aims) ?: listOf(Aim(20, 3))
    }
    override fun headline(g: Game) = if (g.turnDone && g.note.isNotEmpty()) g.note else "${g.int("goal") - g.me.pts} to go"
    override fun col(g: Game, i: Int) = Col("${g.p[i].pts}", listOf(Cell("To go", "${g.int("goal") - g.p[i].pts}")))
    override fun rank(g: Game, i: Int) = g.p[i].pts
}

private object Knockout : Rules(
    "knockout", "Knockout", Group.PARTY, "Lowest score each round loses a life",
    "Everyone throws three darts. The lowest score of the round loses a life. If everyone left ties, nobody does. Last one standing wins.",
    min = 2, opts = listOf(pick("lives", "Lives", 3, 1, 2, 3, 5)),
) {
    override fun setup(g: Game, rnd: () -> Double) = each(g) { lives = g.int("lives") }
    override fun dart(g: Game, d: Dart): Verdict? = null
    override fun turnEnd(g: Game): Verdict? {
        g.me.turn = sum(g.turn)
        if (!last(g)) return null
        val live = g.p.indices.filter { !g.outs[it] }; val lo = live.minOf { g.p[it].turn }; val low = live.filter { g.p[it].turn == lo }
        if (low.size < live.size) for (i in low) if (--g.p[i].lives <= 0) g.outs[i] = true
        for (p in g.p) { p.num = p.turn; p.turn = -1 }
        return if (g.outs.count { !it } == 1) Verdict.OVER else null
    }
    override fun aim(g: Game) = if (g.turnDone) emptyList() else listOf(Aim(20, 3))
    override fun headline(g: Game) = g.p.indices.filter { it != g.cur && !g.outs[it] && g.p[it].turn >= 0 }.minOfOrNull { g.p[it].turn }?.let { "Beat $it" } ?: "Set the pace"
    override fun col(g: Game, i: Int): Col {
        val p = g.p[i]
        return Col(if (i == g.cur && !g.turnDone) "${sum(g.turn)}" else if (p.turn >= 0) "${p.turn}" else if (g.outs[i]) "Out" else "...", listOf(lives(p.lives, "None")), out = g.outs[i])
    }
    override fun rank(g: Game, i: Int) = if (g.outs[i]) 0 else 1
}

val GAMES: List<Rules> = listOf(X01, Cricket, clock, world, Bobs, Jdc, countup, marksup, ninetynine, catch40, f4160, randout, ladder, dragon, Shanghai, halve, bermuda, Killer, Gotcha, Golf, baseball, Knockout)
