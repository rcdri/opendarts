/**
 * Exact board alignment without a network. Every wire's place on a real board is known, so look for each one near where
 * it should be and fit the camera position to all of them at once. Wires hidden by darts, glare or damage are voted
 * down. Mirrors vision/opendarts_vision/align.py.
 */
import { R } from '../engine/board';
import { CROP, type M3, RECT, median, mul, solve, unit } from './geom';

const STEP = 0.5;
interface Probe { x: number; y: number; nx: number; ny: number; red: boolean; sign: number; lim: number; b: number[] }

const MODEL: Probe[] = (() => {
  const out: Probe[] = [], add = (x: number, y: number, nx: number, ny: number, red: boolean, sign: number, lim: number) => {
    const u = x / 170, v = y / 170, q = u * nx + v * ny;
    out.push({ x, y, nx, ny, red, sign, lim, b: [nx, ny, u * nx, v * nx, u * ny, v * ny, u * q, v * q] });
  };
  const rad = Math.PI / 180;
  for (let k = 0; k < 20; k++) {
    const a = (18 * k + 9) * rad, s = k % 2 ? -1 : 1;
    for (const [r0, r1, st] of [[30, 93, 5], [112, 157, 4]]) for (let r = r0; r < r1; r += st) add(r * Math.sin(a), r * Math.cos(a), Math.cos(a), -Math.sin(a), false, s, r * 0.26);
    for (const da of [-6, -2, 2, 6]) {
      const c = (18 * k + da) * rad;
      for (const [r, e] of [[R.t0, 1], [R.t1, -1], [R.d0, 1], [R.d1, -1]]) add(r * Math.sin(c), r * Math.cos(c), Math.sin(c), Math.cos(c), true, s * e, 8);
    }
    if (k % 2 === 0) { const c = 18 * k * rad; add(R.outer * Math.sin(c), R.outer * Math.cos(c), Math.sin(c), Math.cos(c), true, 1, 4.5); add(R.bull * Math.sin(c), R.bull * Math.cos(c), Math.sin(c), Math.cos(c), true, -1, 4); }
  }
  return out;
})();

/** Gaussian blur with sigma 0.8 of a CROP x CROP plane, edges mirrored. */
function soften(a: Float32Array): Float32Array {
  const n = CROP, K = 3, w = Array.from({ length: 2 * K + 1 }, (_, i) => Math.exp(-((i - K) ** 2) / (2 * 0.64))), s = w.reduce((p, q) => p + q, 0), t = new Float32Array(n * n), o = new Float32Array(n * n);
  const at = (i: number) => (i < 0 ? -i : i >= n ? 2 * n - 2 - i : i);
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) { let v = 0; if (x >= K && x < n - K) for (let k = -K; k <= K; k++) v += w[k + K] * a[y * n + x + k]; else for (let k = -K; k <= K; k++) v += w[k + K] * a[y * n + at(x + k)]; t[y * n + x] = v / s; }
  for (let y = 0; y < n; y++) for (let k = -K; k <= K; k++) { const q = at(y + k) * n, f = w[k + K] / s; for (let x = 0; x < n; x++) o[y * n + x] += f * t[q + x]; }
  return o;
}

export interface Alignment { G: M3; agree: number; res: number; moved: number }

/** rgb: the flattened view, planar, -1 to 1. Returns G, which takes true board mm to believed board mm. */
export function align(rgb: Float32Array, reach = [13, 7, 4, 3]): Alignment {
  const n = CROP * CROP, lum = new Float32Array(n), red = new Float32Array(n);
  for (let i = 0; i < n; i++) { const r = rgb[i] * 127.5 + 127.5, g = rgb[n + i] * 127.5 + 127.5, b = rgb[2 * n + i] * 127.5 + 127.5; lum[i] = (r + g + b) / 3; red[i] = r - g; }
  const S = [soften(lum), soften(red)], m = MODEL.length;
  let G: M3 = [1, 0, 0, 0, 1, 0, 0, 0, 1], res: number[] = [], base: number[] = [], p: number[] = [];
  const x = new Array<number>(m), v = new Array<number>(m), ok = new Array<boolean>(m);
  reach.forEach((far, it) => {
    const w = it ? 2.5 : 3.5, half = Math.round((far + w + 1) / STEP), len = 2 * half + 1, gap = 1 / STEP, wid = Math.floor(w / STEP), A = mul(RECT, G), c = new Float64Array(len + 1);
    MODEL.forEach((q, k) => {
      const s = S[q.red ? 1 : 0];
      for (let i = 0; i < len; i++) {
        const o = (i - half) * STEP, X = q.x + q.nx * o, Y = q.y + q.ny * o, z = A[6] * X + A[7] * Y + A[8];
        const fx = Math.max(0, Math.min(CROP - 1.001, (A[0] * X + A[1] * Y + A[2]) / z)), fy = Math.max(0, Math.min(CROP - 1.001, (A[3] * X + A[4] * Y + A[5]) / z)), ix = fx | 0, iy = fy | 0, ax = fx - ix, ay = fy - iy, j = iy * CROP + ix;
        c[i + 1] = c[i] + (1 - ay) * ((1 - ax) * s[j] + ax * s[j + 1]) + ay * ((1 - ax) * s[j + CROP] + ax * s[j + CROP + 1]);
      }
      const lim = Math.min(far, q.lim), i0 = gap + wid, i1 = len - gap - wid;
      const edge = (i: number) => (i < i0 || i >= i1 || Math.abs((i - half) * STEP) > lim ? -1e9 : ((c[i + gap + wid + 1] - c[i + gap + 1] - c[i - gap] + c[i - gap - wid]) / wid) * q.sign);
      let b = -1e10, bi = i0;
      for (let i = i0; i < i1; i++) { const e = edge(i); if (e > b) { b = e; bi = i; } }
      const l = edge(bi - 1), r = edge(bi + 1), den = l - 2 * b + r;
      v[k] = b;
      ok[k] = l > -1e8 && r > -1e8;
      x[k] = (bi - half) * STEP + (ok[k] && den < -1e-6 ? ((0.5 * (l - r)) / den) * STEP : 0);
    });
    const sc = [false, true].map((f) => median(v.filter((_, k) => MODEL[k].red === f).map((z) => Math.max(0, z))) + 2);
    base = v.map((z, k) => (ok[k] ? Math.max(0, Math.min(1.5, z / sc[MODEL[k].red ? 1 : 0])) : 0));
    let h = base.map(() => 1);
    for (let r = 0; r < 8; r++) {
      const M = Array.from({ length: 8 }, (_, i) => Array.from({ length: 8 }, (_, j) => (i === j ? (i < 6 ? 1e-3 : 0.5) : 0))), y = Array(8).fill(0) as number[];
      for (let k = 0; k < m; k++) { const q = base[k] * h[k], b = MODEL[k].b; if (q < 1e-9) continue; for (let i = 0; i < 8; i++) { const t = q * b[i]; y[i] += t * x[k]; for (let j = 0; j < 8; j++) M[i][j] += t * b[j]; } }
      p = solve(M, y);
      res = MODEL.map((q, k) => Math.abs(q.b.reduce((a, t, i) => a + t * p[i], 0) - x[k]));
      const good = res.filter((_, k) => base[k] > 0.3), t = Math.max(0.35, good.length ? 1.5 * median(good) : 9);
      h = res.map((q) => 1 / (1 + (q / t) ** 2) ** 2);
    }
    const s = 170;
    G = unit(mul(G, [1 + p[2] / s, p[3] / s, p[0], p[4] / s, 1 + p[5] / s, p[1], -p[6] / s ** 2, -p[7] / s ** 2, 1]));
  });
  return { G, agree: res.filter((q, k) => q < 1 && base[k] > 0.25).length / m, res: median(res), moved: Math.max(...p.map(Math.abs)) };
}
