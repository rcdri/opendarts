import { type Dart, aimPoint, hit } from './board';
import type { Aim, Game, Rules } from './types';

/** Scatter in millimetres for bot levels 1 to 10. Roughly a 25 average up to a 100 average in 501. */
export const BOT_SIGMA = [0, 62, 48, 38, 31, 25.5, 21, 17.5, 14.5, 11.5, 9];
export const BOT_NAMES = ['', 'First timer', 'Pub guest', 'Casual', 'Regular', 'League', 'County', 'Semi-pro', 'Tour card', 'Top 16', 'World champion'];

function gauss(rnd: () => number) {
  return Math.sqrt(-2 * Math.log(1 - rnd())) * Math.cos(2 * Math.PI * rnd());
}

export function throwAt(t: Aim, sigma: number, rnd: () => number = Math.random): Dart {
  const [x, y] = aimPoint(t.s, t.m);
  const d = hit(x + gauss(rnd) * sigma, y + gauss(rnd) * sigma);
  // darts that sail past the board land at the rim so they can still be drawn
  const r = Math.hypot(d.x!, d.y!);
  if (r > 215) return { s: 0, m: 0, x: (d.x! * 215) / r, y: (d.y! * 215) / r };
  return d;
}

/** Bots play every game, because every game says what is worth aiming at. */
export function botDart(r: Rules, g: Game, level: number, rnd: () => number = Math.random): Dart {
  const sigma = BOT_SIGMA[Math.max(1, Math.min(10, level))];
  let t = r.aim(g)[0] ?? { s: 20, m: 3 };
  // weak players are better off at the big part of the board than at treble 20
  if (r.id === 'x01' && t.s === 20 && t.m === 3 && sigma > 40) t = { s: 25, m: 2 };
  else if (r.id === 'x01' && t.s === 20 && t.m === 3 && sigma > 17 && sigma < 41) t = { s: 19, m: 3 };
  return throwAt(t, sigma, rnd);
}
