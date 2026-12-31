import { type Dart, points } from './board';
import type { Visit } from './games';
import { apply, begin, rulesOf } from './play';
import type { Match } from './types';

export interface X01Stats { avg: number; first9: number; high: number; bestLeg: number; outHit: number; outTry: number; highOut: number; t100: number; t140: number; t180: number; darts: number; legs: number }

export function x01Stats(v: Visit[]): X01Stats {
  const darts = v.reduce((a, x) => a + x.darts, 0), scored = v.reduce((a, x) => a + x.scored, 0);
  const legs = new Map<number, Visit[]>();
  for (const x of v) legs.set(x.leg, [...(legs.get(x.leg) ?? []), x]);
  const f = [...legs.values()].flatMap((l) => l.slice(0, 3)), fd = f.reduce((a, x) => a + x.darts, 0);
  const won = [...legs.values()].filter((l) => l[l.length - 1].to === 0), outs = v.filter((x) => x.to === 0 && !x.bust);
  return {
    darts, legs: won.length, avg: darts ? (3 * scored) / darts : 0, first9: fd ? (3 * f.reduce((a, x) => a + x.scored, 0)) / fd : 0,
    high: Math.max(0, ...v.map((x) => x.scored)), bestLeg: won.length ? Math.min(...won.map((l) => l.reduce((a, x) => a + x.darts, 0))) : 0,
    outHit: outs.length, outTry: v.reduce((a, x) => a + x.dbl, 0), highOut: Math.max(0, ...outs.map((x) => x.from)),
    t100: v.filter((x) => x.scored >= 100 && x.scored < 140).length, t140: v.filter((x) => x.scored >= 140 && x.scored < 180).length, t180: v.filter((x) => x.scored === 180).length,
  };
}

/** Every dart in a match with who threw it and what the game suggested aiming at. */
export function dartsOf(m: Match): { p: number; d: Dart; aim?: { s: number; m: number }; round: number }[] {
  const r = rulesOf(m.game), g = begin(m), out: ReturnType<typeof dartsOf> = [];
  for (const e of m.ev) {
    if (e.t === 'd' && !g.turnDone && !g.over) out.push({ p: g.cur, d: e.d, aim: r.aim(g)[0], round: g.round });
    apply(r, g, e);
  }
  return out;
}

export interface Grouping { n: number; sx: number; sy: number; sigma: number; bx: number; by: number }

/**
 * How tightly a player groups, from camera positions. Uses the spread inside each turn at the same target,
 * so it does not need to know exactly where they were aiming.
 */
export function grouping(turns: Dart[][]): Grouping | null {
  let sx = 0, sy = 0, dof = 0, n = 0;
  for (const t of turns) {
    const q = t.filter((d) => d.x !== undefined);
    if (q.length < 2) continue;
    const mx = q.reduce((a, d) => a + d.x!, 0) / q.length, my = q.reduce((a, d) => a + d.y!, 0) / q.length;
    if (q.some((d) => Math.hypot(d.x! - mx, d.y! - my) > 75)) continue; // changed target
    for (const d of q) { sx += (d.x! - mx) ** 2; sy += (d.y! - my) ** 2; }
    dof += q.length - 1; n += q.length;
  }
  if (dof < 6) return null;
  sx = Math.sqrt(sx / dof); sy = Math.sqrt(sy / dof);
  return { n, sx, sy, sigma: Math.sqrt((sx * sx + sy * sy) / 2), bx: 0, by: 0 };
}

export const turnTotal = (t: Dart[]) => t.reduce((a, d) => a + points(d), 0);
