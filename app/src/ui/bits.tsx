import type { ComponentChildren } from 'preact';
import { signal } from '@preact/signals';

export const route = signal(location.hash.slice(1) || '/');
addEventListener('hashchange', () => { route.value = location.hash.slice(1) || '/'; scrollTo(0, 0); });
export const go = (to: string) => { location.hash = to; };

const P: Record<string, string> = {
  back: 'M15 5l-7 7 7 7', cam: 'M3 8h4l2-3h6l2 3h4v11H3zM12 17a4 4 0 100-8 4 4 0 000 8', undo: 'M8 5L3 10l5 5M3 10h11a6 6 0 010 12h-3', next: 'M5 12h14M13 6l6 6-6 6',
  plus: 'M12 5v14M5 12h14', x: 'M6 6l12 12M18 6L6 18', chart: 'M4 20V10M10 20V4M16 20v-7M22 20H2', gear: 'M12 15.5a3.5 3.5 0 100-7 3.5 3.5 0 000 7zM12 2v3M12 19v3M2 12h3M19 12h3M5 5l2 2M17 17l2 2M19 5l-2 2M7 17l-2 2',
  screen: 'M3 5h18v11H3zM8 20h8M12 16v4', sound: 'M4 9v6h4l5 4V5L8 9zM17 9a4 4 0 010 6', mute: 'M4 9v6h4l5 4V5L8 9zM17 9l5 6M22 9l-5 6', pad: 'M5 5h3v3H5zM10.500 5h3v3h-3zM16 5h3v3h-3zM5 10.500h3v3H5zM10.500 10.500h3v3h-3zM16 10.500h3v3h-3zM5 16h3v3H5zM10.500 16h3v3h-3zM16 16h3v3h-3z',
  board: 'M12 21a9 9 0 100-18 9 9 0 000 18zM12 14.500a2.500 2.500 0 100-5 2.500 2.500 0 000 5zM12 3v6.500M12 14.500V21M3 12h6.500M14.500 12H21', turn: 'M20 11a8 8 0 10-2 6M20 5v6h-6', photo: 'M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 6M16 9.500h.01', bot: 'M5 9h14v10H5zM12 9V5M9 13.500v1M15 13.500v1M12 5h.01',
};
export const Icon = ({ n }: { n: string }) => <svg class="i" viewBox="0 0 24 24" aria-hidden="true"><path d={P[n]} /></svg>;

export function Top({ title, back = '/', children }: { title: string; back?: string; children?: ComponentChildren }) {
  return (
    <header class="top">
      <a class="icon" href={'#' + back} aria-label="Back"><Icon n="back" /></a>
      <h1>{title}</h1>
      <div class="acts">{children}</div>
    </header>
  );
}

export const Toggle = ({ on, set, children, hint }: { on: boolean; set: (v: boolean) => void; children: ComponentChildren; hint?: string }) => (
  <button class="toggle" role="switch" aria-checked={on} onClick={() => set(!on)}><span><b>{children}</b>{hint && <small>{hint}</small>}</span><i /></button>
);

export function Pick<T extends string | number | boolean>({ label, value, choices, set }: { label: string; value: T; choices: { v: T; label: string }[]; set: (v: T) => void }) {
  return (
    <fieldset class="pick"><legend>{label}</legend><div>
      {choices.map((c) => <button key={String(c.v)} aria-pressed={c.v === value} onClick={() => set(c.v)}>{c.label}</button>)}
    </div></fieldset>
  );
}
