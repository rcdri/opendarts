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

/** The difference between two views of the same board, on a scale of 0 to 255. */
export class Change {
  private d = new Float32Array(VIEW * VIEW);
  /** What changes everywhere, because of noise or the light. */
  readonly usual: number;
  constructor(now: Uint8Array, base: Uint8Array) {
    for (let ch = 0; ch < 3; ch++) {
      let a = 0, b = 0;
      for (let i = ch; i < now.length; i += 3) { a += now[i]; b += base[i]; }
      const k = a / Math.max(1, b); // brightness and colour drift of cheap cameras
      for (let i = 0; i < this.d.length; i++) this.d[i] = Math.max(this.d[i], Math.abs(now[3 * i + ch] - k * base[3 * i + ch]));
    }
    this.usual = [...this.d].sort((a, b) => a - b)[this.d.length >> 1];
  }
  /** How much the picture changed around a point in board mm: the average of the five cells that changed most. */
  at(x: number, y: number): number {
    const c = CROP / VIEW, near: number[] = [], r = 16 * MM, cx = CROP / 2 + x * MM, cy = CROP / 2 - y * MM;
    for (let v = Math.max(0, Math.floor((cy - r) / c)); v < VIEW && v * c < cy + r; v++) for (let u = Math.max(0, Math.floor((cx - r) / c)); u < VIEW && u * c < cx + r; u++)
      if (Math.hypot((u + 0.5) * c - cx, (v + 0.5) * c - cy) < r) near.push(this.d[v * VIEW + u]);
    return near.sort((a, b) => b - a).slice(0, 5).reduce((a, b) => a + b, 0) / 5;
  }
  /** Is there anything new that could be a dart? */
  any(): boolean { return this.count()[0] >= 4; }
  /** How much of the board looks different, from 0 to 1. */
  share(): number { const [n, all] = this.count(); return n / all; }
  private count(): [number, number] {
    const c = CROP / VIEW, lim = Math.max(24, 5 * this.usual);
    let n = 0, all = 0;
    for (let i = 0; i < this.d.length; i++) if (Math.hypot(((i % VIEW) + 0.5) * c - CROP / 2, (Math.floor(i / VIEW) + 0.5) * c - CROP / 2) < 185 * MM) { all++; if (this.d[i] > lim) n++; }
    return [n, all];
  }
}
