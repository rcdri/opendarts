import { useState } from 'preact/hooks';
import { cam, startCamera } from '../camera';
import { joinRoom, leaveRoom, openRoom, room, takeSeat } from '../room';
import { match, set, settings } from '../store';
import { Icon, Toggle, Top } from './bits';

export function Room() {
  const [code, setCode] = useState(''), r = room.role.value, m = match.value;
  return (
    <main class="room">
      <Top title="Second screen" />
      {!r && <>
        <section><h2>On the phone watching the board</h2><p>Open a room, then type its code on another phone, tablet or TV. Scores show up there straight away.</p><button class="big" onClick={openRoom}>Open a room</button></section>
        <section><h2>On the other device</h2><p>Use it as a scoreboard, play from another place, or lend its camera as a second angle.</p>
          <form class="join" onSubmit={(e) => { e.preventDefault(); if (code.trim().length > 3) joinRoom(code); }}><input id="room-code" value={code} maxLength={8} autocapitalize="characters" autocomplete="off" spellcheck={false} placeholder="Code" aria-label="Room code" onInput={(e) => setCode(e.currentTarget.value.toUpperCase())} /><button>Join</button></form></section>
      </>}
      {r && <section><p class="code" aria-label="Room code">{room.code.value}</p><p role="status">{room.live.value ? 'Connected' : room.error.value || 'Connecting'}</p></section>}
      {r === 'host' && <section><p>{Object.keys(room.seats.value).length ? `Playing from elsewhere: ${m?.players.filter((p) => room.seats.value[p.id]).map((p) => p.name).join(', ')}` : 'Anyone with this code can see the score and take a seat.'}</p></section>}
      {r === 'guest' && <>
        <section><h2>Use this device as</h2><div class="list">
          <a class="btn big" href="#/play"><Icon n="screen" />Scoreboard</a>
          {m?.players.filter((p) => !p.bot).map((p) => <button key={p.id} aria-pressed={room.seat.value === p.id} disabled={!!room.seats.value[p.id] && room.seat.value !== p.id} onClick={() => takeSeat(room.seat.value === p.id ? '' : p.id)}>Play as {p.name}</button>)}
          <button aria-pressed={room.lending.value} onClick={() => { room.lending.value = !room.lending.value; if (room.lending.value && !cam.on.value) void startCamera(); }}><Icon n="cam" />Second camera for the same board</button>
        </div></section>
      </>}
      {r && <div class="row"><a class="btn big" href={m ? '#/play' : '#/'}>{m ? 'Go to the game' : 'Pick a game'}</a><button onClick={leaveRoom}>Leave room</button></div>}
      <details><summary>Relay server</summary><p>Rooms need a small relay to pass messages between devices. It is part of this project and stores nothing. If you run your own, put its address here.</p>
        <label class="field">Address<input id="relay" type="url" value={settings.value.relay} placeholder={location.origin} onChange={(e) => set({ relay: e.currentTarget.value })} /></label></details>
    </main>
  );
}

export function Settings() {
  const s = settings.value;
  return (
    <main class="settings">
      <Top title="Settings" />
      <section>
        <Toggle on={s.voice} set={(v) => set({ voice: v })} hint="Reads out scores and what you need to finish">Caller</Toggle>
        <Toggle on={s.autoNext} set={(v) => set({ autoNext: v })} hint="Fetching your darts starts the next turn. Darts that never reached the board count as 0">Move on by itself</Toggle>
        <Toggle on={s.pad} set={(v) => set({ pad: v })} hint="Type scores in place of tapping the board">Keypad</Toggle>
      </section>
      <section><h2>About</h2><p>opendarts was made by rcdri and Claude. It is free and open source under the MIT licence. The caller is Kasane Teto, made with her voice library by Mayo Oyamano and TWINDRILL. That voice is free for non-commercial use only. Scoring runs on this device, and matches are saved only here. You can save a backup from the Stats page.</p>{cam.flavour.value && <p class="dim">Engine: {cam.flavour.value}</p>}</section>
    </main>
  );
}
