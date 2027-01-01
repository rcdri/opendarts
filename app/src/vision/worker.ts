/** Runs the detector and tracker away from the main thread, so scoring never makes the screen stutter. */
import { Detector, type Frame, type Models, type Tip } from './detect';
import type { M3 } from './geom';
import { fuse } from './fuse';
import { type Seen, type Step, Tracker } from './tracker';

export type ToWorker =
  | { t: 'init'; base: string }
  | { t: 'frame'; buf: ArrayBuffer; w: number; h: number; now: number }
  | { t: 'photo'; buf: ArrayBuffer; w: number; h: number }
  | { t: 'lock'; H: M3 | null; sure?: boolean }
  | { t: 'room'; n: number; fresh?: boolean; keep?: boolean }
  | { t: 'other'; tips: Tip[]; at: number };
export type FromWorker =
  | { t: 'ready'; flavour: string }
  | { t: 'error'; message: string }
  | { t: 'step'; step: Step; H: M3 | null; read: boolean; soon: boolean; darts: Seen[]; ms: number; buf: ArrayBuffer }
  | { t: 'photo'; H: M3 | null; tips: Tip[]; sure: boolean; ms: number };

const post = (m: FromWorker, tr: Transferable[] = []) => (self as unknown as Worker).postMessage(m, tr);
let det: Detector | null = null, tr: Tracker | null = null, other: { tips: Tip[]; at: number } | null = null;

async function init(base: string) {
  const get = async (n: string) => { const r = await fetch(`${base}models/${n}.odn`); if (!r.ok) throw new Error(`Could not load the ${n} model`); return r.arrayBuffer(); };
  const [board, tip, number] = await Promise.all([get('board'), get('tip'), get('number')]);
  det = await Detector.create({ board, tip, number } as Models);
  tr = new Tracker(det);
  tr.merge = (t) => (other && Date.now() - other.at < 1500 ? fuse(t, other.tips) : t);
  post({ t: 'ready', flavour: det.flavour });
}

self.onmessage = async (e: MessageEvent<ToWorker>) => {
  const m = e.data;
  try {
    if (m.t === 'init') return await init(m.base);
    if (!det || !tr) return;
    if (m.t === 'frame') {
      const t0 = performance.now(), f: Frame = { data: new Uint8ClampedArray(m.buf), w: m.w, h: m.h }, step = tr.push(f, m.now);
      post({ t: 'step', step, H: tr.H, read: tr.read, soon: tr.soon, darts: tr.darts.filter((d) => !d.fell), ms: performance.now() - t0, buf: m.buf }, [m.buf]);
    } else if (m.t === 'photo') {
      const t0 = performance.now();
      det.setFrame({ data: new Uint8ClampedArray(m.buf), w: m.w, h: m.h });
      const q = det.locate(), l = q && det.study(q.H, det.flavour === 'scalar' ? 2 : 8);
      post({ t: 'photo', H: l?.H ?? null, tips: l?.tips ?? [], sure: !!q && q.read, ms: performance.now() - t0 });
    } else if (m.t === 'lock') { if (m.H) { tr.lock(m.H, m.sure); tr.read = true; } else tr.forget(); }
    else if (m.t === 'room') { tr.room = m.n; if (m.fresh) tr.reset(m.keep); }
    else if (m.t === 'other') other = { tips: m.tips, at: Date.now() };
  } catch (x) {
    post({ t: 'error', message: x instanceof Error ? x.message : String(x) });
  }
};
