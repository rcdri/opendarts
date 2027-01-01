"""Number rings and made-up logos for the outer band of the board."""
import glob
import string

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

from .board import SECTORS

N = 1024
K = N / 460.0

# Digits as pen strokes in a 1 x 1.6 box, the way bent-wire numbers are made.
_W = {
    "0": [[(.5, 0), (.1, .3), (.05, .8), (.1, 1.3), (.5, 1.6), (.9, 1.3), (.95, .8), (.9, .3), (.5, 0)]],
    "1": [[(.25, .3), (.55, 0), (.55, 1.6)]],
    "2": [[(.08, .4), (.2, .1), (.5, 0), (.85, .15), (.9, .5), (.6, .95), (.08, 1.6), (.95, 1.6)]],
    "3": [[(.1, .2), (.45, 0), (.85, .2), (.8, .6), (.42, .75), (.9, .95), (.92, 1.35), (.5, 1.6), (.08, 1.4)]],
    "4": [[(.7, 1.6), (.7, 0), (.05, 1.1), (.98, 1.1)]],
    "5": [[(.85, 0), (.2, 0), (.12, .7), (.55, .6), (.92, .95), (.85, 1.4), (.45, 1.6), (.08, 1.4)]],
    "6": [[(.8, .05), (.3, .5), (.08, 1.05), (.25, 1.5), (.6, 1.6), (.92, 1.25), (.75, .85), (.4, .8), (.1, 1.1)]],
    "7": [[(.05, 0), (.95, 0), (.4, 1.6)]],
    "8": [[(.5, .72), (.15, .45), (.25, .08), (.5, 0), (.75, .08), (.85, .45), (.5, .72), (.08, 1.1), (.2, 1.5), (.5, 1.6), (.8, 1.5), (.92, 1.1), (.5, .72)]],
    "9": [[(.9, .5), (.6, .8), (.2, .7), (.08, .35), (.4, 0), (.75, .1), (.92, .5), (.7, 1.1), (.25, 1.6)]],
}
_FONTS = None


def fonts():
    global _FONTS
    if _FONTS is None:
        ok = []
        for f in sorted(glob.glob("/usr/share/fonts/**/*.[to]tf", recursive=True)):
            if any(b in f.lower() for b in ("emoji", "symbol", "math", "cjk", "icon")):
                continue
            try:
                ft = ImageFont.truetype(f, 40)
                if ft.getbbox("8")[2] > 5 and ft.getmask("8").getbbox() != ft.getmask("\uffff").getbbox():
                    ok.append(f)
            except Exception:
                pass
        _FONTS = ok
    return _FONTS


def _curve(pts, rng, smooth):
    p = np.array(pts, float)
    if not smooth or len(p) < 3:
        return p
    out = []
    q = np.vstack([p[0], p, p[-1]])
    for i in range(1, len(q) - 2):
        for t in np.linspace(0, 1, 8, endpoint=False):
            a, b, c, d = q[i - 1:i + 3]
            out.append(.5 * ((2 * b) + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t ** 3))
    return np.array(out + [p[-1]])


def _wire_text(txt, h, thick, rng, smooth, aspect):
    s = h / 1.6
    pad = int(thick * 2 + 4)
    w = int(len(txt) * s * aspect + (len(txt) - 1) * s * .35) + 2 * pad
    im = np.zeros((int(h) + 2 * pad, w), np.uint8)
    x = pad
    for ch in txt:
        for st in _W[ch]:
            p = _curve(st, rng, smooth) * [s * aspect, s] + [x, pad]
            cv2.polylines(im, [np.round(p * 16).astype(np.int32)], False, 255, max(1, int(round(thick))), cv2.LINE_AA, 4)
        x += int(s * aspect + s * .35)
    return im


def _font_text(txt, h, font, outline=0):
    ft = ImageFont.truetype(font, max(8, int(h * 1.35)))
    x0, y0, x1, y1 = ft.getbbox(txt)
    im = Image.new("L", (x1 - x0 + 12, y1 - y0 + 12))
    d = ImageDraw.Draw(im)
    if outline:
        d.text((6 - x0, 6 - y0), txt, font=ft, fill=0, stroke_width=outline, stroke_fill=255)
    else:
        d.text((6 - x0, 6 - y0), txt, font=ft, fill=255)
    return np.array(im)


def _stamp(dst, patch, r, ang, turn):
    """Paste `patch` centred at radius r mm, `ang` radians clockwise from the top, rotated by `turn`."""
    h, w = patch.shape
    cx, cy = N / 2 + r * K * np.sin(ang), N / 2 - r * K * np.cos(ang)
    c, s = np.cos(turn), np.sin(turn)
    M = np.array([[c, -s, cx - c * w / 2 + s * h / 2], [s, c, cy - s * w / 2 - c * h / 2]])
    np.maximum(dst, cv2.warpAffine(patch, M, (N, N), flags=cv2.INTER_LINEAR), out=dst)


def make_texture(seed):
    rng = np.random.default_rng(seed)
    tex = np.zeros((N, N, 3), np.uint8)
    num, la, lb = (np.zeros((N, N), np.uint8) for _ in range(3))
    r = rng.uniform(194, 207)
    h = rng.uniform(17, 31) * K
    style = rng.random()
    flip, side = rng.random() < .7, int(rng.integers(4, 6))  # lower half printed the other way up, as on most boards
    worn = .15 if rng.random() < .35 else 0  # digits that fell off: a 14 without its 4 looks like a 1
    font = str(rng.choice(fonts()))
    thick = rng.uniform(1.3, 3.2) * K
    smooth, aspect = rng.random() < .75, rng.uniform(.75, 1.15)
    outline = int(rng.integers(2, 5)) if rng.random() < .15 else 0
    for i, s in enumerate(SECTORS):
        a = np.radians(18 * i)
        if style < .5:
            p = _wire_text(str(s), h, thick, rng, smooth, aspect)
        elif style < .62:
            f = int(rng.choice([cv2.FONT_HERSHEY_SIMPLEX, cv2.FONT_HERSHEY_DUPLEX, cv2.FONT_HERSHEY_COMPLEX])) if i == 0 else f
            sc, th = h / 22, max(1, int(thick * .8))
            (w, hh), _ = cv2.getTextSize(str(s), f, sc, th)
            p = np.zeros((hh + 16, w + 16), np.uint8)
            cv2.putText(p, str(s), (8, hh + 8), f, sc, 255, th, cv2.LINE_AA)
        else:
            p = _font_text(str(s), h, font, outline)
        if s > 9 and rng.random() < worn:
            p = p.copy()
            half = p.shape[1] // 2
            (p[:, half:] if rng.random() < .7 else p[:, :half])[...] = 0
        turn = a + (np.pi if flip and side < i < 20 - side else 0) + rng.normal(0, .02)
        _stamp(num, p, r, a, turn)
    if rng.random() < .75:  # the wire hoop the numbers hang from
        for rr in ([rng.uniform(211, 223)] if rng.random() < .8 else [rng.uniform(180, 186), rng.uniform(214, 222)]):
            cv2.circle(num, (N * 8, N * 8), int(rr * K * 16), 255, max(1, int(rng.uniform(1.0, 2.4) * K)), cv2.LINE_AA, 4)
    for ch in (la, lb):
        for _ in range(int(rng.integers(0, 3))):
            word = "".join(rng.choice(list(string.ascii_uppercase if rng.random() < .7 else string.ascii_lowercase + "0123456789"), int(rng.integers(3, 11))))
            p = _font_text(word, rng.uniform(9, 24) * K, str(rng.choice(fonts())), int(rng.random() < .2) * 2)
            ang = rng.choice([0, np.pi, rng.uniform(0, 2 * np.pi)]) + rng.normal(0, .03)
            rad = rng.uniform(180, 202)
            if rng.random() < .6:  # bent around the rim
                x = ang - (p.shape[1] / 2) / (rad * K)
                step = 14
                for c in range(0, p.shape[1], step):
                    _stamp(ch, p[:, c:c + step + 1], rad, x + (c + step / 2) / (rad * K), x + (c + step / 2) / (rad * K))
            else:
                _stamp(ch, p, rad, ang, ang if rng.random() < .5 else 0)
        if rng.random() < .25:
            a, rad = rng.uniform(0, 6.28), rng.uniform(185, 200)
            cv2.circle(ch, (int(N / 2 + rad * K * np.sin(a)), int(N / 2 - rad * K * np.cos(a))), int(rng.uniform(6, 20) * K), 255, -1 if rng.random() < .3 else int(rng.integers(2, 7)), cv2.LINE_AA)
    tex[..., 0], tex[..., 1], tex[..., 2] = num, la, lb
    return tex
