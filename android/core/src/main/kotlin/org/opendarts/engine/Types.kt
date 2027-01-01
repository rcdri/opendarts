package org.opendarts.engine

/** Settings of a match by name. Values are Int, String or Boolean. */
typealias Opts = Map<String, Any>

/** One setting of a game. Without [choices] it is a yes/no switch. */
data class OptSpec(val key: String, val label: String, val def: Any, val choices: List<Pair<Any, String>>? = null)

/** A thing worth aiming at right now. The board lights these up and bots throw at the first one. */
data class Aim(val s: Int, val m: Int)

enum class Tone { GOOD, BAD, NOW }
data class Cell(val label: String, val value: String, val tone: Tone? = null)

/** What a scoreboard shows for one player. */
data class Col(val main: String, val cells: List<Cell> = emptyList(), val sub: String? = null, val out: Boolean = false)

data class Visit(val scored: Int, val darts: Int, val from: Int, val to: Int, val leg: Int, val bust: Boolean, val dbl: Int)

/** One player's state. Every game uses the few fields it needs. */
class State {
    // counting down
    var rem = 0; var from = 0; var open = false; var wasOpen = false; var legs = 0; var sets = 0; var legDarts = 0
    val visits = mutableListOf<Visit>()
    // marks, points and targets
    var marks = IntArray(0); var pts = 0; var got = 0; var k = 0; var darts = 0; var hits = 0; var best = 0
    // finishing practice
    var used = 0; var ok = 0; var tries = 0; var target = 0; var next = false; var step: Int? = null
    // killer and knockout
    var num = 0; var lives = 0; var armed = false; var turn = -1
}

/** State that belongs to the match rather than to a player. */
class Shared {
    var newLeg = false; var leg = 0; var nextFirst: Int? = null
    var nums = IntArray(0); var list = listOf<Aim>(); var seeds = DoubleArray(0)
}

class Game(val opts: Opts, val n: Int) {
    var p = listOf<State>()
    var cur = 0
    /** Rounds start at 1 and go up when play returns to the first player. */
    var round = 1
    var first = 0
    val turn = mutableListOf<Dart>()
    var turnDone = false
    /** Short message about the turn, for example "Bust". */
    var note = ""
    var over = false
    var winner: Int? = null
    /** Players who take no more turns. */
    val outs = BooleanArray(n)
    val shared = Shared()

    val me get() = p[cur]
    fun int(k: String) = opts[k] as Int
    fun str(k: String) = opts[k] as String
    fun flag(k: String) = opts[k] == true
}

enum class Verdict { END, WIN, OVER }
enum class Group { MATCH, PRACTICE, PARTY }

abstract class Rules(
    val id: String, val name: String, val group: Group, val blurb: String, val how: String,
    val min: Int = 1, val max: Int = 8, val opts: List<OptSpec> = emptyList(),
) {
    abstract fun setup(g: Game, rnd: () -> Double): List<State>
    open fun startTurn(g: Game) {}
    /** Called for each dart after it was added to g.turn. */
    abstract fun dart(g: Game, d: Dart): Verdict?
    /** Called once when the turn is complete, however it ended. */
    open fun turnEnd(g: Game): Verdict? = null
    abstract fun aim(g: Game): List<Aim>
    abstract fun headline(g: Game): String
    abstract fun col(g: Game, i: Int): Col
    /** Final ordering value, highest first. */
    open fun rank(g: Game, i: Int): Int = 0
}

/** Something that happened: a dart, or null for "next player". */
@JvmInline value class Ev(val d: Dart?)
val NEXT = Ev(null)

/** Bots carry a level from 1 to 10. */
data class Player(val id: String, val name: String, val color: String, val bot: Int = 0)

data class Match(val id: String, val game: String, val opts: Opts, val players: List<Player>, val seed: Long, val at: Long, val ev: List<Ev> = emptyList())
