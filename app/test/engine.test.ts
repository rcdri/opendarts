import { describe, expect, it } from 'vitest';
import { type Dart, aimPoint, hit, label, points } from '../src/engine/board';
import { botDart } from '../src/engine/bot';
import { TARGETS, bestAim, checkout, finishes, hitChances } from '../src/engine/checkout';
import { GAMES } from '../src/engine/games';
import { apply, begin, correct, mulberry, replay, rulesOf, turnIndex, undo } from '../src/engine/play';
import { dartsOf, grouping, x01Stats } from '../src/engine/stats';
import type { Ev, Match, Opts } from '../src/engine/types';

const P = (n: number) => Array.from({ length: n }, (_, i) => ({ id: `p${i}`, name: `P${i}`, color: '#fff' }));
const parse = (t: string): Ev => {
  if (t === '/') return { t: 'n' };
  if (t === '0') return { t: 'd', d: { s: 0, m: 0 } };
  if (t === 'B') return { t: 'd', d: { s: 25, m: 2 } };
  if (t === '25') return { t: 'd', d: { s: 25, m: 1 } };
  const m = t[0] === 'T' ? 3 : t[0] === 'D' ? 2 : 1;
  return { t: 'd', d: { s: Number(t.replace(/[TD]/, '')), m } };
};
const match = (game: string, n: number, opts: Opts, s = '', seed = 1): Match => ({ id: 'x', game, opts, players: P(n), seed, at: 0, ev: s.split(/\s+/).filter(Boolean).map(parse) });
const run = (game: string, n: number, opts: Opts, s: string, seed = 1) => replay(match(game, n, opts, s, seed));

describe('board', () => {
  it('scores every target at its own aim point', () => {
    for (const t of TARGETS) {
      if (t.s === 25) continue;
      const h = hit(...aimPoint(t.s, t.m));
      expect(label(h)).toBe(label(t));
    }
    expect(label(hit(0, 0))).toBe('Bull');
    expect(label(hit(10, 0))).toBe('25');
    expect(label(hit(0, 171))).toBe('Miss');
    expect(hit(-1, 165).s).toBe(20);
    expect(hit(165, 0).s).toBe(6);
    expect(hit(0, -165).s).toBe(3);
  });
});

describe('checkouts', () => {
  it('finds a valid finish for every score that has one, and none for the others', () => {
    const none = [159, 162, 163, 165, 166, 168, 169];
    for (let r = 2; r <= 170; r++) {
      const c = checkout(r, 3);
      if (none.includes(r)) expect(c).toBeNull();
      else {
        expect(c, String(r)).not.toBeNull();
        expect(c!.reduce((a, d) => a + points(d), 0)).toBe(r);
        expect(finishes(c![c!.length - 1], 'double')).toBe(true);
      }
    }
    expect(checkout(171, 3)).toBeNull();
    expect(checkout(1, 3)).toBeNull();
    expect(checkout(180, 3, 'master')).not.toBeNull();
  });
  it('gives the well known routes', () => {
    expect(checkout(170, 3)!.map(label)).toEqual(['T20', 'T20', 'Bull']);
    expect(checkout(40, 3)!.map(label)).toEqual(['D20']);
    expect(checkout(32, 1)!.map(label)).toEqual(['D16']);
    expect(checkout(100, 2)!.map(label)).toEqual(['T20', 'D20']);
  });
  it('gets easier to hit things as the grouping tightens', () => {
    expect(hitChances(8).get('20:3')!).toBeGreaterThan(hitChances(20).get('20:3')!);
    expect(hitChances(20).get('20:3')!).toBeGreaterThan(hitChances(45).get('20:3')!);
  });
  it('sends wild throwers away from treble 20, as the published analysis does', () => {
    const tight = bestAim(6), wild = bestAim(60);
    expect(hit(tight.x, tight.y)).toMatchObject({ s: 20, m: 3 });
    expect(Math.hypot(wild.x, wild.y)).toBeLessThan(70);
  });
});

describe('x01', () => {
  it('plays a nine dart leg', () => {
    const g = run('x01', 2, {}, 'T20 T20 T20 / 0 0 0 / T20 T20 T20 / 0 0 0 / T20 T19 D12');
    expect(g.over).toBe(true);
    expect(g.winner).toBe(0);
    const s = x01Stats(g.p[0].visits);
    expect(s).toMatchObject({ bestLeg: 9, t180: 2, highOut: 141, outHit: 1, outTry: 1 });
    expect(s.avg).toBeCloseTo(167);
  });
  it('busts on 1, on below zero, and on a single finish', () => {
    for (const s of ['20 20', '20 T20', '1 20 20']) {
      const g = run('x01', 1, { start: 101 }, `T20 0 0 / ${s}`);
      expect(g.p[0].rem).toBe(41);
      expect(g.note).toBe('Bust');
      expect(g.turnDone).toBe(true);
    }
  });
  it('needs a double to start when asked', () => {
    const g = run('x01', 1, { start: 301, in: 'double' }, 'T20 D20 20');
    expect(g.p[0].rem).toBe(301 - 60);
  });
  it('a bust in the opening turn closes the player again', () => {
    const g = run('x01', 1, { start: 101, in: 'double' }, 'D20 T20 5');
    expect(g.note).toBe('Bust');
    expect(g.p[0].open).toBe(false);
  });
  it('swaps who starts each leg and counts sets', () => {
    const leg = 'T20 1 D20';
    const g = run('x01', 2, { start: 101, legs: 2, sets: 2 }, `${leg} / 0 0 0 / ${leg} /`);
    expect(g.p[0]).toMatchObject({ sets: 1, legs: 0, rem: 101 });
    expect(g.cur).toBe(0);
    const h = run('x01', 2, { start: 101, legs: 2 }, `${leg} /`);
    expect(h.cur).toBe(1);
    expect(h.round).toBe(1);
  });
});

describe('cricket', () => {
  it('scores on closed numbers until the other side closes them', () => {
    const g = run('cricket', 2, {}, 'T20 T20 20 / T20 20 0 /');
    expect(g.p[0].pts).toBe(80);
    expect(g.p[1].pts).toBe(0);
    expect(g.p[1].marks[0]).toBe(3);
  });
  it('cut-throat gives the points to others', () => {
    const g = run('cricket', 3, { kind: 'cut' }, 'T20 T20 0 / 0 0 0');
    expect(g.p.map((p) => p.pts)).toEqual([0, 60, 60]);
  });
  it('will not end while you are behind', () => {
    const all = 'T19 T18 T17 / 0 0 0 / T16 T15 B / 0 0 0 / 25';
    const g = run('cricket', 2, {}, `0 0 0 / T20 20 20 / T20 0 0 / 0 0 0 / ${all}`);
    expect(g.p[0].marks.every((m: number) => m === 3)).toBe(true);
    expect(g.over).toBe(false);
    expect(run('cricket', 2, { kind: 'none' }, `0 0 0 / T20 20 20 / T20 0 0 / 0 0 0 / ${all}`).winner).toBe(0);
  });
});

describe('other games', () => {
  it("Bob's 27", () => {
    expect(run('bobs27', 1, {}, 'D1 D1 0 /').p[0].pts).toBe(31);
    expect(run('bobs27', 1, {}, '0 0 0 / 0 0 0 / 0 0 0').p[0].pts).toBe(15);
    expect(run('bobs27', 1, {}, '0 0 0 / 0 0 0 / 0 0 0 / 0 0 0 / 0 0 0').over).toBe(true);
  });
  it('a perfect Bob is 1437', () => {
    const g = run('bobs27', 1, {}, [...Array(20)].map((_, i) => `D${i + 1} D${i + 1} D${i + 1} /`).join(' ') + ' B B B');
    expect(g.p[0].pts).toBe(1437);
    expect(g.over).toBe(true);
  });
  it('Shanghai wins at once', () => {
    const g = run('shanghai', 2, {}, '1 2 3 / T1 1 D1');
    expect(g.winner).toBe(1);
  });
  it('halve-it halves', () => expect(run('halve', 1, {}, '20 0 0 / 0 0 0').p[0].pts).toBe(30));
  it('gotcha sends people back', () => expect(run('gotcha', 2, {}, '20 20 5 / T15').p[0].pts).toBe(0));
  it('catch 40 pays by darts used', () => {
    expect(run('catch40', 1, {}, 'T7 D20').p[0].pts).toBe(3);
    expect(run('catch40', 1, {}, 'T7 0 D20').p[0].pts).toBe(2);
    expect(run('catch40', 1, {}, '0 0 0 / T7 D20').p[0].pts).toBe(1);
    expect(run('catch40', 1, {}, '0 0 0 / 0 0 0 /').p[0].k).toBe(1);
  });
  it('golf keeps the best dart', () => expect(run('golf', 1, {}, '1 D1 0').p[0].pts).toBe(1));
  it('JDC maximum is 1000 plus the Shanghai bonuses', () => {
    const num = (n: number) => `${n} D${n} T${n} /`;
    const dbl = [...Array(20)].map((_, i) => `D${i + 1}`).concat('B');
    let s = [10, 11, 12, 13, 14, 15].map(num).join(' ');
    for (let i = 0; i < 21; i += 3) s += ` ${dbl.slice(i, i + 3).join(' ')} /`;
    s += [15, 16, 17, 18, 19, 20].map((n) => ` ${num(n)}`).join('');
    const g = run('jdc', 1, {}, s.replace(/\/$/, ''));
    expect(g.over).toBe(true);
    expect(g.p[0].pts).toBe(6 * 75 + 600 + 21 * 50 + 6 * 105 + 600);
  });
  it('killer needs arming and removes players', () => {
    const g0 = begin(match('killer', 2, { lives: 1 }));
    const [a, b] = g0.p.map((p) => p.num);
    expect(run('killer', 2, { lives: 1 }, `D${b}`).p[1].lives).toBe(1);
    expect(run('killer', 2, { lives: 1 }, `D${a} D${b}`).winner).toBe(0);
  });
});

describe('every game', () => {
  for (const r of GAMES) {
    it(`${r.name}: bots finish it with every option, and undo and replay agree`, () => {
      const combos: Opts[] = [{}];
      for (const o of r.opts) for (const v of o.choices ? o.choices.map((c) => c.v) : [true, false]) combos.push({ [o.key]: v });
      combos.forEach((opts, ci) => {
        for (const n of [Math.max(1, r.min), Math.min(4, r.max)]) {
          const m = match(r.id, n, opts, '', ci + n);
          const g = begin(m), rnd = mulberry(ci * 31 + n);
          let k = 0;
          while (!g.over) {
            expect(++k, `${r.id} ${JSON.stringify(opts)} never ends`).toBeLessThan(9000);
            if (!g.turnDone) {
              expect(g.outs[g.cur]).toBe(false);
              const aim = r.aim(g);
              expect(aim.length, `${r.id} has nothing to aim at`).toBeGreaterThan(0);
              expect(r.headline(g)).toBeTruthy();
              for (let i = 0; i < n; i++) expect(r.col(g, i).main).toBeTruthy();
            }
            const e: Ev = g.turnDone ? { t: 'n' } : { t: 'd', d: botDart(r, g, 10, rnd) };
            m.ev.push(e);
            apply(r, g, e);
          }
          expect(replay(m)).toEqual(g);
          if (n > 1 && g.winner !== null) expect(g.winner).toBeLessThan(n);
          const u = undo(m);
          expect(replay({ ...m, ev: u }).over).toBe(false);
          expect(replay({ ...m, ev: [...u, m.ev[m.ev.length - 1]] })).toEqual(g);
        }
      });
    });
  }
});

describe('editing', () => {
  it('corrects a dart in the middle of a turn', () => {
    const m = match('x01', 1, {}, 'T20 T20 T20 / 20 5');
    const i = turnIndex(m.ev, 0);
    expect(replay({ ...m, ev: correct(m.ev, i, { s: 20, m: 3 }) }).p[0].rem).toBe(501 - 180 - 65);
  });
  it('undo steps back over a player change', () => {
    const m = match('x01', 2, {}, 'T20 T20 T20 /');
    const g = replay({ ...m, ev: undo(m) });
    expect(g.cur).toBe(0);
    expect(g.turn.length).toBe(2);
  });
  it('undo reopens a turn that was ended early and keeps its darts', () => {
    const back = (q: string) => { const m = match('x01', 2, {}, q); return replay({ ...m, ev: undo(m) }); };
    expect(back('T20 20 /')).toMatchObject({ cur: 0, turn: [{ s: 20, m: 3 }, { s: 20, m: 1 }], turnDone: false });
    expect(back('T20 T20 T20 / /')).toMatchObject({ cur: 1, turn: [] }); // three misses nobody threw
    expect(back('/')).toMatchObject({ cur: 0, turn: [] });
  });
  it('a dart that fell out of the board gives its points back', () => {
    const m = match('x01', 2, { start: 101 }, 'T20 9 D16'), g = replay(m);
    expect(g.over).toBe(true);
    const h = replay({ ...m, ev: correct(m.ev, 2, { s: 0, m: 0, fell: true }) });
    expect(h.over).toBe(false);
    expect(h.p[0].rem).toBe(32);
  });
  it('next fills missing darts with misses', () => expect(run('x01', 2, {}, 'T20 /').cur).toBe(1));
});

describe('statistics', () => {
  it('recovers a player’s scatter from their turns', () => {
    const rnd = mulberry(5), gs = () => Math.sqrt(-2 * Math.log(1 - rnd())) * Math.cos(6.283185 * rnd());
    const turns: Dart[][] = Array.from({ length: 200 }, () => Array.from({ length: 3 }, () => hit(gs() * 15, 103 + gs() * 15)));
    expect(grouping(turns)!.sigma).toBeGreaterThan(13.5);
    expect(grouping(turns)!.sigma).toBeLessThan(16.5);
  });
  it('lists darts with what they were thrown at', () => {
    const d = dartsOf(match('clock', 1, {}, '1 5 2 / 3'));
    expect(d.map((x) => x.aim!.s)).toEqual([1, 2, 2, 3]);
  });
  it('knows its games', () => expect(() => rulesOf('nope')).toThrow());
});
