/** The camera session: grabs frames, hands them to the vision worker and turns its answers into darts in the game. */
import { effect, signal } from '@preact/signals';
import { hit } from './engine/board';
import { perTurn } from './engine/play';
import { editing, game, match, next, replaceDart, rules, set, settings, throwDart } from './store';
import { mine, room, shareTips } from './room';
import type { Tip } from './vision/detect';
import type { M3 } from './vision/geom';
import type { Seen, Status } from './vision/tracker';
import type { FromWorker, ToWorker } from './vision/worker';

export const cam = {
  on: signal(false),
  busy: signal(false),
  error: signal(''),
  status: signal<Status | 'off'>('off'),
  H: signal<M3 | null>(null),
  /** False when the numbers on the board could not be read. */
  read: signal(true),
  size: signal<[number, number]>([1280, 720]),
  darts: signal<Seen[]>([]),
  ms: signal(0),
  flavour: signal(''),
  stream: signal<MediaStream | null>(null),
  tips: signal<Tip[]>([]),
  /** Picture being shown in demo mode. */
  still: signal(''),
};

const LONG = 1280;
let worker: Worker | null = null, ready: Promise<void> | null = null, video: HTMLVideoElement | null = null, canvas: HTMLCanvasElement | null = null, ctx: CanvasRenderingContext2D | null = null;
let demo: { imgs: HTMLImageElement[]; i: number; at: number } | null = null;
let timer = 0, waiting = false, lock: { release(): Promise<void> } | null = null;
let photoDone: ((r: Extract<FromWorker, { t: 'photo' }>) => void) | null = null;
/** Where each dart the camera reported sits in the match, so a better look can correct it. */
const placed = new Map<number, number>();
let placedIn = '';

const send = (m: ToWorker, tr: Transferable[] = []) => worker?.postMessage(m, tr);

function boot(): Promise<void> {
  return (ready ??= new Promise((ok, no) => {
    worker = new Worker(new URL('./vision/worker.ts', import.meta.url), { type: 'module' });
    worker.onerror = (e) => no(new Error(e.message || 'The scoring engine could not start'));
    worker.onmessage = (e: MessageEvent<FromWorker>) => {
      const m = e.data;
      if (m.t === 'ready') { cam.flavour.value = m.flavour; ok(); }
      else if (m.t === 'error') { cam.error.value = m.message; waiting = false; no(new Error(m.message)); }
      else if (m.t === 'photo') photoDone?.(m);
      else if (m.t === 'step') step(m);
    };
    send({ t: 'init', base: new URL('./', document.baseURI).href });
  }));
}

function step(m: Extract<FromWorker, { t: 'step' }>) {
  waiting = false;
  cam.status.value = m.step.status;
  cam.H.value = m.H;
  cam.read.value = m.read;
  cam.darts.value = m.darts;
  if (m.step.looked) { cam.ms.value = m.ms; cam.tips.value = m.step.tips; shareTips(m.step.tips); }
  for (const e of m.step.events) {
    const g = game.value, mt = match.value;
    if (e.t === 'dart' && g && mt && !mt.players[g.cur].bot && mine(mt.players[g.cur].id) && editing.value === null) {
      const i = throwDart(e.dart);
      if (i >= 0) { if (placedIn !== mt.id) placed.clear(); placedIn = mt.id; placed.set(e.id, i); }
    } else if (e.t === 'moved' && mt && placedIn === mt.id) {
      const i = placed.get(e.id), ev = i === undefined ? undefined : mt.ev[i];
      // only while the same turn is still open, and never over a correction made by hand
      if (i !== undefined && ev?.t === 'd' && ev.d.x !== undefined && !mt.ev.slice(i).some((x) => x.t === 'n')) replaceDart(i, e.dart);
    } else if (e.t === 'cleared') {
      placed.clear();
      if (g && mt && settings.value.autoNext && !g.over && g.turn.length && !mt.players[g.cur].bot && mine(mt.players[g.cur].id)) next();
    }
  }
}

function tick() {
  timer = window.setTimeout(tick, document.hidden ? 1000 : 140);
  if (waiting) return;
  const src = demo ? demoFrame() : video && video.readyState >= 2 && video.videoWidth ? video : null;
  if (!src) return;
  const sw = src instanceof HTMLVideoElement ? src.videoWidth : src.naturalWidth, sh = src instanceof HTMLVideoElement ? src.videoHeight : src.naturalHeight;
  const s = Math.min(1, LONG / Math.max(sw, sh)), w = Math.round(sw * s), h = Math.round(sh * s);
  if (!canvas || canvas.width !== w || canvas.height !== h) {
    if (canvas) send({ t: 'lock', H: null }); // the phone was turned
    canvas = document.createElement('canvas');
    canvas.width = w; canvas.height = h;
    ctx = canvas.getContext('2d', { willReadFrequently: true });
    cam.size.value = [w, h];
  }
  ctx!.drawImage(src, 0, 0, w, h);
  const buf = ctx!.getImageData(0, 0, w, h).data.buffer as ArrayBuffer;
  waiting = true;
  send({ t: 'frame', buf, w, h, now: performance.now() }, [buf]);
}

/** The next dart is only thrown once the last one has been scored and the game is ready for it. */
function demoFrame(): HTMLImageElement {
  const d = demo!, g = game.value, now = performance.now(), n = d.i % 4, scored = g ? g.turn.length : 0;
  if (cam.status.value !== 'searching' && g && !g.over && now - d.at > (n === 3 ? 3200 : 1900) && (n === 3 ? g.turnDone : scored === n || now - d.at > 6000)) {
    d.i = (d.i + 1) % d.imgs.length; d.at = now;
    cam.still.value = d.imgs[d.i].src;
  }
  return d.imgs[d.i];
}

/** Plays rendered pictures through the real scoring code, for people without a board at hand. */
export async function startDemo() {
  stopCamera();
  cam.busy.value = true;
  cam.error.value = '';
  try {
    const list = (await (await fetch('./demo/list.json')).json()) as string[];
    const imgs = await Promise.all(list.map(async (f) => { const i = new Image(); i.src = `./demo/${f}`; await i.decode(); return i; }));
    await boot();
    demo = { imgs, i: 0, at: performance.now() };
    cam.still.value = imgs[0].src;
    cam.on.value = true;
    cam.status.value = 'searching';
    tick();
  } catch { cam.error.value = 'The demo could not be loaded.'; } finally { cam.busy.value = false; }
}

export async function startCamera() {
  if (demo) stopCamera();
  if (cam.on.value || cam.busy.value) return;
  cam.busy.value = true;
  cam.error.value = '';
  try {
    if (!navigator.mediaDevices?.getUserMedia) throw new Error('This browser only allows the camera on a secure (https) page.');
    const want = { width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 15, max: 30 } }, id = settings.value.device;
    const s = await navigator.mediaDevices.getUserMedia({ audio: false, video: id ? { ...want, deviceId: { exact: id } } : { ...want, facingMode: { ideal: 'environment' } } })
      .catch((e) => { if (id) { set({ device: '' }); return navigator.mediaDevices.getUserMedia({ audio: false, video: { ...want, facingMode: { ideal: 'environment' } } }); } throw e; });
    video = document.createElement('video');
    video.muted = true; video.playsInline = true; video.srcObject = s;
    await video.play();
    cam.stream.value = s;
    s.getVideoTracks()[0].addEventListener('ended', stopCamera);
    await boot();
    cam.on.value = true;
    cam.status.value = 'searching';
    set({ camera: true });
    lock = await (navigator as any).wakeLock?.request('screen').catch(() => null) ?? null;
    tick();
  } catch (e) {
    cam.stream.value?.getTracks().forEach((t) => t.stop());
    cam.stream.value = null;
    const n = (e as DOMException).name;
    cam.error.value = n === 'NotAllowedError' ? 'The camera is blocked. Allow it in your browser settings, then try again.' : n === 'NotFoundError' ? 'No camera was found on this device.' : e instanceof Error ? e.message : String(e);
  } finally { cam.busy.value = false; }
}

export function stopCamera() {
  clearTimeout(timer);
  cam.stream.value?.getTracks().forEach((t) => t.stop());
  cam.stream.value = null;
  cam.on.value = false;
  cam.status.value = 'off';
  cam.H.value = null;
  video = null; canvas = null; waiting = false; demo = null; cam.still.value = '';
  void lock?.release().catch(() => {});
  send({ t: 'lock', H: null });
}
document.addEventListener('visibilitychange', () => { if (!document.hidden && cam.on.value) void (navigator as any).wakeLock?.request('screen').then((l: typeof lock) => (lock = l), () => {}); });

export const relock = (H: M3 | null) => { cam.H.value = H; send({ t: 'lock', H, sure: true }); };
room.onTips = (tips) => send({ t: 'other', tips, at: 0 });

export async function readPhoto(file: Blob) {
  await boot();
  const url = URL.createObjectURL(file), img = new Image();
  try { img.src = url; await img.decode(); } finally { URL.revokeObjectURL(url); }
  const s = Math.min(1, 1600 / Math.max(img.naturalWidth, img.naturalHeight)), c = document.createElement('canvas');
  c.width = Math.round(img.naturalWidth * s); c.height = Math.round(img.naturalHeight * s);
  const x = c.getContext('2d')!;
  x.drawImage(img, 0, 0, c.width, c.height);
  const buf = x.getImageData(0, 0, c.width, c.height).data.buffer as ArrayBuffer;
  const r = await new Promise<Extract<FromWorker, { t: 'photo' }>>((ok) => { photoDone = ok; send({ t: 'photo', buf, w: c.width, h: c.height }, [buf]); });
  return { ...r, w: c.width, h: c.height, src: c.toDataURL('image/jpeg', 0.85), darts: r.tips.map((t) => hit(t.x, t.y)) };
}

// tell the tracker how many darts the current turn still expects
let turnKey = '';
effect(() => {
  const g = game.value, m = match.value, r = rules.value;
  if (!cam.on.value || !g || !m || !r) return;
  const bot = !!m.players[g.cur].bot || !mine(m.players[g.cur].id), n = g.over || g.turnDone || bot ? 0 : perTurn(r, g) - g.turn.length;
  const key = `${m.id}:${m.ev.filter((e) => e.t === 'n').length}`, fresh = key !== turnKey;
  turnKey = key;
  send({ t: 'room', n, fresh, keep: true });
});
