/**
 * Combining two cameras. From one viewpoint a dart is a line across the board: the tip is somewhere on that line,
 * and how far along it is the uncertain part. Two viewpoints give two lines, and the tip is where they cross.
 * Each camera's opinion is an ellipse that is narrow across the dart and long along it; multiplying the two
 * ellipses gives the crossing point, weighted by how sure each camera is.
 */
import type { Tip } from './detect';

const ACROSS = 1.4;
const spread = (t: Tip) => (t.hidden ? 12 : t.ax || t.ay ? 2.2 + 2.5 * (1 - t.conf) : 2);

type Info = { a: number; b: number; d: number };
function info(t: Tip): Info {
  const al = 1 / spread(t) ** 2, ac = 1 / (t.ax || t.ay ? ACROSS : spread(t)) ** 2;
  return { a: al * t.ax * t.ax + ac * (1 - t.ax * t.ax), b: (al - ac) * t.ax * t.ay, d: al * t.ay * t.ay + ac * (1 - t.ay * t.ay) };
}

export function combine(p: Tip, q: Tip): { tip: Tip; miss: number } {
  const A = info(p), B = info(q), S = { a: A.a + B.a, b: A.b + B.b, d: A.d + B.d }, det = S.a * S.d - S.b * S.b;
  const u = A.a * p.x + A.b * p.y + B.a * q.x + B.b * q.y, v = A.b * p.x + A.d * p.y + B.b * q.x + B.d * q.y;
  const x = (S.d * u - S.b * v) / det, y = (S.a * v - S.b * u) / det;
  const m = (i: Info, t: Tip) => i.a * (t.x - x) ** 2 + 2 * i.b * (t.x - x) * (t.y - y) + i.d * (t.y - y) ** 2;
  const best = p.conf >= q.conf ? p : q;
  return { tip: { x, y, conf: 1 - (1 - p.conf) * (1 - q.conf), ax: best.ax, ay: best.ay, hidden: p.hidden && q.hidden }, miss: m(A, p) + m(B, q) };
}

/** Pair up what two cameras saw. A dart only one of them saw is kept if that camera was reasonably sure. */
export function fuse(a: Tip[], b: Tip[]): Tip[] {
  const pairs: { i: number; j: number; tip: Tip; miss: number }[] = [];
  a.forEach((p, i) => b.forEach((q, j) => { const c = combine(p, q); if (c.miss < 14 && Math.hypot(p.x - q.x, p.y - q.y) < 40) pairs.push({ i, j, ...c }); }));
  pairs.sort((x, y) => x.miss - y.miss);
  const ua = new Set<number>(), ub = new Set<number>(), out: Tip[] = [];
  for (const p of pairs) if (!ua.has(p.i) && !ub.has(p.j)) { ua.add(p.i); ub.add(p.j); out.push(p.tip); }
  a.forEach((t, i) => { if (!ua.has(i) && t.conf > 0.5) out.push(t); });
  b.forEach((t, j) => { if (!ub.has(j) && t.conf > 0.5) out.push(t); });
  return out;
}
