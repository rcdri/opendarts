import { useState } from 'preact/hooks';
import { BOT_NAMES, BOT_SIGMA } from '../engine/bot';
import { GAMES } from '../engine/games';
import { rulesOf } from '../engine/play';
import type { Opts, Player } from '../engine/types';
import { COLORS, game, lastGame, lastOpts, lineup, match, players, rules, start, startDemoMatch, uid } from '../store';
import { cam, startDemo } from '../camera';
import { Board } from './Board';
import { Icon, Pick, Toggle, Top, go } from './bits';

const GROUPS = [['match', 'Matches'], ['practice', 'Practice'], ['party', 'Party games']] as const;

export function Home() {
  const live = match.value && game.value && !game.value.over ? match.value : null, last = rulesOf(lastGame.value);
  return (
    <main class="home">
      <section class="cover">
        <div class="art"><Board aims={[{ s: 20, m: 3 }]} darts={[{ s: 20, m: 3, x: -3, y: 103 }, { s: 20, m: 3, x: 7, y: 100 }, { s: 20, m: 3, x: 2, y: 106 }]} color="#f4f1e8" label="Three darts in treble 20" /></div>
        <div class="say">
          <h1>opendarts</h1>
          <p>Point your phone at the board and throw. It keeps score.</p>
          <div class="row">
            {live ? <a class="btn big" href="#/play">Resume {rules.value!.name}</a> : <a class="btn big" href={`#/new/${last.id}`}>Play {last.name === 'X01' ? '501' : last.name}</a>}
            <a class="btn" href="#/camera"><Icon n="cam" />Set up camera</a>
          </div>
          {!live && <button class="plain" disabled={cam.busy.value} onClick={async () => { await startDemo(); if (!cam.error.value) { startDemoMatch(); go('/play'); } }}>{cam.busy.value ? 'Loading the demo' : 'No board handy? Watch it score'}</button>}
        </div>
      </section>
      <nav class="links">
        <a href="#/stats"><Icon n="chart" />Stats</a>
        <a href="#/room"><Icon n="screen" />Second screen</a>
        <a href="#/settings"><Icon n="gear" />Settings</a>
      </nav>
      {GROUPS.map(([k, t]) => (
        <section class="games" key={k}><h2>{t}</h2><div>
          {GAMES.filter((g) => g.group === k).map((g) => <a key={g.id} href={`#/new/${g.id}`}><b>{g.name}</b><span>{g.blurb}</span></a>)}
        </div></section>
      ))}
    </main>
  );
}

function People({ min, max }: { min: number; max: number }) {
  const [name, setName] = useState(''), [level, setLevel] = useState(0);
  const all = players.value, on = lineup.value.filter((id) => all.some((p) => p.id === id));
  const add = (p: Omit<Player, 'id' | 'color'>) => { const id = uid(), used = new Set(all.map((x) => x.color)); players.value = [...all, { id, color: COLORS.find((c) => !used.has(c)) ?? COLORS[all.length % COLORS.length], ...p }]; lineup.value = [...on, id].slice(-max); };
  const flip = (id: string) => { lineup.value = on.includes(id) ? on.filter((x) => x !== id) : [...on, id].slice(-max); };
  return (
    <section class="people">
      <h2>Who is throwing?</h2>
      <p class="dim">{min > 1 ? `Pick at least ${min}. ` : ''}Tap in the order you throw.</p>
      <ul>
        {all.map((p) => <li key={p.id}><button aria-pressed={on.includes(p.id)} style={{ '--p': p.color }} onClick={() => flip(p.id)}><i>{on.includes(p.id) ? on.indexOf(p.id) + 1 : ''}</i><b>{p.name}</b>{p.bot ? <small>{BOT_NAMES[p.bot]}</small> : null}</button>
          <button class="icon" aria-label={`Remove ${p.name}`} onClick={() => { players.value = all.filter((x) => x.id !== p.id); }}><Icon n="x" /></button></li>)}
      </ul>
      <form onSubmit={(e) => { e.preventDefault(); const n = name.trim(); if (n) { add({ name: n.slice(0, 16) }); setName(''); } }}>
        <input id="player-name" value={name} maxLength={16} placeholder="Add a player" aria-label="Player name" onInput={(e) => setName(e.currentTarget.value)} /><button disabled={!name.trim()}>Add</button>
      </form>
      <div class="bots">
        <label for="bot-level">Or play against a bot</label>
        <input id="bot-level" type="range" min="1" max="10" value={level || 4} onInput={(e) => setLevel(Number(e.currentTarget.value))} />
        <button onClick={() => add({ name: `Bot ${level || 4}`, bot: level || 4 })}><Icon n="bot" />Add {BOT_NAMES[level || 4].toLowerCase()}</button>
        <small class="dim">Spread about {Math.round(BOT_SIGMA[level || 4])} mm</small>
      </div>
    </section>
  );
}

export function Setup({ id }: { id: string }) {
  const r = rulesOf(id), [o, setO] = useState<Opts>({ ...Object.fromEntries(r.opts.map((x) => [x.key, x.def])), ...lastOpts.value[id] });
  const who = lineup.value.map((x) => players.value.find((p) => p.id === x)).filter(Boolean) as Player[], short = Math.max(0, r.min - who.length);
  return (
    <main class="setup">
      <Top title={r.name} />
      <p class="how">{r.how}</p>
      <div class="cols">
        <People min={r.min} max={r.max} />
        {r.opts.length > 0 && <section class="opts"><h2>Rules</h2>
          {r.opts.map((x) => x.choices ? <Pick key={x.key} label={x.label} value={o[x.key]} choices={x.choices} set={(v) => setO({ ...o, [x.key]: v })} /> : <Toggle key={x.key} on={!!o[x.key]} set={(v) => setO({ ...o, [x.key]: v })}>{x.label}</Toggle>)}
        </section>}
      </div>
      <footer class="foot"><button class="big" disabled={short > 0} onClick={() => { start(id, o, who); go('/play'); }}>{short ? `Add ${short} more player${short > 1 ? 's' : ''}` : 'Start'}</button></footer>
    </main>
  );
}
