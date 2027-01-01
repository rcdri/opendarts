/**
 * Rooms: several devices on one match. The device that opened the room owns the match; the others show it, play a seat
 * in it from somewhere else, or lend their camera as a second viewpoint. A small relay passes messages and stores nothing.
 */
import { effect, signal } from '@preact/signals';
import type { Match } from './engine/types';
import { type Move, link, match, next, replaceDart, settings, throwDart, undoLast } from './store';
import type { Tip } from './vision/detect';

type Msg = { t: 'hi' } | { t: 'state'; m: Match | null; seats: Record<string, string> } | { t: 'seat'; p: string; on: boolean; who: string } | { t: 'move'; m: Move; who: string } | { t: 'tips'; tips: Tip[] };

export const room = {
  code: signal(''),
  role: signal<'' | 'host' | 'guest'>(''),
  live: signal(false),
  error: signal(''),
  /** player id -> device playing that seat from elsewhere */
  seats: signal<Record<string, string>>({}),
  seat: signal(''),
  lending: signal(false),
  onTips: null as ((t: Tip[]) => void) | null,
};
const me = Math.random().toString(36).slice(2, 10);
let ws: WebSocket | null = null, tries = 0, stash: Match | null = null;

const url = (code: string) => {
  const base = settings.value.relay.trim() || location.origin;
  return base.replace(/^http/, 'ws').replace(/\/+$/, '') + '/room/' + encodeURIComponent(code);
};
const send = (m: Msg) => { if (ws?.readyState === 1) ws.send(JSON.stringify(m)); };
const state = () => send({ t: 'state', m: match.value, seats: room.seats.value });

/** Is this device the one playing that player? */
export const mine = (id: string) => (room.role.value === 'guest' ? room.seat.value === id : !room.seats.value[id]);
export const shareTips = (tips: Tip[]) => { if (room.lending.value) send({ t: 'tips', tips }); };

function connect() {
  const code = room.code.value, s = (ws = new WebSocket(url(code)));
  s.onopen = () => { tries = 0; room.live.value = true; room.error.value = ''; if (room.role.value === 'host') state(); else { send({ t: 'hi' }); if (room.seat.value) send({ t: 'seat', p: room.seat.value, on: true, who: me }); } };
  s.onclose = () => {
    if (ws !== s) return;
    room.live.value = false;
    room.error.value = tries ? 'No connection to the room. Trying again.' : '';
    setTimeout(() => { if (ws === s && room.code.value === code) connect(); }, Math.min(15000, 500 * 2 ** tries++));
  };
  s.onmessage = (e) => { let m: Msg; try { m = JSON.parse(e.data); } catch { return; } (room.role.value === 'host' ? host : guest)(m); };
}

function host(m: Msg) {
  if (m.t === 'hi') state();
  else if (m.t === 'seat') { const q = { ...room.seats.value }; if (m.on) q[m.p] = m.who; else if (q[m.p] === m.who) delete q[m.p]; room.seats.value = q; }
  else if (m.t === 'tips') room.onTips?.(m.tips);
  else if (m.t === 'move') {
    const d = m.m;
    if (!Object.values(room.seats.value).includes(m.who)) return;
    if (d.t === 'dart') throwDart(d.d); else if (d.t === 'next') next(); else if (d.t === 'undo') undoLast(); else replaceDart(d.i, d.d);
  }
}
function guest(m: Msg) { if (m.t === 'state') { match.value = m.m; room.seats.value = m.seats; } }

effect(() => { void match.value; void room.seats.value; if (room.role.peek() === 'host') state(); });

const LETTERS = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789';
export function openRoom() {
  const r = crypto.getRandomValues(new Uint8Array(6));
  room.code.value = Array.from(r, (x) => LETTERS[x % LETTERS.length]).join('');
  room.role.value = 'host'; room.seats.value = {}; tries = 0;
  connect();
}
export function joinRoom(code: string) {
  stash = match.value;
  room.code.value = code.trim().toUpperCase();
  room.role.value = 'guest'; room.seat.value = ''; tries = 0;
  match.value = null;
  link.send = (m) => send({ t: 'move', m, who: me });
  connect();
}
export function takeSeat(p: string) {
  if (room.seat.value) send({ t: 'seat', p: room.seat.value, on: false, who: me });
  room.seat.value = p;
  if (p) send({ t: 'seat', p, on: true, who: me });
}
export function leaveRoom() {
  if (room.seat.value) takeSeat('');
  const s = ws; ws = null; s?.close();
  if (room.role.value === 'guest') { link.send = null; match.value = stash; }
  room.code.value = ''; room.role.value = ''; room.live.value = false; room.error.value = ''; room.seats.value = {}; room.lending.value = false;
}
