import { CROP } from './geom';

// Did anything change on the board? A dart that landed changes the picture where it sits. A worn patch, a loose wire or
// a printed logo that looks like a dart has always been there.

/** Cells along each side of a view. */
export const VIEW = 96;
const MM = 480 / 416; // flattened pixels per mm

/** A small colour picture (RGB) of the flattened board, from three planes of -1..1. */
export function view(p: Float32Array): Uint8Array {
  const c = CROP / VIEW, n = CROP * CROP, out = new Uint8Array(3 * VIEW * VIEW);
  for (let ch = 0; ch < 3; ch++) for (let y = 0; y < VIEW; y++) for (let x = 0; x < VIEW; x++) {
    let s = 0;
    for (let v = 0; v < c; v++) { const o = ch * n + (y * c + v) * CROP + x * c; for (let u = 0; u < c; u++) s += p[o + u]; }
    out[3 * (y * VIEW + x) + ch] = Math.max(0, Math.min(255, Math.floor((s / (c * c) + 1) * 127.5 + 0.5)));
  }
  return out;
}

const C = CROP / VIEW;
/** Distance of a cell from the bull, in flattened pixels. */
const far = (i: number) => Math.hypot(((i % VIEW) + 0.5) * C - CROP / 2, (Math.floor(i / VIEW) + 0.5) * C - CROP / 2);

/** The difference between two views of the same board, on a scale of 0 to 255. */
export class Change {
  private d = new Float32Array(VIEW * VIEW);
  /** What changes everywhere, because of noise or the light. */
  readonly usual: number;
  constructor(now: Uint8Array, base: Uint8Array) {
    const n = VIEW * VIEW, diff = new Float32Array(3 * n), edge = new Float32Array(3 * n), mix: number[] = [];
    for (let ch = 0; ch < 3; ch++) {
      let a = 0, b = 0;
      for (let i = ch; i < now.length; i += 3) { a += now[i]; b += base[i]; }
      const k = a / Math.max(1, b); // brightness and colour drift of cheap cameras
      for (let i = 0; i < n; i++) {
        const x = i % VIEW, y = (i - x) / VIEW;
        let lo = 255, hi = 0, l = 255, h = 0; // darkest and lightest of the spots around it, in both pictures
        for (let v = y && y - 1; v <= y + 1 && v < VIEW; v++) for (let u = x && x - 1; u <= x + 1 && u < VIEW; u++) { const j = 3 * (v * VIEW + u) + ch, p = now[j], q = base[j]; if (p < lo) lo = p; if (p > hi) hi = p; if (q < l) l = q; if (q > h) h = q; }
        const e = Math.max(hi - lo, k * (h - l)), g = Math.abs(now[3 * i + ch] - k * base[3 * i + ch]);
        diff[3 * i + ch] = g; edge[3 * i + ch] = e;
        if (e > 60 && far(i) < 185 * MM) mix.push(g / e);
      }
    }
    // When the board wobbled, every edge on it is a little off, and how much says what to forgive. A dart is too small to matter for that.
    mix.sort((a, b) => a - b);
    const w = mix.length > 200 ? mix[Math.floor(mix.length * 0.75)] : 0, off = 2 * w * Math.max(0, Math.min(1, (w - 0.025) / 0.02));
    for (let i = 0; i < 3 * n; i++) { const j = Math.floor(i / 3); this.d[j] = Math.max(this.d[j], diff[i] - off * edge[i]); }
    this.usual = [...this.d].sort((a, b) => a - b)[n >> 1];
  }
  /** How much the picture changed around a point in board mm: the average of the five cells that changed most. */
  at(x: number, y: number, r = 16): number {
    const near: number[] = [], R = r * MM, cx = CROP / 2 + x * MM, cy = CROP / 2 - y * MM;
    for (let v = Math.max(0, Math.floor((cy - R) / C)); v < VIEW && v * C < cy + R; v++) for (let u = Math.max(0, Math.floor((cx - R) / C)); u < VIEW && u * C < cx + R; u++)
      if (Math.hypot((u + 0.5) * C - cx, (v + 0.5) * C - cy) < R) near.push(this.d[v * VIEW + u]);
    return near.sort((a, b) => b - a).slice(0, 5).reduce((a, b) => a + b, 0) / 5;
  }
  /** The same right behind the tip of a dart. A grey point on a grey field hardly shows, but the barrel does. */
  body(t: { x: number; y: number; ax: number; ay: number }): number { return t.ax || t.ay ? this.at(t.x + 28 * t.ax, t.y + 28 * t.ay, 12) : 0; }
  /** Is there anything new that could be a dart? */
  any(): boolean { return this.count()[0] >= 4; }
  /** How much of the board looks different, from 0 to 1. */
  share(): number { const [n, all] = this.count(); return n / all; }
  private count(): [number, number] {
    const lim = Math.max(24, 5 * this.usual);
    let n = 0, all = 0;
    for (let i = 0; i < this.d.length; i++) if (far(i) < 185 * MM) { all++; if (this.d[i] > lim) n++; }
    return [n, all];
  }
}
