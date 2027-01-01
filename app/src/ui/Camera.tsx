import { useEffect, useRef, useState } from 'preact/hooks';
import { cam, readPhoto, relock, startCamera, stopCamera } from '../camera';
import { type Dart, R, SECTORS, label, points } from '../engine/board';
import { match, set, settings } from '../store';
import { type M3, at, fromFour, mul, rot } from '../vision/geom';
import { Icon, Top } from './bits';

/** The scoring wires, bent to sit on top of the picture. */
function wires(H: M3): string {
  const ring = (r: number) => Array.from({ length: 73 }, (_, i) => { const a = (i * 5 * Math.PI) / 180, [x, y] = at(H, r * Math.sin(a), r * Math.cos(a)); return `${i ? 'L' : 'M'}${x.toFixed(1)} ${y.toFixed(1)}`; }).join('');
  const spoke = (k: number) => { const a = ((k * 18 + 9) * Math.PI) / 180, p = at(H, R.outer * Math.sin(a), R.outer * Math.cos(a)), q = at(H, R.d1 * Math.sin(a), R.d1 * Math.cos(a)); return `M${p[0].toFixed(1)} ${p[1].toFixed(1)}L${q[0].toFixed(1)} ${q[1].toFixed(1)}`; };
  return [R.bull, R.outer, R.t0, R.t1, R.d0, R.d1].map(ring).join('') + SECTORS.map((_, k) => spoke(k)).join('');
}
const GRIPS: [number, number][] = [[0, R.d1], [R.d1, 0], [0, -R.d1], [-R.d1, 0]];

function Overlay({ H, size, edit, darts, tips }: { H: M3; size: [number, number]; edit?: boolean; darts?: Dart[]; tips?: { x: number; y: number }[] }) {
  const ref = useRef<SVGSVGElement>(null), held = useRef(-1), u = Math.max(...size) / 100;
  const move = (e: PointerEvent) => {
    if (held.current < 0) return;
    const b = ref.current!.getBoundingClientRect(), k = Math.max(size[0] / b.width, size[1] / b.height);
    const p: [number, number] = [(e.clientX - b.left - b.width / 2) * k + size[0] / 2, (e.clientY - b.top - b.height / 2) * k + size[1] / 2];
    cam.H.value = fromFour(GRIPS, GRIPS.map((g, i) => (i === held.current ? p : at(H, ...g))));
  };
  return (
    <svg ref={ref} class="wires" viewBox={`0 0 ${size[0]} ${size[1]}`} onPointerMove={move} onPointerUp={() => { held.current = -1; }}>
      <path d={wires(H)} style={{ strokeWidth: u * 0.22 }} />
      {SECTORS.map((s, k) => { const a = (k * 18 * Math.PI) / 180, [x, y] = at(H, 190 * Math.sin(a), 190 * Math.cos(a)); return <text key={s} x={x} y={y} dy="0.35em" style={{ fontSize: u * 2.6 }} class={s === 20 ? 'twenty' : ''}>{s}</text>; })}
      {edit && GRIPS.map((g, i) => { const [x, y] = at(H, ...g); return <circle key={i} cx={x} cy={y} r={u * 2.4} class="grip" onPointerDown={(e) => { held.current = i; (e.currentTarget.ownerSVGElement as SVGSVGElement).setPointerCapture(e.pointerId); }} />; })}
      {(darts ?? tips ?? []).map((t, i) => { const [x, y] = at(H, t.x!, t.y!); return <g key={i} class="found"><circle cx={x} cy={y} r={u * 0.9} />{darts && <text x={x} y={y - u * 2} style={{ fontSize: u * 3.4 }}>{label(darts[i])}</text>}</g>; })}
    </svg>
  );
}

/** Two sectors at a time: the colours already rule out everything in between. */
const turnBy = (k: number) => cam.H.value && relock(mul(cam.H.value, rot((36 * k * Math.PI) / 180)));

function Live() {
  const box = useRef<HTMLDivElement>(null), [edit, setEdit] = useState(false), [list, setList] = useState<MediaDeviceInfo[]>([]);
  const s = cam.stream.value, H = cam.H.value, size = cam.size.value;
  useEffect(() => {
    if (!s) return;
    const v = document.createElement('video');
    v.muted = true; v.playsInline = true; v.srcObject = s;
    void v.play().catch(() => {});
    box.current!.prepend(v);
    void navigator.mediaDevices.enumerateDevices().then((d) => setList(d.filter((x) => x.kind === 'videoinput')), () => {});
    return () => { v.srcObject = null; v.remove(); };
  }, [s]);
  const flat = H && (() => { const [a, b] = [at(H, 0, 100), at(H, 100, 0)], c = at(H, 0, 0), la = Math.hypot(a[0] - c[0], a[1] - c[1]), lb = Math.hypot(b[0] - c[0], b[1] - c[1]); return Math.min(la, lb) / Math.max(la, lb); })();
  const small = H && Math.hypot(at(H, 170, 0)[0] - at(H, -170, 0)[0], at(H, 170, 0)[1] - at(H, -170, 0)[1]) < 260;
  return (
    <>
      <div class="view" ref={box} style={{ aspectRatio: `${size[0]} / ${size[1]}` }}>{cam.still.value && <img src={cam.still.value} alt="Rendered board" />}{H && <Overlay H={H} size={size} edit={edit} tips={cam.darts.value} />}</div>
      <p class="status" role="status">
        {!H ? 'Looking for the board. Get the whole board in the picture.' : small ? 'Board found, but it is small in the picture. Move closer for better accuracy.' : flat && flat < 0.35 ? 'Board found. This is a very steep angle, so darts can hide each other.' : !cam.read.value ? 'Board found, but I can\'t read its numbers, so I took the top as 20. Turn it below if that is wrong.' : 'Board found. Check that the 20 sits on the 20.'}
      </p>
      {H && <div class="row">
        <button onClick={() => turnBy(-1)}><Icon n="turn" />Turn left</button>
        <button onClick={() => turnBy(1)}><span class="flip"><Icon n="turn" /></span>Turn right</button>
        <button aria-pressed={edit} onClick={() => { if (edit) relock(cam.H.value); setEdit(!edit); }}>{edit ? 'Save position' : 'Adjust by hand'}</button>
        <button onClick={() => relock(null)}>Find again</button>
      </div>}
      {list.length > 1 && <label class="field">Camera<select id="camera-device" value={settings.value.device} onChange={(e) => { set({ device: e.currentTarget.value }); stopCamera(); void startCamera(); }}><option value="">Automatic</option>{list.map((d, i) => <option key={d.deviceId} value={d.deviceId}>{d.label || `Camera ${i + 1}`}</option>)}</select></label>}
      <p class="dim">{cam.ms.value ? `Each look takes ${Math.round(cam.ms.value)} ms on this device.` : ''}</p>
      <div class="row"><a class="btn big" href={match.value ? '#/play' : '#/'}>{match.value ? 'Back to the game' : 'Done'}</a><button onClick={() => { stopCamera(); set({ camera: false }); }}>Turn camera off</button></div>
    </>
  );
}

export function Camera() {
  const [shot, setShot] = useState<Awaited<ReturnType<typeof readPhoto>> | null>(null), [busy, setBusy] = useState(false), [err, setErr] = useState('');
  const photo = async (f?: File) => { if (!f) return; setBusy(true); setErr(''); try { setShot(await readPhoto(f)); } catch (e) { setErr(e instanceof Error ? e.message : 'Could not read that picture'); } setBusy(false); };
  return (
    <main class="camera">
      <Top title="Camera" />
      {cam.on.value ? <Live /> : <>
        <ol class="steps">
          <li><b>Stand the phone near the board</b><span>Anywhere with a clear view works, even well off to one side. Straight in front is most accurate.</span></li>
          <li><b>Keep the whole board in the picture</b><span>The app finds it by itself, then watches for darts.</span></li>
          <li><b>Throw</b><span>Each dart is scored as it lands. Taking the darts out moves on to the next player.</span></li>
        </ol>
        <div class="row">
          <button class="big" disabled={cam.busy.value} onClick={startCamera}>{cam.busy.value ? 'Starting' : 'Start camera'}</button>
          <label class="btn file"><Icon n="photo" />{busy ? 'Reading' : 'Try a photo'}<input id="photo" type="file" accept="image/*" onChange={(e) => photo(e.currentTarget.files?.[0])} /></label>
        </div>
        {(cam.error.value || err) && <p class="bad" role="alert">{cam.error.value || err}</p>}
        {shot && <>
          <div class="view" style={{ aspectRatio: `${shot.w} / ${shot.h}` }}><img src={shot.src} alt="Your photo" />{shot.H && <Overlay H={shot.H} size={[shot.w, shot.h]} darts={shot.darts} />}</div>
          <p class="status" role="status" data-darts={shot.darts.map(label).join(' ')}>{!shot.H ? 'No board found in this photo.' : `${shot.darts.length ? shot.darts.map(label).join(', ') + `. Total ${shot.darts.reduce((a, d) => a + points(d), 0)}.` : 'Board found, no darts on it.'}${shot.sure ? '' : ' The numbers could not be read, so the top of the board was taken as 20.'} Took ${Math.round(shot.ms)} ms.`}</p>
        </>}
        <p class="dim">Pictures stay on this device. Nothing is uploaded.</p>
      </>}
    </main>
  );
}
