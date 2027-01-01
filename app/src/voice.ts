/** The caller. Uses the voices built into the phone, so it works offline and adds nothing to the download. */
import { effect } from '@preact/signals';
import { points } from './engine/board';
import { game, match, settings } from './store';

let voice: SpeechSynthesisVoice | null = null;
const pickVoice = () => { const v = speechSynthesis.getVoices(); voice = v.find((x) => x.lang === 'en-GB' && x.localService) ?? v.find((x) => x.lang.startsWith('en-GB')) ?? v.find((x) => x.lang.startsWith('en')) ?? null; };
if (typeof speechSynthesis !== 'undefined') { pickVoice(); speechSynthesis.addEventListener?.('voiceschanged', pickVoice); }

let first = '';
/** Something to say before whatever the next move makes the caller say. Call `say()` afterwards in case that was nothing. */
export const preface = (t: string) => { first = t; };

export function say(text = '') {
  text = [first, text].filter(Boolean).join('. ');
  first = '';
  if (!text) return;
  if (!settings.value.voice || typeof speechSynthesis === 'undefined') return;
  speechSynthesis.cancel();
  const u = new SpeechSynthesisUtterance(text);
  if (voice) u.voice = voice;
  u.rate = 1.05;
  speechSynthesis.speak(u);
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
