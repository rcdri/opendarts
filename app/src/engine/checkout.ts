import { R, SECTORS, type Dart, aimPoint, hit } from './board';

export type Out = 'double' | 'master' | 'straight';

interface Route {
  p: number;
  path: Dart[];
}

/** Every distinct target on the board. */
export const TARGETS: Dart[] = (() => {
  const t: Dart[] = [];
  for (const s of [...Array(20).keys()].map((i) => i + 1)) for (const m of [1, 2, 3]) t.push({ s, m });
  t.push({ s: 25, m: 1 }, { s: 25, m: 2 });
  return t;
})();

export const finishes = (d: Dart, out: Out) => d.s > 0 && (out === 'straight' || d.m === 2 || (out === 'master' && d.m === 3));

/**
 * Chance of hitting each target for a player whose darts scatter with standard deviation `sigma` mm.
 * Worked out numerically once per sigma, then cached.
 */
const cache = new Map<number, Map<string, number>>();
export function hitChances(sigma: number): Map<string, number> {
  const k = Math.round(Math.min(60, Math.max(3, sigma)));
  let c = cache.get(k);
  if (c) return c;
  c = new Map();
  const n = 14;
  // equal-probability rings of a 2D Gaussian
  const pts: [number, number][] = [];
  for (let i = 0; i < n; i++) {
    const r = k * Math.sqrt(-2 * Math.log(1 - (i + 0.5) / n));
    const na = 6 + i * 2;
    for (let j = 0; j < na; j++) pts.push([r, ((j + (i % 2) / 2) / na) * 2 * Math.PI]);
  }
  for (const t of TARGETS) {
    const [x, y] = aimPoint(t.s, t.m);
    let ok = 0;
    let tot = 0;
    for (let i = 0, q = 0; i < n; i++) {
      const na = 6 + i * 2;
      for (let j = 0; j < na; j++, q++) {
        const [r, a] = pts[q];
        const h = hit(x + r * Math.cos(a), y + r * Math.sin(a));
        const good = h.s === t.s && (t.m === 1 ? h.m === 1 || (t.s === 25 && h.m === 2) : h.m === t.m);
        if (good) ok += 1 / na;
        tot += 1 / na;
      }
    }
    c.set(`${t.s}:${t.m}`, ok / tot);
  }
  cache.set(k, c);
  return c;
}

const routes = new Map<string, (Route | null)[][]>();

function table(out: Out, sigma: number): (Route | null)[][] {
  const key = `${out}:${Math.round(sigma)}`;
  const have = routes.get(key);
  if (have) return have;
  const ch = hitChances(sigma);
  const T: (Route | null)[][] = [Array(181).fill(null)];
  for (let k = 1; k <= 3; k++) {
    const row: (Route | null)[] = Array(181).fill(null);
    for (let rem = 1; rem <= 180; rem++) {
      let best: Route | null = null;
      for (const t of TARGETS) {
        const left = rem - t.s * t.m;
        if (left < 0 || (left === 1 && out !== 'straight')) continue;
        const p = ch.get(`${t.s}:${t.m}`)!;
        let r: Route | null = null;
        if (left === 0) {
          if (finishes(t, out)) r = { p, path: [t] };
        } else {
          const next = T[k - 1][left];
          if (next) r = { p: p * next.p, path: [t, ...next.path] };
        }
        // fewer darts is worth a lot: leftover darts are second chances
        if (r) {
          const v = r.p * (1 + 0.55 * (k - r.path.length));
          const b = best ? best.p * (1 + 0.55 * (k - best.path.length)) : -1;
          if (v > b + 1e-9) best = r;
        }
      }
      row[rem] = best;
    }
    T.push(row);
  }
  routes.set(key, T);
  return T;
}

/** Best way to finish `rem` with `darts` darts in hand, or null if it cannot be done. Pass the player's own scatter for tailored advice. */
export function checkout(rem: number, darts = 3, out: Out = 'double', sigma = 14): Dart[] | null {
  if (rem < 1 || rem > 180 || darts < 1) return null;
  return table(out, sigma)[Math.min(3, darts)][rem]?.path ?? null;
}

/** What to throw at with no finish on: score heavily, but leave a finish. */
export function setup(rem: number, darts: number, out: Out = 'double'): Dart {
  const t20 = { s: 20, m: 3 };
  if (rem > 230 || darts > 1) return rem - 60 > 1 ? t20 : { s: 1, m: 1 };
  for (const t of [t20, { s: 19, m: 3 }, { s: 18, m: 3 }, { s: 17, m: 3 }, { s: 20, m: 1 }, { s: 19, m: 1 }]) if (checkout(rem - t.s * t.m, 3, out)) return t;
  return t20;
}

/** Where should this player aim for the highest average score? Follows Tibshirani, Price and Taylor, "A statistician plays darts" (2011). */
export function bestAim(sigma: number, bias: [number, number] = [0, 0]): { x: number; y: number; mean: number } {
  const step = Math.min(5, Math.max(1.5, sigma / 4)); // the beds are only 10 mm wide
  const n = Math.ceil(R.d1 / step);
  const w: [number, number, number][] = [];
  const m = Math.ceil((2.6 * sigma) / step);
  let sum = 0;
  for (let i = -m; i <= m; i++)
    for (let j = -m; j <= m; j++) {
      const q = Math.exp(-((i * i + j * j) * step * step) / (2 * sigma * sigma));
      w.push([i, j, q]);
      sum += q;
    }
  const N = 2 * (n + m) + 1;
  const map = new Float32Array(N * N);
  for (let i = 0; i < N; i++)
    for (let j = 0; j < N; j++) {
      const h = hit((i - n - m) * step, (j - n - m) * step);
      map[i * N + j] = h.s * h.m;
    }
  let best = { x: 0, y: 0, mean: -1 };
  for (let i = -n; i <= n; i++)
    for (let j = -n; j <= n; j++) {
      if (i * i + j * j > n * n) continue;
      let v = 0;
      for (const [a, b, q] of w) v += q * map[(i + a + n + m) * N + (j + b + n + m)];
      v /= sum;
      if (v > best.mean) best = { x: i * step - bias[0], y: j * step - bias[1], mean: v };
    }
  return best;
}

export const sectorCount = SECTORS.length;
