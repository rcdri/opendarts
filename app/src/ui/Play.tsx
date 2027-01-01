import { useEffect, useMemo } from 'preact/hooks';
import { cam, startCamera, stopCamera } from '../camera';
import { BOT_NAMES, botDart } from '../engine/bot';
import { type Dart, label, points } from '../engine/board';
import { perTurn } from '../engine/play';
import type { Col, Game, Match } from '../engine/types';
import { mine, room } from '../room';
import { editing, game, match, next, rules, set, settings, start, throwDart, undoLast } from '../store';
import { Board, Pad } from './Board';
import { Icon, go } from './bits';

const Mark = ({ n }: { n: number }) => (
  <svg viewBox="0 0 24 24" class="mark" role="img" aria-label={`${n} of 3`}>{n > 0 && <path d="M5 19L19 5" />}{n > 1 && <path d="M5 5l14 14" />}{n > 2 && <circle cx="12" cy="12" r="10.5" />}</svg>
);
const Cells = ({ col, id }: { col: Col; id: string }) => (
  <dl class={'cells' + ((col.cells?.length ?? 0) > 4 ? ' many' : '')}>
    {col.cells?.map((c) => <div key={c.label} class={c.tone ?? ''}><dt>{c.label}</dt><dd>{id === 'cricket' ? <Mark n={Number(c.value)} /> : c.value}</dd></div>)}
  </dl>
);

const STATUS: Record<string, string> = { searching: 'Looking for the board', moving: 'Watching', watching: 'Ready', full: 'Take your darts out' };

/** Bots throw by themselves, one dart at a time, once the board has been cleared. */
function useBot(m: Match | null, g: Game | null) {
  const busy = cam.on.value && cam.darts.value.some((d) => d.told);
  useEffect(() => {
    if (!m || !g || g.over || !m.players[g.cur].bot || editing.value !== null || room.role.value === 'guest') return;
    const r = rules.value!;
    if (busy && !g.turn.length) return;
    const id = setTimeout(() => (g.turnDone ? next() : throwDart(botDart(r, g, m.players[g.cur].bot!))), g.turnDone ? 1500 : 850);
    return () => clearTimeout(id);
  }, [m, g, busy]);
}

function Over({ m, g }: { m: Match; g: Game }) {
  const w = g.winner === null ? null : m.players[g.winner];
  return (
    <div class="over" role="dialog" aria-label="Match finished">
      <p>{w ? (m.players.length > 1 ? `${w.name} wins` : 'Finished') : 'A draw'}</p>
      <div class="row">
        {room.role.value !== 'guest' && <button class="big" onClick={() => start(m.game, m.opts, m.players.length > 1 ? [...m.players.slice(1), m.players[0]] : m.players)}>Play again</button>}
        <a class="btn" href="#/stats">Stats</a>
        <button onClick={undoLast}>Undo last dart</button>
        <button onClick={() => { if (cam.still.value) stopCamera(); match.value = null; go('/'); }}>Done</button>
      </div>
    </div>
  );
}

export function Play() {
  const m = match.value, g = game.value, r = rules.value;
  useBot(m, g);
  useEffect(() => { if (settings.value.camera && !cam.on.value && m && room.role.value !== 'guest') void startCamera(); }, []);
  const aims = useMemo(() => (g && r ? r.aim(g) : []), [g]);
  if (!m || !g || !r) return <main class="empty"><p>{room.role.value === 'guest' ? 'Waiting for the host to start a game.' : 'No game is running.'}</p><a class="btn big" href="#/">Home</a></main>;
  const who = m.players[g.cur], col = r.col(g, g.cur), slots = Math.min(3, perTurn(r, g)), shift = Math.max(0, Math.ceil(g.turn.length / 3) * 3 - 3), turn = g.turn.slice(shift);
  const can = mine(who.id) && !who.bot, human = (d: Dart) => { if (can || editing.value !== null) { navigator.vibrate?.(12); throwDart(d); } };
  const on = cam.on.value, sum = g.turn.reduce((a, d) => a + points(d), 0);
  return (
    <main class={'play' + (on ? ' far' : '') + (g.over ? ' done' : '')} style={{ '--c': who.color }}>
      <section class="hero" aria-live="polite">
        <div class="bar">
          <a class="icon" href="#/" aria-label="Leave game" onClick={() => { if (cam.still.value) { stopCamera(); match.value = null; } }}><Icon n="back" /></a>
          <h1>{who.name}{who.bot ? <small>{BOT_NAMES[who.bot]}</small> : null}</h1>
          {room.role.value && <a class="chip" href="#/room">{room.live.value ? room.code.value : 'Offline'}</a>}
          <button class="icon" aria-label={settings.value.voice ? 'Turn the caller off' : 'Turn the caller on'} onClick={() => set({ voice: !settings.value.voice })}><Icon n={settings.value.voice ? 'sound' : 'mute'} /></button>
        </div>
        <output class={'score n' + Math.min(4, col.main.length)}>{col.main}</output>
        <p class="line">{r.headline(g)}</p>
        <Cells col={col} id={m.game} />
      </section>

      <section class="turn" aria-label="This turn">
        {Array.from({ length: slots }, (_, i) => {
          const d = turn[i], k = i + shift;
          return <button key={i} class={(d ? 'has' : '') + (editing.value === k ? ' edit' : '')} disabled={!d || (!can && room.role.value === 'guest')} aria-label={d ? `Dart ${i + 1}: ${d.fell ? 'fell out' : label(d)}. Tap to change` : `Dart ${i + 1}`} onClick={() => (editing.value = editing.value === k ? null : k)}>{d ? (d.fell ? 'Out' : label(d)) : ''}</button>;
        })}
        <b>{g.turn.length ? sum : ''}</b>
      </section>

      {m.players.length > 1 && (
        <section class="others" aria-label="Scores">
          {m.players.map((p, i) => i !== g.cur && { p, i }).filter(Boolean).map((x) => {
            const { p, i } = x as { p: typeof who; i: number }, c = r.col(g, i);
            return <div key={p.id} class={g.outs[i] ? 'out' : ''} style={{ '--p': p.color }}><i /><span>{p.name}</span><Cells col={c} id={m.game} /><b>{c.main}</b></div>;
          })}
        </section>
      )}

      <section class="input">
        {g.over ? <Over m={m} g={g} /> : settings.value.pad && !on ? <Pad onDart={human} /> : (
          cam.still.value ? <figure class="still"><img src={cam.still.value} alt="Rendered picture of the board" /></figure> : <Board aims={g.turnDone ? [] : aims} darts={turn} color={who.color} onDart={can || editing.value !== null ? human : undefined} />
        )}
        {editing.value !== null && <p class="hint">Tap where dart {editing.value - shift + 1} really landed</p>}
        {editing.value === null && cam.note.value && <p class="hint" role="status">{cam.note.value}</p>}
      </section>

      <nav class="tools">
        <button onClick={undoLast} disabled={!m.ev.length}><Icon n="undo" /><span>Undo</span></button>
        <button onClick={() => set({ pad: !settings.value.pad })} disabled={on}><Icon n={settings.value.pad ? 'board' : 'pad'} /><span>{settings.value.pad ? 'Board' : 'Keypad'}</span></button>
        <a href="#/camera" class={'btn ' + cam.status.value}><Icon n="cam" /><span>{on ? STATUS[cam.status.value] : 'Camera'}</span></a>
        <button class="go" onClick={next} disabled={g.over || !can}><Icon n="next" /><span>{g.turnDone || g.turn.length ? 'Next' : 'Skip'}</span></button>
      </nav>
    </main>
  );
}
