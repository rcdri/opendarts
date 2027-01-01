import { MISS, type Dart } from './board';
import { GAMES } from './games';
import type { Ev, Game, Match, Rules, Verdict } from './types';

export function mulberry(seed: number) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export const rulesOf = (id: string): Rules => {
  const r = GAMES.find((g) => g.id === id);
  if (!r) throw new Error(`Unknown game ${id}`);
  return r;
};

export const perTurn = (r: Rules, g: Game) => (typeof r.perTurn === 'function' ? r.perTurn(g) : (r.perTurn ?? 3));

export function begin(m: Pick<Match, 'game' | 'opts' | 'players' | 'seed'>): Game {
  const r = rulesOf(m.game);
  const opts = { ...Object.fromEntries(r.opts.map((o) => [o.key, o.def])), ...m.opts };
  const n = m.players.length;
  const g: Game = { opts, n, p: [], cur: 0, round: 1, first: 0, turn: [], turnDone: false, note: '', over: false, winner: null, outs: Array(n).fill(false), shared: {} };
  g.p = r.setup(g, mulberry(m.seed));
  r.startTurn?.(g);
  return g;
}

function finish(r: Rules, g: Game, v: Verdict) {
  if (v === 'win') {
    g.over = true;
    g.winner = g.cur;
  } else if (v === 'over') {
    g.over = true;
    const rank = r.rank ?? (() => 0);
    const vals = g.p.map((_, i) => rank(g, i));
    const best = Math.max(...vals);
    g.winner = g.n > 1 && vals.filter((x) => x === best).length > 1 ? null : vals.indexOf(best);
  }
}

function endTurn(r: Rules, g: Game) {
  if (g.turnDone) return;
  g.turnDone = true;
  const v = r.turnEnd?.(g);
  if (!g.over) finish(r, g, v);
}

/** Mutates g. */
export function apply(r: Rules, g: Game, e: Ev): void {
  if (g.over) return;
  if (e.t === 'd') {
    if (g.turnDone) return;
    g.turn.push(e.d);
    const v = r.dart(g, e.d);
    finish(r, g, v);
    if (g.over) g.turnDone = true;
    else if (v === 'end' || g.turn.length >= perTurn(r, g)) endTurn(r, g);
    return;
  }
  // "next": darts that never made it onto the board count as misses
  while (!g.turnDone && !g.over) apply(r, g, { t: 'd', d: MISS });
  if (g.over) return;
  if (g.shared.nextFirst !== undefined) {
    g.cur = g.shared.nextFirst;
    delete g.shared.nextFirst;
  } else {
    for (let k = 0; k < g.n; k++) {
      g.cur = (g.cur + 1) % g.n;
      if (g.cur === g.first) g.round++;
      if (!g.outs[g.cur]) break;
    }
  }
  g.turn = [];
  g.turnDone = false;
  g.note = '';
  r.startTurn?.(g);
}

export function replay(m: Match, upTo = m.ev.length): Game {
  const r = rulesOf(m.game);
  const g = begin(m);
  for (let i = 0; i < upTo; i++) apply(r, g, m.ev[i]);
  return g;
}

/** Take back the last dart, stepping back over a player change if needed. A turn that was ended early is only reopened. */
export function undo(m: Match): Ev[] {
  const e = m.ev.slice();
  if (e.at(-1)?.t === 'n' && !replay(m, e.length - 1).turnDone) return e.slice(0, -1);
  while (e.length && e[e.length - 1].t === 'n') e.pop();
  e.pop();
  return e;
}

/** Position in the event list of dart k of the current turn. */
export function turnIndex(ev: Ev[], k: number): number {
  let start = ev.length;
  while (start > 0 && ev[start - 1].t === 'd') start--;
  return start + k;
}

export function correct(ev: Ev[], index: number, d: Dart): Ev[] {
  const e = ev.slice();
  if (e[index]?.t === 'd') e[index] = { t: 'd', d };
  return e;
}
