/** Turns a stream of camera frames into "a dart landed here" and "the darts were taken out". */
import { type Dart, R, SECTORS, hit } from '../engine/board';
import { Change } from './change';
import { FAINT, type Frame, type Look, type Tip, type Up } from './detect';
import { type M3, at, inv } from './geom';

/** The parts of Detector the tracker needs, so tests can stand in for it. */
export interface Eyes {
  setFrame(f: Frame): void;
  thumb(w: number, h: number): Uint8Array;
  look(H: M3, thresh?: number): Look;
  locate(up?: Up): { H: M3; margin: number; read?: boolean; agree: number } | null;
}

export interface Seen {
  id: number; x: number; y: number; ax: number; ay: number; conf: number; n: number; missed: number; told: boolean; hidden: boolean;
  /** Stretch of movement in which it first showed up, and the last one after which it was still there. */
  born: number; seen: number;
  /** When it went missing. */
  since: number;
  /** It dropped out of the board. Kept for a while in case it was only hard to see. */
  fell?: boolean;
  /** It is behind a newer dart. */
  under?: boolean;
}

/** A stretch of movement in front of the board. `peak` is the largest share of the board that changed at once. */
interface Motion { id: number; from: number; to: number; peak: number; armed: boolean; spent: boolean }

export type Event =
  | { t: 'dart'; id: number; dart: Dart; conf: number }
  | { t: 'moved'; id: number; dart: Dart }
  /** The dart dropped out by itself, so it no longer counts. */
  | { t: 'fell'; id: number; dart: Dart }
  /** It was there after all. */
  | { t: 'back'; id: number; dart: Dart }
  | { t: 'cleared' }
  /** Someone was at the board and there is nothing in it: every dart of this turn missed. */
  | { t: 'visit' }
  | { t: 'lost' }
  | { t: 'found' };

export type Status = 'searching' | 'moving' | 'watching' | 'full';

export interface Step { status: Status; events: Event[]; looked: boolean; tips: Tip[] }

const TW = 96, TH = 96;
/** More than this share of the board has to change before it counts as movement, and before it is worth a look. */
const MOVE = 0.004, STIR = 0.0015;
/** A dart landing or dropping changes a small part of the picture for a moment. A hand changes a lot, for longer. */
const BRIEF = 650, SMALL = 0.03, VISIT = 1500;
/** While the picture keeps changing a little, because the board or the phone wobbles, look this often: just after a throw, and later on. */
const SHAKY = 450, SHAKY_LATER = 1200;
/** How long a dart has to be gone before it counts as fallen: after a brief flicker, and when a hand may be involved. */
const GONE = 1500, GONE_HAND = 6000;
/** ... and when a hand took at least two of them and left something behind. */
const GONE_MOST = 3000;
/** Nobody walks back, throws three darts and comes to fetch them faster than this. */
const TURN = 10000;
/** A dart changes less of the board than this, a hand in front of it usually more. */
const COVER = 0.06;
/** From here on a sighting is trusted without knowing where the picture changed. */
const SURE = 0.35;

/** How close a spot is to the nearest scoring wire, in mm. */
export function wireGap(x: number, y: number): number {
  const r = Math.hypot(x, y);
  let g = Math.min(...[R.bull, R.outer, R.t0, R.t1, R.d0, R.d1].map((q) => Math.abs(r - q)));
  if (r > R.outer && r < R.d1) {
    const w = (2 * Math.PI) / SECTORS.length, a = (((Math.atan2(x, y) + w / 2) % w) + w) % w;
    g = Math.min(g, r * Math.sin(Math.min(a, w - a)));
  }
  return g;
}

export class Tracker {
  H: M3 | null = null;
  darts: Seen[] = [];
  /** Darts still expected this turn. New ones are ignored once it reaches 0, until the board is cleared. */
  room = 3;
  private prev: Uint8Array | null = null;
  private prevAt = 0;
  private mask: Uint8Array | null = null;
  private still = 0;
  private dirty = true;
  private empty = 0;
  private bad = 0;
  /** How well the wires usually fit, from 0 to 1. */
  private fit = 0;
  private lastLook = -1e9;
  private id = 1;
  private now = 0;
  private turnAt = 0;
  private blank = 0;
  /** When the picture last changed clearly, even if only because it wobbled, and when it last changed at all. */
  private shook = -1e9;
  private stir = -1e9;
  private stirred = false;
  /** The last stretch of movement that was more than a dart landing or dropping. */
  private hand = 0;
  /** The board without the darts of this turn. Only what differs from it can be a dart. */
  private base: Uint8Array | null = null;
  private view: Uint8Array | undefined;
  /** The board as it was before the last movement, and the newest view with the movement it came after. */
  private before: Uint8Array | null = null;
  private last: { v: Uint8Array; move: number } | null = null;
  /** Darts from this number on landed after `before`. */
  private mark = 1;
  /** A dart was called, and the board with it has not been looked at in peace yet. */
  private fresh = false;
  private move: Motion = { id: 0, from: -1e9, to: -1e9, peak: 0, armed: false, spent: true };
  /** Extra opinion from a second camera, refreshed from outside. */
  merge: ((tips: Tip[]) => Tip[]) | null = null;

  constructor(private eyes: Eyes) {}

  /** Where the 20 was last seen, so a knocked phone finds the same rotation again. */
  private up: Up | undefined;
  /** False when the numbers could not be read and only the way the board hangs says where the 20 is. */
  read = true;

  lock(H: M3, sure = false) {
    this.H = H;
    const c = at(H, 0, 0), t = at(H, 0, 100), n = Math.hypot(t[0] - c[0], t[1] - c[1]);
    this.base = this.before = this.last = null;
    this.up = { x: (t[0] - c[0]) / n, y: (t[1] - c[1]) / n, sure: sure || !!this.up?.sure, turned: this.up?.turned };
    this.mask = null;
    this.dirty = true;
    this.bad = this.fit = 0;
  }

  /** Start over from nothing, including which way up the board is. */
  forget() { this.H = null; this.up = undefined; this.reset(); }

  /** Forget all darts, for example after an undo or a manual "next". */
  reset(keepDarts = false) {
    this.darts = keepDarts ? this.darts.filter((d) => !d.fell) : [];
    this.turnAt = this.now; this.move.spent = true;
    this.blank = 0;
    this.empty = 0;
    this.dirty = true;
  }

  /** Only movement on or near the board matters, not people walking behind it. */
  private area(f: Frame) {
    if (this.mask || !this.H) return;
    const Hi = inv(this.H), m = new Uint8Array(TW * TH);
    for (let y = 0; y < TH; y++) for (let x = 0; x < TW; x++) {
      const px = ((x + 0.5) * f.w) / TW, py = ((y + 0.5) * f.h) / TH, w = Hi[6] * px + Hi[7] * py + Hi[8], [a, b] = at(Hi, px, py);
      m[y * TW + x] = w > 0 && a * a + b * b < 235 * 235 ? 1 : 0;
    }
    this.mask = m;
  }

  /**
   * How much of the board changed since the last picture. `any` counts every change. A dart that hits makes the board and often
   * the phone wobble for seconds, and along every edge that looks like a change. So `real` leaves out what the spots right
   * next to it can explain: moving by less than one cell only mixes neighbours.
   */
  private motion(f: Frame): { any: number; real: number } {
    const t = this.eyes.thumb(TW, TH), p = this.prev;
    // pictures can come quickly, but always compare with one that is a moment old, or slow movement would go unnoticed
    if (!p || this.now - this.prevAt >= 100) { this.prev = t; this.prevAt = this.now; }
    if (!p) return { any: 1, real: 1 };
    this.area(f);
    // take out changes in overall brightness, which cheap cameras make all the time
    const bins = new Int32Array(511);
    let n = 0, mid = -255, any = 0, real = 0;
    for (let i = 0; i < t.length; i++) if (!this.mask || this.mask[i]) { bins[t[i] - p[i] + 255]++; n++; }
    for (let s = bins[0]; 2 * s < n; s += bins[mid + 255]) mid++;
    /** How far a value is from everything around the same place in the other picture. */
    const beyond = (v: number, q: Uint8Array, i: number) => {
      const x = i % TW, y = (i - x) / TW;
      let lo = 255, hi = 0;
      for (let b = y && y - 1; b <= y + 1 && b < TH; b++) for (let a = x && x - 1; a <= x + 1 && a < TW; a++) { const u = q[b * TW + a]; if (u < lo) lo = u; if (u > hi) hi = u; }
      return Math.max(lo - v, v - hi) - 0.3 * (hi - lo);
    };
    for (let i = 0; i < t.length; i++) if (!this.mask || this.mask[i]) if (Math.abs(t[i] - p[i] - mid) > 9) {
      any++;
      if (beyond(t[i] - mid, p, i) > 9 || beyond(p[i] + mid, t, i) > 9) real++;
    }
    return { any: any / Math.max(1, n), real: real / Math.max(1, n) };
  }

  /** True while something is going on, so the next picture should come quickly. The rest of the time a few pictures a second do, which saves the battery. */
  get soon() { return !!this.H && (this.now - this.move.to < 3000 || this.darts.some((d) => !d.told)); }

  private brief() { return this.move.to - this.move.from <= BRIEF && this.move.peak <= SMALL; }

  push(f: Frame, now: number): Step {
    this.now = now;
    this.eyes.setFrame(f);
    const events: Event[] = [];
    const done = (status: Status, looked = false, tips: Tip[] = []): Step => ({ status, events, looked, tips });
    if (!this.H) {
      const q = this.eyes.locate(this.up);
      if (!q) return done('searching');
      this.read = q.read ?? true;
      this.lock(q.H);
      events.push({ t: 'found' });
    }
    const { any, real: m } = this.motion(f), jolt = any > MOVE && now - this.shook > 500;
    if (any > MOVE) this.shook = now;
    if (any > STIR) { if (now - this.stir > 500) this.dirty = true; this.stirred = true; this.stir = now; }
    if (m > MOVE || jolt) {
      this.still = 0;
      this.dirty = true;
      this.blank = 0;
      const v = this.move;
      if (now - v.to > 500) this.move = { id: v.id + 1, from: now, to: now, peak: m, armed: now - this.turnAt > TURN && now - v.to > VISIT, spent: false };
      else { v.to = now; v.peak = Math.max(v.peak, m); }
      return done('moving');
    }
    this.still++;
    const status = (): Status => (this.room <= 0 ? 'full' : 'watching');
    const unsure = this.darts.some((d) => !d.told || (d.n < 3 && !d.missed)) || this.empty > 0 || this.blank === 1 || this.bad > 0
      || (now - this.lastLook > 450 && this.darts.some((d) => d.missed && !d.fell && !d.under));
    const shaky = this.stirred && now - this.lastLook > (now - this.move.to < 5000 ? SHAKY : SHAKY_LATER);
    // look when something changed, while unsure, and now and then in case a change was too small to notice
    if ((this.brief() ? now - this.move.to < 90 : this.still < 2 || now - this.move.to < 250) || !(this.dirty || unsure || shaky || now - this.lastLook > 2500)) return done(status());
    this.lastLook = now;
    this.dirty = this.stirred = false;
    const q = this.eyes.look(this.H!, FAINT);
    const gone = q.agree < 0.25;
    if (gone || q.agree < 0.75 * this.fit) {
      // The board is covered, or the phone was knocked. Rings look alike, so wires that fit much worse than before can be the wrong ones.
      if (++this.bad >= 4) {
        this.bad = 0;
        const again = this.eyes.locate(this.up);
        this.dirty = true;
        if (again && (gone || again.agree > q.agree + 0.1)) this.lock(again.H);
        else if (gone) { this.H = null; events.push({ t: 'lost' }); }
        else this.fit = q.agree; // it is where we thought, only harder to see now
      }
      return done(status(), true);
    }
    this.bad = 0;
    this.fit = Math.max(this.fit, q.agree);
    if (this.up) this.up.turned = q.turned;
    if (q.moved > 0.6) { this.H = q.H; this.mask = null; }
    this.view = q.view;
    if (q.view) {
      if (this.last && this.last.move !== this.move.id) { this.before = this.last.v; this.mark = this.id; }
      this.last = { v: q.view, move: this.move.id };
    }
    const own = this.sift(q.tips), tips = this.merge ? this.merge(own) : own;
    this.take(tips, events);
    return done(status(), true, tips);
  }

  /** Leaves out things that look like a dart but were there before anyone threw. */
  private sift(tips: Tip[]): Tip[] {
    const v = this.view;
    if (!v) return tips;
    if (!this.base) {
      // just started, or the camera moved: only clear darts count until the board has been seen empty
      const t = this.darts.length ? tips : tips.filter((q) => q.conf >= 0.5 && !q.hidden);
      if (!t.length && !this.darts.length) { this.base = v; this.settle(); }
      return t;
    }
    const c = new Change(v, this.base);
    const t = c.usual > 15 ? tips // the light changed too much to tell
      : tips.filter((q) => this.darts.some((d) => Math.hypot(d.x - q.x, d.y - q.y) < 9) || Math.max(c.at(q.x, q.y), c.body(q)) >= (q.hidden || q.conf < 0.45 ? Math.max(12, 2.6 * c.usual) : Math.max(8, 2 * c.usual)));
    if (!t.length && !this.darts.length && !c.any()) this.base = v; // keep up with slow changes of the light
    return t;
  }

  /** Everything on the board is known. Only what changes from here on can be a dart, even if it lands without a visible movement. */
  private settle() {
    if (!this.view) return;
    this.before = this.view; this.mark = this.id; this.fresh = false;
    this.move = { ...this.move, id: this.move.id + 1, from: this.move.to, peak: 0 };
    this.last = { v: this.view, move: this.move.id };
  }

  /** The board is as good as empty. */
  private clear(events: Event[]) {
    this.darts = []; this.empty = 0; this.turnAt = this.now; this.move.spent = true; this.base = this.view ?? null;
    this.settle();
    events.push({ t: 'cleared' });
  }

  /** Match what we see now with what we already know. */
  private take(tips: Tip[], events: Event[]) {
    if (!this.brief()) this.hand = this.move.id;
    const pairs: { d: Seen; t: Tip; r: number }[] = [];
    for (const d of this.darts) for (const t of tips) {
      if (d.fell) continue;
      // Once a dart's position has settled it does not wander. A tip that turns up a little further away
      // after a throw is a new dart, probably hiding the old one.
      const r = Math.hypot(d.x - t.x, d.y - t.y), settled = d.told && d.n >= 3 && !d.hidden && !t.hidden;
      if (r < (settled ? 4 : 9)) pairs.push({ d, t, r });
    }
    pairs.sort((a, b) => a.r - b.r);
    const dd = new Set<Seen>(), tt = new Set<Tip>();
    for (const { d, t } of pairs) {
      if (dd.has(d) || tt.has(t)) continue;
      dd.add(d); tt.add(t);
      const before = hit(d.x, d.y), w = t.conf * (t.hidden ? 0.3 : 1), k = w / (Math.min(d.n, 5) * d.conf + w);
      // a hidden guess never overrides a dart we saw properly
      if (!t.hidden || d.hidden) { d.x += (t.x - d.x) * k; d.y += (t.y - d.y) * k; d.hidden = d.hidden && !!t.hidden; }
      d.n++;
      d.missed = 0;
      d.under = false;
      d.seen = this.move.id;
      if (t.ax || t.ay) { d.ax = t.ax; d.ay = t.ay; }
      const after = hit(d.x, d.y);
      if (d.told && (after.s !== before.s || after.m !== before.m)) events.push({ t: 'moved', id: d.id, dart: after });
    }
    // something exactly where a dart "fell" means it never did
    for (const d of this.darts) {
      if (!d.fell) continue;
      const t = tips.find((q) => !tt.has(q) && Math.hypot(d.x - q.x, d.y - q.y) < (d.seen === this.move.id ? 6 : 3));
      if (!t) continue;
      tt.add(t); dd.add(d);
      d.fell = false; d.missed = 0; d.seen = this.move.id;
      events.push({ t: 'back', id: d.id, dart: hit(d.x, d.y) });
    }
    const fresh = tips.filter((t) => !tt.has(t));
    for (const d of this.darts) if (!dd.has(d) && !d.missed++) d.since = this.now;
    // sightings that never got confirmed were noise
    this.darts = this.darts.filter((d) => d.told || d.missed < 2);

    const up = this.darts.filter((d) => d.told && !d.fell);
    if (!tips.length && up.length && !(up.length === 1 && this.brief())) {
      if (++this.empty >= 2) this.clear(events);
      return;
    }
    this.empty = 0;
    if (!tips.length && !up.length && this.room > 0 && this.move.armed && !this.move.spent && this.move.peak >= SMALL && this.move.to - this.move.from >= VISIT && ++this.blank >= 2) {
      this.move.spent = true;
      this.blank = 0;
      this.base = this.view ?? null;
      events.push({ t: 'visit' });
    }
    if (this.room > 0) for (const t of this.likely(fresh)) if (this.darts.filter((d) => !d.told).length < this.room) this.darts.push({ id: this.id++, x: t.x, y: t.y, ax: t.ax, ay: t.ay, conf: t.conf, n: 1, missed: 0, told: false, hidden: !!t.hidden, born: this.move.id, seen: this.move.id, since: 0 });
    for (const d of up) if (d.missed) this.hide(d);
    // Someone took most of the darts out. What is left has been forgotten, or was never a dart.
    const gone = up.filter((d) => d.missed >= 3 && !d.under && d.seen < this.hand);
    if (this.view && gone.length * 2 >= up.length && gone.length && gone.every((d) => this.now - d.since >= (gone.length > 1 ? GONE_MOST : GONE_HAND))) return this.clear(events);
    for (const d of up) if (d.missed) this.missing(d, events);
    // announce the ones we are sure about: clear sightings straight away, close calls after a few more looks
    for (const d of this.darts) {
      if (d.told || d.missed || this.room <= 0) continue;
      const need = d.hidden ? 4 : (d.conf > 0.7 ? 1 : d.conf > SURE ? 2 : 3) + (wireGap(d.x, d.y) < 2.5 ? 2 : 0);
      if (d.n < need) continue;
      d.told = true;
      this.room--;
      this.fresh = true;
      events.push({ t: 'dart', id: d.id, dart: hit(d.x, d.y), conf: d.conf });
    }
    if (this.fresh && this.darts.every((d) => d.told && !d.missed && (d.n >= 3 || d.fell))) this.settle();
  }

  /**
   * Which new sightings are darts? One dart lands at a time, and it can only be where the picture has just changed. So the
   * best sighting there is believed even when it is faint, and anything else has to be clear.
   */
  private likely(fresh: Tip[]): Tip[] {
    const c = this.before && this.view ? new Change(this.view, this.before) : null;
    if (!c) return fresh.filter((t) => t.hidden || t.conf >= SURE);
    const hand = !this.brief();
    // while someone is taking darts out nothing new lands, and a hand can look like a dart
    if (hand && (c.share() > COVER || this.darts.some((d) => d.told && !d.fell && d.missed && !d.under))) return [];
    const lim = Math.max(12, 2.5 * c.usual);
    const all = fresh.map((t) => { const inside = Math.hypot(t.x, t.y) < R.d1 + 3, k = c.at(t.x, t.y) / lim; return { t, inside, k, s: t.conf * (inside ? 1 : 0.5) * Math.min(1, k / 1.5) }; }).sort((a, b) => b.s - a.s);
    // a faint one that has not been called yet makes way for a clearly better one
    if (all.length && all[0].k >= 1) this.darts = this.darts.filter((d) => d.told || d.id < this.mark || d.conf >= 0.5 || all[0].s < 1.5 * d.conf);
    let n = this.darts.filter((d) => d.id >= this.mark).length;
    const sure = all.filter(({ t, inside, k }) => {
      // nothing changed here, so it has to be very clear; next to the board are more things that look like darts
      const need = k < 1 ? (inside ? 0.8 : 2) : n ? 0.5 : !inside ? 0.3 : k < 1.5 ? 0.2 : 0;
      if (t.conf < Math.max(need, hand ? SURE : 0)) return false;
      n++;
      return true;
    });
    // no tip where something changed, but maybe one that hardly shows, with a new barrel behind it
    if (!n && !hand) { const q = all.filter(({ t, inside }) => inside && t.conf >= 0.2 && c.body(t) >= 1.5 * lim).sort((a, b) => b.t.conf - a.t.conf)[0]; if (q) sure.push(q); }
    return sure.map((q) => q.t);
  }

  /** Is a dart we can't see behind a newer one? */
  private hide(d: Seen) {
    d.under = this.darts.some((q) => {
      if (q === d || q.fell || q.missed || q.born <= d.seen) return false;
      const k = Math.max(0, Math.min(130, (d.x - q.x) * q.ax + (d.y - q.y) * q.ay)); // closest point along its body
      return Math.hypot(d.x - q.x - k * q.ax, d.y - q.y - k * q.ay) < 24;
    });
  }

  /** A dart we knew is not visible, and nothing is in front of it: it dropped out. */
  private missing(d: Seen, events: Event[]) {
    if (d.under || d.missed < 3 || this.now - d.since < (d.seen >= this.hand && d.seen !== this.move.id ? GONE : GONE_HAND)) return;
    d.fell = true;
    events.push({ t: 'fell', id: d.id, dart: hit(d.x, d.y) });
  }
}
