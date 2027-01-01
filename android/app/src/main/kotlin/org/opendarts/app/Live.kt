package org.opendarts.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.opendarts.engine.Dart
import org.opendarts.engine.Game
import org.opendarts.engine.Match
import org.opendarts.engine.Opts
import org.opendarts.engine.Player
import org.opendarts.engine.Rules
import org.opendarts.play.Table
import kotlin.random.Random

/** The match in progress as the screens see it. */
class Live(private val store: Store, say: (String) -> Unit) {
    val table: Table = Table(say, ::refresh)
    var match by mutableStateOf<Match?>(null); private set
    var game by mutableStateOf<Game?>(null); private set
    var rules by mutableStateOf<Rules?>(null); private set
    var editing by mutableStateOf<Int?>(null); private set
    var note by mutableStateOf(""); private set
    /** Called after every change. */
    val listeners = mutableListOf<() -> Unit>()
    /** A match that is only being watched or is a demo is not saved here. */
    private fun own(m: Match) = table.link == null && !m.id.startsWith("demo")
    private var finished = ""
    var settings: Settings
        get() = store.settings
        set(s) { store.settings = s; table.autoNext = s.autoNext }

    private fun refresh() {
        val m = table.match; val before = match
        game = table.game; rules = table.rules; match = m; editing = table.editing; note = table.note
        if (m !== before) {
            if (m == null || own(m)) { if (table.link == null) store.saveMatch(m) }
            if (m != null && own(m)) {
                if (table.game!!.over) { finished = m.id; store.keep(listOf(m)) }
                else if (finished == m.id) { finished = ""; store.forget(m.id) } // the winning dart was taken back
            }
        }
        listeners.forEach { it() }
    }

    fun start() { table.autoNext = settings.autoNext; table.set(store.savedMatch()) }
    fun begin(game: String, opts: Opts, who: List<Player>) {
        store.remember(game, opts)
        table.set(Match(uid(), game, opts, who, Random.nextInt(Int.MAX_VALUE).toLong(), System.currentTimeMillis()))
    }
    fun beginDemo() = table.set(Match("demo" + uid(), "x01", mapOf("start" to 301), listOf(Player("d1", "Rosa", COLORS[0]), Player("d2", "Malik", COLORS[2])), 1, System.currentTimeMillis()))
    fun end() = table.set(null)
    fun edit(slot: Int?) { table.editing = slot }
    fun throwDart(d: Dart) { table.throwDart(d) }
}
