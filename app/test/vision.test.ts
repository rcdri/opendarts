/** The browser version has to give the same answers as the Python version the models were trained and measured with. */
import { existsSync, readFileSync } from 'node:fs';
import { decode } from 'jpeg-js';
import { beforeAll, describe, expect, it } from 'vitest';
import { hit } from '../src/engine/board';
import { Detector } from '../src/vision/detect';
import { type M3, at, inv, mul, rot } from '../src/vision/geom';

const dir = new URL('./fixtures/', import.meta.url), model = (n: string) => { const b = readFileSync(new URL(`../public/models/${n}.odn`, import.meta.url)); return b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength) as ArrayBuffer; };
const cases = existsSync(new URL('expected.json', dir)) ? (JSON.parse(readFileSync(new URL('expected.json', dir), 'utf8')) as { file: string; H: number[]; truth: number[][]; found: boolean; mm: number[][]; got: number[] }[]) : [];

describe.each(['fma', 'simd', 'scalar'] as const)('%s engine', (flavour) => {
  let d: Detector;
  beforeAll(async () => { d = await Detector.create({ board: model('board'), tip: model('tip'), number: model('number') }, flavour); });
  it.each(cases.map((c) => [c.file, c] as const))('agrees with Python on %s', (_, c) => {
    const j = decode(readFileSync(new URL(c.file, dir)), { useTArray: true });
    d.setFrame({ data: j.data, w: j.width, h: j.height });
    const q = d.locate();
    expect(!!q).toBe(c.found);
    if (!q) return;
    for (const [x, y] of [[0, 160], [160, 0], [-110, -110]]) { const [a, b] = at(inv(q.H), ...at(c.got as unknown as M3, x, y)); expect(Math.hypot(a - x, b - y)).toBeLessThan(1); }
    const { tips } = d.study(q.H);
    expect(tips.length).toBe(c.mm.length);
    for (const [x, y] of c.mm) expect(Math.min(...tips.map((t) => Math.hypot(t.x - x, t.y - y)))).toBeLessThan(0.8);
  });
  it('scores by the numbers when the number ring was turned', () => {
    const j = decode(readFileSync(new URL('scene0.jpg', dir)), { useTArray: true }), a = Math.PI / 10;
    d.setFrame({ data: j.data, w: j.width, h: j.height });
    const H = d.locate()!.H, p = d.study(H), q = d.study(mul(H, rot(a))), back = rot(-a);
    expect([p.turned, q.turned]).toEqual([false, true]);
    expect(q.tips.length).toBe(p.tips.length);
    for (const t of p.tips) { const [x, y] = at(back, t.x, t.y); expect(Math.min(...q.tips.map((u) => Math.hypot(u.x - x, u.y - y)))).toBeLessThan(1); }
  }, 30000);
  it('gets the score right on the easy pictures', () => {
    for (const c of [cases[0], cases[4], cases[5]]) {
      const j = decode(readFileSync(new URL(c.file, dir)), { useTArray: true });
      d.setFrame({ data: j.data, w: j.width, h: j.height });
      const { tips } = d.study(d.locate()!.H), name = (p: { s: number; m: number }) => `${p.m}x${p.s}`;
      const scoring = (q: number[][]) => q.map(([x, y]) => hit(x, y)).filter((p) => p.m).map(name).sort(); // a dart next to the scoring part may be overlooked
      expect(scoring(tips.map((t) => [t.x, t.y]))).toEqual(scoring(c.truth));
    }
  }, 30000);
});
