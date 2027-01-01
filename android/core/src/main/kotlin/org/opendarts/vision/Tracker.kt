package org.opendarts.vision

import org.opendarts.engine.Dart
import org.opendarts.engine.R
import org.opendarts.engine.hit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Turns a stream of camera frames into "a dart landed here" and "the darts were taken out".

/** A dart the tracker knows about. */
class Seen(val id: Int, t: Tip, move: Int) {
    var x = t.x; var y = t.y; var ax = t.ax; var ay = t.ay; val conf = t.conf; var hidden = t.hidden
    var n = 1; var missed = 0; var told = false
    /** Stretch of movement in which it first showed up, and the last one after which it was still there. */
    val born = move; var seen = move
    /** When it went missing. */
    var since = 0.0
    /** It dropped out of the board. Kept for a while in case it was only hard to see. */
    var fell = false
    /** It is behind a newer dart. */
    var under = false
    val dart get() = hit(x, y)
}

sealed interface Event {
    data class Landed(val id: Int, val dart: Dart, val conf: Double) : Event
    data class Moved(val id: Int, val dart: Dart) : Event
    /** The dart dropped out by itself, so it no longer counts. */
    data class Fell(val id: Int, val dart: Dart) : Event
    /** It was there after all. */
    data class Back(val id: Int, val dart: Dart) : Event
    data object Cleared : Event
    /** Someone was at the board and there is nothing in it: every dart of this turn missed. */
    data object Visit : Event
    data object Lost : Event
    data object BoardFound : Event
}

enum class Status { OFF, SEARCHING, MOVING, WATCHING, FULL }
class Step(val status: Status, val events: List<Event>, val looked: Boolean, val tips: List<Tip>)

private const val TW = 96
private const val TH = 96
/** More than this share of the board has to change before it counts as movement, and before it is worth a look. */
private const val MOVE = .004
private const val STIR = .0015
/** A dart landing or dropping changes a small part of the picture for a moment. A hand changes a lot, for longer. */
private const val BRIEF = 650
private const val SMALL = .03
private const val VISIT = 1500
/** While the picture keeps changing a little, because the board or the phone wobbles, look this often: just after a throw, and later on. */
private const val SHAKY = 450
private const val SHAKY_LATER = 1200
/** How long a dart has to be gone before it counts as fallen: after a brief flicker, and when a hand may be involved. */
private const val GONE = 1500
private const val GONE_HAND = 6000
/** ... and when a hand took at least two of them and left something behind. */
private const val GONE_MOST = 3000
/** Nobody walks back, throws three darts and comes to fetch them faster than this. */
private const val TURN = 10000
/** A dart changes less of the board than this, a hand in front of it usually more. */
private const val COVER = .06
/** From here on a sighting is trusted without knowing where the picture changed. */
private const val SURE = .35

/** How close a spot is to the nearest scoring wire, in mm. */
fun wireGap(x: Double, y: Double): Double {
    val r = hypot(x, y)
    val g = doubleArrayOf(R.BULL, R.OUTER, R.T0, R.T1, R.D0, R.D1).minOf { abs(r - it) }
    if (r <= R.OUTER || r >= R.D1) return g
    val w = 2 * PI / 20; val a = ((atan2(x, y) + w / 2) % w + w) % w
    return min(g, r * sin(min(a, w - a)))
}

class Tracker(private val eyes: Eyes) {
    /** A stretch of movement in front of the board. [peak] is the largest share of the board that changed at once. */
    private class Motion(val id: Int, val from: Double, var to: Double, var peak: Double, val armed: Boolean, var spent: Boolean)

    var h: M3? = null; private set
    var darts = listOf<Seen>(); private set
    /** Darts still expected this turn. New ones are ignored once it reaches 0, until the board is cleared. */
    var room = 3
    /** False when the numbers could not be read and only the way the board hangs says where the 20 is. */
    var read = true
    /** Which way is up in the picture according to gravity, when the phone knows. */
    var level: Up? = null
    /** Extra opinion from a second camera, refreshed from outside. */
    var merge: ((List<Tip>) -> List<Tip>)? = null

    private var prev: ByteArray? = null
    private var prevAt = 0.0
    private var mask: BooleanArray? = null
    private var still = 0
    private var dirty = true
    private var empty = 0
    private var bad = 0
    /** How well the wires usually fit, from 0 to 1. */
    private var fit = 0.0
    private var lastLook = -1e9
    private var id = 1
    private var now = 0.0
    private var turnAt = 0.0
    private var blank = 0
    /** When the picture last changed clearly, even if only because it wobbled, and when it last changed at all. */
    private var shook = -1e9
    private var stir = -1e9
    private var stirred = false
    /** The last stretch of movement that was more than a dart landing or dropping. */
    private var hand = 0
    /** The board without the darts of this turn. Only what differs from it can be a dart. */
    private var base: ByteArray? = null
    private var view: ByteArray? = null
    /** The board as it was before the last movement, and the newest view with the movement it came after. */
    private var before: ByteArray? = null
    private var last: Pair<ByteArray, Int>? = null
    /** Darts from this number on landed after [before]. */
    private var mark = 1
    /** A dart was called, and the board with it has not been looked at in peace yet. */
    private var fresh = false
    private var move = Motion(0, -1e9, -1e9, 0.0, armed = false, spent = true)
    /** Where the 20 was last seen, so a knocked phone finds the same rotation again. */
    private var up: Up? = null

    fun lock(h: M3, sure: Boolean = false) {
        this.h = h
        val c = at(h, 0.0, 0.0); val t = at(h, 0.0, 100.0); val n = hypot(t.x - c.x, t.y - c.y)
        up = Up((t.x - c.x) / n, (t.y - c.y) / n, sure || up?.sure == true, up?.turned == true)
        base = null; before = null; last = null
        mask = null
        dirty = true
        bad = 0
        fit = 0.0
    }

    /** The camera zoomed: everything in the picture moved by [m], and the board with it. */
    fun shift(m: M3) { val was = fit; lock(mul(m, h ?: return)); fit = was }

    /** Start over from nothing, including which way up the board is. */
    fun forget() { h = null; up = null; reset() }

    /** Forget all darts, for example after an undo or a manual "next". */
    fun reset(keepDarts: Boolean = false) {
        darts = if (keepDarts) darts.filter { !it.fell } else emptyList()
        turnAt = now; move.spent = true
        blank = 0
        empty = 0
        dirty = true
    }

    /** Only movement on or near the board matters, not people walking behind it. */
    private fun area(f: Frame) {
        val hh = h
        if (mask != null || hh == null) return
        val hi = inv(hh)
        mask = BooleanArray(TW * TH) { i ->
            val px = (i % TW + .5) * f.w / TW; val py = (i / TW + .5) * f.h / TH; val (a, b) = at(hi, px, py)
            hi[6] * px + hi[7] * py + hi[8] > 0 && a * a + b * b < 235 * 235
        }
    }

    /**
     * How much of the board changed since the last picture. The first number counts every change. A dart that hits makes the board and
     * often the phone wobble for seconds, and along every edge that looks like a change. So the second number leaves out what the spots
     * right next to it can explain: moving by less than one cell only mixes neighbours.
     */
    private fun motion(f: Frame): Pair<Double, Double> {
        val t = eyes.thumb(TW, TH); val p = prev
        // pictures can come quickly, but always compare with one that is a moment old, or slow movement would go unnoticed
        if (p == null || now - prevAt >= 100) { prev = t; prevAt = now }
        if (p == null) return 1.0 to 1.0
        area(f)
        // take out changes in overall brightness, which cheap cameras make all the time
        val k = mask; val bins = IntArray(511); var n = 0
        for (i in t.indices) if (k == null || k[i]) { bins[(t[i].toInt() and 255) - (p[i].toInt() and 255) + 255]++; n++ }
        var mid = -255; var s = bins[0]
        while (2 * s < n) { mid++; s += bins[mid + 255] }
        /** How far a value is from everything around the same place in the other picture. */
        fun beyond(v: Int, q: ByteArray, i: Int): Double {
            val x = i % TW; val y = i / TW; var lo = 255; var hi = 0
            for (b in max(0, y - 1)..min(TH - 1, y + 1)) for (a in max(0, x - 1)..min(TW - 1, x + 1)) { val u = q[b * TW + a].toInt() and 255; if (u < lo) lo = u; if (u > hi) hi = u }
            return max(lo - v, v - hi) - .3 * (hi - lo)
        }
        var any = 0; var real = 0
        for (i in t.indices) {
            if (k != null && !k[i]) continue
            val a = t[i].toInt() and 255; val b = p[i].toInt() and 255
            if (abs(a - b - mid) <= 9) continue
            any++
            if (beyond(a - mid, p, i) > 9 || beyond(b + mid, t, i) > 9) real++
        }
        return any.toDouble() / max(1, n) to real.toDouble() / max(1, n)
    }

    /** True while something is going on, so the next picture should come quickly. The rest of the time a few pictures a second do, which saves the battery. */
    val soon get() = h != null && (now - move.to < 3000 || darts.any { !it.told })

    private val brief get() = move.to - move.from <= BRIEF && move.peak <= SMALL

    /** One frame. [now] is a clock in milliseconds. */
    fun push(f: Frame, now: Double): Step {
        this.now = now
        eyes.setFrame(f)
        val events = mutableListOf<Event>()
        if (h == null) {
            val q = eyes.locate(up ?: level) ?: return Step(Status.SEARCHING, events, false, emptyList())
            read = q.read
            lock(q.h)
            events += Event.BoardFound
        }
        val (any, m) = motion(f); val jolt = any > MOVE && now - shook > 500
        if (any > MOVE) shook = now
        if (any > STIR) { if (now - stir > 500) dirty = true; stirred = true; stir = now }
        if (m > MOVE || jolt) {
            still = 0
            dirty = true
            blank = 0
            val v = move
            if (now - v.to > 500) move = Motion(v.id + 1, now, now, m, now - turnAt > TURN && now - v.to > VISIT, false)
            else { v.to = now; v.peak = max(v.peak, m) }
            return Step(Status.MOVING, events, false, emptyList())
        }
        still++
        fun done(looked: Boolean, tips: List<Tip> = emptyList()) = Step(if (room <= 0) Status.FULL else Status.WATCHING, events, looked, tips)
        val unsure = darts.any { !it.told || (it.n < 3 && it.missed == 0) } || empty > 0 || blank == 1 || bad > 0 ||
            (now - lastLook > 450 && darts.any { it.missed > 0 && !it.fell && !it.under })
        val shaky = stirred && now - lastLook > if (now - move.to < 5000) SHAKY else SHAKY_LATER
        // look when something changed, while unsure, and now and then in case a change was too small to notice
        if ((if (brief) now - move.to < 90 else still < 2 || now - move.to < 250) || !(dirty || unsure || shaky || now - lastLook > 2500)) return done(false)
        lastLook = now
        dirty = false; stirred = false
        val q = eyes.look(h!!, FAINT)
        val gone = q.agree < .25
        if (gone || q.agree < .75 * fit) {
            // The board is covered, or the phone was knocked. Rings look alike, so wires that fit much worse than before can be the wrong ones.
            if (++bad >= 4) {
                bad = 0
                val again = eyes.locate(up ?: level)
                dirty = true
                if (again != null && (gone || again.agree > q.agree + .1)) lock(again.h)
                else if (gone) { h = null; events += Event.Lost }
                else fit = q.agree // it is where we thought, only harder to see now
            }
            return done(true)
        }
        bad = 0
        fit = max(fit, q.agree)
        up = up?.copy(turned = q.turned)
        if (q.moved > .6) { h = q.h; mask = null }
        view = q.view
        q.view?.let { v -> last?.let { if (it.second != move.id) { before = it.first; mark = id } }; last = v to move.id }
        val own = sift(q.tips); val tips = merge?.invoke(own) ?: own
        take(tips, events)
        return done(true, tips)
    }

    /** Leaves out things that look like a dart but were there before anyone threw. */
    private fun sift(tips: List<Tip>): List<Tip> {
        val v = view ?: return tips; val b = base
        if (b == null) {
            // just started, or the camera moved: only clear darts count until the board has been seen empty
            val t = if (darts.isNotEmpty()) tips else tips.filter { it.conf >= .5 && !it.hidden }
            if (t.isEmpty() && darts.isEmpty()) { base = v; settle() }
            return t
        }
        val c = Change(v, b)
        val t = if (c.usual > 15) tips // the light changed too much to tell
        else tips.filter { q -> darts.any { hypot(it.x - q.x, it.y - q.y) < 9 } || max(c.at(q.x, q.y), c.body(q)) >= if (q.hidden || q.conf < .45) max(12.0, 2.6 * c.usual) else max(8.0, 2 * c.usual) }
        if (t.isEmpty() && darts.isEmpty() && !c.any()) base = v // keep up with slow changes of the light
        return t
    }

    /** Everything on the board is known. Only what changes from here on can be a dart, even if it lands without a visible movement. */
    private fun settle() {
        val v = view ?: return
        before = v; mark = id; fresh = false
        move = Motion(move.id + 1, move.to, move.to, 0.0, move.armed, move.spent)
        last = v to move.id
    }

    /** The board is as good as empty. */
    private fun clear(events: MutableList<Event>) { darts = emptyList(); empty = 0; turnAt = now; move.spent = true; base = view; settle(); events += Event.Cleared }

    /** Match what we see now with what we already know. */
    private fun take(tips: List<Tip>, events: MutableList<Event>) {
        if (!brief) hand = move.id
        class Match(val d: Seen, val t: Int, val r: Double)
        val pairs = darts.filter { !it.fell }.flatMap { d ->
            tips.mapIndexedNotNull { i, t ->
                // Once a dart's position has settled it does not wander. A tip that turns up a little further away
                // after a throw is a new dart, probably hiding the old one.
                val r = hypot(d.x - t.x, d.y - t.y); val settled = d.told && d.n >= 3 && !d.hidden && !t.hidden
                if (r < (if (settled) 4 else 9)) Match(d, i, r) else null
            }
        }.sortedBy { it.r }
        val dd = HashSet<Seen>(); val tt = HashSet<Int>()
        for (p in pairs) {
            val d = p.d; val t = tips[p.t]
            if (d in dd || p.t in tt) continue
            dd += d; tt += p.t
            val before = d.dart; val w = t.conf * if (t.hidden) .3 else 1.0; val k = w / (min(d.n, 5) * d.conf + w)
            // a hidden guess never overrides a dart we saw properly
            if (!t.hidden || d.hidden) { d.x += (t.x - d.x) * k; d.y += (t.y - d.y) * k; d.hidden = d.hidden && t.hidden }
            d.n++
            d.missed = 0
            d.under = false
            d.seen = move.id
            if (t.ax != 0.0 || t.ay != 0.0) { d.ax = t.ax; d.ay = t.ay }
            val after = d.dart
            if (d.told && (after.s != before.s || after.m != before.m)) events += Event.Moved(d.id, after)
        }
        // something exactly where a dart "fell" means it never did
        for (d in darts) {
            if (!d.fell) continue
            val i = tips.indices.firstOrNull { it !in tt && hypot(d.x - tips[it].x, d.y - tips[it].y) < if (d.seen == move.id) 6 else 3 } ?: continue
            tt += i; dd += d
            d.fell = false; d.missed = 0; d.seen = move.id
            events += Event.Back(d.id, d.dart)
        }
        for (d in darts) if (d !in dd && d.missed++ == 0) d.since = now
        // sightings that never got confirmed were noise
        darts = darts.filter { it.told || it.missed < 2 }

        val here = darts.filter { it.told && !it.fell }
        if (tips.isEmpty() && here.isNotEmpty() && !(here.size == 1 && brief)) {
            if (++empty >= 2) clear(events)
            return
        }
        empty = 0
        if (tips.isEmpty() && here.isEmpty() && room > 0 && move.armed && !move.spent && move.peak >= SMALL && move.to - move.from >= VISIT && ++blank >= 2) {
            move.spent = true
            blank = 0
            base = view
            events += Event.Visit
        }
        if (room > 0) for (t in likely(tips.filterIndexed { i, _ -> i !in tt })) if (darts.count { !it.told } < room) darts = darts + Seen(id++, t, move.id)
        for (d in here) if (d.missed > 0) hide(d)
        // Someone took most of the darts out. What is left has been forgotten, or was never a dart.
        val gone = here.filter { it.missed >= 3 && !it.under && it.seen < hand }
        if (view != null && gone.isNotEmpty() && gone.size * 2 >= here.size && gone.all { now - it.since >= if (gone.size > 1) GONE_MOST else GONE_HAND }) return clear(events)
        for (d in here) if (d.missed > 0) missing(d, events)
        // announce the ones we are sure about: clear sightings straight away, close calls after a few more looks
        for (d in darts) {
            if (d.told || d.missed > 0 || room <= 0) continue
            val need = if (d.hidden) 4 else (if (d.conf > .7) 1 else if (d.conf > SURE) 2 else 3) + if (wireGap(d.x, d.y) < 2.5) 2 else 0
            if (d.n < need) continue
            d.told = true
            room--
            fresh = true
            events += Event.Landed(d.id, d.dart, d.conf)
        }
        if (fresh && darts.all { it.told && it.missed == 0 && (it.n >= 3 || it.fell) }) settle()
    }

    /**
     * Which new sightings are darts? One dart lands at a time, and it can only be where the picture has just changed. So the
     * best sighting there is believed even when it is faint, and anything else has to be clear.
     */
    private fun likely(fresh: List<Tip>): List<Tip> {
        val v = view; val b = before
        if (v == null || b == null) return fresh.filter { it.hidden || it.conf >= SURE }
        val c = Change(v, b); val hand = !brief
        // while someone is taking darts out nothing new lands, and a hand can look like a dart
        if (hand && (c.share() > COVER || darts.any { it.told && !it.fell && it.missed > 0 && !it.under })) return emptyList()
        val lim = max(12.0, 2.5 * c.usual)
        class Guess(val t: Tip) { val inside = hypot(t.x, t.y) < R.D1 + 3; val k = c.at(t.x, t.y) / lim; val s = t.conf * (if (inside) 1.0 else .5) * min(1.0, k / 1.5) }
        val all = fresh.map(::Guess).sortedByDescending { it.s }; val best = all.firstOrNull()
        // a faint one that has not been called yet makes way for a clearly better one
        if (best != null && best.k >= 1) darts = darts.filter { it.told || it.id < mark || it.conf >= .5 || best.s < 1.5 * it.conf }
        var n = darts.count { it.id >= mark }
        val sure = all.filter { g ->
            // nothing changed here, so it has to be very clear; next to the board are more things that look like darts
            val need = if (g.k < 1) (if (g.inside) .8 else 2.0) else if (n > 0) .5 else if (!g.inside) .3 else if (g.k < 1.5) .2 else 0.0
            (g.t.conf >= max(need, if (hand) SURE else 0.0)).also { if (it) n++ }
        }
        // no tip where something changed, but maybe one that hardly shows, with a new barrel behind it
        val faint = if (n > 0 || hand) null else all.filter { it.inside && it.t.conf >= .2 && c.body(it.t) >= 1.5 * lim }.maxByOrNull { it.t.conf }
        return (sure + listOfNotNull(faint)).map { it.t }
    }

    /** Is a dart we can't see behind a newer one? */
    private fun hide(d: Seen) {
        d.under = darts.any { q ->
            if (q === d || q.fell || q.missed > 0 || q.born <= d.seen) return@any false
            val k = ((d.x - q.x) * q.ax + (d.y - q.y) * q.ay).coerceIn(0.0, 130.0) // closest point along its body
            hypot(d.x - q.x - k * q.ax, d.y - q.y - k * q.ay) < 24
        }
    }

    /** A dart we knew is not visible, and nothing is in front of it: it dropped out. */
    private fun missing(d: Seen, events: MutableList<Event>) {
        if (d.under || d.missed < 3 || now - d.since < (if (d.seen >= hand && d.seen != move.id) GONE else GONE_HAND)) return
        d.fell = true
        events += Event.Fell(d.id, d.dart)
    }
}
