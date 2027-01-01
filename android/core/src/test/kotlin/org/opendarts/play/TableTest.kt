package org.opendarts.play

import org.opendarts.engine.Match
import org.opendarts.engine.MISS
import org.opendarts.engine.Player
import org.opendarts.engine.hit
import org.opendarts.vision.Event
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TableTest {
    private val said = mutableListOf<String>()
    private val t20 = hit(0.0, 102.0); private val s20 = hit(0.0, 130.0); private val s5 = hit(-41.0, 125.0)
    private fun table(vararg names: String = arrayOf("Ana", "Ben"), start: Int = 501) = Table({ said += it }).apply {
        set(Match("m", "x01", mapOf("start" to start), names.mapIndexed { i, n -> Player("p$i", n.removePrefix("bot "), "#000000", if (n.startsWith("bot ")) 5 else 0) }, 1, 0))
    }
    private var id = 0
    private fun Table.land(vararg d: org.opendarts.engine.Dart) = d.map { id++; seen(listOf(Event.Landed(id, it, .9))); id }

    @Test fun aTurnWithTheCamera() {
        val t = table(); t.land(t20, t20, s20)
        assertEquals(listOf("140"), said); assertEquals(0, t.expected()!!.n); assertEquals(361, t.game!!.p[0].rem)
        t.seen(listOf(Event.Cleared))
        assertEquals(1, t.game!!.cur); assertEquals(3, t.expected()!!.n); assertEquals("", t.note)
    }
    @Test fun aDartThatFallsOutNoLongerCounts() {
        val t = table(); val (_, b) = t.land(t20, t20)
        t.seen(listOf(Event.Fell(b, t20)))
        assertEquals(441, t.game!!.p[0].rem); assertEquals("The T20 fell out, so it does not count.", t.note); assertEquals("Dart fell out", said.last())
        t.seen(listOf(Event.Back(b, t20)))
        assertEquals(381, t.game!!.p[0].rem); assertTrue("still in the board" in t.note)
    }
    @Test fun aDartFallingAfterTheThirdGivesANewTotal() {
        val t = table(); val ids = t.land(t20, t20, t20)
        said.clear(); t.seen(listOf(Event.Fell(ids[0], t20)))
        assertEquals("Dart fell out. 120", said.first()); assertEquals(381, t.game!!.p[0].rem)
    }
    @Test fun dartsThatNeverReachedTheBoardCountAsZero() {
        val t = table(); t.land(t20); t.seen(listOf(Event.Cleared))
        assertEquals(1, t.game!!.cur); assertEquals("Ana: 2 darts missed the board and count as 0. Undo if that is wrong.", t.note)
        t.undoLast()
        assertEquals(0, t.game!!.cur); assertEquals(1, t.game!!.turn.size); assertEquals("", t.note)
    }
    @Test fun aTurnWithoutAnyDartIsNeverEndedByItself() {
        val t = table(); t.seen(listOf(Event.Visit)) // three misses, or someone walking past
        assertEquals(0, t.game!!.cur); assertEquals(emptyList(), said.toList()); assertEquals("No darts seen. If Ana missed all three, press Skip.", t.note)
        t.land(t20, t20, t20); t.seen(listOf(Event.Visit)) // the turn is complete, so this is someone having a look
        assertEquals(0, t.game!!.cur)
        t.seen(listOf(Event.Cleared)); t.seen(listOf(Event.Visit, Event.Visit)) // the next player is not skipped
        assertEquals(1, t.game!!.cur)
    }
    @Test fun goingToTheBoardAfterADartFellOutEndsTheTurn() {
        val t = table(); val (a) = t.land(t20); t.seen(listOf(Event.Fell(a, t20), Event.Visit))
        assertEquals(1, t.game!!.cur); assertEquals(501, t.game!!.p[0].rem)
    }
    @Test fun aCorrectionByHandStays() {
        val t = table(); val (a) = t.land(s5)
        t.editing = 0; t.throwDart(s20)
        assertEquals(481, t.game!!.p[0].rem)
        t.seen(listOf(Event.Moved(a, t20), Event.Fell(a, s5)))
        assertEquals(481, t.game!!.p[0].rem); assertEquals("", t.note)
        t.land(t20, t20)
        assertEquals("140", said.last()) // nothing about the dart that was corrected
    }
    @Test fun aBetterLookCorrectsTheDartQuietly() {
        val t = table(); val (a) = t.land(s5); t.seen(listOf(Event.Moved(a, s20)))
        assertEquals(481, t.game!!.p[0].rem); assertEquals(emptyList(), said)
    }
    @Test fun theCameraIgnoresBotsAndOtherPeoplesTurns() {
        val t = table("bot Rex", "Ben"); t.land(t20); t.seen(listOf(Event.Cleared))
        assertEquals(0, t.match!!.ev.size); assertEquals(0, t.expected()!!.n)
        val u = table("Ana", "Ben"); u.mine = { it != "p0" }; u.land(t20)
        assertEquals(0, u.match!!.ev.size)
    }
    @Test fun finishesAreAnnounced() {
        val t = table("Ana", "Ben", start = 101); t.land(t20, hit(0.0, 50.0), MISS); t.next()
        repeat(3) { t.throwDart(MISS) }; t.next()
        assertEquals(listOf("80", "Ben, you require 101", "No score", "Ana, you require 21"), said)
        t.undoLast(); assertEquals(4, said.size) // taking something back is silent
    }
    @Test fun aGuestAsksTheHost() {
        val t = table(); val sent = mutableListOf<Move>(); t.link = { sent += it }
        val (a) = t.land(t20); assertEquals(listOf<Move>(Move.Throw(t20)), sent); assertEquals(0, t.match!!.ev.size)
        t.set(t.match!!.copy(ev = listOf(org.opendarts.engine.Ev(t20)))) // the host answers
        t.seen(listOf(Event.Moved(a, s20))); t.next()
        assertEquals(listOf(Move.Fix(0, s20), Move.Next), sent.drop(1))
    }
}
