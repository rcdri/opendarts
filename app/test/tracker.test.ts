import { describe, expect, it } from 'vitest';
import { label } from '../src/engine/board';
import { type Look, type Tip, type Up, choose } from '../src/vision/detect';
import { combine, fuse } from '../src/vision/fuse';
import { type M3, at, discHomography, fitEllipse, fromFour, inv, mul, rot, template, unit } from '../src/vision/geom';
import { type Event, Tracker, wireGap } from '../src/vision/tracker';

const I: M3 = [1, 0, 240, 0, -1, 240, 0, 0, 1];
const tip = (x: number, y: number, conf = 0.95, extra: Partial<Tip> = {}): Tip => ({ x, y, conf, ax: 0, ay: 0, ...extra });

/** A pretend camera: tests say what is on the board and whether something is moving. */
class Fake {
  tips: Tip[] = [];
  noise = 0;
  /** Share of the picture that is moving. */
  cover = 1;
  seed = 1;
  agree = 0.9;
  looks = 0;
  setFrame() {}
  thumb(w: number, h: number) { const a = new Uint8Array(w * h).fill(90); if (this.noise) for (let i = 0; i < a.length * this.cover; i++) a[(i * 5) % a.length] += ((i * 7919 + this.seed++ * 104729) % 61) * this.noise; return a; }
  look(H: M3): Look { this.looks++; return { tips: this.tips.map((t) => ({ ...t })), H, agree: this.agree, moved: 0 }; }
  ups: (Up | undefined)[] = [];
  locate(up?: Up) { this.ups.push(up); return { H: I, margin: 9 }; }
}
const rig = () => {
  const cam = new Fake(), tr = new Tracker(cam), log: Event[] = [];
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
    r.run(40); r.hand(); r.run(30);
    expect(names(r.log)).toEqual(['visit']);
  });
  it('ends the turn when the last dart had fallen out and someone comes to fetch them', () => {
    const r = rig();
    land(r, A);
    r.flick(); r.cam.tips = []; r.run(30);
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
  it('does not mistake a throwing arm for a visit', () => {
    const r = rig();
    r.run(40);
    for (let i = 0; i < 3; i++) { r.hand(6); r.run(14); }
    expect(r.log).toEqual([]);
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
  const none = Array(10).fill(0), votes = (r: number, n: number) => none.map((_, i) => (i === r ? 4 * n : 0)), turned = (H: M3) => Math.round((Math.atan2(H[1], H[0]) * -180) / Math.PI / 36 + 20) % 10;
  it('takes the top as 20 when the numbers are gone', () => { const q = choose(mul(I, rot(0.2)), none); expect(turned(q.H)).toBe(0); expect(q.read).toBe(false); });
  it('believes clear numbers over the way it hangs', () => { const q = choose(I, votes(5, 15)); expect(turned(q.H)).toBe(5); expect(q.read).toBe(true); });
  it('does not turn the board for one lone reading', () => expect(turned(choose(I, votes(1, 1)).H)).toBe(0));
  it('needs only a few good ones for a crooked board', () => expect(turned(choose(I, votes(1, 4)).H)).toBe(1));
});
