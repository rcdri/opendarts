/** Dartboard geometry. Millimetres, x to the right, y up, bull at 0,0. Matches vision/opendarts_vision/board.py. */
export const SECTORS = [20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5];
export const R = { bull: 6.35, outer: 15.9, t0: 97, t1: 107, d0: 160, d1: 170, board: 225.5 };

/** One dart. `s` is the sector (25 for the bull, 0 for a miss) and `m` the multiplier. x and y are known when the camera saw it. */
export interface Dart {
  s: number;
  m: number;
  x?: number;
  y?: number;
  /** It hit the board and dropped out again, so it scores nothing. */
  fell?: boolean;
}

export const MISS: Dart = { s: 0, m: 0 };

export function hit(x: number, y: number): Dart {
  const r = Math.hypot(x, y);
  if (r <= R.bull) return { s: 25, m: 2, x, y };
  if (r <= R.outer) return { s: 25, m: 1, x, y };
  if (r > R.d1) return { s: 0, m: 0, x, y };
  const deg = ((Math.atan2(x, y) * 180) / Math.PI + 369) % 360;
  const s = SECTORS[Math.floor(deg / 18)];
  const m = r >= R.t0 && r <= R.t1 ? 3 : r >= R.d0 ? 2 : 1;
  return { s, m, x, y };
}

export const points = (d: Dart) => d.s * d.m;

export function label(d: Dart): string {
  if (!d.s || !d.m) return 'Miss';
  if (d.s === 25) return d.m === 2 ? 'Bull' : '25';
  return (d.m === 3 ? 'T' : d.m === 2 ? 'D' : '') + d.s;
}

/** Centre of a target, where a player would aim. Singles aim at the fat part outside the treble. */
export function aimPoint(s: number, m: number): [number, number] {
  if (s === 25 || s === 0) return [0, 0];
  const a = (SECTORS.indexOf(s) * 18 * Math.PI) / 180;
  const r = m === 3 ? (R.t0 + R.t1) / 2 : m === 2 ? (R.d0 + R.d1) / 2 : 133;
  return [r * Math.sin(a), r * Math.cos(a)];
}

export const same = (a: Dart, b: Dart) => a.s === b.s && a.m === b.m;
