/** Geometry used by the vision pipeline. Mirrors vision/opendarts_vision/pipeline.py. */
import { R, SECTORS } from '../engine/board';

export type M3 = [number, number, number, number, number, number, number, number, number];
export type P2 = [number, number];

export const CROP = 480;
export const EXTENT = 208;
const K = CROP / (2 * EXTENT);
/** Board mm -> flattened view pixels, and back. */
export const RECT: M3 = [K, 0, CROP / 2, 0, -K, CROP / 2, 0, 0, 1];

export const mul = (a: M3, b: M3): M3 => {
  const o = [] as unknown as M3;
  for (let i = 0; i < 3; i++) for (let j = 0; j < 3; j++) o[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j];
  return o;
};
export const inv = (m: M3): M3 => {
  const [a, b, c, d, e, f, g, h, i] = m;
  const A = e * i - f * h, B = f * g - d * i, C = d * h - e * g, D = a * A + b * B + c * C;
  return [A / D, (c * h - b * i) / D, (b * f - c * e) / D, B / D, (a * i - c * g) / D, (c * d - a * f) / D, C / D, (b * g - a * h) / D, (a * e - b * d) / D];
};
export const unit = (m: M3): M3 => m.map((v) => v / m[8]) as M3;
export const at = (m: M3, x: number, y: number): P2 => {
  const w = m[6] * x + m[7] * y + m[8];
  return [(m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w];
};
export const RECT_INV = inv(RECT);
/** Where the board should be in the flattened view: dark against light sectors, then the coloured rings. Planar, -1 to 1. Mirrors board.template() in Python. */
export function template(x0 = 0, y0 = 0, w = CROP, h = CROP): Float32Array<ArrayBuffer> {
  const out = new Float32Array(2 * w * h), soft = (d: number) => Math.max(0, Math.min(1, d / 1.2 + 0.5));
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const X = (x + x0) / K - EXTENT, Y = EXTENT - (y + y0) / K, r = Math.hypot(X, Y), i = y * w + x;
      const a = Math.max(-1, Math.min(1, (Math.cos(10 * Math.atan2(X, Y)) * r) / 12)) * soft(R.d1 - r) * soft(r - R.outer);
      const ring = Math.min(1, soft(R.bull - r) + soft((R.t1 - R.t0) / 2 - Math.abs(r - (R.t0 + R.t1) / 2)) + soft((R.d1 - R.d0) / 2 - Math.abs(r - (R.d0 + R.d1) / 2)));
      out[i] = a; out[w * h + i] = 2 * ring - 1;
    }
  return out;
}
/** Turn board coordinates clockwise by a radians. */
export const rot = (a: number): M3 => [Math.cos(a), Math.sin(a), 0, -Math.sin(a), Math.cos(a), 0, 0, 0, 1];

/** Solve A x = b in place by Gaussian elimination with pivoting. */
export function solve(A: number[][], b: number[]): number[] {
  const n = b.length;
  for (let c = 0; c < n; c++) {
    let p = c;
    for (let r = c + 1; r < n; r++) if (Math.abs(A[r][c]) > Math.abs(A[p][c])) p = r;
    [A[c], A[p]] = [A[p], A[c]];
    [b[c], b[p]] = [b[p], b[c]];
    for (let r = c + 1; r < n; r++) {
      const f = A[r][c] / A[c][c];
      if (!f) continue;
      for (let k = c; k < n; k++) A[r][k] -= f * A[c][k];
      b[r] -= f * b[c];
    }
  }
  for (let c = n - 1; c >= 0; c--) {
    for (let k = c + 1; k < n; k++) b[c] -= A[c][k] * b[k];
    b[c] /= A[c][c];
  }
  return b;
}

const zeros = (n: number) => Array.from({ length: n }, () => Array(n).fill(0) as number[]);
export const median = (a: number[]) => {
  const s = [...a].sort((x, y) => x - y), n = s.length;
  return n % 2 ? s[(n - 1) / 2] : (s[n / 2 - 1] + s[n / 2]) / 2;
};

/** Centre and shape matrix [a, b, d] (symmetric [[a, b], [b, d]]) of the ellipse through the points. */
export function fitEllipse(p: P2[]): { c: P2; m: [number, number, number] } | null {
  const n = p.length;
  let mx = 0, my = 0;
  for (const q of p) { mx += q[0] / n; my += q[1] / n; }
  const all = (mx + my) / 2;
  let s = 0;
  for (const q of p) s += ((q[0] - all) ** 2 + (q[1] - all) ** 2) / (2 * n);
  s = Math.max(1e-6, Math.sqrt(s));
  const X = p.map(([a, b]) => [(a - mx) / s, (b - my) / s]);
  let w: number[] = Array(n).fill(1), v = [0, 0, 0, 0, 0];
  for (let it = 0; it < 12; it++) {
    const A = zeros(5), b = [0, 0, 0, 0, 0];
    X.forEach(([x, y], i) => {
      const r = [x * x, x * y, y * y, x, y], q = w[i];
      for (let j = 0; j < 5; j++) { b[j] += r[j] * q; for (let k = 0; k < 5; k++) A[j][k] += r[j] * r[k] * q; }
    });
    for (let j = 0; j < 5; j++) A[j][j] += 1e-9;
    v = solve(A, b);
    const [a, bb, c, d, e] = v;
    const g = X.map(([x, y]) => Math.max(1e-6, Math.hypot(2 * a * x + bb * y + d, bb * x + 2 * c * y + e)));
    const r = X.map(([x, y], i) => Math.abs(a * x * x + bb * x * y + c * y * y + d * x + e * y - 1) / g[i]);
    const k = Math.max(0.012, median(r) * 1.5);
    w = r.map((q, i) => 1 / (1 + (q / k) ** 2) / g[i] ** 2);
  }
  const [a, b, c, d, e] = v, D = 4 * a * c - b * b;
  if (D <= 0) return null;
  const cx = (b * e - 2 * c * d) / D, cy = (b * d - 2 * a * e) / D;
  const f = 1 + a * cx * cx + b * cx * cy + c * cy * cy;
  const M: [number, number, number] = [a / f, b / 2 / f, c / f];
  if (M[0] + M[2] <= 0 || M[0] * M[2] - M[1] ** 2 <= 0) return null;
  return { c: [cx * s + mx, cy * s + my], m: [M[0] / s ** 2, M[1] / s ** 2, M[2] / s ** 2] };
}

/** A disc's outline plus the image of its centre fix the homography up to turning the disc. */
export function discHomography(c: P2, m: [number, number, number], bull: P2, radius = 170): M3 {
  const det = Math.sqrt(m[0] * m[2] - m[1] * m[1]), t = Math.sqrt(m[0] + m[2] + 2 * det);
  const W = [(m[0] + det) / t, m[1] / t, m[1] / t, (m[2] + det) / t];
  const dx = bull[0] - c[0], dy = bull[1] - c[1];
  let bx = W[0] * dx + W[1] * dy, by = W[2] * dx + W[3] * dy, n = Math.hypot(bx, by);
  if (n > 0.85) { bx *= 0.85 / n; by *= 0.85 / n; n = 0.85; }
  const ux = n > 1e-6 ? bx / n : 1, uy = n > 1e-6 ? by / n : 0;
  const B: M3 = [ux, uy, 0, -uy, ux, 0, 0, 0, 1], Bt: M3 = [ux, -uy, 0, uy, ux, 0, 0, 0, 1];
  const T: M3 = [1, 0, n, 0, Math.sqrt(1 - n * n), 0, n, 0, 1];
  const dw = W[0] * W[3] - W[1] * W[2];
  const Wi: M3 = [W[3] / dw, -W[1] / dw, c[0], -W[2] / dw, W[0] / dw, c[1], 0, 0, 1];
  return unit(mul(mul(mul(mul(Wi, Bt), T), B), [1 / radius, 0, 0, 0, -1 / radius, 0, 0, 0, 1]));
}

/** Exact homography from four points. Used when the player lines the board up by hand. */
export function fromFour(src: P2[], dst: P2[]): M3 {
  const A = zeros(8), b = Array(8).fill(0) as number[];
  src.forEach(([x, y], i) => {
    const [u, v] = dst[i];
    A[2 * i] = [x, y, 1, 0, 0, 0, -x * u, -y * u]; b[2 * i] = u;
    A[2 * i + 1] = [0, 0, 0, x, y, 1, -x * v, -y * v]; b[2 * i + 1] = v;
  });
  return [...solve(A, b), 1] as unknown as M3;
}

/** 32 x 32 patch pixel -> board mm, for the printed number of sector k. */
export function numberPatch(k: number, n = 32, half = 26, r = 201): M3 {
  const a = (18 * k * Math.PI) / 180, s = (2 * half) / n, sn = Math.sin(a), cs = Math.cos(a);
  return [cs * s, -sn * s, sn * (r + half) - cs * half, -sn * s, -cs * s, cs * (r + half) + sn * half, 0, 0, 1];
}

export const sectorAt = (k: number) => SECTORS[((k % 20) + 20) % 20];
