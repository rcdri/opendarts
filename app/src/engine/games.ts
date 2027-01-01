import { type Dart, SECTORS, label, points } from './board';
import { type Out, checkout, finishes, setup } from './checkout';
import type { Aim, Cell, Game, OptSpec, Rules } from './types';

const pick = (key: string, label: string, def: any, choices: any[]): OptSpec => ({ key, label, def, choices: choices.map((c) => (Array.isArray(c) ? { v: c[0], label: c[1] } : { v: c, label: String(c) })) });
const flag = (key: string, label: string, def: boolean): OptSpec => ({ key, label, def });
const last = (g: Game) => g.outs.every((o, i) => o || ((i - g.first + g.n) % g.n) <= ((g.cur - g.first + g.n) % g.n));
const endAfter = (g: Game, rounds: number) => (g.round >= rounds && last(g) ? ('over' as const) : undefined);
const sum = (t: Dart[]) => t.reduce((a, d) => a + points(d), 0);
const each = <T>(g: Game, f: (i: number) => T) => Array.from({ length: g.n }, (_, i) => f(i));
const name = (s: number, m: number) => (s === 25 ? (m === 2 ? 'Bull' : 'Bull or 25') : (m === 3 ? 'T' : m === 2 ? 'D' : '') + s);

// ---- X01 -------------------------------------------------------------------------------------

export interface Visit { scored: number; darts: number; from: number; to: number; leg: number; bust: boolean; dbl: number }
interface PX { rem: number; from: number; open: boolean; wasOpen: boolean; legs: number; sets: number; visits: Visit[]; legDarts: number }

const x01: Rules<PX> = {
  id: 'x01', name: 'X01', group: 'match', min: 1, max: 8,
  blurb: '501, 301 and friends, with legs and sets',
  how: 'Count down from the starting score to exactly zero. With double out, the last dart has to land in a double or the bull. Go below zero, or leave 1, and the turn does not count.',
  opts: [
    pick('start', 'Start', 501, [101, 170, 201, 301, 401, 501, 601, 701, 901, 1001, 1501]),
    pick('out', 'Finish', 'double', [['double', 'Double'], ['master', 'Double or treble'], ['straight', 'Anything']]),
    pick('in', 'Start on', 'straight', [['straight', 'Anything'], ['double', 'Double'], ['master', 'Double or treble']]),
    pick('legs', 'Legs to win a set', 1, [1, 2, 3, 4, 5, 6, 7]),
    pick('sets', 'Sets to win', 1, [1, 2, 3, 4, 5, 6, 7]),
  ],
  setup: (g) => each(g, () => ({ rem: g.opts.start as number, from: g.opts.start as number, open: g.opts.in === 'straight', wasOpen: false, legs: 0, sets: 0, visits: [], legDarts: 0 })),
  startTurn(g) {
    if (g.shared.newLeg) {
      g.shared.newLeg = false;
      g.shared.leg = (g.shared.leg ?? 0) + 1;
      g.round = 1;
      for (const p of g.p) Object.assign(p, { rem: g.opts.start, open: g.opts.in === 'straight', legDarts: 0 });
    }
    const p = g.p[g.cur];
    p.from = p.rem;
    p.wasOpen = p.open;
  },
  dart(g, d) {
    const p = g.p[g.cur];
    const out = g.opts.out as Out;
    const log = (bust: boolean) => {
      const scored = bust ? 0 : p.from - p.rem;
      // darts thrown at a finish that one dart could have completed
      let r = p.from, dbl = 0;
      for (const t of g.turn) { if (r > 0 && checkout(r, 1, out)) dbl++; r -= points(t); }
      p.visits.push({ scored, darts: g.turn.length, from: p.from, to: p.rem, leg: g.shared.leg ?? 0, bust, dbl });
      p.legDarts += g.turn.length;
    };
    if (!p.open) {
      if (!finishes(d, g.opts.in as Out)) { if (g.turn.length === 3) log(false); return; }
      p.open = true;
    }
    const left = p.rem - points(d);
    if (left < 0 || (left === 1 && out !== 'straight') || (left === 0 && !finishes(d, out))) {
      p.rem = p.from;
      p.open = p.wasOpen;
      g.note = 'Bust';
      log(true);
      return 'end';
    }
    p.rem = left;
    if (left > 0) { if (g.turn.length === 3) log(false); return; }
    log(false);
    p.legs++;
    g.shared.newLeg = true;
    g.shared.nextFirst = g.first = ((g.shared.leg ?? 0) + 1) % g.n;
    if (p.legs >= (g.opts.legs as number)) {
      p.sets++;
      if (p.sets >= (g.opts.sets as number)) return 'win';
      for (const q of g.p) q.legs = 0;
      g.note = 'Set won';
    } else g.note = 'Leg won';
    return 'end';
  },
  aim(g) {
    const p = g.p[g.cur], out = g.opts.out as Out, k = 3 - g.turn.length;
    if (g.turnDone || k < 1) return [];
    if (!p.open) return [{ s: 20, m: 2 }];
    return checkout(p.rem, k, out) ?? [setup(p.rem, k, out)];
  },
  headline(g) {
    const p = g.p[g.cur], k = 3 - g.turn.length;
    if (g.turnDone) return g.note || `${p.from - p.rem} scored`;
    if (!p.open) return 'Needs a double to start';
    const c = checkout(p.rem, k, g.opts.out as Out);
    return c ? c.map(label).join('  ') : k === 1 ? 'One dart left' : `${k} darts to throw`;
  },
  col(g, i) {
    const p = g.p[i], d = p.visits.reduce((a, v) => a + v.darts, 0), s = p.visits.reduce((a, v) => a + v.scored, 0);
    const cells: Cell[] = [];
    if ((g.opts.sets as number) > 1) cells.push({ label: 'Sets', value: String(p.sets) });
    if ((g.opts.legs as number) > 1) cells.push({ label: 'Legs', value: String(p.legs) });
    cells.push({ label: 'Average', value: d ? ((3 * s) / d).toFixed(1) : '0.0' }, { label: 'Last', value: p.visits.length ? String(p.visits[p.visits.length - 1].scored) : '0' }, { label: 'Darts', value: String(p.legDarts) });
    return { main: String(p.rem), cells };
  },
};

// ---- Cricket ---------------------------------------------------------------------------------

interface PC { marks: number[]; pts: number }

const cricket: Rules<PC> = {
  id: 'cricket', name: 'Cricket', group: 'match', min: 1, max: 6,
  blurb: 'Close 15 to 20 and the bull. Five versions',
  how: 'Hit a number three times to close it. Doubles count twice and trebles three times. Once you have closed a number, extra hits score until everyone else closes it too. Close everything and be ahead on points to win.',
  opts: [
    pick('kind', 'Version', 'standard', [['standard', 'Standard'], ['cut', 'Cut-throat'], ['none', 'No score'], ['tactics', 'Tactics (10 to 20)'], ['random', 'Random numbers']]),
  ],
  setup(g, rnd) {
    const k = g.opts.kind;
    let nums = [20, 19, 18, 17, 16, 15];
    if (k === 'tactics') nums = [20, 19, 18, 17, 16, 15, 14, 13, 12, 11, 10];
    if (k === 'random') {
      const bag = [...SECTORS];
      nums = Array.from({ length: 6 }, () => bag.splice(Math.floor(rnd() * bag.length), 1)[0]).sort((a, b) => b - a);
    }
    g.shared.nums = [...nums, 25];
    return each(g, () => ({ marks: g.shared.nums.map(() => 0), pts: 0 }));
  },
  dart(g, d) {
    const p = g.p[g.cur], k = g.shared.nums.indexOf(d.s), kind = g.opts.kind;
    if (k >= 0 && d.m) {
      for (let i = 0; i < d.m; i++) {
        if (p.marks[k] < 3) p.marks[k]++;
        else if (kind !== 'none') {
          const openTo = g.p.filter((q, j) => j !== g.cur && q.marks[k] < 3);
          if (kind === 'cut') openTo.forEach((q) => (q.pts += d.s));
          else if (openTo.length) p.pts += d.s;
        }
      }
    }
    if (p.marks.every((m) => m >= 3) && (kind === 'none' || g.p.every((q) => (kind === 'cut' ? p.pts <= q.pts : p.pts >= q.pts)))) return 'win';
  },
  aim(g) {
    if (g.turnDone) return [];
    const p = g.p[g.cur], N: number[] = g.shared.nums, others = g.p.filter((_, i) => i !== g.cur);
    const behind = g.opts.kind !== 'none' && g.opts.kind !== 'cut' && others.some((q) => q.pts > p.pts);
    const t: Aim[] = [];
    const scoring = N.filter((_, k) => p.marks[k] >= 3 && others.some((q) => q.marks[k] < 3));
    if (behind && scoring.length) t.push({ s: scoring[0], m: scoring[0] === 25 ? 2 : 3 });
    N.forEach((s, k) => { if (p.marks[k] < 3) t.push({ s, m: s === 25 ? (p.marks[k] === 2 ? 1 : 2) : p.marks[k] === 2 ? 1 : 3 }); });
    if (!t.length && scoring.length) t.push({ s: scoring[0], m: scoring[0] === 25 ? 2 : 3 });
    return t;
  },
  headline(g) {
    const p = g.p[g.cur], open = g.shared.nums.filter((_: number, k: number) => p.marks[k] < 3);
    return open.length ? `Open: ${open.map((s: number) => (s === 25 ? 'Bull' : s)).join(' ')}` : 'All closed. Score to win';
  },
  col(g, i) {
    const p = g.p[i];
    return { main: g.opts.kind === 'none' ? `${p.marks.filter((m) => m >= 3).length}/${p.marks.length}` : String(p.pts), cells: g.shared.nums.map((s: number, k: number) => ({ label: s === 25 ? 'B' : String(s), value: String(p.marks[k]), tone: p.marks[k] >= 3 ? 'good' : undefined })) };
  },
  rank: (g, i) => (g.opts.kind === 'cut' ? -g.p[i].pts : g.p[i].pts),
};

// ---- target lists: halve-it, Bermuda, Shanghai, round the world and so on ----------------------

type Goal = number | 'D' | 'T' | 'B' | 'SB' | 'DB';
const goalName = (t: Goal) => (t === 'D' ? 'Any double' : t === 'T' ? 'Any treble' : t === 'B' ? 'Bull or 25' : t === 'SB' ? '25' : t === 'DB' ? 'Bull' : String(t));
const goalHit = (t: Goal, d: Dart) => (d.m === 0 ? false : t === 'D' ? d.m === 2 : t === 'T' ? d.m === 3 : t === 'B' ? d.s === 25 : t === 'SB' ? d.s === 25 && d.m === 1 : t === 'DB' ? d.s === 25 && d.m === 2 : d.s === t);
const goalAim = (t: Goal): Aim => (t === 'D' ? { s: 20, m: 2 } : t === 'T' ? { s: 20, m: 3 } : t === 'B' || t === 'DB' ? { s: 25, m: 2 } : t === 'SB' ? { s: 25, m: 1 } : { s: t, m: 3 });

interface PS { pts: number; got: number }

function halving(id: string, title: string, blurb: string, goals: (g: Game) => Goal[], opts: OptSpec[] = []): Rules<PS> {
  const goal = (g: Game): Goal => goals(g)[g.round - 1];
  return {
    id, name: title, group: 'party', min: 1, max: 8, blurb,
    how: 'Each round has a target. Hits score their value. Miss with all three darts and your total is cut in half.',
    opts,
    setup: (g) => each(g, () => ({ pts: g.opts.start as number ?? 0, got: 0 })),
    startTurn: (g) => { g.p[g.cur].got = 0; },
    dart(g, d) { const p = g.p[g.cur]; if (goalHit(goal(g), d)) { p.pts += points(d); p.got++; } },
    turnEnd(g) {
      const p = g.p[g.cur];
      if (!p.got) { p.pts = Math.ceil(p.pts / 2); g.note = 'Halved'; }
      return endAfter(g, goals(g).length);
    },
    aim: (g) => (g.turnDone ? [] : [goalAim(goal(g))]),
    headline: (g) => goalName(goal(g)),
    col: (g, i) => ({ main: String(g.p[i].pts), cells: i === g.cur ? [{ label: 'Round', value: `${g.round}/${goals(g).length}` }, { label: 'Target', value: goalName(goal(g)), tone: 'now' }] : [] }),
    rank: (g, i) => g.p[i].pts,
  };
}

const halve = halving('halve', 'Halve-It', 'Hit the target or lose half your points', (g) => (g.opts.long ? [20, 19, 18, 'D', 17, 16, 15, 'T', 14, 13, 'B'] : [20, 19, 'D', 18, 17, 'T', 16, 15, 'B']), [pick('start', 'Starting points', 40, [0, 40, 100]), flag('long', 'Long version', false)]);
const bermuda = halving('bermuda', 'Bermuda Triangle', 'Thirteen rounds from 12 up to the bull', () => [12, 13, 14, 'D', 15, 16, 17, 'T', 18, 19, 20, 'SB', 'DB']);

const shanghai: Rules<PS> = {
  id: 'shanghai', name: 'Shanghai', group: 'party', min: 1, max: 8,
  blurb: 'Single, double and treble in one turn wins on the spot',
  how: 'Round 1 is played on 1, round 2 on 2 and so on. Only hits on that number score. Hit its single, double and treble in one turn and you win right away.',
  opts: [pick('rounds', 'Rounds', 7, [7, 10, 20]), pick('from', 'First number', 1, [1, 10, 11, 14, 15])],
  setup: (g) => each(g, () => ({ pts: 0, got: 0 })),
  dart(g, d) {
    const p = g.p[g.cur], t = target(g);
    if (d.s === t && d.m) p.pts += points(d);
    if (g.turn.length === 3 && [1, 2, 3].every((m) => g.turn.some((x) => x.s === t && x.m === m))) { g.note = 'Shanghai!'; return 'win'; }
  },
  turnEnd: (g) => endAfter(g, Math.min(g.opts.rounds as number, 21 - (g.opts.from as number))),
  aim(g) {
    const t = target(g), miss = [3, 2, 1].filter((m) => !g.turn.some((x) => x.s === t && x.m === m));
    return g.turnDone ? [] : [{ s: t, m: miss.length < 3 && miss.length > 0 ? miss[0] : 3 }];
  },
  headline: (g) => `On ${target(g)}`,
  col: (g, i) => ({ main: String(g.p[i].pts), cells: i === g.cur ? [{ label: 'Target', value: String(target(g)), tone: 'now' }] : [] }),
  rank: (g, i) => g.p[i].pts,
};
const target = (g: Game) => (g.opts.from as number) + g.round - 1;

// ---- round the board ---------------------------------------------------------------------------

interface PR { k: number; darts: number }

function around(id: string, title: string, blurb: string, how: string, list: (g: Game) => Aim[], opts: OptSpec[]): Rules<PR> {
  const ok = (g: Game, t: Aim, d: Dart) => d.s === t.s && d.m > 0 && (t.m === 1 ? true : d.m === t.m || (t.s === 25 && t.m === 3));
  return {
    id, name: title, group: 'practice', min: 1, max: 8, blurb, how, opts,
    setup: (g) => { g.shared.list = list(g); return each(g, () => ({ k: 0, darts: 0 })); },
    dart(g, d) {
      const p = g.p[g.cur], L: Aim[] = g.shared.list;
      p.darts++;
      if (ok(g, L[p.k], d)) p.k = Math.min(L.length, p.k + (g.opts.skip && L[p.k].s !== 25 ? d.m : 1));
      if (p.k >= L.length) return 'win';
    },
    aim: (g) => (g.turnDone ? [] : [g.shared.list[g.p[g.cur].k]]),
    headline(g) { const t = g.shared.list[Math.min(g.p[g.cur].k, g.shared.list.length - 1)]; return `Hit ${name(t.s, t.m)}`; },
    col(g, i) { const p = g.p[i], t = g.shared.list[Math.min(p.k, g.shared.list.length - 1)]; return { main: p.k >= g.shared.list.length ? 'Done' : name(t.s, t.m).replace('Bull or 25', '25'), cells: [{ label: 'Progress', value: `${p.k}/${g.shared.list.length}` }, { label: 'Darts', value: String(p.darts) }] }; },
    rank: (g, i) => g.p[i].k,
  };
}

const clock = around('clock', 'Around the Clock', 'Hit 1 to 20 in order, then the bull',
  'Hit every number in order. First to finish wins. On your own, try to beat your lowest number of darts.',
  (g) => {
    const m = g.opts.ring as number;
    const L = Array.from({ length: 20 }, (_, i) => ({ s: i + 1, m }));
    if (g.opts.down) L.reverse();
    if (g.opts.bull) L.push({ s: 25, m: m === 1 ? 1 : 2 });
    return L;
  },
  [pick('ring', 'Counts', 1, [[1, 'Anywhere'], [2, 'Doubles only'], [3, 'Trebles only']]), flag('bull', 'Finish on the bull', true), flag('skip', 'Doubles and trebles skip ahead', false), flag('down', 'Start from 20', false)]);

const dragon = around('dragon', 'Chase the Dragon', 'Trebles 10 to 20, then 25 and the bull',
  'Hit the trebles from 10 to 20 in order, then the 25, then the bull. It is much harder than it sounds.',
  () => [...Array.from({ length: 11 }, (_, i) => ({ s: 10 + i, m: 3 })), { s: 25, m: 1 }, { s: 25, m: 2 }], []);

// ---- scoring practice ----------------------------------------------------------------------------

interface PN { pts: number; hits: number; darts: number; best: number; from: number }
const fresh = (): PN => ({ pts: 0, hits: 0, darts: 0, best: 0, from: 0 });

function rounds(o: Partial<Rules<PN>> & Pick<Rules<PN>, 'id' | 'name' | 'blurb' | 'how' | 'group'>, count: (g: Game) => number, at: (g: Game) => Aim, worth: (g: Game, d: Dart) => number, unit = 'Hits'): Rules<PN> {
  return {
    min: 1, max: 8, opts: [],
    setup: (g) => each(g, fresh),
    startTurn: (g) => { const p = g.p[g.cur]; p.from = p.pts; },
    dart(g, d) { const p = g.p[g.cur], w = worth(g, d); p.darts++; p.pts += w; if (w) p.hits++; },
    turnEnd(g) { const p = g.p[g.cur]; p.best = Math.max(p.best, p.pts - p.from); return endAfter(g, count(g)); },
    aim: (g) => (g.turnDone ? [] : [at(g)]),
    headline: (g) => { const t = at(g); return `Aim for ${name(t.s, t.m)}`; },
    col: (g, i) => ({ main: String(g.p[i].pts), cells: [{ label: 'Round', value: `${Math.min(g.round, count(g))}/${count(g)}` }, { label: unit, value: g.p[i].darts ? `${Math.round((100 * g.p[i].hits) / g.p[i].darts)}%` : '0%' }, { label: 'Best turn', value: String(g.p[i].best) }] }),
    rank: (g, i) => g.p[i].pts,
    ...o,
  };
}

const countup = rounds({ id: 'countup', name: 'Count Up', group: 'practice', blurb: 'Score as much as you can in 8 rounds', how: 'Every dart scores its value. Highest total after the last round wins.', opts: [pick('rounds', 'Rounds', 8, [5, 8, 10, 20])], headline: (g) => `${sum(g.turn)} this turn` },
  (g) => g.opts.rounds as number, () => ({ s: 20, m: 3 }), (_, d) => points(d), 'On the board');

const marksup = rounds({ id: 'marksup', name: 'Cricket Count Up', group: 'practice', blurb: 'Eight rounds, one cricket number each', how: 'Rounds go 20, 19, 18, 17, 16, 15, bull, and then any of them. A single is one mark, a double two and a treble three.', headline: (g) => (g.round < 7 ? `On ${21 - g.round}` : g.round === 7 ? 'On the bull' : 'Any cricket number') },
  () => 8, (g) => (g.round === 7 ? { s: 25, m: 2 } : { s: g.round > 7 ? 20 : 21 - g.round, m: 3 }), (g, d) => ((g.round < 7 ? d.s === 21 - g.round : g.round === 7 ? d.s === 25 : d.s >= 15) ? d.m : 0));

const world = rounds({ id: 'world', name: 'Round the World', group: 'practice', blurb: 'Three darts at every number', how: 'Three darts at each number from 1 to 20, then the bull. A single scores 1, a double 2 and a treble 3.', headline: (g) => (g.round > 20 ? 'On the bull' : `On ${g.round}`) },
  () => 21, (g) => (g.round > 20 ? { s: 25, m: 2 } : { s: g.round, m: 3 }), (g, d) => (d.s === (g.round > 20 ? 25 : g.round) ? d.m : 0));

const ninetynine = rounds({ id: 'ninetynine', name: '99 Darts', group: 'practice', blurb: '99 darts at one number', how: 'Pick a number and throw 99 darts at it. A single scores 1, a double 2 and a treble 3.', opts: [pick('num', 'Number', 20, [20, 19, 18, 17, 16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, [25, 'Bull']])], headline: (g) => `On ${g.opts.num === 25 ? 'the bull' : g.opts.num}` },
  () => 33, (g) => ({ s: g.opts.num as number, m: g.opts.num === 25 ? 2 : 3 }), (g, d) => (d.s === g.opts.num ? d.m : 0));

const baseball = rounds({ id: 'baseball', name: 'Baseball', group: 'party', blurb: 'Nine innings, one number each', how: 'Inning 1 is played on 1, inning 2 on 2 and so on. A single is one run, a double two and a treble three. Most runs wins.', headline: (g) => `Inning ${g.round}: hit ${g.round}` },
  () => 9, (g) => ({ s: g.round, m: 3 }), (g, d) => (d.s === g.round ? d.m : 0));

const golfScore = (hole: number, d: Dart) => (d.s !== hole || !d.m ? 5 : d.m === 2 ? 1 : d.m === 3 ? 2 : 3);
const golf: Rules<PN> = {
  id: 'golf', name: 'Golf', group: 'party', min: 1, max: 8,
  blurb: 'Lowest score over 9 or 18 holes',
  how: 'Hole 1 is played on 1, hole 2 on 2 and so on. Your best dart counts: a double is 1 stroke, a treble 2, a single 3. Missing with all three is 5. Lowest total wins.',
  opts: [pick('holes', 'Holes', 9, [9, 18])],
  setup: (g) => each(g, fresh),
  dart: (g) => { g.p[g.cur].darts++; },
  turnEnd(g) { const s = Math.min(...g.turn.map((d) => golfScore(g.round, d))); g.p[g.cur].pts += s; g.note = s === 1 ? 'Hole in one!' : `${s} strokes`; return endAfter(g, g.opts.holes as number); },
  aim: (g) => (g.turnDone ? [] : [{ s: g.round, m: 2 }]),
  headline: (g) => (g.turnDone ? g.note : `Hole ${g.round}: D${g.round} is best`),
  col: (g, i) => ({ main: String(g.p[i].pts), cells: [{ label: 'Hole', value: `${Math.min(g.round, g.opts.holes as number)}/${g.opts.holes}` }] }),
  rank: (g, i) => -g.p[i].pts,
};

const bobs: Rules<PN> = {
  id: 'bobs27', name: "Bob's 27", group: 'practice', min: 1, max: 8,
  blurb: 'The classic doubles drill',
  how: "Start with 27 points. Throw three darts at double 1, then double 2, all the way to the bull. Every hit adds the double's value. Miss with all three and you lose it once. Drop to zero and you are out.",
  opts: [flag('safe', 'Keep going below zero', false)],
  setup: (g) => each(g, () => ({ ...fresh(), pts: 27 })),
  dart(g, d) { const p = g.p[g.cur], s = g.round > 20 ? 25 : g.round; p.darts++; if (d.s === s && d.m === 2) { p.hits++; p.pts += 2 * s; } },
  turnEnd(g) {
    const p = g.p[g.cur], s = g.round > 20 ? 25 : g.round;
    if (!g.turn.some((d) => d.s === s && d.m === 2)) p.pts -= 2 * s;
    p.best = g.round;
    if (p.pts <= 0 && !g.opts.safe) { const end = g.round >= 21 && last(g); g.outs[g.cur] = true; g.note = 'Out'; if (end || g.outs.every(Boolean)) return 'over'; return; }
    return endAfter(g, 21);
  },
  aim: (g) => (g.turnDone ? [] : [{ s: g.round > 20 ? 25 : g.round, m: 2 }]),
  headline: (g) => (g.round > 20 ? 'Aim for the bull' : `Aim for D${g.round}`),
  col: (g, i) => ({ main: String(g.p[i].pts), out: g.outs[i], cells: [{ label: 'Double', value: g.round > 20 ? 'Bull' : `D${g.round}`, tone: 'now' }, { label: 'Hits', value: String(g.p[i].hits) }] }),
  rank: (g, i) => g.p[i].best * 10000 + g.p[i].pts,
};

const jdcGoal = (g: Game, k: number): Aim => (g.round <= 6 ? { s: 9 + g.round, m: 3 } : g.round <= 13 ? ((q) => (q > 20 ? { s: 25, m: 2 } : { s: q, m: 2 }))((g.round - 7) * 3 + k + 1) : { s: g.round + 1, m: 3 });
const jdc: Rules<PN> = {
  id: 'jdc', name: 'JDC Challenge', group: 'practice', min: 1, max: 8,
  blurb: 'The junior circuit routine: numbers, doubles, numbers',
  how: 'Part 1: three darts each at 10 to 15. Part 2: one dart at every double and the bull, 50 points a hit. Part 3: three darts each at 15 to 20. Single, double and treble in one turn is a Shanghai and adds 100.',
  opts: [], setup: (g) => each(g, fresh),
  startTurn: (g) => { g.p[g.cur].from = g.p[g.cur].pts; },
  dart(g, d) {
    const p = g.p[g.cur], t = jdcGoal(g, g.turn.length - 1); p.darts++;
    if (g.round > 6 && g.round <= 13) { if (d.s === t.s && d.m === 2) { p.pts += 50; p.hits++; } } else if (d.s === t.s && d.m) { p.pts += points(d); p.hits++; }
  },
  turnEnd(g) {
    const t = jdcGoal(g, 0), p = g.p[g.cur];
    if ((g.round <= 6 || g.round > 13) && [1, 2, 3].every((m) => g.turn.some((x) => x.s === t.s && x.m === m))) { p.pts += 100; g.note = 'Shanghai! +100'; }
    return endAfter(g, 19);
  },
  aim: (g) => (g.turnDone ? [] : [jdcGoal(g, g.turn.length)]),
  headline(g) { const t = jdcGoal(g, Math.min(2, g.turn.length)); return `Part ${g.round <= 6 ? 1 : g.round <= 13 ? 2 : 3}: ${t.m === 2 ? name(t.s, 2) : t.s}`; },
  col: (g, i) => ({ main: String(g.p[i].pts), cells: [{ label: 'Round', value: `${Math.min(g.round, 19)}/19` }, { label: 'Hits', value: String(g.p[i].hits) }] }),
  rank: (g, i) => g.p[i].pts,
};

// ---- finishing practice ---------------------------------------------------------------------------

interface PF { k: number; rem: number; from: number; used: number; pts: number; ok: number; tries: number; target: number; next: boolean }

function finishing(o: Pick<Rules<PF>, 'id' | 'name' | 'blurb' | 'how'> & { opts?: OptSpec[] }, cfg: { count: (g: Game) => number; darts: (g: Game) => number; target: (g: Game<PF>, p: PF) => number; worth: (used: number, g: Game) => number; after?: (g: Game, p: PF, ok: boolean) => void }): Rules<PF> {
  return {
    ...o, opts: o.opts ?? [], group: 'practice', min: 1, max: 8,
    setup(g, rnd) { g.shared.seeds = Array.from({ length: 200 }, rnd); return each(g, () => ({ k: 0, rem: 0, from: 0, used: 0, pts: 0, ok: 0, tries: 0, target: 0, next: true })); },
    startTurn(g) {
      const p = g.p[g.cur];
      if (p.next) { p.rem = p.target = cfg.target(g, p); p.used = 0; p.next = false; }
      p.from = p.rem;
    },
    dart(g, d) {
      const p = g.p[g.cur], left = p.rem - points(d);
      p.used++;
      const close = (ok: boolean) => { p.tries++; p.k++; if (ok) { p.ok++; p.pts += cfg.worth(p.used, g); } p.next = true; cfg.after?.(g, p, ok); g.note = ok ? `${p.target} out!` : `${p.target} missed`; return 'end' as const; };
      if (left === 0 && finishes(d, 'double')) { p.rem = 0; return close(true); }
      if (left <= 1) { p.used += 3 - g.turn.length; p.rem = p.from; g.note = 'Bust'; return p.used >= cfg.darts(g) ? close(false) : 'end'; }
      p.rem = left;
      if (p.used >= cfg.darts(g)) return close(false);
    },
    turnEnd(g) {
      if (g.p[g.cur].k >= cfg.count(g)) g.outs[g.cur] = true;
      return g.outs.every(Boolean) ? 'over' : undefined;
    },
    aim(g) { const p = g.p[g.cur], k = 3 - g.turn.length; return g.turnDone || k < 1 ? [] : (checkout(p.rem, Math.min(k, cfg.darts(g) - p.used)) ?? [setup(p.rem, k)]); },
    headline(g) { const p = g.p[g.cur], c = checkout(p.rem, 3 - g.turn.length); return g.turnDone ? g.note || `${p.rem} left` : c ? `${p.rem}:  ${c.map(label).join('  ')}` : `${p.rem} left`; },
    col(g, i) { const p = g.p[i]; return { main: String(p.pts), out: g.outs[i], cells: [{ label: 'Finish', value: String(p.rem || p.target || '...'), tone: 'now' }, { label: 'Try', value: `${Math.min(p.k + (g.outs[i] ? 0 : 1), cfg.count(g))}/${cfg.count(g)}` }, { label: 'Hit', value: `${p.ok}` }, { label: 'Darts left', value: String(Math.max(0, cfg.darts(g) - (p.next ? 0 : p.used))) }] }; },
    rank: (g, i) => g.p[i].pts,
  };
}

const catch40 = finishing({ id: 'catch40', name: 'Catch 40', blurb: 'Finish everything from 61 to 100', how: 'Six darts at each finish from 61 to 100. Out in two darts is 3 points, in three darts 2 points, in four to six darts 1 point. The most you can score is 120.' },
  { count: () => 40, darts: () => 6, target: (_, p) => 61 + p.k, worth: (u) => (u <= 2 ? 3 : u === 3 ? 2 : 1) });
const f4160 = finishing({ id: 'f4160', name: '41 to 60', blurb: 'Three darts at each small finish', how: 'Three darts at each finish from 41 to 60. One point for every one you hit.' },
  { count: () => 20, darts: () => 3, target: (_, p) => 41 + p.k, worth: () => 1 });
const NOFIN = [159, 162, 163, 165, 166, 168, 169];
const randout = finishing({ id: 'randout', name: 'Random Checkout', blurb: 'A surprise finish every time', how: 'You get a random finish and a set number of darts to take it out. One point for each success.', opts: [pick('range', 'Finishes', 'mid', [['low', '2 to 40'], ['mid', '41 to 100'], ['high', '101 to 170'], ['all', 'All']]), pick('darts', 'Darts for each', 6, [3, 6, 9]), pick('count', 'How many', 10, [5, 10, 20, 40])] },
  {
    count: (g) => g.opts.count as number, darts: (g) => g.opts.darts as number, worth: () => 1,
    target(g, p) { const [a, b] = { low: [2, 40], mid: [41, 100], high: [101, 170], all: [2, 170] }[g.opts.range as string]!; let t = a + Math.floor(g.shared.seeds[p.k % 200] * (b - a + 1)); while (NOFIN.includes(t)) t++; return t; },
  });
const ladder = finishing({ id: 'ladder', name: 'Checkout Ladder', blurb: 'Climb one finish at a time from 121 or 81', how: 'Nine darts to take out the finish. Make it and the next one is one higher. Miss and you drop back by one, but never below the start. Your score is the highest finish you made.', opts: [pick('start', 'Start', 121, [41, 81, 121]), pick('count', 'Tries', 10, [5, 10, 20])] },
  { count: (g) => g.opts.count as number, darts: () => 9, target: (g, p) => (p as any).step ?? (g.opts.start as number), worth: () => 0, after(g, p, ok) { const q = p as any; if (ok) p.pts = Math.max(p.pts, p.target); q.step = Math.min(170, Math.max(g.opts.start as number, p.target + (ok ? 1 : -1))); while (NOFIN.includes(q.step)) q.step++; } });

// ---- party -----------------------------------------------------------------------------------------

interface PK { num: number; lives: number; armed: boolean }
const killer: Rules<PK> = {
  id: 'killer', name: 'Killer', group: 'party', min: 2, max: 8,
  blurb: 'Arm yourself, then take out your friends',
  how: "Everyone gets a random number. Hit your own double to become a killer. Killers take a life every time they hit another player's double. Last one standing wins.",
  opts: [pick('lives', 'Lives', 3, [1, 3, 5]), pick('ring', 'Counts', 2, [[2, 'Doubles'], [3, 'Trebles'], [1, 'Anywhere']]), flag('oops', 'Hitting your own double as a killer costs a life', false)],
  setup(g, rnd) { const bag = [...SECTORS]; return each(g, () => ({ num: bag.splice(Math.floor(rnd() * bag.length), 1)[0], lives: g.opts.lives as number, armed: false })); },
  dart(g, d) {
    const p = g.p[g.cur], ring = g.opts.ring as number;
    if (!d.m || (ring !== 1 && d.m !== ring)) return;
    const j = g.p.findIndex((q, i) => q.num === d.s && !g.outs[i]);
    if (j < 0) return;
    if (j === g.cur) { if (!p.armed) { p.armed = true; g.note = 'Armed'; return; } if (!g.opts.oops) return; }
    else if (!p.armed) return;
    if (--g.p[j].lives <= 0) g.outs[j] = true;
    const alive = g.outs.map((o, i) => (o ? -1 : i)).filter((i) => i >= 0);
    if (alive.length === 1) { g.shared.last = alive[0]; return alive[0] === g.cur ? 'win' : 'over'; }
    if (g.outs[g.cur]) return 'end';
  },
  aim(g) { const p = g.p[g.cur], m = g.opts.ring as number; if (g.turnDone) return []; return p.armed ? g.p.map((q, i) => ({ q, i })).filter((x) => x.i !== g.cur && !g.outs[x.i]).sort((a, b) => a.q.lives - b.q.lives).map((x) => ({ s: x.q.num, m })) : [{ s: p.num, m }]; },
  headline(g) { const p = g.p[g.cur]; return p.armed ? 'Killer! Take a life' : `Hit ${name(p.num, g.opts.ring as number)} to arm`; },
  col: (g, i) => ({ main: String(g.p[i].num), sub: g.p[i].armed ? 'Killer' : undefined, out: g.outs[i], cells: [{ label: 'Lives', value: g.p[i].lives > 0 ? '●'.repeat(g.p[i].lives) : 'Out', tone: g.p[i].lives > 1 ? undefined : 'bad' }] }),
  rank: (g, i) => (g.outs[i] ? 0 : 1),
};

const gotcha: Rules<PN> = {
  id: 'gotcha', name: 'Gotcha', group: 'party', min: 2, max: 8,
  blurb: 'Race to the target and knock others back to zero',
  how: "Count up to exactly the target. Land on another player's score and they go back to zero. Go over and the turn does not count.",
  opts: [pick('goal', 'Target', 301, [101, 201, 301, 501])],
  setup: (g) => each(g, fresh),
  startTurn: (g) => { g.p[g.cur].from = g.p[g.cur].pts; },
  dart(g, d) {
    const p = g.p[g.cur], t = g.opts.goal as number;
    if (p.pts + points(d) > t) { p.pts = p.from; g.note = 'Too many'; return 'end'; }
    p.pts += points(d); p.darts++;
    if (p.pts === t) return 'win';
    if (points(d)) g.p.forEach((q, i) => { if (i !== g.cur && q.pts === p.pts) { q.pts = 0; g.note = 'Gotcha!'; } });
  },
  aim(g) {
    if (g.turnDone) return [];
    const p = g.p[g.cur], k = 3 - g.turn.length, gaps = [(g.opts.goal as number) - p.pts, ...g.p.filter((_, i) => i !== g.cur).map((q) => q.pts - p.pts).filter((x) => x > 0).sort((a, b) => b - a)];
    for (const x of gaps) { const c = checkout(x, Math.min(k, 2), 'straight'); if (c) return c; }
    return [{ s: 20, m: 3 }];
  },
  headline: (g) => (g.turnDone && g.note ? g.note : `${(g.opts.goal as number) - g.p[g.cur].pts} to go`),
  col: (g, i) => ({ main: String(g.p[i].pts), cells: [{ label: 'To go', value: String((g.opts.goal as number) - g.p[i].pts) }] }),
  rank: (g, i) => g.p[i].pts,
};

const knockout: Rules<PK & { turn: number }> = {
  id: 'knockout', name: 'Knockout', group: 'party', min: 2, max: 8,
  blurb: 'Lowest score each round loses a life',
  how: 'Everyone throws three darts. The lowest score of the round loses a life. If everyone left ties, nobody does. Last one standing wins.',
  opts: [pick('lives', 'Lives', 3, [1, 2, 3, 5])],
  setup: (g) => each(g, () => ({ num: 0, armed: false, lives: g.opts.lives as number, turn: -1 })),
  dart: () => {},
  turnEnd(g) {
    g.p[g.cur].turn = sum(g.turn);
    if (!last(g)) return;
    const live = g.p.map((_, i) => i).filter((i) => !g.outs[i]), lo = Math.min(...live.map((i) => g.p[i].turn)), low = live.filter((i) => g.p[i].turn === lo);
    if (low.length < live.length) for (const i of low) if (--g.p[i].lives <= 0) g.outs[i] = true;
    for (const p of g.p) { p.num = p.turn; p.turn = -1; }
    if (g.outs.filter((o) => !o).length === 1) return 'over';
  },
  aim: (g) => (g.turnDone ? [] : [{ s: 20, m: 3 }]),
  headline(g) { const o = g.p.filter((q, i) => i !== g.cur && !g.outs[i] && q.turn >= 0).map((q) => q.turn); return o.length ? `Beat ${Math.min(...o)}` : 'Set the pace'; },
  col: (g, i) => ({ main: i === g.cur && !g.turnDone ? String(sum(g.turn)) : g.p[i].turn >= 0 ? String(g.p[i].turn) : g.outs[i] ? 'Out' : '...', out: g.outs[i], cells: [{ label: 'Lives', value: g.p[i].lives > 0 ? '●'.repeat(g.p[i].lives) : 'None', tone: g.p[i].lives > 1 ? undefined : 'bad' }] }),
  rank: (g, i) => (g.outs[i] ? 0 : 1),
};

export const GAMES: Rules<any>[] = [x01, cricket, clock, world, bobs, jdc, countup, marksup, ninetynine, catch40, f4160, randout, ladder, dragon, shanghai, halve, bermuda, killer, gotcha, golf, baseball, knockout];
