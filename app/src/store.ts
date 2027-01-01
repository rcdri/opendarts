/** Everything the app remembers. Small things live in localStorage, finished matches in IndexedDB. Nothing leaves the device. */
import { computed, effect, signal } from '@preact/signals';
import type { Dart } from './engine/board';
import { correct, replay, rulesOf, turnIndex, undo } from './engine/play';
import type { Ev, Match, Opts, Player } from './engine/types';

const read = <T>(k: string, d: T): T => { try { const v = localStorage.getItem('od.' + k); return v ? (JSON.parse(v) as T) : d; } catch { return d; } };
const write = (k: string, v: unknown) => { try { localStorage.setItem('od.' + k, JSON.stringify(v)); } catch { /* private mode or full: carry on without saving */ } };
function kept<T>(k: string, d: T) { const s = signal<T>(read(k, d)); effect(() => write(k, s.value)); return s; }

export const COLORS = ['#c21f32', '#0e754c', '#1d5bb8', '#8f6300', '#7a3b8f', '#0d767d', '#bd4a12', '#48566a'];
export const uid = () => Math.random().toString(36).slice(2, 10);

export interface Settings { voice: boolean; autoNext: boolean; pad: boolean; camera: boolean; device: string; relay: string }
export const settings = kept<Settings>('settings', { voice: true, autoNext: true, pad: false, camera: false, device: '', relay: '' });
export const set = (p: Partial<Settings>) => { settings.value = { ...settings.value, ...p }; };

export const players = kept<Player[]>('players', []);
export const lineup = kept<string[]>('lineup', []);
export const lastOpts = kept<Record<string, Opts>>('opts', {});
export const lastGame = kept<string>('game', 'x01');

export const match = kept<Match | null>('live', null);
export const game = computed(() => (match.value ? replay(match.value) : null));
export const rules = computed(() => (match.value ? rulesOf(match.value.game) : null));
/** Slot of the current turn that is being corrected, if any. */
export const editing = signal<number | null>(null);

/** A throwaway match for demo mode. It is never saved to the history. */
export function startDemoMatch() {
  editing.value = null;
  match.value = { id: 'demo' + uid(), game: 'x01', opts: { start: 301 }, players: [{ id: 'd1', name: 'Rosa', color: COLORS[0] }, { id: 'd2', name: 'Malik', color: COLORS[2] }], seed: 1, at: Date.now(), ev: [] };
}

export function start(gameId: string, opts: Opts, who: Player[]) {
  lastGame.value = gameId;
  lastOpts.value = { ...lastOpts.value, [gameId]: opts };
  editing.value = null;
  match.value = { id: uid(), game: gameId, opts, players: who, seed: Math.floor(Math.random() * 2 ** 31), at: Date.now(), ev: [] };
}
/** When this device has joined someone else's room, moves go to the host instead of the local match. */
export type Move = { t: 'dart'; d: Dart } | { t: 'next' } | { t: 'undo' } | { t: 'fix'; i: number; d: Dart };
export const link: { send: ((m: Move) => void) | null } = { send: null };

const push = (e: Ev) => { const m = match.value; if (m) match.value = { ...m, ev: [...m.ev, e] }; };

/** Adds a dart to the current turn. Returns its place in the event list, or -1 when no dart is expected. */
export function throwDart(d: Dart): number {
  const g = game.value, m = match.value;
  if (!g || !m || g.over) return -1;
  if (editing.value !== null) {
    if (link.send) { link.send({ t: 'fix', i: turnIndex(m.ev, editing.value), d }); editing.value = null; return -1; }
    match.value = { ...m, ev: correct(m.ev, turnIndex(m.ev, editing.value), d) };
    editing.value = null;
    return -1;
  }
  if (g.turnDone) return -1;
  if (link.send) { link.send({ t: 'dart', d }); return m.ev.length; } // where the host will put it
  push({ t: 'd', d });
  return m.ev.length;
}
export const next = () => { editing.value = null; if (link.send) return link.send({ t: 'next' }); if (game.value && !game.value.over) push({ t: 'n' }); };
export const undoLast = () => { editing.value = null; if (link.send) return link.send({ t: 'undo' }); const m = match.value; if (m) match.value = { ...m, ev: undo(m) }; };
export const replaceDart = (index: number, d: Dart) => { if (link.send) return link.send({ t: 'fix', i: index, d }); const m = match.value; if (m) match.value = { ...m, ev: correct(m.ev, index, d) }; };

// ---- history -------------------------------------------------------------------------------------------------------
let db: Promise<IDBDatabase> | null = null;
const open = () => (db ??= new Promise((ok, no) => {
  const r = indexedDB.open('opendarts', 1);
  r.onupgradeneeded = () => r.result.createObjectStore('matches', { keyPath: 'id' });
  r.onsuccess = () => ok(r.result);
  r.onerror = () => no(r.error);
}));
async function tx<T>(mode: IDBTransactionMode, f: (s: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const d = await open();
  return new Promise((ok, no) => { const r = f(d.transaction('matches', mode).objectStore('matches')); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
}
export const history = signal<Match[]>([]);
export async function loadHistory() { try { history.value = (await tx('readonly', (s) => s.getAll() as IDBRequest<Match[]>)).sort((a, b) => b.at - a.at); } catch { /* no storage */ } }
export async function forget(id: string) { await tx('readwrite', (s) => s.delete(id)); await loadHistory(); }
export async function addMatches(ms: Match[]) { for (const m of ms) await tx('readwrite', (s) => s.put(m)); await loadHistory(); }

let saved = '';
effect(() => {
  const m = match.value, g = game.value;
  if (!m || !g || m.id.startsWith('demo')) return;
  if (g.over) { saved = m.id; void tx('readwrite', (s) => s.put(m)).then(loadHistory, () => {}); }
  else if (saved === m.id) { saved = ''; void forget(m.id).catch(() => {}); } // the winning dart was undone
});
