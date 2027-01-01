/** Turns a stream of camera frames into "a dart landed here" and "the darts were taken out". */
import { type Dart, R, SECTORS, hit } from '../engine/board';
import type { Frame, Look, Tip, Up } from './detect';
import { type M3, at, inv } from './geom';

/** The parts of Detector the tracker needs, so tests can stand in for it. */
export interface Eyes {
  setFrame(f: Frame): void;
  thumb(w: number, h: number): Uint8Array;
  look(H: M3): Look;
  locate(up?: Up): { H: M3; margin: number; read?: boolean } | null;
}

export interface Seen { id: number; x: number; y: number; conf: number; n: number; missed: number; told: boolean; hidden: boolean }

export type Event =
  | { t: 'dart'; id: number; dart: Dart; conf: number }
  | { t: 'moved'; id: number; dart: Dart }
  | { t: 'cleared' }
  | { t: 'lost' }
  | { t: 'found' };

export type Status = 'searching' | 'moving' | 'watching' | 'full';

export interface Step { status: Status; events: Event[]; looked: boolean; tips: Tip[] }

const TW = 96, TH = 96;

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
  private mask: Uint8Array | null = null;
  private still = 0;
  private dirty = true;
  private empty = 0;
  private bad = 0;
  private lastLook = -1e9;
  private id = 1;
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
    this.up = { x: (t[0] - c[0]) / n, y: (t[1] - c[1]) / n, sure: sure || !!this.up?.sure };
    this.mask = null;
    this.dirty = true;
    this.bad = 0;
  }

  /** Start over from nothing, including which way up the board is. */
  forget() { this.H = null; this.up = undefined; this.reset(); }

  /** Forget all darts, for example after an undo or a manual "next". */
  reset(keepDarts = false) {
    if (!keepDarts) this.darts = [];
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

  private motion(f: Frame): number {
    const t = this.eyes.thumb(TW, TH), p = this.prev;
    this.prev = t;
    if (!p) return 1;
    this.area(f);
    // take out changes in overall brightness, which cheap cameras make all the time
    let n = 0, mean = 0;
    for (let i = 0; i < t.length; i++) if (!this.mask || this.mask[i]) { mean += t[i] - p[i]; n++; }
    mean /= Math.max(1, n);
    let c = 0;
    for (let i = 0; i < t.length; i++) if (!this.mask || this.mask[i]) if (Math.abs(t[i] - p[i] - mean) > 9) c++;
    return c / Math.max(1, n);
  }

  push(f: Frame, now: number): Step {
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
    const m = this.motion(f);
    if (m > 0.004) {
      this.still = 0;
      this.dirty = true;
      return done('moving');
    }
    this.still++;
    const status = (): Status => (this.room <= 0 ? 'full' : 'watching');
    const unsure = this.darts.some((d) => !d.told || (d.n < 3 && !d.missed)) || this.empty > 0 || this.bad > 0;
    // look when something changed, while unsure, and now and then in case a change was too small to notice
    if (this.still < 2 || !(this.dirty || unsure || now - this.lastLook > 2500)) return done(status());
    this.lastLook = now;
    this.dirty = false;
    const q = this.eyes.look(this.H!);
    if (q.agree < 0.25) {
      // the board is covered or the phone was knocked
      if (++this.bad >= 4) {
        this.bad = 0;
        const again = this.eyes.locate(this.up);
        if (again) { this.lock(again.H); this.dirty = true; } else { this.H = null; events.push({ t: 'lost' }); }
      }
      return done(status(), true);
    }
    this.bad = 0;
    if (q.moved > 0.6) { this.H = q.H; this.mask = null; }
    const tips = this.merge ? this.merge(q.tips) : q.tips;
    this.take(tips, events);
    return done(status(), true, tips);
  }

  /** Match what we see now with what we already know. */
  private take(tips: Tip[], events: Event[]) {
    const pairs: { d: Seen; t: Tip; r: number }[] = [];
    for (const d of this.darts) for (const t of tips) {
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
      const after = hit(d.x, d.y);
      if (d.told && (after.s !== before.s || after.m !== before.m)) events.push({ t: 'moved', id: d.id, dart: after });
    }
    const fresh = tips.filter((t) => !tt.has(t));
    for (const d of this.darts) if (!dd.has(d)) d.missed++;
    // sightings that never got confirmed were noise
    this.darts = this.darts.filter((d) => d.told || d.missed < 2);

    if (!tips.length && this.darts.some((d) => d.told)) {
      if (++this.empty >= 2) { this.darts = []; this.empty = 0; events.push({ t: 'cleared' }); }
      return;
    }
    this.empty = 0;
    if (this.room > 0) for (const t of fresh) if (this.darts.filter((d) => !d.told).length < this.room) this.darts.push({ id: this.id++, x: t.x, y: t.y, conf: t.conf, n: 1, missed: 0, told: false, hidden: !!t.hidden });
    // announce the ones we are sure about: clear sightings straight away, close calls after a few more looks
    for (const d of this.darts) {
      if (d.told || d.missed || this.room <= 0) continue;
      const need = d.hidden ? 4 : (d.conf > 0.7 ? 1 : 2) + (wireGap(d.x, d.y) < 2.5 ? 2 : 0);
      if (d.n < need) continue;
      d.told = true;
      this.room--;
      events.push({ t: 'dart', id: d.id, dart: hit(d.x, d.y), conf: d.conf });
    }
  }
}
