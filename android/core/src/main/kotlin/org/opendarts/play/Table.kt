package org.opendarts.play

import org.opendarts.engine.Dart
import org.opendarts.engine.Ev
import org.opendarts.engine.Game
import org.opendarts.engine.Match
import org.opendarts.engine.NEXT
import org.opendarts.engine.PER_TURN
import org.opendarts.engine.Rules
import org.opendarts.engine.correct
import org.opendarts.engine.replay
import org.opendarts.engine.rulesOf
import org.opendarts.engine.turnIndex
import org.opendarts.engine.undo
import org.opendarts.vision.Event

/** What a device that joined someone else's match asks the host to do. */
sealed interface Move {
    data class Throw(val d: Dart) : Move
    data class Fix(val i: Int, val d: Dart) : Move
    data object Next : Move
    data object Undo : Move
}

/** How many darts the camera should still expect. [turn] changes whenever a new turn starts. */
data class Expected(val n: Int, val turn: String)

private val NO_FINISH = setOf(169, 168, 166, 165, 163, 162, 159)

/**
 * The match in progress. Every move goes through here, whether it came from a finger, the camera, a bot or another device,
 * and this decides what the caller says about it. Use it from one thread.
 */
class Table(private val say: (String) -> Unit = {}, private val changed: () -> Unit = {}) {
    var match: Match? = null; private set
    var game: Game? = null; private set
    var rules: Rules? = null; private set
    /** Slot of the current turn that is being corrected, if any. */
    var editing: Int? = null
        set(v) { field = v; changed() }
    /** What the camera last decided by itself, in words. */
    var note = ""; private set
    /** Go on to the next player when the darts are taken out. */
    var autoNext = true
    /** Whether this device plays for that player. */
    var mine: (String) -> Boolean = { true }
    /** Set while this device is a guest in someone else's match: moves go to the host. */
    var link: ((Move) -> Unit)? = null

    private class Placed(val i: Int, var d: Dart)
    /** Where each dart the camera reported sits in the match, so that a better look can correct it. */
    private val placed = HashMap<Int, Placed>()
    private var placedIn = ""
    private var first = ""

    /** Open, replace or close the match. */
    fun set(m: Match?) {
        val before = match; val g = m?.let { replay(it) }
        match = m; game = g; rules = m?.let { rulesOf(it.game) }
        if ((m?.ev?.size ?: 0) < (before?.ev?.size ?: 0)) note = "" // an undo answers whatever the note said
        if (m?.id != before?.id) { editing = null; note = "" }
        if (m != null && g != null && before != null && m.id == before.id && m.ev != before.ev && m.ev.size >= before.ev.size) call(m, g)
        changed()
    }

    private fun push(e: Ev) { val m = match ?: return; set(m.copy(ev = m.ev + e)) }

    /** Adds a dart to the current turn. Returns its place in the event list, or -1 when no dart is expected. */
    fun throwDart(d: Dart): Int {
        val m = match ?: return -1; val g = game ?: return -1; val slot = editing
        if (slot != null) { val i = turnIndex(m.ev, slot); editing = null; replaceDart(i, d); return -1 }
        if (g.over || g.turnDone) return -1
        link?.let { it(Move.Throw(d)); return m.ev.size } // where the host will put it
        push(Ev(d))
        return m.ev.size
    }
    fun next() { editing = null; link?.let { return it(Move.Next) }; if (game?.over == false) push(NEXT) }
    fun undoLast() { editing = null; link?.let { return it(Move.Undo) }; val m = match ?: return; set(m.copy(ev = undo(m))) }
    fun replaceDart(i: Int, d: Dart) { link?.let { return it(Move.Fix(i, d)) }; val m = match ?: return; set(m.copy(ev = correct(m.ev, i, d))) }

    fun clearNote() { if (note.isNotEmpty()) { note = ""; changed() } }
    private fun tell(t: String) { if (t != note) { note = t; changed() } }

    /** Whether the camera may act for the player whose turn it is. */
    private fun watching(m: Match, g: Game) = m.players[g.cur].let { it.bot == 0 && mine(it.id) } && editing == null

    fun expected(): Expected? {
        val m = match ?: return null; val g = game ?: return null; val p = m.players[g.cur]
        return Expected(if (g.over || g.turnDone || p.bot > 0 || !mine(p.id)) 0 else PER_TURN - g.turn.size, "${m.id}:${m.ev.count { it.d == null }}")
    }

    /** What the camera saw. */
    fun seen(events: List<Event>) { for (e in events) when (e) {
        is Event.Landed -> {
            val m = match; val g = game
            if (m != null && g != null && watching(m, g)) {
                val i = throwDart(e.dart)
                if (i >= 0) { if (placedIn != m.id) placed.clear(); placedIn = m.id; placed[e.id] = Placed(i, e.dart) }
                tell("")
            }
        }
        is Event.Moved -> fix(e.id, e.dart)
        is Event.Fell -> {
            first = "Dart fell out"
            if (fix(e.id, Dart(0, 0, fell = true))) { tell("The ${e.dart.label} fell out, so it does not count."); total() } else first = ""
        }
        is Event.Back -> if (fix(e.id, e.dart)) { tell("The ${e.dart.label} is still in the board, so it counts again."); total() }
        Event.Cleared, Event.Visit -> { placed.clear(); leave(e == Event.Cleared) }
        Event.Lost, Event.BoardFound -> {}
    } }

    /** Only while the same turn is still open, and never over a correction made by hand. */
    private fun fix(id: Int, d: Dart): Boolean {
        val m = match ?: return false; val p = placed[id] ?: return false; val now = m.ev.getOrNull(p.i)?.d
        if (placedIn != m.id || now == null || now.x != p.d.x || now.fell != p.d.fell || m.ev.drop(p.i).any { it.d == null }) return false
        p.d = d
        replaceDart(p.i, d)
        return true
    }
    private fun total() { val g = game; speak(if (g != null && g.turnDone && !g.over) "${g.turn.sumOf { it.points }}" else "") }

    /**
     * The darts were taken out, or someone went to the board and came back without any. With no dart seen all turn that someone may
     * just be walking past, so then the player decides.
     */
    private fun leave(cleared: Boolean) {
        val m = match ?: return; val g = game ?: return
        if (!autoNext || g.over || !watching(m, g) || (if (cleared) g.turn.isEmpty() else g.turnDone)) return
        val left = if (g.turnDone) 0 else PER_TURN - g.turn.size; val who = m.players[g.cur].name
        if (g.turn.isEmpty()) return tell("No darts seen. If $who missed all three, press Skip.")
        next()
        speak("")
        tell(if (left == 0) "" else "$who: ${if (left == 1) "one dart missed the board and counts" else "$left darts missed the board and count"} as 0. Undo if that is wrong.")
    }

    /** Says [t], after anything that was waiting to be said first. */
    private fun speak(t: String) {
        val s = listOf(first, t).filter { it.isNotEmpty() }.joinToString(". ")
        first = ""
        if (s.isNotEmpty()) say(s)
    }

    private fun call(m: Match, g: Game) {
        val who = m.players[g.cur]; val x01 = m.game == "x01"; val w = g.winner
        if (g.over) return speak(if (w == null) "It is a draw" else if (x01) "Game shot, and the match, ${m.players[w].name}" else "${m.players[w].name} wins")
        if (g.turnDone) {
            val sum = g.turn.sumOf { it.points }
            return speak(if (x01) { if (g.note == "Bust") "No score" else g.note.ifEmpty { if (sum > 0) "$sum" else "No score" } } else g.note.ifEmpty { "$sum" })
        }
        if (g.turn.isEmpty() && x01 && who.bot == 0) { val rem = g.p[g.cur].rem; if (rem <= 170 && rem !in NO_FINISH) speak("${who.name}, you require $rem") }
    }
}
