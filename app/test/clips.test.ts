import { existsSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { clips } from '../src/clips';

// the same list is in android/core/src/test/kotlin/org/opendarts/play/ClipsTest.kt
const CALLS: [string, string | null][] = [
  ['0', '0'], ['26', '26'], ['100', '100'], ['101', '100and 1'], ['179', '100and 79'], ['180', '180'], ['181', null], ['No score', 'no-score'], ['Ana, you require 40', 'you-require 40'],
  ['J. Smith, you require 32, you require 170', 'you-require 100and 70'], ['Game shot, and the match, Ana', 'game-shot'], ['No score wins', 'game-over'], ['It is a draw', 'draw'],
  ['Dart fell out', 'fell-out'], ['Dart fell out. 60', 'fell-out 60'], ['Dart fell out. Ana, you require 121', 'fell-out you-require 100and 21'], ['Shanghai!', 'shanghai'], ['Shanghai! +100', 'shanghai 100'],
  ['Hole in one!', 'hole-in-one'], ['5 strokes', '5 strokes'], ['121 out!', '100and 21 out'], ['40 missed', '40 missed'], ['Gotcha!', 'gotcha'], ['Too many', 'too-many'], ['constructor', null], ['Something new', null], ['', ''],
];
describe('caller', () => {
  it('knows which recordings make up a call', () => { for (const [t, c] of CALLS) expect(clips(t)?.join(' ') ?? null, t).toBe(c); });
  it('has every recording', () => {
    const all = new Set([...Array(181)].flatMap((_, n) => clips(`${n}`)!).concat(CALLS.flatMap(([t]) => clips(t) ?? []), ['leg-won', 'set-won', 'halved', 'armed', 'bust']));
    expect([...all].filter((n) => !existsSync(`public/teto/${n}.mp3`))).toEqual([]);
  });
});
