/** Photo to darts: find the board, flatten it, find the tips. Mirrors vision/opendarts_vision/pipeline.py. */
import { type Alignment, align } from './align';
import { view } from './change';
import { CROP, type M3, type P2, RECT_INV, at, discHomography, fitEllipse, inv, median, mul, numberPatch, rot, sectorAt, template, unit } from './geom';
import { type Flavour, type Kernels, Net, type Tensor, loadKernels } from './nn';

export interface Models { board: ArrayBuffer; tip: ArrayBuffer; number: ArrayBuffer }
export interface Frame { data: Uint8Array | Uint8ClampedArray; w: number; h: number }
/** Board mm. `ax`, `ay` point along the board from the tip towards the flight (0, 0 when unknown). `hidden` tips were inferred from the dart's body. */
export interface Tip { x: number; y: number; conf: number; ax: number; ay: number; hidden?: boolean }
/** `agree` is the share of wires that were where they should be, `moved` how far the board slipped, in mm, `view` a small picture of it, and `turned` says the 20 is on a light sector. */
export interface Look { tips: Tip[]; H: M3; agree: number; moved: number; view?: Uint8Array; turned?: boolean }
/** `read` says whether the printed numbers had a say, or only the way the board hangs. */
export interface Found { H: M3; margin: number; read: boolean; agree: number }
/** Direction of the 20 in the picture. `sure` when a person confirmed it, `turned` when it is on a light sector. */
export interface Up { x: number; y: number; sure: boolean; turned?: boolean }
export const UP: Up = { x: 0, y: -1, sure: false };

const sig = (x: number) => 1 / (1 + Math.exp(-x));
const TH = Array.from({ length: 240 }, (_, i) => (i * 1.5 * Math.PI) / 180);
const RS = [44, 56, 68, 80, 118, 128, 138, 148, 102, 165];

export class Detector {
  private frame: { p: number; n: number } = { p: 0, n: 0 };
  private f: Frame = { data: new Uint8Array(0), w: 0, h: 0 };
  private m: number;
  private th = 0;
  private flat = 0;
  private ideal: Float32Array<ArrayBuffer> | null = null;

  private constructor(private k: Kernels, readonly flavour: Flavour, private board: Net, private tip: Net, private number: Net) {
    this.m = k.alloc(64);
  }

  static async create(m: Models, only?: Flavour): Promise<Detector> {
    const { k, flavour } = await loadKernels(only);
    return new Detector(k, flavour, new Net(k, m.board), new Net(k, m.tip), new Net(k, m.number));
  }

  setFrame(f: Frame) {
    const n = f.w * f.h * 4;
    if (n > this.frame.n) this.frame = { p: this.k.alloc(n), n };
    new Uint8Array(this.k.memory.buffer, this.frame.p, n).set(f.data);
    this.f = f;
  }

  private warp(m: M3, out: number, n: number, ss: number, h = n) {
    new Float32Array(this.k.memory.buffer, this.m, 9).set(m);
    this.k.warp(this.frame.p, this.f.w, this.f.h, this.m, out, n, h, ss);
  }

  /** Small grey picture of the frame, for spotting movement. */
  thumb(tw: number, th: number): Uint8Array {
    this.th ||= this.k.alloc(160 * 160);
    this.k.thumb(this.frame.p, this.f.w, this.f.h, this.th, tw, th);
    return new Uint8Array(this.k.memory.buffer, this.th, tw * th).slice();
  }

  private px(x: number, y: number): [number, number, number] | null {
    const X = Math.round(x), Y = Math.round(y);
    if (X < 0 || Y < 0 || X >= this.f.w || Y >= this.f.h) return null;
    const i = 4 * (Y * this.f.w + X), d = this.f.data;
    return [d[i], d[i + 1], d[i + 2]];
  }

  /** Rotation, up to a multiple of 36 degrees, from the dark/light and red/green pattern. */
  private phase(H: M3): number {
    let re = 0, im = 0;
    RS.forEach((r, i) => {
      const v: (number | null)[] = TH.map((t) => { const p = this.px(...at(H, r * Math.sin(t), r * Math.cos(t))); return p && (i >= 8 ? (p[0] - p[1]) * 2 : -(p[0] + p[1] + p[2]) / 3); });
      const ok = v.filter((x) => x !== null) as number[];
      if (ok.length < 60) return;
      const mean = ok.reduce((a, b) => a + b, 0) / ok.length;
      v.forEach((x, j) => { if (x !== null) { re += ((x - mean) * Math.cos(10 * TH[j])) / ok.length; im += ((x - mean) * Math.sin(10 * TH[j])) / ok.length; } });
    });
    return Math.atan2(im, re) / 10;
  }

  /** near: a rough board position. The picture is flattened with it first, which turns a steep view into an easy one. */
  findBoard(near?: M3): M3 | null {
    const { w, h } = this.f, n = 256, s = n / Math.max(w, h), ox = (n - w * s) / 2, oy = (n - h * s) / 2;
    const Li: M3 = near ? mul(near, LOOK_INV) : [1 / s, 0, -ox / s, 0, 1 / s, -oy / s, 0, 0, 1];
    const [t] = this.board.run(n, n, (p) => this.warp(Li, p, n, near ? 1 : Math.max(1, Math.min(4, Math.round(1 / s)))));
    const g = t.w, mask = new Float32Array(g * g);
    let best = -1e9, bi = 0;
    for (let i = 0; i < g * g; i++) { mask[i] = sig(t.data[i]); if (t.data[g * g + i] > best) { best = t.data[g * g + i]; bi = i; } }
    if (sig(best) < 0.15) return null;
    const by = Math.floor(bi / g), bx = bi % g;
    let sw = 0, sx = 0, sy = 0;
    for (let y = Math.max(0, by - 2); y < Math.min(g, by + 3); y++) for (let x = Math.max(0, bx - 2); x < Math.min(g, bx + 3); x++) { const q = sig(t.data[g * g + y * g + x]); sw += q; sx += q * x; sy += q * y; }
    const bull: P2 = [(sx / sw + 0.5) * 4, (sy / sw + 0.5) * 4];
    const m = 6 / s, ok = (x: number, y: number) => { // ignore outline points that touch the edge of the photo
      const u = (x + 0.5) * 4, v = (y + 0.5) * 4, z = Li[6] * u + Li[7] * v + Li[8], X = (Li[0] * u + Li[1] * v + Li[2]) / z, Y = (Li[3] * u + Li[4] * v + Li[5]) / z;
      return z * Li[8] > 0 && X > m && X < w - m && Y > m && Y < h - m;
    };
    const pts: P2[] = [];
    for (let y = 0; y < g; y++)
      for (let x = 0; x < g; x++) {
        if (!ok(x, y)) continue;
        const a = mask[y * g + x];
        if (x + 1 < g && ok(x + 1, y)) { const b = mask[y * g + x + 1]; if (a > 0.5 !== b > 0.5) pts.push([(x + (0.5 - a) / (b - a) + 0.5) * 4, (y + 0.5) * 4]); }
        if (y + 1 < g && ok(x, y + 1)) { const b = mask[(y + 1) * g + x]; if (a > 0.5 !== b > 0.5) pts.push([(x + 0.5) * 4, (y + (0.5 - a) / (b - a) + 0.5) * 4]); }
      }
    if (pts.length < 12) return null;
    const e = fitEllipse(pts);
    if (!e) return null;
    let H = mul(Li, discHomography(e.c, e.m, bull));
    H = mul(H, rot(this.phase(H)));
    return unit(upright(H));
  }

  /**
   * One look at the board: tips in board mm, and its position with any small slip corrected. A board looks the same in a mirror and
   * turned by two numbers, so `way` picks one of the WAYS to look at it. What is seen every way is a dart.
   */
  look(H: M3, thresh = LOW, way = 0): Look {
    const n = CROP;
    this.ideal ??= template();
    let q: Alignment | null = null, small: Uint8Array, T = WAYS[way % WAYS.length], turned = false;
    const [t, body] = this.tip.run(n, n, (p) => {
      this.warp(mul(H, RECT_INV), p, n, 1);
      const flat = new Float32Array(this.k.memory.buffer, p, 3 * n * n);
      small = view(flat);
      // the networks know boards with a dark 20, so look one number further and turn the answer back
      turned = ringTurned(flat, this.ideal!);
      if (turned) T = mul(rot(Math.PI / 10), T);
      if (turned || way % WAYS.length) this.warp(mul(mul(H, T), RECT_INV), p, n, 1);
      q = align(flat, [4, 3]);
      new Float32Array(this.k.memory.buffer, p + 12 * n * n, 2 * n * n).set(this.ideal!);
    });
    const { G, agree } = q!, ok = agree >= 0.25; // too much is covered to measure a slip, so trust what we had
    const toMm = mul(T, ok ? mul(inv(G), RECT_INV) : RECT_INV);
    const tips = decode(t, body, thresh).map((d): Tip => {
      const p = at(toMm, d.x, d.y), e = at(toMm, d.x + d.ax * 20, d.y + d.ay * 20), w = Math.hypot(e[0] - p[0], e[1] - p[1]);
      return { x: p[0], y: p[1], conf: d.conf, hidden: d.hidden, ax: w > 1e-6 ? (e[0] - p[0]) / w : 0, ay: w > 1e-6 ? (e[1] - p[1]) / w : 0 };
    });
    return { tips, H: ok ? unit(mul(mul(H, T), mul(G, inv(T)))) : H, agree, moved: ok ? Math.hypot(G[2], G[5]) : 0, view: small!, turned };
  }

  /**
   * Where is the 20? There are twenty options, and the colours leave ten: a 20 is dark. Two more clues decide: the printed
   * numbers, as far as they can be read, and how boards hang, with the 20 at the top. Missing or ruined numbers add nothing, so
   * the other clues take over. Some people turn the number ring to wear the board evenly, which can leave the 20 on a light
   * sector, so numbers that are clearly readable beat the colours too.
   */
  orient(H: M3, up: Up = UP): Omit<Found, 'agree'> {
    const lp: Float32Array[] = [];
    for (let k = 0; k < 20; k++) {
      const [t] = this.number.run(32, 32, (p) => this.warp(mul(H, numberPatch(k)), p, 32, 2));
      let mx = -1e9;
      for (const v of t.data) mx = Math.max(mx, v);
      let z = 0;
      for (const v of t.data) z += Math.exp(v - mx);
      lp.push(t.data.map((v) => Math.max(-4, v - mx - Math.log(z))));
    }
    return choose(H, Array.from({ length: 20 }, (_, r) => lp.reduce((a, l, k) => a + l[sectorAt(k + r) - 1], 0)), up);
  }

  /** Looks at one picture in several ways and lets them vote. */
  study(H: M3, ways = WAYS.length): Look {
    const all = Array.from({ length: ways }, (_, w) => this.look(H, LOW, w));
    return { ...all[0], tips: vote(all.map((l) => l.tips)) };
  }

  /** From roughly right to exact. Tries a few starting points when the first does not settle. */
  refine(H: M3): { H: M3; agree: number } {
    let best = { H, agree: -1 };
    for (const [turn, size] of [[0, 1], [0, 0.94], [0, 1.06], [0.1, 1], [-0.1, 1]]) {
      let K = mul(mul(H, rot(turn)), [size, 0, 0, 0, size, 0, 0, 0, 1]), agree = 0;
      for (const reach of [[13, 7, 4, 3], [5, 3]]) { const q = align(this.flatten(K), reach); K = mul(K, q.G); agree = q.agree; }
      if (agree > best.agree) best = { H: unit(K), agree };
      if (agree > 0.55) break;
    }
    return best;
  }

  private flatten(H: M3): Float32Array {
    this.flat ||= this.k.alloc(3 * 4 * CROP * CROP);
    this.warp(mul(H, RECT_INV), this.flat, CROP, 1);
    return new Float32Array(this.k.memory.buffer, this.flat, 3 * CROP * CROP);
  }

  /** Everything needed to start scoring from this camera position. When lining up fails, flatten with what we have and look again. */
  locate(up?: Up): Found | null {
    let H = this.findBoard(), best = { H: H!, agree: 0 };
    for (let i = 0; i < 3 && H; i++) {
      const q = this.refine(H);
      if (q.agree > best.agree) best = q;
      if (q.agree > 0.45) break;
      H = this.findBoard(H);
    }
    return best.agree < 0.2 ? null : { ...this.orient(best.H, up), agree: best.agree };
  }
}

/** Is the 20 on a light sector? That happens when the number ring was turned by an odd number of sectors. */
function ringTurned(f: Float32Array, ideal: Float32Array): boolean {
  const n = CROP, m = n * n;
  let s = 0;
  for (let y = 1; y < n; y += 3) for (let x = 1; x < n; x += 3) { const i = y * n + x; s += ideal[i] * (ideal[m + i] < 0 ? (f[i] + f[m + i] + f[2 * m + i]) / 3 : f[m + i] - f[i]); }
  return s > 0;
}

/** Picks one of the twenty rotations from the votes of the printed numbers, the colours and the direction the 20 should be in. */
export function choose(H: M3, votes: number[], up: Up = UP): Omit<Found, 'agree'> {
  const v = votes.map((q, r) => {
    const K = mul(H, rot((-18 * r * Math.PI) / 180)), c = at(K, 0, 0), t = at(K, 0, 100), dx = t[0] - c[0], dy = t[1] - c[1];
    const a = (Math.acos(Math.max(-1, Math.min(1, (dx * up.x + dy * up.y) / Math.hypot(dx, dy)))) * 180) / Math.PI;
    return q - Math.min(up.sure ? 40 : 12, 0.5 * (a / (up.sure ? 6 : 10)) ** 2) - (r % 2 === (up.turned ? 1 : 0) ? 0 : up.sure ? 30 : 14);
  });
  const r = v.indexOf(Math.max(...v)), s = [...v].sort((a, b) => b - a);
  return { H: unit(mul(H, rot((-18 * r * Math.PI) / 180))), margin: s[0] - s[1], read: votes[r] - median(votes) > 8 };
}

/** The 256 x 256 view of a second look -> board mm. */
const LOOK_INV: M3 = [520 / 256, 0, -260, 0, -520 / 256, 260, 0, 0, 1];

/** Equivalent ways to look at a board: turned by two numbers at a time, every other one in a mirror. */
export const WAYS: M3[] = [[0, 0], [0, 1], [1, 0], [-1, 1], [4, 0], [5, 1], [-3, 0], [3, 1]].map(([k, m]) => mul(rot((k * Math.PI) / 5), [m ? -1 : 1, 0, 0, 0, 1, 0, 0, 0, 1]));
/** Weakest peak worth a vote. */
const LOW = 0.08;
/** How sure they have to be together: in a single photo, and while watching, when the tracker knows where the picture changed. */
export const CLEAR = 0.3, FAINT = 0.1;

/** Puts together what several looks at the same picture saw. Sure is what all of them see. */
export function vote(looks: Tip[][], thresh = CLEAR): Tip[] {
  const sum: { t: Tip; w: number; by: Set<number>; seen: number }[] = [];
  for (const { t, i } of looks.flatMap((l, i) => l.map((t) => ({ t, i }))).sort((a, b) => b.t.conf - a.t.conf)) {
    const d = (g: { t: Tip }) => Math.hypot(g.t.x - t.x, g.t.y - t.y), g = sum.filter((q) => !q.by.has(i) && d(q) < 7).sort((a, b) => d(a) - d(b))[0];
    if (!g) { sum.push({ t: { ...t }, w: t.conf, by: new Set([i]), seen: t.hidden ? 0 : t.conf }); continue; }
    g.w += t.conf; g.by.add(i); if (!t.hidden) g.seen += t.conf;
    g.t.x += ((t.x - g.t.x) * t.conf) / g.w; g.t.y += ((t.y - g.t.y) * t.conf) / g.w;
  }
  return sum.map(({ t, w, seen }) => ({ ...t, conf: w / looks.length, hidden: seen < w / 2 })).filter((t) => t.conf > thresh).sort((a, b) => b.conf - a.conf);
}
const HIDDEN = 24;
/** ... and only on the scoring part of the board, in flattened pixels, because anywhere else it scores nothing. */
const REACH = 196;

/** Tips from the score map, backed up by the votes of the dart bodies. Works in pixels of the flattened view. */
export function decode(t: Tensor, body: Tensor, thresh: number) {
  // four sub-cells are packed into channels
  const g = t.w * t.h, W = t.w * 2, Hh = t.h * 2, d = t.data, lt = Math.log(LOW / (1 - LOW));
  const cell = (x: number, y: number) => ((y & 1) * 2 + (x & 1)) * g + (y >> 1) * t.w + (x >> 1);
  let tips: { x: number; y: number; conf: number; ax: number; ay: number; hidden?: boolean }[] = [];
  for (let c = 0; c < 4; c++)
    for (let i = 0; i < g; i++) {
      const v = d[c * g + i];
      if (v <= lt) continue;
      const x = (i % t.w) * 2 + (c & 1), y = Math.floor(i / t.w) * 2 + (c >> 1);
      let peak = true;
      for (let e = -1; e <= 1 && peak; e++) for (let q = -1; q <= 1; q++) { const X = x + q, Y = y + e; if ((q || e) && X >= 0 && Y >= 0 && X < W && Y < Hh && d[cell(X, Y)] > v) { peak = false; break; } }
      if (!peak) continue;
      const j = cell(x, y);
      tips.push({ x: (x + d[4 * g + j] + 0.5) * 2, y: (y + d[8 * g + j] + 0.5) * 2, conf: sig(v), ax: 0, ay: 0 });
    }
  // votes: where each body cell thinks its tip is
  const n = body.w * body.h, b = body.data, V: { cx: number; cy: number; x: number; y: number; far: number; w: number; free: boolean }[] = [];
  for (let i = 0; i < n; i++) {
    if (b[i] <= 0) continue;
    const cx = ((i % body.w) + 0.5) * 4, cy = (Math.floor(i / body.w) + 0.5) * 4, dx = b[n + i] * 32, dy = b[2 * n + i] * 32, far = Math.hypot(dx, dy);
    V.push({ cx, cy, x: cx + dx, y: cy + dy, far, w: 1 / (1 + (far / 40) ** 2), free: true });
  }
  for (const q of tips) {
    let sup = 0;
    for (const v of V) if (Math.hypot(v.x - q.x, v.y - q.y) < 7 + 0.12 * v.far) sup += v.w;
    q.conf *= 0.5 + 0.5 * Math.min(1, sup / 3);
  }
  tips = tips.filter((q) => q.conf > thresh).sort((p, q) => q.conf - p.conf);
  tips = tips.filter((q, i) => !tips.slice(0, i).some((p) => Math.hypot(p.x - q.x, p.y - q.y) <= 3.2));
  const claim = (q: { x: number; y: number }) => { for (const v of V) if (Math.hypot(v.x - q.x, v.y - q.y) <= 9 + 0.2 * v.far) v.free = false; };
  tips.forEach(claim);
  // bodies whose tip nobody saw: a tight bundle of votes with no tip nearby
  for (let r = 0; r < 3; r++) {
    const F = V.filter((v) => v.free && Math.hypot(v.x - CROP / 2, v.y - CROP / 2) < REACH);
    if (F.reduce((a, v) => a + v.w, 0) < HIDDEN) break;
    let best = 0, bq = F[0];
    for (let i = 0; i < F.length; i += Math.max(1, Math.floor(F.length / 80))) { let m = 0; for (const v of F) if (Math.hypot(v.x - F[i].x, v.y - F[i].y) < 7) m += v.w; if (m > best) { best = m; bq = F[i]; } }
    if (best < HIDDEN) break;
    let sw = 0, x = 0, y = 0;
    for (const v of F) if (Math.hypot(v.x - bq.x, v.y - bq.y) < 7) { sw += v.w; x += v.w * v.x; y += v.w * v.y; }
    const q = { x: x / sw, y: y / sw, conf: 0.3, ax: 0, ay: 0, hidden: true };
    tips.push(q); claim(q);
  }
  for (const q of tips) {
    let x = 0, y = 0, m = 0;
    for (const v of V) { const ex = v.cx - q.x, ey = v.cy - q.y, e = Math.hypot(ex, ey); if (e > 6 && Math.hypot(v.x - q.x, v.y - q.y) < 7 + 0.12 * v.far) { x += ex / e; y += ey / e; m++; } }
    if (m >= 3) { const e = Math.max(1e-6, Math.hypot(x, y)); q.ax = x / e; q.ay = y / e; }
  }
  return tips;
}

/** Choose the rotation that puts the dark sector nearest the top of the picture in the 20 position. */
export function upright(H: M3): M3 {
  const c = at(H, 0, 0);
  let best = 9, out = H;
  for (let k = 0; k < 10; k++) {
    const R = mul(H, rot((36 * k * Math.PI) / 180)), p = at(R, 0, 100), v = (p[1] - c[1]) / Math.hypot(p[0] - c[0], p[1] - c[1]);
    if (v < best) { best = v; out = R; }
  }
  return out;
}
