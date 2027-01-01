import { writeFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';
import { afterAll, describe, expect, it } from 'vitest';
import { hit, label } from '../src/engine/board';
import { type Look, type Tip, type Up, choose } from '../src/vision/detect';
import { Change, VIEW } from '../src/vision/change';
import { combine, fuse } from '../src/vision/fuse';
import { type M3, at, discHomography, fitEllipse, fromFour, inv, mul, rot, template, unit } from '../src/vision/geom';
import { type Event, Tracker, wireGap } from '../src/vision/tracker';

const I: M3 = [1, 0, 240, 0, -1, 240, 0, 0, 1];
const tip = (x: number, y: number, conf = 0.95, extra: Partial<Tip> = {}): Tip => ({ x, y, conf, ax: 0, ay: 0, ...extra });

/** Light and dark stripes, seen by a camera that moved sideways by a part of one spot. */
const stripes = (x: number, off: number) => { const at = (i: number) => ((i >> 2) % 2 ? 200 : 40); return (1 - off) * at(x) + off * at(x + 1); };
/** A small picture of a board with something dark at every dart. */
const paint = (t: Tip[], light = 1, off = -1) => {
  const v = new Uint8Array(3 * VIEW * VIEW), K = 480 / 416 / 5;
  for (let y = 0; y < VIEW; y++) for (let x = 0; x < VIEW; x++) for (let c = 0; c < 3; c++) v[3 * (y * VIEW + x) + c] = light * (t.some((q) => Math.hypot(x + 0.5 - 48 - q.x * K, y + 0.5 - 48 + q.y * K) < 2) ? 40 : off < 0 ? 110 + ((x * 7 + y * 13) % 20) : c ? stripes(x, off) : 110);
  return v;
};

/** A pretend camera: tests say what is on the board and whether something is moving. */
class Fake {
  tips: Tip[] = [];
  noise = 0;
  /** Share of the picture that is moving. */
  cover = 1;
  seed = 1;
  agree = 0.9;
  looks = 0;
  /** What is really on the board, when a test wants the tracker to see a picture of it. */
  real: Tip[] | null = null;
  light = 1;
  /** How far the board and the phone wobble, in spots of the picture. */
  sway = 0;
  /** How well the wires fit when the board gets looked for again. */
  fit = 0.9;
  private off() { return this.sway ? (this.sway * ((this.seed = (this.seed * 7919 + 13) % 101))) / 101 : -1; }
  setFrame() {}
  thumb(w: number, h: number) { const o = this.off(), a = o < 0 ? new Uint8Array(w * h).fill(90) : new Uint8Array(w * h).map((_, i) => stripes(i % w, o)); if (this.noise) for (let i = 0; i < a.length * this.cover; i++) a[(i * 5) % a.length] += ((i * 7919 + this.seed++ * 104729) % 61) * this.noise; return a; }
  look(H: M3): Look { this.looks++; return { tips: this.tips.map((t) => ({ ...t })), H, agree: this.agree, moved: 0, view: this.real ? paint(this.real, this.light, this.off()) : undefined }; }
  ups: (Up | undefined)[] = [];
  locate(up?: Up) { this.ups.push(up); return { H: I, margin: 9, agree: this.fit }; }
}
/** With RECORD=1, everything the tracker saw and said here is saved as a test for the Kotlin version, which has to do the same. */
const tape: object[][] = [], round = (_: string, v: unknown) => (v instanceof Uint8Array ? Buffer.from(v).toString('base64') : v);
const record = (tr: Tracker, cam: Fake) => {
  if (!process.env.RECORD) return tr;
  const ops: object[] = []; let now: Record<string, unknown> = {};
  tape.push(ops);
  const spy = <K extends 'thumb' | 'look' | 'locate'>(k: K, save: (v: ReturnType<Fake[K]>) => void) => { const f = (cam[k] as (...a: unknown[]) => ReturnType<Fake[K]>).bind(cam); (cam as unknown as Record<string, unknown>)[k] = (...a: unknown[]) => { const v = f(...a); save(v); return v; }; };
  spy('thumb', (v) => { now.thumb = v; }); spy('look', (v) => { now.look = v; }); spy('locate', (v) => { (now.locate as unknown[]).push(v); });
  for (const op of ['lock', 'forget', 'reset'] as const) { const f = (tr[op] as (...a: unknown[]) => void).bind(tr); let busy = false; (tr as unknown as Record<string, unknown>)[op] = (...a: unknown[]) => { if (!inside && !busy) ops.push({ op, a: structuredClone(a) }); busy = true; f(...a); busy = false; }; }
  let inside = false;
  const push = tr.push.bind(tr);
  tr.push = (f, t) => {
    now = { op: 'push', now: t, w: f.w, h: f.h, room: tr.room, locate: [] };
    inside = true; const s = push(f, t); inside = false;
    ops.push(JSON.parse(JSON.stringify({ ...now, out: { status: s.status, looked: s.looked, events: s.events, room: tr.room, darts: tr.darts.map((d) => [d.id, d.x, d.y, d.n, d.missed, d.told, d.hidden, !!d.fell, !!d.under]) } }, round)));
    return s;
  };
  return tr;
};
afterAll(() => { if (process.env.RECORD) writeFileSync(new URL('../../android/core/src/test/resources/tracker.json.gz', import.meta.url), gzipSync(JSON.stringify(tape), { level: 9 })); });
const rig = () => {
  const cam = new Fake(), tr = record(new Tracker(cam), cam), log: Event[] = [];
  let now = 0;
  const run = (n = 8) => { for (let i = 0; i < n; i++) log.push(...tr.push({ data: new Uint8Array(0), w: 480, h: 480 }, (now += 150)).events); };
  const wave = () => { cam.noise = 1; run(4); cam.noise = 0; };
  /** A dart landing or dropping: small and over at once. */
  const flick = () => { cam.noise = 1; cam.cover = 0.03; run(1); cam.noise = 0; cam.cover = 1; };
  /** Someone reaching in front of the board. */
  const hand = (n = 14) => { cam.noise = 1; cam.cover = 0.4; run(n); cam.noise = 0; cam.cover = 1; };
  run();
  log.length = 0;
  return { cam, tr, log, run, wave, flick, hand };
};
const names = (l: Event[]) => l.map((e) => (e.t === 'dart' ? label(e.dart) : e.t));

describe('tracker', () => {
  it('reports three darts, then the board being cleared', () => {
    const { cam, tr, log, run, wave } = rig();
    for (const p of [[0, 102], [8, 101], [-60, 20]] as [number, number][]) { wave(); cam.tips.push(tip(...p)); run(); }
    expect(names(log)).toEqual(['T20', 'T20', '14']);
    expect(tr.room).toBe(0);
    wave(); cam.tips = []; run();
    expect(names(log).at(-1)).toBe('cleared');
  });
  it('remembers a dart that gets covered by the next one', () => {
    const { cam, log, run, wave } = rig();
    wave(); cam.tips = [tip(0, 102)]; run();
    wave(); cam.tips = [tip(5, 104)]; run();         // first one vanishes behind the second
    wave(); cam.tips = [tip(5, 104), tip(-80, 0)]; run(20);
    expect(names(log)).toEqual(['T20', 'T20', '11']);
  });
  it('does not mistake one dart for two when the tip position wobbles', () => {
    const { cam, log, run, wave } = rig();
    wave();
    for (let i = 0; i < 12; i++) { cam.tips = [tip((i % 3) * 2 - 2, 130 + (i % 2) * 2)]; run(2); }
    expect(names(log)).toEqual(['20']);
  });
  it('ignores a one-off ghost', () => {
    const { cam, log, run, wave } = rig();
    wave(); cam.tips = [tip(50, 50, 0.45)]; run(2); cam.tips = []; run(10);
    expect(log).toEqual([]);
  });
  it('looks more often before calling a dart that is touching a wire', () => {
    const { cam, log, run, wave } = rig();
    wave(); cam.tips = [tip(0, 106.5)]; const a = cam.looks; run(12);
    expect(names(log)).toEqual(['T20']);
    expect(cam.looks - a).toBeGreaterThanOrEqual(3);
    expect(wireGap(0, 106.5)).toBeCloseTo(0.5);
    expect(wireGap(0, 130)).toBeGreaterThan(15);
  });
  it('stays quiet while a hand is in the way', () => {
    const { cam, log, run } = rig();
    cam.noise = 1; cam.tips = [tip(0, 0)]; run(30);
    expect(log).toEqual([]);
  });
  it('does not take new darts until a full board is cleared', () => {
    const { cam, log, run, wave } = rig();
    wave(); cam.tips = [tip(0, 0), tip(0, 130), tip(0, -130)]; run(12);
    wave(); cam.tips.push(tip(130, 0)); run(12);
    expect(log.filter((e) => e.t === 'dart').length).toBe(3);
  });
  it('finds the board again after the phone is knocked', () => {
    const { cam, tr, log, run, wave } = rig();
    wave(); cam.agree = 0.1; run(6); cam.agree = 0.9; run(4);
    cam.tips = [tip(0, 102)]; wave(); run();
    expect(tr.H).not.toBeNull();
    expect(names(log)).toContain('T20');
  });
  it('looks for the board again when the wires suddenly fit much worse', () => {
    const { cam, log, run, wave } = rig();
    wave(); cam.agree = 0.55; cam.tips = [tip(-60, 20)]; run(6); // lined up with the wrong rings, so this is not where the dart is
    expect(names(log)).toEqual([]);
    cam.agree = 0.9; cam.tips = [tip(0, 102)]; run();
    expect(cam.ups.length).toBe(2);
    expect(names(log)).toEqual(['T20']);
  });
  it('carries on when the board is only harder to see than before', () => {
    const { cam, log, run, flick } = rig();
    cam.agree = cam.fit = 0.6; flick(); cam.tips = [tip(0, 102)]; run(12);
    expect(cam.ups.length).toBe(2);
    expect(names(log)).toEqual(['T20']);
    flick(); cam.tips.push(tip(-60, 20)); run();
    expect(cam.ups.length).toBe(2);
    expect(names(log)).toEqual(['T20', '14']);
  });
  it('keeps a rotation the player confirmed when it has to look again', () => {
    const { cam, tr, run } = rig();
    tr.lock(mul(I, rot(Math.PI / 2)), true);
    cam.agree = 0.1; run(14);
    expect(cam.ups[1]).toMatchObject({ sure: true });
    expect(cam.ups[1]!.x).toBeCloseTo(1);
  });
  it('barely works when nothing changes, to save battery', () => {
    const { cam, run } = rig();
    const a = cam.looks; run(100); // 15 seconds
    expect(cam.looks - a).toBeLessThan(9);
  });
});

describe('darts that do not stay in the board', () => {
  const A = tip(0, 102), B = tip(-80, 0), C = tip(60, -60);
  const land = (r: ReturnType<typeof rig>, ...t: Tip[]) => { for (const q of t) { r.flick(); r.cam.tips = [...r.cam.tips, q]; r.run(10); } };
  it('takes the score away when one drops out and the others stay', () => {
    const r = rig();
    land(r, A, B);
    r.flick(); r.cam.tips = [B]; r.run(20);
    expect(names(r.log)).toEqual(['T20', '11', 'fell']);
    expect(r.log.at(-1)).toMatchObject({ id: 1 });
    expect(r.tr.room).toBe(1); // it was still thrown
  });
  it('does not end the turn when the only dart drops out', () => {
    const r = rig();
    land(r, A);
    r.flick(); r.cam.tips = []; r.run(20);
    land(r, B);
    expect(names(r.log)).toEqual(['T20', 'fell', '11']);
  });
  it('calls it a fetch when a hand took the only dart', () => {
    const r = rig();
    land(r, A);
    r.hand(); r.cam.tips = []; r.run(20);
    expect(names(r.log)).toEqual(['T20', 'cleared']);
  });
  it('is not fooled by darts being pulled one by one, with pauses', () => {
    const r = rig();
    land(r, A, B, C);
    r.hand(); r.cam.tips = [B, C]; r.run(12);
    r.hand(6); r.cam.tips = [C]; r.run(12);
    r.hand(6); r.cam.tips = []; r.run(12);
    expect(names(r.log).slice(3)).toEqual(['cleared']);
  });
  it('notices a dart that was knocked out by the next one', () => {
    const r = rig();
    land(r, A);
    r.flick(); r.cam.tips = [tip(-80, 0, 0.95, { ax: -1, ay: 0 })]; r.run(20);
    expect(names(r.log)).toEqual(['T20', '11', 'fell']);
  });
  it('keeps a dart that is only behind the body of a newer one', () => {
    const r = rig();
    land(r, A);
    r.flick(); r.cam.tips = [tip(0, 40, 0.95, { ax: 0.1, ay: 0.995 })]; r.run(80);
    expect(names(r.log)).toEqual(['T20', '20']);
  });
  it('gives the score back when the dart turns out to be there', () => {
    const r = rig();
    land(r, A, B);
    r.flick(); r.cam.tips = [B]; r.run(20); r.cam.tips = [A, B]; r.run(20);
    expect(names(r.log)).toEqual(['T20', '11', 'fell', 'back']);
  });
  it('needs much longer to give up on a dart when nothing moved at all', () => {
    const r = rig();
    land(r, A, B);
    r.cam.tips = [B]; r.run(30);
    r.cam.tips = [A, B]; r.run(20);
    expect(names(r.log)).toEqual(['T20', '11']);
  });
  it('sees someone fetching darts from the floor as a turn of misses, once', () => {
    const r = rig();
    r.run(70); r.hand(); r.run(30);
    expect(names(r.log)).toEqual(['visit']);
  });
  it('ends the turn when the last dart had fallen out and someone comes to fetch them', () => {
    const r = rig();
    land(r, A);
    r.flick(); r.cam.tips = []; r.run(70);
    r.hand(); r.run(10);
    expect(names(r.log)).toEqual(['T20', 'fell', 'visit']);
  });
  it('does not blame the next player for the last one walking away', () => {
    const r = rig();
    land(r, A, B, C);
    r.hand(); r.cam.tips = []; r.run(6);
    r.tr.room = 3; r.tr.reset(true); // the app starts the next turn
    r.hand(); r.run(10); r.hand(); r.run(10);
    expect(names(r.log).slice(3)).toEqual(['cleared']);
  });
  it('does not count the hand that takes the darts out as the next player fetching theirs', () => {
    const r = rig();
    land(r, A, B, C); r.run(40);
    r.hand(); r.cam.tips = []; r.run(3); r.hand(2); r.run(1);
    if (names(r.log).at(-1) !== 'cleared') r.run(2);
    expect(names(r.log).at(-1)).toBe('cleared');
    r.tr.room = 3; r.tr.reset(true); // the app starts the next turn
    for (let i = 0; i < 6; i++) { r.hand(3); r.run(3); } // the same hand is still busy
    r.run(20); r.hand(20); r.run(10); // and someone walks past a few seconds later
    expect(names(r.log).slice(3)).toEqual(['cleared']);
  });
  it('does not mistake a throwing arm for a visit', () => {
    const r = rig();
    r.run(40);
    for (let i = 0; i < 3; i++) { r.hand(6); r.run(14); }
    expect(r.log).toEqual([]);
  });
});

describe('things that only look like darts', () => {
  const ghost = tip(30, 90, 0.9), A = tip(0, 102), B = tip(-80, 0), C = tip(60, -60);
  /** A board where the network always sees a dart that isn't there. */
  const worn = (weak = false) => {
    const r = rig(); const g = weak ? { ...ghost, conf: 0.45 } : ghost;
    r.cam.real = []; r.cam.tips = weak ? [g] : []; r.tr.forget(); r.run(); r.log.length = 0; r.cam.tips = [g];
    return { ...r, land: (...t: Tip[]) => { for (const q of t) { r.flick(); r.cam.real!.push(q); r.cam.tips.push(q); r.run(10); } }, take: () => { r.hand(); r.cam.real = []; r.cam.tips = [g]; } };
  };
  it('never counts a spot where the picture did not change', () => {
    for (const weak of [false, true]) {
      const r = worn(weak);
      r.run(30); r.land(A, B, C); r.take(); r.run(12);
      expect(names(r.log)).toEqual(['T20', '11', '2', 'cleared']);
    }
  });
  it('still works when the light gets dimmer', () => {
    const r = worn();
    r.land(A); r.cam.light = 0.6; r.flick(); r.run(10); r.land(B); r.take(); r.run(12);
    expect(names(r.log)).toEqual(['T20', '11', 'cleared']);
  });
  it('ends the turn when everything but a false dart is gone', () => {
    const r = worn();
    r.cam.real = [ghost]; r.land(A, B); // counted, because something really changed there
    r.hand(); r.cam.real = [ghost]; r.cam.tips = [ghost]; r.run(40);
    r.tr.room = 3; r.land(C);
    const n = names(r.log);
    expect(n.slice(0, 3).sort()).toEqual(['1', '11', 'T20']);
    expect(n.slice(3)).toEqual(['cleared', '2']);
  });
  it('believes a faint dart where the picture changed, but only the best one', () => {
    const r = worn(), faint = { ...A, conf: 0.2 }, stray = tip(40, 102, 0.3);
    r.cam.tips = [ghost, faint]; r.run(20);
    expect(r.log).toEqual([]); // nothing landed yet
    r.cam.tips = [ghost]; r.run(4);
    r.flick(); r.cam.real = [A, { ...stray, x: -14 }]; r.cam.tips = [ghost, faint, { ...stray, x: -14, conf: 0.18 }]; r.run(12);
    expect(names(r.log)).toEqual(['T20']);
  });
  it('scores at once while the board still wobbles from the hit, and nothing that is not there', () => {
    const r = rig();
    r.cam.sway = 0.35; r.cam.real = []; r.tr.forget(); r.run(); r.log.length = 0;
    const faint = tip(20, 95, 0.17); // looks a little like a dart, next to the first one
    for (const q of [A, B, tip(50, -60, 0.3)]) { r.flick(); r.cam.real.push(q); r.cam.tips = [...r.cam.real, faint]; r.run(6); expect(r.log.length).toBe(r.cam.real.length); }
    r.run(40);
    expect(names(r.log)).toEqual([label(hit(A.x, A.y)), label(hit(B.x, B.y)), label(hit(50, -60))]);
    r.hand(); r.cam.real = []; r.cam.tips = []; r.run(6);
    expect(names(r.log).at(-1)).toBe('cleared');
  });
  it('drops a faint sighting when the real dart shows up a moment later', () => {
    const r = rig(), faint = tip(-15, 5, 0.27);
    r.cam.real = []; r.tr.forget(); r.run(); r.log.length = 0;
    r.flick(); r.cam.real = [A, faint]; r.cam.tips = [faint]; r.run(1);
    while (!r.tr.darts.length) r.run(1);
    r.cam.tips = [faint, { ...A, conf: 0.48 }]; r.run(12);
    expect(names(r.log)).toEqual(['T20']);
  });
  it('does not score the hand that takes the darts out', () => {
    const r = worn(), paw = tip(-40, -90, 0.45);
    r.land(A, B); // the third one missed
    r.hand(); r.cam.real = [A, paw]; r.cam.tips = [ghost, A, paw]; r.run(12); // one dart is out, and a hand rests on the board
    r.take(); r.run(12);
    expect(names(r.log)).toEqual(['T20', '11', 'cleared']);
  });
  it('measures change where it happens', () => {
    const c = new Change(paint([A]), paint([]));
    expect(c.at(A.x, A.y)).toBeGreaterThan(30);
    expect(c.at(B.x, B.y)).toBeLessThan(3);
    expect(c.any()).toBe(true);
    expect(new Change(paint([], 0.7), paint([])).any()).toBe(false);
  });
});

describe('two cameras', () => {
  it('finds a tip neither camera can see, where the two lines cross', () => {
    // true tip at (10, 100). Each camera is 9 mm wrong, but only along the dart.
    const s = Math.SQRT1_2, a = tip(10 + 9 * s, 100 + 9 * s, 0.3, { ax: s, ay: s, hidden: true }), b = tip(10 - 9 * s, 100 + 9 * s, 0.3, { ax: -s, ay: s, hidden: true });
    const { tip: t } = combine(a, b);
    expect(Math.hypot(t.x - 10, t.y - 100)).toBeLessThan(0.3);
  });
  it('keeps neighbours apart and drops weak one-sided sightings', () => {
    const a = [tip(0, 100), tip(6, 100)], b = [tip(0.5, 100.5), tip(6.5, 99.5), tip(-90, 0, 0.4)];
    expect(fuse(a, b).length).toBe(2);
    expect(fuse([tip(0, 0)], []).length).toBe(1);
  });
});

describe('geometry', () => {
  const H = unit(mul([0.9, 0.2, 300, -0.15, -0.6, 260, 0.0006, -0.0004, 1], rot(0.1)));
  it('gets the homography back from the outline and bull', () => {
    const p = Array.from({ length: 50 }, (_, i) => at(H, 170 * Math.cos(i / 8), 170 * Math.sin(i / 8))), e = fitEllipse(p)!;
    const K = mul(inv(discHomography(e.c, e.m, at(H, 0, 0))), H);
    for (const [x, y] of [[100, 0], [0, 100], [-70, 70]]) expect(Math.hypot(...at(K, x, y))).toBeCloseTo(Math.hypot(x, y), 1);
  });
  it('draws the same reference board as Python', () => {
    const t = template(), v = (c: number, x: number, y: number) => t[c * 480 * 480 + y * 480 + x];
    expect(v(0, 240, 150)).toBeCloseTo(1, 1);           // sector 20 is dark
    expect(v(0, 240 + 28, 240 - 86)).toBeCloseTo(-1, 1); // sector 1 is light
    expect(v(1, 240, Math.round(240 - 102 * (480 / 416)))).toBe(1);
    expect(v(1, 240, 150)).toBe(-1);
    const p = template(64, 32, 96, 128);
    expect(p[10 * 96 + 7]).toBeCloseTo(v(0, 71, 42), 6);
  });
  it('solves four points exactly', () => {
    const s: [number, number][] = [[0, 170], [170, 0], [0, -170], [-170, 0]], F = fromFour(s, s.map((p) => at(H, ...p)));
    expect(at(F, 50, 60)[1]).toBeCloseTo(at(H, 50, 60)[1], 6);
  });
});

describe('which way up', () => {
  const none = Array(20).fill(0), votes = (r: number, n: number) => none.map((_, i) => (i === r ? 4 * n : 0)), turned = (H: M3) => Math.round((Math.atan2(H[1], H[0]) * -180) / Math.PI / 18 + 40) % 20;
  it('takes the top as 20 when the numbers are gone', () => { const q = choose(mul(I, rot(0.2)), none); expect(turned(mul(q.H, rot(-0.2)))).toBe(0); expect(q.read).toBe(false); });
  it('believes clear numbers over the way it hangs', () => { const q = choose(I, votes(10, 15)); expect(turned(q.H)).toBe(10); expect(q.read).toBe(true); });
  it('does not turn the board for one lone reading', () => expect(turned(choose(I, votes(2, 1)).H)).toBe(0));
  it('needs only a few good ones for a crooked board', () => expect(turned(choose(I, votes(2, 4)).H)).toBe(2));
  it('believes a turned number ring only when it can read it', () => {
    expect(turned(choose(I, votes(1, 12)).H)).toBe(1);
    expect(turned(mul(choose(mul(I, rot(0.3)), none).H, rot(-0.3)))).toBe(0);
    expect(turned(mul(choose(mul(I, rot(-0.3)), none, { x: 0, y: -1, sure: true }).H, rot(0.3)))).toBe(0);
    expect(turned(choose(I, none, { x: -Math.sin(Math.PI / 10), y: -Math.cos(Math.PI / 10), sure: true, turned: true }).H)).toBe(1);
  });
});
