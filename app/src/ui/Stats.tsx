import { useEffect, useMemo, useRef, useState } from 'preact/hooks';
import { type Dart, hit, label } from '../engine/board';
import { bestAim } from '../engine/checkout';
import type { Visit } from '../engine/games';
import { replay, rulesOf } from '../engine/play';
import { dartsOf, grouping, x01Stats } from '../engine/stats';
import type { Match } from '../engine/types';
import { addMatches, forget, history, loadHistory, players } from '../store';
import { Board } from './Board';
import { Icon, Top } from './bits';

const day = (t: number) => new Date(t).toLocaleDateString(undefined, { day: 'numeric', month: 'short' });

/** One line: the 3-dart average over your last matches. */
function Trend({ pts }: { pts: { at: number; avg: number }[] }) {
  const ref = useRef<SVGSVGElement>(null), [w, setW] = useState(600), [i, setI] = useState<number | null>(null);
  useEffect(() => { const ro = new ResizeObserver(() => setW(ref.current?.clientWidth || 600)); ro.observe(ref.current!); return () => ro.disconnect(); }, []);
  const h = 190, L = 34, Rr = 44, T = 14, B = 26, max = Math.ceil((Math.max(...pts.map((p) => p.avg)) + 5) / 20) * 20, min = Math.max(0, Math.floor((Math.min(...pts.map((p) => p.avg)) - 5) / 20) * 20);
  const x = (k: number) => L + (k * (w - L - Rr)) / Math.max(1, pts.length - 1), y = (v: number) => h - B - ((v - min) * (h - T - B)) / (max - min || 1), ticks: number[] = [];
  for (let v = min; v <= max; v += 20) ticks.push(v);
  const near = (e: PointerEvent) => { const b = ref.current!.getBoundingClientRect(); setI(Math.max(0, Math.min(pts.length - 1, Math.round(((e.clientX - b.left - L) * (pts.length - 1)) / (w - L - Rr))))); };
  const last = pts.length - 1;
  return (
    <figure class="trend">
      <figcaption><b>Three-dart average</b> <span class="dim">last {pts.length} X01 matches</span></figcaption>
      <svg ref={ref} height={h} viewBox={`0 0 ${w} ${h}`} tabIndex={0} role="img" aria-label={`Average by match, most recent ${pts[last].avg.toFixed(1)}`} onPointerMove={near} onPointerDown={near} onPointerLeave={() => setI(null)}
        onKeyDown={(e) => { if (e.key === 'ArrowLeft') setI(Math.max(0, (i ?? last) - 1)); if (e.key === 'ArrowRight') setI(Math.min(last, (i ?? last) + 1)); }}>
        {ticks.map((t) => <g key={t}><line x1={L} x2={w - Rr} y1={y(t)} y2={y(t)} class="grid" /><text x={L - 8} y={y(t)} dy="0.35em" class="ax" text-anchor="end">{t}</text></g>)}
        <text x={L} y={h - 6} class="ax">{day(pts[0].at)}</text><text x={w - Rr} y={h - 6} class="ax" text-anchor="end">{day(pts[last].at)}</text>
        <path d={pts.map((p, k) => `${k ? 'L' : 'M'}${x(k)} ${y(p.avg)}`).join('')} class="ln" />
        <circle cx={x(last)} cy={y(pts[last].avg)} r="5" class="dot" /><text x={x(last) + 10} y={y(pts[last].avg)} dy="0.35em" class="end">{pts[last].avg.toFixed(0)}</text>
        {i !== null && <g><line x1={x(i)} x2={x(i)} y1={T} y2={h - B} class="cross" /><circle cx={x(i)} cy={y(pts[i].avg)} r="5" class="dot" /></g>}
      </svg>
      {i !== null && <div class="tip" style={{ left: `${Math.min(w - 110, Math.max(0, x(i) - 50))}px` }}><b>{pts[i].avg.toFixed(1)}</b><span>{day(pts[i].at)}</span></div>}
    </figure>
  );
}

const Tile = ({ k, v, s }: { k: string; v: string; s?: string }) => <div class="tile"><span>{k}</span><b>{v}</b>{s && <small>{s}</small>}</div>;

export function Stats() {
  useEffect(() => { void loadHistory(); }, []);
  const ms = history.value, people = useMemo(() => { const m = new Map<string, string>(); [...ms].reverse().forEach((x) => x.players.forEach((p) => { if (!p.bot) m.set(p.id, p.name); })); players.value.forEach((p) => { if (!p.bot && m.has(p.id)) m.set(p.id, p.name); }); return [...m]; }, [ms]);
  const [sel, setSel] = useState(''), id = people.some(([k]) => k === sel) ? sel : people[0]?.[0];
  const q = useMemo(() => {
    if (!id) return null;
    const visits: Visit[] = [], trend: { at: number; avg: number }[] = [], darts: Dart[] = [], turns: Dart[][] = [];
    let won = 0, played = 0;
    for (const m of [...ms].reverse()) {
      const i = m.players.findIndex((p) => p.id === id);
      if (i < 0) continue;
      const g = replay(m);
      if (m.players.length > 1) { played++; if (g.winner === i) won++; }
      if (m.game === 'x01') { const v = g.p[i].visits as Visit[], off = visits.length ? Math.max(...visits.map((z) => z.leg)) + 1 : 0; visits.push(...v.map((z) => ({ ...z, leg: z.leg + off }))); if (v.length) trend.push({ at: m.at, avg: x01Stats(v).avg }); }
      let key = '', t: Dart[] = [];
      for (const d of dartsOf(m)) { if (d.p !== i) continue; darts.push(d.d); const k = `${d.round}:${d.aim?.s}:${d.aim?.m}`; if (k !== key) { if (t.length) turns.push(t); t = []; key = k; } t.push(d.d); }
      if (t.length) turns.push(t);
    }
    const g = grouping(turns.slice(-150)), best = g && bestAim(g.sigma);
    return { s: visits.length ? x01Stats(visits) : null, trend: trend.slice(-30), darts, where: darts.filter((d) => d.x !== undefined).slice(-400), g, best, won, played };
  }, [ms, id]);
  const save = () => { const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([JSON.stringify(ms)], { type: 'application/json' })); a.download = 'opendarts-matches.json'; a.click(); };
  const load = async (f?: File) => { if (!f) return; try { const x = JSON.parse(await f.text()) as Match[]; await addMatches(x.filter((m) => m?.id && Array.isArray(m.ev) && rulesOf(m.game))); } catch { alert('That file is not an opendarts backup.'); } };
  const file = <label class="btn file">Restore backup<input id="restore" type="file" accept="application/json" onChange={(e) => load(e.currentTarget.files?.[0])} /></label>;
  if (!q) return <main class="stats"><Top title="Stats" /><div class="blank"><p>Finish a game and your numbers show up here.</p><div class="row"><a class="btn big" href="#/new/x01">Play 501</a>{file}</div></div></main>;
  const { s, g, best } = q;
  return (
    <main class="stats">
      <Top title="Stats" />
      {people.length > 1 && <div class="who" role="group" aria-label="Player">{people.map(([k, n]) => <button key={k} aria-pressed={k === id} onClick={() => setSel(k)}>{n}</button>)}</div>}
      {s && <section class="tiles">
        <Tile k="Average" v={s.avg.toFixed(1)} /><Tile k="First nine" v={s.first9.toFixed(1)} />
        <Tile k="Checkouts" v={s.outTry ? `${Math.round((100 * s.outHit) / s.outTry)}%` : '0%'} s={`${s.outHit} of ${s.outTry} darts at a finish`} />
        <Tile k="Best finish" v={s.highOut ? String(s.highOut) : 'None yet'} /><Tile k="Best leg" v={s.bestLeg ? `${s.bestLeg} darts` : 'None yet'} />
        <Tile k="180s" v={String(s.t180)} s={`${s.t140} over 140, ${s.t100} over 100`} />
        {q.played > 0 && <Tile k="Matches won" v={`${q.won} of ${q.played}`} />}
      </section>}
      {q.trend.length > 1 && <Trend pts={q.trend} />}
      {q.where.length > 0 && <section class="aim">
        <div class="heat"><Board label={`Your last ${q.where.length} darts`}>{q.where.map((d, i) => <circle key={i} cx={d.x} cy={-d.y!} r="3.4" class="b-dot" />)}{best && g && <g class="b-best"><circle cx={best.x} cy={-best.y} r={g.sigma} /><circle cx={best.x} cy={-best.y} r="3" /></g>}</Board></div>
        <div>
          <h2>{best ? `Aim at ${label(hit(best.x, best.y))}` : 'Where your darts land'}</h2>
          {g && best ? <p>Your darts land about {Math.round(g.sigma)} mm from where you aim. With that spread, the ringed spot scores the most over time, about {(best.mean * 3).toFixed(0)} a turn.</p> : <p>A few more turns with the camera on, or tapped on the board, and this will work out the best place for you to aim.</p>}
          <p class="dim">Last {q.where.length} darts with a known position.</p>
        </div>
      </section>}
      <section class="past"><h2>Matches</h2><ul>
        {ms.slice(0, 50).map((m) => { const o = replay(m); return <li key={m.id}><b>{rulesOf(m.game).name}</b><span>{m.players.map((p) => p.name).join(', ')}</span><span class="dim">{o.winner !== null && m.players.length > 1 ? `${m.players[o.winner].name} won. ` : ''}{day(m.at)}</span><button class="icon" aria-label="Delete match" onClick={() => forget(m.id)}><Icon n="x" /></button></li>; })}
      </ul><div class="row"><button onClick={save}>Save backup</button>{file}</div></section>
    </main>
  );
}
