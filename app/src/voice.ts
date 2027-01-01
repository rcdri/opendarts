/** The caller: Kasane Teto, from recordings in the app. The phone's own voice says whatever was never recorded. */
import { effect } from '@preact/signals';
import { clips } from './clips';
import { points } from './engine/board';
import { game, match, settings } from './store';

let voice: SpeechSynthesisVoice | null = null;
const pickVoice = () => { const v = speechSynthesis.getVoices(); voice = v.find((x) => x.lang === 'en-GB' && x.localService) ?? v.find((x) => x.lang.startsWith('en-GB')) ?? v.find((x) => x.lang.startsWith('en')) ?? null; };
if (typeof speechSynthesis !== 'undefined') { pickVoice(); speechSynthesis.addEventListener?.('voiceschanged', pickVoice); }

let audio: AudioContext | null = null, playing: AudioBufferSourceNode[] = [], turn = 0;
const sounds = new Map<string, Promise<AudioBuffer>>();
// browsers only allow sound that follows a touch, so get ready at the first one
const wake = () => { try { audio ??= new AudioContext(); if (audio.state !== 'running') audio.resume().catch(() => {}); } catch { /* no sound here */ } };
if (typeof AudioContext !== 'undefined') for (const e of ['pointerdown', 'pointerup', 'keydown']) addEventListener(e, wake, { passive: true });
const load = (n: string) => {
  let b = sounds.get(n);
  if (!b) {
    b = fetch(`./teto/${n}.mp3`).then((r) => { if (!r.ok) throw new Error(n); return r.arrayBuffer(); }).then((d) => new Promise<AudioBuffer>((ok, no) => { audio!.decodeAudioData(d, ok, no); }));
    sounds.set(n, b);
    b.catch(() => sounds.delete(n));
  }
  return b;
};
const stop = () => { turn++; playing.forEach((s) => s.stop()); playing = []; if (typeof speechSynthesis !== 'undefined') speechSynthesis.cancel(); };

function phone(text: string) {
  if (typeof speechSynthesis === 'undefined') return;
  const u = new SpeechSynthesisUtterance(text);
  if (voice) u.voice = voice;
  u.rate = 1.05;
  speechSynthesis.speak(u);
}
async function play(text: string) {
  const names = clips(text), mine = turn;
  try {
    if (!names || audio?.state !== 'running') throw new Error('phone');
    const all = await Promise.all(names.map(load));
    if (mine !== turn) return;
    let at = audio.currentTime;
    playing = all.map((b) => { const s = audio!.createBufferSource(); s.buffer = b; s.connect(audio!.destination); s.start(at); at += b.duration; return s; });
  } catch { if (mine === turn) phone(text); }
}

let first = '';
/** Something to say before whatever the next move makes the caller say. Call `say()` afterwards in case that was nothing. */
export const preface = (t: string) => { first = t; };

export function say(text = '') {
  text = [first, text].filter(Boolean).join('. ');
  first = '';
  if (!text) return;
  if (!settings.value.voice) return;
  stop();
  play(text);
}

let seen = '';
effect(() => {
  const m = match.value, g = game.value;
  if (!m || !g) return;
  const key = `${m.id}:${m.ev.length}:${g.turnDone}:${g.over}`;
  if (key === seen) return;
  const before = seen;
  seen = key;
  if (!before.startsWith(m.id) || Number(before.split(':')[1]) > m.ev.length) return; // just opened, or an undo
  const who = m.players[g.cur];
  if (g.over) return say(g.winner === null ? 'It is a draw' : m.game === 'x01' ? `Game shot, and the match, ${m.players[g.winner].name}` : `${m.players[g.winner].name} wins`);
  if (g.turnDone) {
    const sum = g.turn.reduce((a, d) => a + points(d), 0);
    return say(m.game === 'x01' ? (g.note === 'Bust' ? 'No score' : g.note || (sum ? String(sum) : 'No score')) : g.note || String(sum));
  }
  if (!g.turn.length && m.ev.length && m.game === 'x01' && !who.bot) {
    const rem = g.p[g.cur].rem as number;
    if (rem <= 170 && ![169, 168, 166, 165, 163, 162, 159].includes(rem)) say(`${who.name}, you require ${rem}`);
  }
});
