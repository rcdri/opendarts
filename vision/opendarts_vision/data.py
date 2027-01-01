"""Training samples: warps, alignment jitter, and everything a bad phone camera does to a picture."""
import cv2
import numpy as np
import torch
from torch.utils.data import Dataset

from .board import CROP, SECTORS, apply_h, rect_matrix, template

cv2.setNumThreads(0)
R480 = rect_matrix()
R480_INV = np.linalg.inv(R480)


def camera_abuse(im, rng, strength=1.0):
    """im: uint8 BGR. Colour casts, noise, blur, smeared lenses, blown highlights, JPEG mush."""
    p = lambda q: rng.random() < q * strength
    h, w = im.shape[:2]
    if p(.35):  # low resolution sensor or far away board
        k = rng.uniform(.35, .9)
        im = cv2.resize(cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA), (w, h), interpolation=int(rng.choice([cv2.INTER_LINEAR, cv2.INTER_CUBIC])))
    if p(.15):
        im = cv2.GaussianBlur(im, (0, 0), rng.uniform(.5, 1.7))
    if p(.1):  # shake
        n = int(rng.integers(3, 8))
        k = np.zeros((n, n), np.float32)
        a = rng.uniform(0, np.pi)
        c = (n - 1) / 2
        cv2.line(k, (int(round(c - c * np.cos(a))), int(round(c - c * np.sin(a)))), (int(round(c + c * np.cos(a))), int(round(c + c * np.sin(a)))), 1.0)
        im = cv2.filter2D(im, -1, k / max(k.sum(), 1))
    f = im.astype(np.float32) / 255
    if p(.8):
        f = f * rng.normal(1, .1, 3).astype(np.float32)
        f = np.maximum(f, 0) ** np.float32(np.exp(rng.normal(0, .28)))
        f = (f - .4) * np.float32(np.exp(rng.normal(0, .2))) + .4 + np.float32(rng.normal(0, .07))
    if p(.45):  # saturation
        g = f.mean(2, keepdims=True)
        f = g + (f - g) * np.float32(rng.uniform(.25, 1.5))
    if p(.15):  # greasy lens
        s = cv2.resize(f, (w // 8, h // 8), interpolation=cv2.INTER_AREA)
        s = cv2.resize(cv2.GaussianBlur(np.maximum(s, 0), (0, 0), rng.uniform(1.5, 5)), (w, h))
        f = f * .85 + s * np.float32(rng.uniform(.15, .55)) + np.float32(rng.uniform(0, .06))
    if p(.3):  # a lamp hot spot or a soft shadow
        cx, cy, r = rng.uniform(0, w), rng.uniform(0, h), rng.uniform(.25, .9) * w
        yy, xx = np.ogrid[:h, :w]
        m = np.exp(-((xx - cx) ** 2 + (yy - cy) ** 2) / (2 * r * r)).astype(np.float32)[..., None]
        f = f * (1 + m * np.float32(rng.uniform(-.6, 1.2)))
    if p(.12):  # hard shadow edge
        a, d = rng.uniform(0, 2 * np.pi), rng.uniform(-.3, .3) * w
        yy, xx = np.ogrid[:h, :w]
        m = ((xx - w / 2) * np.cos(a) + (yy - h / 2) * np.sin(a) > d).astype(np.float32)
        f = f * (1 - cv2.GaussianBlur(m, (0, 0), rng.uniform(1, 6))[..., None] * np.float32(rng.uniform(.2, .6)))
    if p(.45):
        n = rng.normal(0, 1, f.shape).astype(np.float32)
        if rng.random() < .4:  # blotchy, denoised-looking chroma noise
            n = cv2.GaussianBlur(n, (0, 0), 1.0) * 2.2
        f = f + n * np.float32(rng.uniform(.005, .06)) * np.sqrt(np.clip(f, .05, 1))
    im = (np.clip(f, 0, 1) * 255 + .5).astype(np.uint8)
    if p(.15):  # phone over-sharpening
        b = cv2.GaussianBlur(im, (0, 0), 1.2)
        im = cv2.addWeighted(im, 1 + rng.uniform(.3, 1.2), b, -rng.uniform(.3, 1.2), 0)
    if p(.35):
        im = cv2.imdecode(cv2.imencode(".jpg", im, [cv2.IMWRITE_JPEG_QUALITY, int(rng.integers(22, 85))])[1], 1)
    return im


def jitter_h(rng, k=1.0):
    """Small random homography in board mm: how wrong the board finder may be."""
    a = np.radians(rng.normal(0, 1.6 * k))
    s = np.exp(rng.normal(0, .02 * k, 2))
    sh = rng.normal(0, .012 * k)
    A = np.array([[np.cos(a), -np.sin(a)], [np.sin(a), np.cos(a)]]) @ np.array([[s[0], sh], [0, s[1]]])
    P = np.eye(3)
    P[:2, :2] = A
    P[:2, 2] = rng.normal(0, 3.5 * k, 2)
    P[2, :2] = rng.normal(0, 7e-5 * k, 2)
    return P


def symmetry(rng):
    """The board's colours repeat every 36 degrees and mirror left to right."""
    a = np.radians(36 * rng.integers(10))
    S = np.array([[np.cos(a), -np.sin(a), 0], [np.sin(a), np.cos(a), 0], [0, 0, 1]])
    return S @ np.diag([-1.0, 1, 1]) if rng.random() < .5 else S


def read(path, reduce=1):
    return cv2.imread(path, {1: cv2.IMREAD_COLOR, 2: cv2.IMREAD_REDUCED_COLOR_2}[reduce])


def tip_targets(px, vis, n):
    """px: tips in crop pixels. Heat map, offsets and masks at stride 2."""
    g = n // 2
    heat = np.zeros((g, g), np.float32)
    keep = np.ones((g, g), np.float32)
    off = np.zeros((2, g, g), np.float32)
    om = np.zeros((g, g), np.float32)
    best = np.full((g, g), 1e9, np.float32)
    yy, xx = np.mgrid[:g, :g].astype(np.float32)
    for (x, y), v in zip(px, vis):
        cx, cy = x / 2 - .5, y / 2 - .5
        if not (-1 < cx < g and -1 < cy < g):
            continue
        d2 = (xx - cx) ** 2 + (yy - cy) ** 2
        if v < .12:  # nobody could see this one
            keep[d2 < 36] = 0
            continue
        t = np.exp(-d2 / (2 * 1.25 ** 2))
        ix, iy = int(np.clip(round(cx), 0, g - 1)), int(np.clip(round(cy), 0, g - 1))
        t[iy, ix] = 1
        heat = np.maximum(heat, t)
        near = (np.maximum(abs(xx - ix), abs(yy - iy)) <= 1) & (d2 < best)
        best[near] = d2[near]
        off[0][near], off[1][near] = (cx - xx)[near], (cy - yy)[near]
        om[near] = 1
        keep[iy, ix] = 1
    return heat, keep, off, om


def body_targets(ids, C, px, n):
    """Which cells (stride 4) show a dart, and the vector from each to that dart's tip in units of 32 px."""
    g = n // 4
    S = np.array([[.5, 0, -.25], [0, .5, -.25], [0, 0, 1.0]])
    a = cv2.warpPerspective(ids, S @ C, (2 * g, 2 * g), flags=cv2.INTER_NEAREST)
    a = a.reshape(g, 2, g, 2).transpose(0, 2, 1, 3).reshape(g, g, 4).max(2)
    a[a > len(px)] = 0
    m = (a > 0).astype(np.float32)
    v = np.zeros((2, g, g), np.float32)
    w = np.zeros((g, g), np.float32)
    if m.any():
        y, x = np.nonzero(a)
        k = a[y, x] - 1
        q = px[k]
        v[0, y, x], v[1, y, x] = (q[:, 0] - (x + .5) * 4) / 32, (q[:, 1] - (y + .5) * 4) / 32
        w[y, x] = 1 / np.bincount(k, minlength=len(px))[k]  # small glimpses of a dart count as much as big ones
    return m, v, w


def nearest_tip(px, n):
    """For every pixel at stride 2, where the closest labelled tip is. Far away when there is none."""
    g = n // 2
    if not len(px):
        return np.full((2, g, g), 1e4, np.float32)
    yy, xx = (np.mgrid[:g, :g] + .5) * 2
    k = ((xx[..., None] - px[:, 0]) ** 2 + (yy[..., None] - px[:, 1]) ** 2).argmin(2)
    return px[k].transpose(2, 0, 1).astype(np.float32)


TEMPLATE = np.round(template() * 255).astype(np.uint8)


class TipData(Dataset):
    def __init__(self, items, n, size=320, train=True, weights=None, seed=0, focus=.85, ramp=0):
        """focus: share of crops placed around a dart. ramp: camera damage builds up over this many samples."""
        self.items, self.n, self.size, self.train, self.seed, self.focus, self.ramp = items, n, size, train, seed, focus, ramp
        self.p = None if weights is None else np.cumsum(weights) / np.sum(weights)

    def __len__(self):
        return self.n

    def __getitem__(self, i):
        rng = np.random.default_rng((self.seed, i))
        it = self.items[int(np.searchsorted(self.p, rng.random())) if self.p is not None else int(rng.integers(len(self.items)))]
        im = read(it["file"])
        H, n = it["H"], self.size
        # the network sees the board through a slightly wrong alignment: crop pixel -> believed mm -> true mm -> photo
        k = rng.choice([.05, .15, .4], p=[.4, .4, .2])
        S = symmetry(rng)
        P = S @ jitter_h(rng, k)
        ox, oy = rng.integers(0, CROP - n + 1, 2)
        if len(it["tips"]) and rng.random() < self.focus:
            q = apply_h(np.linalg.inv(P @ R480_INV), it["tips"][int(rng.integers(len(it["tips"])))][None])[0]
            ox, oy = np.clip(q - rng.uniform(.15, .85, 2) * n, 0, CROP - n).astype(int)
        T = np.array([[1, 0, ox], [0, 1, oy], [0, 0, 1.0]])
        to_mm = P @ R480_INV @ T
        C = np.linalg.inv(H @ to_mm)
        small = np.sqrt(abs(np.linalg.det((H @ to_mm)[:2, :2])))
        crop = cv2.warpPerspective(im, C, (n, n), flags=cv2.INTER_LINEAR if small < 1.6 else cv2.INTER_AREA, borderMode=cv2.BORDER_CONSTANT)
        crop = camera_abuse(crop, rng, (1.0 if it["src"] == "synth" else .7) * (min(1, .15 + .85 * i / self.ramp) if self.ramp else 1))
        px = apply_h(np.linalg.inv(to_mm), it["tips"]) if len(it["tips"]) else np.zeros((0, 2))
        heat, keep, off, om = tip_targets(px, it.get("vis", np.ones(len(px))), n)
        ids = cv2.imread(it["file"][:-3] + "png", cv2.IMREAD_UNCHANGED) if it["src"] == "synth" else None
        if ids is not None:
            bm, bv, bw = body_targets(ids, C, px, n)
        else:
            bm, bv, bw = np.zeros((n // 4, n // 4), np.float32), np.zeros((2, n // 4, n // 4), np.float32), np.zeros((n // 4, n // 4), np.float32)
        x = np.concatenate([crop[..., ::-1].transpose(2, 0, 1), TEMPLATE[:, oy:oy + n, ox:ox + n]])
        return torch.from_numpy(x), heat[None], keep[None], off, om[None], bm[None], bv, bw[None], np.float32(ids is not None), nearest_tip(px, n)


def letterbox(shape, n=256):
    """Photo pixel -> network input pixel."""
    h, w = shape[:2]
    k = n / max(h, w)
    return np.array([[k, 0, (n - w * k) / 2], [0, k, (n - h * k) / 2], [0, 0, 1.0]])


class BoardData(Dataset):
    """Whole frames for the board finder. Targets: scoring area coverage and a bull heat map at stride 4."""

    def __init__(self, items, n, seed=0, size=256):
        self.items, self.n, self.seed, self.size = items, n, seed, size

    def __len__(self):
        return self.n

    def __getitem__(self, i):
        rng = np.random.default_rng((self.seed, i, 5))
        it = self.items[int(rng.integers(len(self.items)))]
        im, n = read(it["file"]), self.size
        L = letterbox(im.shape, n)
        c = n / 2
        a = rng.normal(0, .12) if rng.random() < .7 else rng.uniform(-np.pi, np.pi)
        s = np.exp(rng.uniform(-.75, 0) if rng.random() < .15 else rng.uniform(-.3, .32))
        A = np.array([[np.cos(a), -np.sin(a), 0], [np.sin(a), np.cos(a), 0], [0, 0, 1.0]]) @ np.diag([s * np.exp(rng.normal(0, .08)), s, 1])
        if rng.random() < .5:
            A = A @ np.diag([-1.0, 1, 1])
        A[2, :2] = rng.normal(0, 4e-4, 2)
        t = rng.normal(0, 16, 2)
        M = np.array([[1, 0, c + t[0]], [0, 1, c + t[1]], [0, 0, 1.0]]) @ A @ np.array([[1, 0, -c], [0, 1, -c], [0, 0, 1.0]]) @ L
        fill = tuple(int(v) for v in rng.integers(0, 200, 3)) if rng.random() < .5 else (0, 0, 0)
        x = cv2.warpPerspective(im, M, (n, n), flags=cv2.INTER_AREA, borderMode=cv2.BORDER_REPLICATE if rng.random() < .6 else cv2.BORDER_CONSTANT, borderValue=fill)
        x = camera_abuse(x, rng, .9)
        if rng.random() < .2:  # something in the way
            q = rng.integers(0, n, 2)
            cv2.rectangle(x, tuple(int(v) for v in q), tuple(int(v) for v in q + rng.integers(10, 90, 2)), tuple(int(v) for v in rng.integers(0, 256, 3)), -1)
        H = M @ it["H"]
        th = np.linspace(0, 2 * np.pi, 96, endpoint=False)
        ring = apply_h(H, np.stack([np.cos(th), np.sin(th)], 1) * 170)
        big = np.zeros((n, n), np.uint8)
        cv2.fillPoly(big, [np.round(ring * 16).astype(np.int32)], 255, cv2.LINE_AA, 4)
        mask = cv2.resize(big, (n // 4, n // 4), interpolation=cv2.INTER_AREA).astype(np.float32) / 255
        b = apply_h(H, [[0, 0]])[0] / 4 - .5
        yy, xx = np.mgrid[:n // 4, :n // 4]
        heat = np.exp(-((xx - b[0]) ** 2 + (yy - b[1]) ** 2) / (2 * 1.3 ** 2)).astype(np.float32)
        return torch.from_numpy(x[..., ::-1].transpose(2, 0, 1).copy()), mask[None], heat[None]


class NumberData(Dataset):
    """32 x 32 patches cut from the number ring, upright with respect to the bull."""

    def __init__(self, items, n, seed=0):
        self.items, self.n, self.seed = items, n, seed

    def __len__(self):
        return self.n

    def __getitem__(self, i):
        rng = np.random.default_rng((self.seed, i, 9))
        it = self.items[int(rng.integers(len(self.items)))]
        im = read(it["file"])
        xs, ys = [], []
        ks = rng.permutation(20)[:8]
        for k in ks:
            C = np.linalg.inv(it["H"] @ jitter_h(rng, .5) @ number_patch(int(k)))
            x = cv2.warpPerspective(im, C, (32, 32), flags=cv2.INTER_AREA)
            q = apply_h(it["H"] @ number_patch(int(k)), [[16, 16]])[0]
            inside = 0 < q[0] < im.shape[1] and 0 < q[1] < im.shape[0]
            if rng.random() < .22:  # worn off, painted over or never there: nothing to read
                e = np.concatenate([x[:4], x[-4:]]).reshape(-1, 3)
                blank = np.median(e, 0) + rng.normal(0, e.std(0).clip(1, 12) * .5, (32, 32, 3))
                x = cv2.GaussianBlur(np.clip(blank, 0, 255).astype(np.uint8), (0, 0), rng.uniform(.4, 1.5))
                inside = False
            elif rng.random() < .25:  # scuffed but readable
                for _ in range(int(rng.integers(1, 5))):
                    a, b = rng.integers(0, 32, 2), rng.integers(0, 32, 2)
                    cv2.line(x, a.tolist(), b.tolist(), rng.integers(0, 255, 3).tolist(), 1, cv2.LINE_AA)
            xs.append(camera_abuse(x, rng, .8)[..., ::-1].transpose(2, 0, 1))
            ys.append(SECTORS[k] - 1 if inside else 20)
        return torch.from_numpy(np.stack(xs).copy()), torch.tensor(ys)


def number_patch(k, n=32, half=26.0, r=201.0):
    """Patch pixel -> board mm for the number of sector k. 'Up' in the patch points away from the bull."""
    a = np.radians(18 * k)
    u, v = np.array([np.sin(a), np.cos(a)]), np.array([np.cos(a), -np.sin(a)])
    s = 2 * half / n
    return np.array([[v[0] * s, -u[0] * s, u[0] * (r + half) - v[0] * half], [v[1] * s, -u[1] * s, u[1] * (r + half) - v[1] * half], [0, 0, 1.0]])
