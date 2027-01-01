"""Makes the caller's clips with Kasane Teto's official English voice library for UTAU.

    pip install numpy scipy soundfile pyworld onnxruntime kokoro-onnx        (and ffmpeg)
    python teto.py LIBRARY_FOLDER KOKORO_FOLDER OUT_FOLDER

LIBRARY_FOLDER holds the .wav files and oto.ini of "重音テト英語音源", from https://kasaneteto.jp/utau/. The library itself may not be
passed on, so it is not in this repository. What it says may be used freely for anything non-commercial. See NOTICE.md.
KOKORO_FOLDER holds onnx/model.onnx of https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX-timestamped as model.onnx, and
voices/bf_emma.bin of https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX as bf_emma.bin. Both are under Apache 2.0.

How a clip is made:
1. Each sound in the library is a piece of a word: "wV" is a w going into a vowel, "V n-" that vowel ending in an n. A phrase is a
   chain of those. On its own that sounds like a robot with a heavy accent, because the library was made for singing by a Japanese
   speaker: every note is flat, every vowel leans towards "ah".
2. So a natural British voice (Kokoro) reads the same phrase as an example. None of its sound is used. It is only measured, every 5 ms:
   how high, how loud, voice or breath, and the position of the mouth, which is where the lowest two or three resonances are.
3. Teto's chain is stretched to the same rhythm and measured too. The clip is put together (by WORLD) from both: rhythm, melody, loudness
   and the lower part of the vowels follow the example; her pitch, the size of her head and the upper part of the vowels are her own.
   The closer she follows, the clearer she speaks and the less she sounds like herself.
4. best.json holds the settings for each clip that several speech recognisers understood best, with the fewest stray sounds.
"""
import functools
import json
import subprocess
import sys
from pathlib import Path

import numpy as np
import onnxruntime
import pyworld
import soundfile
from kokoro_onnx.tokenizer import Tokenizer
from scipy.ndimage import gaussian_filter1d
from scipy.signal import butter, hilbert, resample_poly, sosfiltfilt

SR = 44100  # the library
MS = SR / 1000
OUT = 24000  # the example and the finished clips
HZ = np.linspace(0, OUT / 2, 1025)
PITCH = 310.  # Hz, her middle. The library was sung at 285; a bit higher sounds more like her once the melody moves
VOWELS = {'@', '{', '3', 'A', 'aI', 'aU', 'E', 'eI', 'i', 'I', 'O', 'o', 'OI', 'oU', 'u', 'U', 'V'}
GLIDES = {'aI': 75, 'aU': 75, 'OI': 75, 'eI': 55, 'oU': 55}  # the time these need to get from one vowel to the other

# British, like most darts callers: no r after a vowel. 1 after a vowel marks the syllable that carries the word, ' a lighter one
SAY = {w: p.split() for w, p in {
    'zero': "z I1 r oU'", 'one': 'w A1 n', 'two': 't u1', 'three': 'T r i1', 'four': 'f o1', 'five': 'f aI1 v', 'six': 's i1 k s',
    'seven': 's E1 v @ n', 'eight': 'eI1 t', 'nine': 'n aI1 n', 'ten': 't E1 n', 'eleven': '@ l E1 v @ n', 'twelve': 't w {1 l v',
    'thirteen': "T 3' t i1 n", 'fourteen': "f o' t i1 n", 'fifteen': "f I' f t i1 n", 'sixteen': "s I' k s t i1 n",
    'seventeen': "s E' v @ n t i1 n", 'eighteen': "eI' t i1 n", 'nineteen': "n aI' n t i1 n",
    'twenty': 't w E1 n t i', 'thirty': 'T 31 t i', 'forty': 'f o1 t i', 'fifty': 'f I1 f t i', 'sixty': 's I1 k s t i',
    'seventy': 's E1 v @ n t i', 'eighty': 'eI1 t i', 'ninety': 'n aI1 n t i', 'hundred': 'h V1 n d r @ d', 'and': '3 n d',
    'no': 'n oU1', 'score': 's k o1', 'you': "j u'", 'require': 'r I k w aI1 3', 'game': 'g eI1 m', 'shot': 'S A1 t', 'the': 'D 3',
    'match': 'm {1 tS', 'its': "I' t s", 'a': '@', 'draw': 'd r o1', 'over': 'oU1 v 3', 'dart': 'd A1 t', 'fell': "f E' l", 'out': 'aU1 t',
    'leg': 'l E1 g', 'set': 's E1 t', 'won': 'w A1 n', 'shanghai': "S {' N h aI1", 'hole': 'h oU1 l', 'in': 'I n',
    'strokes': 's t r oU1 k s', 'missed': 'm I1 s t', 'armed': 'A1 m d', 'too': "t u'", 'many': 'm E1 n i', 'gotcha': 'g A1 tS @',
    'bust': 'b A1 s t', 'cut': 'k V1 t', 'half': 'h A1 f', 'are': "A'",
}.items()}

ONES = 'zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen'.split()
TENS = '_ _ twenty thirty forty fifty sixty seventy eighty ninety'.split()


def words(n):
    return ONES[n] if n < 20 else TENS[n // 10] + (' ' + ONES[n % 10] if n % 10 else '')


# file name: (what her pieces are chained for, what the example reads, how many words of that to keep)
CLIPS = {str(n): (words(n), f'{words(n)}!'.capitalize(), 0) for n in range(100)} | {k: (*v, 0) for k, v in {
    '100': ('one hundred', 'One hundred!'), '180': ('one hundred and eighty', 'One hundred and eighty!'),
    'no-score': ('no score', 'No score!'), 'game-shot': ('game shot and the match', 'Game shot, and the match!'),
    'game-over': ('game over', 'Game over!'), 'draw': ('its a draw', "It's a draw!"), 'fell-out': ('a dart fell out', 'A dart fell out!'),
    'leg-won': ('won the leg', 'Won the leg!'), 'set-won': ('set won', 'Set won!'), 'halved': ('cut in half', 'Cut in half!'), 'shanghai': ('shanghai', 'Shanghai!'),
    'hole-in-one': ('hole in one', 'Hole in one!'), 'strokes': ('strokes', 'Strokes.'), 'out': ('out', 'Out!'), 'missed': ('missed', 'Missed.'),
    'armed': ('you are armed', 'You are armed!'), 'too-many': ('too many', 'Too many!'), 'gotcha': ('gotcha', 'Gotcha!'), 'bust': ('bust', 'Bust!'),
}.items()} | {'100and': ('one hundred and', 'One hundred and one!', 3), 'you-require': ('you require', 'You require,', 0)}

# hi: how much of the sound above top (Hz) comes from the example, 0 to 1. size: how much smaller her head is. pace: length of the chain.
# speed, skip: how the example reads. hiss: 1 keeps her own f, s, t and so on, 2 makes them twice as loud
DEFAULT = dict(hi=.1, top=3000, size=1.12, pace=1., speed=1., skip=0, hiss=0)


class Bank:
    """The library: where each piece is in which recording, and every single vibration in those recordings."""

    def __init__(self, folder):
        self.dir, self.pieces = Path(folder), {}
        for line in (self.dir / 'oto.ini').read_text('cp932', 'replace').splitlines():
            if '=' in line:
                f, rest = line.split('=', 1)
                name, start, _, cut, beat, _ = rest.split(',')  # the beat is where the vowel, or the closing consonant, begins
                self.pieces.setdefault(name, (f, float(start), float(start) + float(beat), float(start) - float(cut)))

    @functools.lru_cache(None)
    def sound(self, f):
        x, sr = soundfile.read(self.dir / f)
        assert sr == SR
        x = np.ascontiguousarray(sosfiltfilt(butter(2, 110, 'high', fs=SR, output='sos'), x if x.ndim == 1 else x.mean(1)))
        f0, t = pyworld.harvest(x, SR, f0_floor=180, f0_ceil=420)
        # the tops of the slowest wave in the voice: they sit at the same place in every recording, so pieces join without a click
        turn = np.unwrap(np.angle(hilbert(sosfiltfilt(butter(2, [170, 430], 'band', fs=SR, output='sos'), x)))) / (2 * np.pi)
        tops = np.where(np.diff(np.floor(turn)) > 0)[0] + 1
        tops = tops[np.interp(tops / SR, t, (f0 > 0).astype(float)) > .5]
        at, voiced, pos = [], [], 0
        for a in [*tops, len(x)]:
            if voiced and voiced[-1] and a - at[-1] < .6 * SR / 420:
                continue
            while a - pos > 1.6 * SR / 180:  # no voice here (s, t, silence): cut every 4 ms instead
                pos += int(4 * MS)
                at.append(pos); voiced.append(False)
            at.append(a); voiced.append(True)
            pos = a
        at, voiced = np.array(at), np.array(voiced)
        # the recordings are not equally loud: bring the vowels in each to the same level
        x *= .12 / np.percentile(np.sqrt(np.convolve(x ** 2, np.ones(441) / 441, 'same'))[at[:-1][voiced[:-1]]], 80)
        return x, at, voiced, np.maximum(8, np.diff(at, prepend=0)), np.maximum(8, np.diff(at, append=len(x)))


def chain(bank, text):
    """The syllables as (consonants, vowel, stress), and the pieces to say them with as (name, kind, syllable)."""
    syl, tail = [], []
    for p in (p for w in text.split() for p in SAY[w]):
        v = p.rstrip("1'")
        if v in VOWELS:
            syl.append((tail, v, 2 if p[-1] == '1' else 1 if p[-1] == "'" else 0))
            tail = []
        else:
            tail.append(p)
    out, before = [], None
    for k, (cons, v, _) in enumerate(syl):
        lead, todo = '- ' if before is None else '', cons[:-1]
        if before and not cons:
            out.append((f'{before} {v}', 'glide', k))
        elif before:
            out.append((f'{before} {cons[0]}', 'close', k - 1))
            if len(cons) > 1 and out[-1][0][-1] not in 'sTfd':
                todo = cons[1:-1]
                if cons[:2] == ['k', 's']:
                    out.append(('k s-', 'next', k - 1))
                    todo = cons[2:-1]
        # Her joined "dr", "tr" and "thr" have no r in them at all, so those are put together from single sounds. So is her "ri".
        for c, d in zip(todo, cons[-len(todo):]):
            out.append((lead + c + (d if d == 'w' or c == 's' else ''), 'single', k))
            lead = ''
        if cons or not before:
            name = 'rI' if (cons[-1:], v) == (['r'], 'i') else ''.join(cons[-1:]) + v
            out.append((lead + name if lead + name in bank.pieces else name, 'open', k))
        before = 'O' if v == 'o' else v
    n = len(syl) - 1
    if len(tail) < 2:
        out.append((f'{before} {"".join(tail)}-', 'end', n))
    else:
        out.append((f'{before} {tail[0]}', 'close', n))
        out += [(f'{a} {b}-', 'end' if i == len(tail) - 2 else 'next', n) for i, (a, b) in enumerate(zip(tail, tail[1:]))]
    return syl, out


def plan(bank, text, pace):
    """When to play which part of which recording: [file, from, to, start, fade in, dB for the sounds without voice]. Times in ms. Also the length of it all."""
    syl, pieces = chain(bank, text)
    out, now = [], 0.
    for i, (name, kind, k) in enumerate(pieces):
        f, start, beat, end = bank.pieces[name]
        v, stress = syl[k][1:]
        last, glide = k == len(syl) - 1, GLIDES.get(v, 0)
        after, kin = pieces[i + 1] if i + 1 < len(pieces) else ('', '', 0), pieces[i - 1][1] if i else ''
        long = pace * ({2: 115, 1: 80, 0: 50}[stress] + (40 if last and stress else 15 if last else 0) + (20 if v in 'iuoOA3' and stress == 2 else 0)
                       + (80 if after[0].endswith(' -') and stress else 0))
        fade = 25
        if kind == 'open':
            first = name.strip('- ')[0]
            lead = (25 if v in 'iI' else 45) if first == 'r' and kin == 'single' else 110 if first in 'sSTfzh' else 75
            a, b, fade = max(start, beat - lead), beat + long, 12 if kin == 'single' else 18
        elif kind == 'glide':
            lead = 40 + 2 * GLIDES.get(name.split()[0], 0)
            a, b = beat - lead, beat + 20 + long
        elif kind == 'single':
            c, fade = name.strip('- '), 12
            if c in ('tw', 'kw'):
                a, b = max(start, beat - 40), beat + 25
            elif c[0] == 's':
                a, b = max(start, beat - 100), beat
            elif c in ('T', 'f'):
                a, b = max(start, beat - 15), beat + 75
            else:
                a, b = max(start, beat - 60), beat + 4
        elif kind == 'close':
            # the next piece often brings the same consonant, so this one only leads up to it
            same = after[1] in ('open', 'single') and after[0][0] == name.split()[1][0]
            a, b, fade = beat - 50 - glide, beat + 20 if same else end, 30
        elif kind == 'next':
            a, b = max(start, beat - 30), beat + 70
        else:
            a, b, fade = beat - (50 + glide if name.split()[0] in VOWELS else 30), min(end, beat + {'d': 30 if name[0] == 'n' else 135, 'g': 135, 's': 170, 'v': 150, 'f': 170}.get(name[-2], 250)), 30
        b = min(b, end) if kind != 'single' else b
        hiss = {'T': 9, 'f': 7, 't': 4, 'p': 4, 'k': 3}.get(name.replace('-', '').split()[-1][0], 0) + (4 if kind == 'end' and len(name) > 3 else 0)
        fade = min(fade, .5 * (b - a), .5 * (out[-1][2] - out[-1][1])) if out else 0
        out.append([f, a, b, now - fade if out else 0., fade, hiss])
        now = out[-1][3] + b - a
    return out, now


class Example:
    """The natural voice that shows how a phrase is said."""
    MIDDLE = 186.5  # Hz, its usual pitch

    def __init__(self, folder):
        self.model = onnxruntime.InferenceSession(str(Path(folder) / 'model.onnx'), providers=['CPUExecutionProvider'])
        self.voice = np.fromfile(Path(folder) / 'bf_emma.bin', np.float32).reshape(-1, 1, 256)
        self.letters = Tokenizer()

    def read(self, text, keep=0, speed=1., skip=0):
        """Reads the text, and uses only its first [keep] words, or what follows the first [skip]."""
        ipa = self.letters.phonemize(text, 'en-gb')
        ids = self.letters.tokenize(ipa)
        y, long = self.model.run(None, {'input_ids': np.array([[0, *ids, 0]], np.int64), 'style': self.voice[len(ids)], 'speed': np.array([speed], np.float32)})
        y, long = y.squeeze().astype(float), np.cumsum(long.squeeze())
        at = (long / long[-1] * len(y)).astype(int)  # where each letter starts
        space = [k for k, c in enumerate(ipa) if c == ' '] + [len(ipa)]
        first, last = space[skip - 1] + 1 if skip else 0, space[keep - 1] if keep else len(ipa)
        letters = ipa[first:last].replace('ˈ', '').replace('ˌ', '').rstrip('.!')
        # It likes to hum a little "the" in front and an "uh" behind. So find the stretches of voice with the first and the last vowel, and
        # allow only what the letters before and after them need: no voice before an f or a t, and none after an s.
        f0, shape = measure(y)
        loud = loudness(shape)
        loud -= loud.max()
        edge = np.flatnonzero(np.diff(np.concatenate([[0], f0 > 0, [0]])))
        voice = edge.reshape(-1, 2)
        vowel = [k for k in range(first, last) if ipa[k] in 'aeiouɑɒɔəɛɜɪʊʌɐ']
        i, j = (int(np.argmin([max(0, v[0] - m, m - v[1]) for v in voice])) for m in ((at[k] + at[k + 1]) / 240 for k in (vowel[0], vowel[-1])))
        room = 60 if letters[:2] in ('st', 'sk') else 44 if letters[0] in 'ptkfθsʃh' else 14 if letters[0] in 'bdɡvðz' else 3
        start = max(voice[i - 1][1] + 1 if i else 0, voice[i][0] - room)
        if skip and voice[i][0] * 120 < at[first] - 30 * 24:  # one stretch with the word before
            start = (at[first] - 30 * 24) // 120 + int(np.argmin(loud[(at[first] - 30 * 24) // 120:][:12]))
        room = 52 if letters[-1] in 'ptkfθsʃ' else 16 if letters[-1] in 'bdɡvðz' else 6
        stop = min(voice[j + 1][0] - 1 if j + 1 < len(voice) else len(f0), voice[j][1] + room)
        if keep:  # stop in the silence before the t of the next word
            quiet = level(y)[at[last] - 300:at[last + 3]]
            stop = (at[last] - 300 + int(np.argmax(quiet < 1.5 * quiet.min() + .01 * level(y).max()))) // 120
        on = np.flatnonzero(loud[start:stop] > -48)
        start, stop = start + on[0], start + on[-1] + 1
        if vowel[0] == first + ipa[first:last].index(letters[0]):  # before a vowel it hums as well, which makes "late" of "eight": wait for the mouth to open
            mouth = loudness(shape[start:stop], 500, 3500)
            start += int(np.argmax(mouth > mouth[:25].max() - 4))
        lead, y = y[start * 120:max(start, voice[i][0]) * 120], y[start * 120:stop * 120].copy()
        short = {'s': 95, 'ʃ': 95, 'f': 75, 'θ': 75}.get(letters[0], 0) * 24 - len(lead)
        if short > 0 and len(lead) > 600:  # it hummed through half of the s: make the other half longer, back and forth
            lead = lead[240:-120]
            y = np.concatenate([np.tile(np.concatenate([lead, lead[::-1]]), 5)[-short:], y])
        y[:72] *= np.linspace(0, 1, 72)
        y[-240:] *= np.linspace(1, 0, 240)
        return y, ipa[first:last]


def level(y):
    return np.sqrt(np.convolve(y ** 2, np.ones(240) / 240, 'same'))


def measure(y):
    """Every 5 ms: the pitch (0 for breath), and the shape of the sound in dB."""
    y = np.ascontiguousarray(y, np.float64)
    f0, t = pyworld.harvest(y, OUT, f0_floor=90, f0_ceil=420, frame_period=5.)
    f0 = pyworld.stonemask(y, f0, t, OUT)
    shape = 10 * np.log10(pyworld.cheaptrick(y, f0, t, OUT, fft_size=2048, f0_floor=71.) + 1e-14)
    f0[loudness(shape, 0, 1000) < loudness(shape, 3000, 8000)] = 0  # an s or a t, whatever it thinks it hears
    for on, longest in ((False, 3), (True, 4)):  # a voice does not stop or start for 20 ms: that crackles
        edge = np.flatnonzero(np.diff(np.concatenate([[not on], f0 > 0, [not on]]).astype(int)))
        for a, b in zip(edge[::2], edge[1::2]):
            if b - a <= longest and a and b < len(f0):
                f0[a:b] = 0 if on else (f0[a - 1] + f0[b]) / 2
    loud = loudness(shape)
    for i in range(3, len(f0) - 1):  # a t or d opens once: what follows within 60 ms and is over after 5 ms is a crackle
        if not f0[i - 1:i + 2].any() and max(loud[i - 1], loud[i + 1]) + 5 < loud[i] < loud[max(0, i - 12):i - 1].max() + 3:
            shape[i] = (shape[i - 1] + shape[i + 1]) / 2
    # a little smoother: what changes faster than this along the scale is the voice, not the mouth
    c = np.fft.irfft(shape, axis=1)
    q = np.minimum(np.arange(2048), 2048 - np.arange(2048)) / OUT
    return f0, np.fft.rfft(c * np.interp(q, [.0021, .003], [1, 0]), axis=1).real


def loudness(shape, low=0, high=8000):
    return 10 * np.log10((10 ** (shape / 10) * ((HZ >= low) & (HZ < high))).mean(1) + 1e-12)


def landmarks(f0, shape, size=1.):
    """What two different voices have in common when they say the same thing."""
    b = np.stack([np.interp(np.array([200, 350, 500, 700, 900, 1150, 1450, 1800, 2200, 2700, 3300, 4000, 5000, 6200, 7600, 9200]) * size, HZ, s) for s in shape])
    p = 10 ** (b / 10)
    loud = 10 * np.log10(p.mean(1) + 1e-9)
    loud -= np.percentile(loud, 90)
    step = np.clip(loud, -45, 0) / 8
    hiss = 10 * np.log10((p[:, 11:].sum(1) + 1e-9) / (p[:, :4].sum(1) + 1e-9))
    mouth = gaussian_filter1d(b - b.mean(1, keepdims=True), 1, axis=0) * np.clip((loud + 35) / 25, 0, 1)[:, None] / 16
    return np.column_stack([step * 1.6, np.gradient(step) * 3, np.clip(hiss, -50, 30) / 12, (f0 > 0) * 2.5, mouth])


def line_up(a, b):
    """For every moment of a, the moment in b where the same sound is made (dynamic time warping). Both in steps of 5 ms."""
    n, m = len(a), len(b)
    cost = np.sqrt(((a[:, None] - b[None]) ** 2).mean(-1))
    best, back = np.full((n, m), 1e9), np.zeros((n, m), int)
    best[0, 0] = cost[0, 0]
    for i in range(n):
        for j in range(max(0, int(m * (i / n - .35))), min(m, int(m * (i / n + .35)) + 2)):
            if i or j:
                ways = (best[i - 1, j - 1] if i and j else 1e9, (best[i - 1, j] if i else 1e9) + .25, (best[i, j - 1] if j else 1e9) + .25)
                back[i, j] = np.argmin(ways)
                best[i, j] = min(ways) + cost[i, j]
    i, j, found = n - 1, m - 1, [[] for _ in range(n)]
    while i or j:
        found[i].append(j)
        i, j = i - (back[i, j] != 2), j - (back[i, j] != 1)
    found[0].append(0)
    return np.maximum.accumulate(gaussian_filter1d(np.array([np.mean(f) for f in found]) * 5., 1.6))


def lay(bank, parts, total, when=lambda t: t, bend=lambda t: 0., hum=None, seed=0):
    """Lays the vibrations of the recordings down one after the other. when(t) tells which moment of the chain is heard at t ms, bend(t)
    how many semitones it is moved, and hum(t) whether the voice should sound there."""
    chance, last = np.random.default_rng(seed), {}
    y, now = np.zeros(int((total + 300) * MS)), 20 * MS
    while now < total * MS:
        t = now / MS
        here, step, main = when(t), 0., 0.
        for i, (f, a, b, start, fade, hiss) in enumerate(parts):
            if not start <= here < start + b - a:
                continue
            w = min(1, (here - start) / fade) if fade else 1.
            if i + 1 < len(parts) and here > parts[i + 1][3]:
                w = min(w, 1 - min(1, (here - parts[i + 1][3]) / max(1, parts[i + 1][4])))
            x, at, voiced, left, right = bank.sound(f)
            j = int(np.argmin(np.abs(at - (a + here - start) * MS)))
            if hum and hum(t) != voiced[j]:  # she hisses where the voice should sound, or the other way round: look close by
                near = np.where((voiced == hum(t)) & (np.abs(at - at[j]) < 45 * MS))[0]
                j = int(near[np.argmin(np.abs(at[near] - at[j]))]) if len(near) else j
            # never the same bit twice in a row: that buzzes
            if not voiced[j]:
                near = np.arange(max(0, j - 5), min(len(at), j + 6))
                j = int(chance.choice(near[~voiced[near] & (np.abs(at[near] - at[j]) < 16 * MS)]))
            elif last.get(i) == j:
                near = [k for k in (j - 1, j + 1) if 0 <= k < len(at) and voiced[k] and abs(at[k] - at[j]) < 8 * MS]
                j = int(chance.choice(near)) if near else j
            last[i] = j
            l, r, up = left[j], right[j], 2 ** (bend(t) / 12) if voiced[j] else 1.
            if w > main:
                main, step = w, r / up
            o = int(round(now)) - l
            if w > 0 and o >= 0 and at[j] >= l and at[j] + r <= len(x):
                window = np.concatenate([.5 - .5 * np.cos(np.pi * np.arange(l) / l), .5 + .5 * np.cos(np.pi * np.arange(r) / r)])
                y[o:o + l + r] += x[at[j] - l:at[j] + r] * window * w * up ** -.5 * 10 ** (hiss * (not voiced[j]) / 20)
        now += step or 4 * MS
    return resample_poly(y, 80, 147)[:int((total + 20) * 24)]


def speak(bank, example, text, spoken, keep=0, hi=.1, top=2000, size=1.12, pace=1., speed=1., skip=0, hiss=0, seed=0):
    guide, _ = example.read(spoken, keep, speed, skip)
    g0, gs = measure(guide)
    hum, t = g0 > 0, np.arange(len(g0)) * 5.
    # the melody in semitones around each voice's own middle
    tune = gaussian_filter1d(np.interp(t, t[hum], 12 * np.log2(g0[hum] / example.MIDDLE)), 1.5)
    tune = np.clip(.85 * tune, -6, 5)
    # first in her own rhythm, to see where each sound is; then in the rhythm of the example
    parts, total = plan(bank, text, pace)
    when = line_up(landmarks(g0, gs), landmarks(*measure(lay(bank, parts, total)), size))
    y = lay(bank, parts, len(t) * 5., lambda x: np.interp(x, t, when), lambda x: np.interp(x, t, tune), lambda x: np.interp(x, t, hum) > .5, seed)
    f0, own = measure(y)
    hers, was = y, loudness(own)
    n = min(len(own), len(gs))
    f0, own, gs, g0, hum, tune = f0[:n], own[:n], gs[:n], g0[:n], hum[:n], tune[:n]
    sure = np.where(f0 > 0)[0]  # where her voice fails for a moment, take the nearest place where it does not
    own = own[[sure[np.argmin(np.abs(sure - i))] if hum[i] and not f0[i] and len(sure) else i for i in range(n)]]
    voice = gaussian_filter1d(hum.astype(float), 1.)[:, None]
    # the example, as if its head were as small as hers
    smaller = lambda m: np.stack([np.interp(HZ / size, HZ, row) for row in m])
    goal = smaller(gs) * voice + gs * (1 - voice)
    # in a vowel the high sounds stay hers; n and m need them to be understood
    vowel = 1 / (1 + np.exp(-(loudness(gs, 600, 3500) - loudness(gs, 0, 450) + 20) / 2.5))
    high = np.clip((HZ - top) / 1500, 0, 1)[None] * (1 - (hi * vowel + 1 - vowel))[:, None]
    move = (goal - loudness(goal)[:, None]) - (own - loudness(own)[:, None])
    shape = own + np.clip(move, -40, 40) * (1 - high * voice)
    shape = gaussian_filter1d(shape, .5, axis=0)
    shape += (loudness(gs) - loudness(shape))[:, None]
    breath = pyworld.d4c(np.ascontiguousarray(guide), g0, np.arange(n) * .005, OUT, fft_size=2048)
    breath = np.where(hum[:, None], np.clip(smaller(breath), 1e-4, .9999), 1.)
    y = pyworld.synthesize(np.where(hum, PITCH * 2 ** (tune / 12), 0.), np.ascontiguousarray(10 ** (shape / 10)), np.ascontiguousarray(breath), OUT, 5.)
    if hiss:  # f, s, t and so on straight from her recordings, as loud as in the example
        m = min(len(y), len(hers))
        x, at = np.arange(m) / 120, np.arange(n)
        own_part = np.interp(x, at, 1 - gaussian_filter1d(hum.astype(float), .7))
        up = np.interp(x, at, np.clip(loudness(gs) - was[:n], -30, 20))
        y = y[:m] * np.sqrt(1 - own_part) + hers[:m] * hiss * 10 ** (up / 20) * np.sqrt(own_part)
    y[:72] *= np.linspace(0, 1, 72)
    y[-240:] *= np.linspace(1, 0, 240)
    # equally loud to the ear: high sounds count more, pauses do not count
    loud = (10 ** (shape / 10) * np.interp(HZ, [60, 200, 1000, 2000], [0, 1, 1, 2.5])).mean(1)
    y *= 10 ** -.87 / np.sqrt(loud[loud > .1 * loud.mean()].mean())
    return y * min(1, .95 / np.abs(y).max())


def main(library, kokoro, out):
    bank, example, out = Bank(library), Example(kokoro), Path(out)
    best = json.loads((Path(__file__).parent / 'best.json').read_text())  # the settings that came out clearest for each clip
    out.mkdir(parents=True, exist_ok=True)
    for name, (text, spoken, keep) in CLIPS.items():
        sound = speak(bank, example, **dict(text=text, spoken=spoken, keep=keep) | DEFAULT | best.get(name, {}))
        subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'f64le', '-ar', str(OUT), '-ac', '1', '-i', '-', '-b:a', '48k', '-map_metadata', '-1',
                        str(out / f'{name}.mp3')], input=sound.tobytes(), check=True)


if __name__ == '__main__':
    main(*sys.argv[1:])
