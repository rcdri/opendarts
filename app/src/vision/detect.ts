/** Photo to darts: find the board, flatten it, find the tips. Mirrors vision/opendarts_vision/pipeline.py. */
import { CROP, type M3, type P2, RECT, RECT_INV, at, discHomography, fitEllipse, fitHomography, inv, mul, numberPatch, rot, sectorAt, template, unit } from './geom';
import { type Flavour, type Kernels, Net, type Tensor, loadKernels } from './nn';

export interface Models { board: ArrayBuffer; tip: ArrayBuffer; number: ArrayBuffer }
export interface Frame { data: Uint8Array | Uint8ClampedArray; w: number; h: number }
/** Board mm. `ax`, `ay` point along the board from the tip towards the flight (0, 0 when unknown). `hidden` tips were inferred from the dart's body. */
export interface Tip { x: number; y: number; conf: number; ax: number; ay: number; hidden?: boolean }
export interface Look { tips: Tip[]; H: M3; res: number; shift: number; blur: number }
export interface Found { H: M3; margin: number }

const sig = (x: number) => 1 / (1 + Math.exp(-x));
const TH = Array.from({ length: 240 }, (_, i) => (i * 1.5 * Math.PI) / 180);
const RS = [44, 56, 68, 80, 118, 128, 138, 148, 102, 165];

export class Detector {
  private frame: { p: number; n: number } = { p: 0, n: 0 };
  private f: Frame = { data: new Uint8Array(0), w: 0, h: 0 };
  private m: number;
  private th = 0;
  private ideal = { key: '', t: new Float32Array(0) };
  thresh = 0.35;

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

  findBoard(): M3 | null {
    const { w, h } = this.f, n = 256, s = n / Math.max(w, h), ox = (n - w * s) / 2, oy = (n - h * s) / 2;
    const Li: M3 = [1 / s, 0, -ox / s, 0, 1 / s, -oy / s, 0, 0, 1];
    const [t] = this.board.run(n, n, (p) => this.warp(Li, p, n, Math.max(1, Math.min(4, Math.round(1 / s)))));
    const g = t.w, mask = new Float32Array(g * g);
    let best = -1e9, bi = 0;
    for (let i = 0; i < g * g; i++) { mask[i] = sig(t.data[i]); if (t.data[g * g + i] > best) { best = t.data[g * g + i]; bi = i; } }
    if (sig(best) < 0.15) return null;
    const by = Math.floor(bi / g), bx = bi % g;
    let sw = 0, sx = 0, sy = 0;
    for (let y = Math.max(0, by - 2); y < Math.min(g, by + 3); y++) for (let x = Math.max(0, bx - 2); x < Math.min(g, bx + 3); x++) { const q = sig(t.data[g * g + y * g + x]); sw += q; sx += q * x; sy += q * y; }
    const bull: P2 = [(sx / sw + 0.5) * 4, (sy / sw + 0.5) * 4];
    const m = 6 / s, ok = (x: number, y: number) => { const X = ((x + 0.5) * 4 - ox) / s, Y = ((y + 0.5) * 4 - oy) / s; return X > m && X < w - m && Y > m && Y < h - m; };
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

  /** One look at the flattened board. `roi` limits the work to part of it (flattened pixels, multiples of 32). */
  look(H: M3, roi?: { x: number; y: number; w: number; h: number }): Look {
    const r = roi ?? { x: 0, y: 0, w: CROP, h: CROP };
    const toPhoto = mul(H, RECT_INV), m = mul(toPhoto, [1, 0, r.x, 0, 1, r.y, 0, 0, 1]);
    const key = `${r.x},${r.y},${r.w},${r.h}`;
    if (this.ideal.key !== key) this.ideal = { key, t: template(r.x, r.y, r.w, r.h) };
    const [t, f, body] = this.tip.run(r.h, r.w, (p) => { this.warp(m, p, r.w, 1, r.h); new Float32Array(this.k.memory.buffer, p + 12 * r.w * r.h, 2 * r.w * r.h).set(this.ideal.t); });
    // alignment
    const a: P2[] = [], b: P2[] = [], w: number[] = [], fn = f.w * f.h;
    let shift = 0, blur = 0, cnt = 0;
    for (let y = 0; y < f.h; y++)
      for (let x = 0; x < f.w; x++) {
        const i = y * f.w + x, cx = (x + 0.5) * 16 + r.x, cy = (y + 0.5) * 16 + r.y;
        if (Math.hypot(cx - 240, cy - 240) >= 225) continue;
        const dx = f.data[i] * 16, dy = f.data[fn + i] * 16, s = Math.max(-4, Math.min(4, f.data[2 * fn + i]));
        a.push([cx, cy]); b.push([cx + dx, cy + dy]); w.push(Math.exp(-2 * s));
        shift += (Math.abs(dx) + Math.abs(dy)) / 2; blur += Math.exp(s); cnt++;
      }
    const fit = roi ? { H: [1, 0, 0, 0, 1, 0, 0, 0, 1] as M3, res: 0 } : fitHomography(a, b, w);
    const toMm = mul(RECT_INV, fit.H);
    const tips = decode(t, body, this.thresh).map((q): Tip => {
      const p = at(toMm, q.x + r.x, q.y + r.y), e = at(toMm, q.x + r.x + q.ax * 20, q.y + r.y + q.ay * 20), n = Math.hypot(e[0] - p[0], e[1] - p[1]);
      return { x: p[0], y: p[1], conf: q.conf, hidden: q.hidden, ax: n > 1e-6 ? (e[0] - p[0]) / n : 0, ay: n > 1e-6 ? (e[1] - p[1]) / n : 0 };
    });
    return { tips, H: unit(mul(mul(mul(H, RECT_INV), inv(fit.H)), RECT)), res: fit.res, shift: shift / cnt, blur: blur / cnt };
  }

  /** Vote on which of the ten colour-compatible rotations agrees with the printed numbers. */
  orient(H: M3): Found {
    const lp: Float32Array[] = [];
    for (let k = 0; k < 20; k++) {
      const [t] = this.number.run(32, 32, (p) => this.warp(mul(H, numberPatch(k)), p, 32, 2));
      let mx = -1e9;
      for (const v of t.data) mx = Math.max(mx, v);
      let z = 0;
      for (const v of t.data) z += Math.exp(v - mx);
      lp.push(t.data.map((v) => Math.max(-4, v - mx - Math.log(z))));
    }
    const votes = Array.from({ length: 10 }, (_, r) => lp.reduce((a, l, k) => a + l[sectorAt(k + 2 * r) - 1], 0));
    const r = votes.indexOf(Math.max(...votes)), s = [...votes].sort((a, b) => b - a);
    return { H: unit(mul(H, rot((-36 * r * Math.PI) / 180))), margin: s[0] - s[1] };
  }

  /** Everything needed to start scoring from this camera position. */
  locate(): Found | null {
    let H = this.findBoard();
    if (!H) return null;
    let q: Look | null = null;
    for (let i = 0; i < 2; i++) { q = this.look(H); H = q.H; }
    if (q!.res > 4 || q!.shift > 12) return null;
    const o = this.orient(H);
    return o.margin > 4 ? o : { H, margin: 0 };
  }
}

const LOW = 0.08;
const HIDDEN = 6;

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
    const F = V.filter((v) => v.free);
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
