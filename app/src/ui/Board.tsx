import { memo } from 'preact/compat';
import { useRef, useState } from 'preact/hooks';
import { type Dart, R, SECTORS, aimPoint, hit, label } from '../engine/board';
import type { Aim } from '../engine/types';

const rad = (d: number) => (d * Math.PI) / 180;
const f = (n: number) => n.toFixed(2);
/** Board mm (y up) to SVG (y down). */
export const pt = (r: number, deg: number) => `${f(r * Math.sin(rad(deg)))} ${f(-r * Math.cos(rad(deg)))}`;
export function arc(r0: number, r1: number, k: number) {
  const a = k * 18 - 9, b = a + 18;
  return `M${pt(r0, a)}L${pt(r1, a)}A${r1} ${r1} 0 0 1 ${pt(r1, b)}L${pt(r0, b)}A${r0} ${r0} 0 0 0 ${pt(r0, a)}Z`;
}

const Face = memo(({ id }: { id: string }) => (
  <g id={id}>
    <circle r="225.5" class="b-rim" />
    {SECTORS.map((s, k) => (
      <g key={s}>
        <path d={arc(R.outer, R.t0, k) + arc(R.t1, R.d0, k)} class={k % 2 ? 'b-light' : 'b-dark'} />
        <path d={arc(R.t0, R.t1, k) + arc(R.d0, R.d1, k)} class={k % 2 ? 'b-green' : 'b-red'} />
      </g>
    ))}
    <circle r={R.outer} class="b-green" />
    <circle r={R.bull} class="b-red" />
    <g class="b-wire">
      {[R.bull, R.outer, R.t0, R.t1, R.d0, R.d1].map((r) => <circle key={r} r={r} />)}
      {SECTORS.map((_, k) => <path key={k} d={`M${pt(R.outer, k * 18 + 9)}L${pt(R.d1 + 6, k * 18 + 9)}`} />)}
    </g>
    <g class="b-num">{SECTORS.map((s, k) => { const [x, y] = pt(198, k * 18).split(' '); return <text key={s} x={x} y={y} dy="0.36em">{s}</text>; })}</g>
  </g>
));

const shape = (a: Aim) => {
  if (a.s === 25) return a.m === 2 ? `M0 ${-R.bull}A${R.bull} ${R.bull} 0 1 1 -.01 ${-R.bull}Z` : `M0 ${-R.outer}A${R.outer} ${R.outer} 0 1 1 -.01 ${-R.outer}Z`;
  const k = SECTORS.indexOf(a.s);
  if (k < 0) return '';
  return a.m === 3 ? arc(R.t0, R.t1, k) : a.m === 2 ? arc(R.d0, R.d1, k) : arc(R.outer, R.t0, k) + arc(R.t1, R.d0, k);
};

/** Where to draw a dart: its real position, or the middle of the bed when it was typed in. */
export const spot = (d: Dart, i = 0): [number, number] | null => (d.x !== undefined ? [d.x, d.y!] : d.s ? (([x, y]) => [x + (i % 3) * 5 - 5, y] as [number, number])(aimPoint(d.s, d.m)) : null);

let n = 0;
interface Props { aims?: Aim[]; darts?: Dart[]; color?: string; onDart?: (d: Dart) => void; children?: any; label?: string }

export function Board({ aims = [], darts = [], color, onDart, children, label: name = 'Dartboard' }: Props) {
  const id = useRef('b' + n++).current, ref = useRef<SVGSVGElement>(null), [at, setAt] = useState<[number, number] | null>(null);
  const where = (e: PointerEvent): [number, number] => {
    const b = ref.current!.getBoundingClientRect(), k = 451 / Math.min(b.width, b.height);
    // a finger covers what it points at, so the target sits a little above it
    return [(e.clientX - b.left - b.width / 2) * k, -((e.clientY - b.top - b.height / 2) * k) + (e.pointerType === 'touch' ? 34 : 0)];
  };
  const down = (e: PointerEvent) => { if (!onDart || e.button) return; ref.current!.setPointerCapture(e.pointerId); setAt(where(e)); };
  const move = (e: PointerEvent) => { if (at) setAt(where(e)); };
  const up = () => { if (!at) return; const d = hit(...at); setAt(null); onDart!(d.s ? d : { s: 0, m: 0, x: at[0], y: at[1] }); };
  return (
    <div class="board">
      <svg ref={ref} viewBox="-225.5 -225.5 451 451" role="img" aria-label={name} class={onDart ? 'live' : ''} onPointerDown={down} onPointerMove={move} onPointerUp={up} onPointerCancel={() => setAt(null)}>
        <Face id={id} />
        {aims.map((a, i) => <path key={`${a.s}-${a.m}`} d={shape(a)} class={i ? 'b-aim' : 'b-aim first'} />)}
        {children}
        {darts.map((d, i) => { const p = spot(d, i); return p && <g key={i} class="b-dart" transform={`translate(${f(p[0])} ${f(-p[1])})`}><circle r="8.5" style={{ fill: color }} /><circle r="2.2" class="pin" /></g>; })}
        {at && <g class="b-cross"><circle cx={at[0]} cy={-at[1]} r="3" /></g>}
      </svg>
      {at && (
        <div class="loupe" style={{ [at[1] > 60 ? 'bottom' : 'top']: '0', [at[0] > 0 ? 'left' : 'right']: '0' }}>
          <svg viewBox={`${at[0] - 32} ${-at[1] - 32} 64 64`}><use href={`#${id}`} /><circle cx={at[0]} cy={-at[1]} r="1.6" class="b-pin" /></svg>
          <b>{label(hit(...at))}</b>
        </div>
      )}
    </div>
  );
}

/** Buttons for people who would rather type. */
export function Pad({ onDart }: { onDart: (d: Dart) => void }) {
  const [m, setM] = useState(1);
  const go = (s: number) => { onDart(s ? { s, m: s === 25 ? Math.min(2, m) : m } : { s: 0, m: 0 }); setM(1); };
  return (
    <div class="pad">
      <div class="mult" role="group" aria-label="Multiplier">
        {([[1, 'Single'], [2, 'Double'], [3, 'Treble']] as const).map(([v, t]) => <button key={v} aria-pressed={m === v} onClick={() => setM(v)}>{t}</button>)}
      </div>
      <div class="keys">
        {Array.from({ length: 20 }, (_, i) => <button key={i} onClick={() => go(i + 1)}>{i + 1}</button>)}
        <button class="wide" onClick={() => go(25)}>{m === 1 ? '25' : 'Bull'}</button>
        <button class="wide" onClick={() => go(0)}>Miss</button>
      </div>
    </div>
  );
}
