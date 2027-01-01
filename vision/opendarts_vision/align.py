"""Exact board alignment without a network. Every wire's place on a real board is known, so look for each one near where it
should be and fit the camera position to all of them at once. Wires hidden by darts, glare or damage are voted down."""
import cv2
import numpy as np

from .board import CROP, R_BULL, R_DOUBLE_IN, R_DOUBLE_OUT, R_OUTER_BULL, R_TREBLE_IN, R_TREBLE_OUT, rect_matrix

STEP = .5  # mm between samples along a search line


def _model():
    """Points on the wires: x, y, search direction, signal (0 brightness, 1 red against green), expected sign, reach limit."""
    out = []
    for k in range(20):
        a = np.radians(18 * k + 9)
        u, t = (np.sin(a), np.cos(a)), (np.cos(a), -np.sin(a))  # outwards, clockwise
        for r in list(np.arange(30, 93, 5.0)) + list(np.arange(112, 157, 4.0)):
            out.append([r * u[0], r * u[1], t[0], t[1], 0, 1 if k % 2 == 0 else -1, r * .26])
        for da in (-6, -2, 2, 6):
            a = np.radians(18 * k + da)
            u, s = (np.sin(a), np.cos(a)), 1 if k % 2 == 0 else -1  # even sectors have red beds
            for r, e in ((R_TREBLE_IN, 1), (R_TREBLE_OUT, -1), (R_DOUBLE_IN, 1), (R_DOUBLE_OUT, -1)):
                out.append([r * u[0], r * u[1], u[0], u[1], 1, s * e, 8.0])
        if k % 2 == 0:
            a = np.radians(18 * k)
            u = (np.sin(a), np.cos(a))
            out.append([R_OUTER_BULL * u[0], R_OUTER_BULL * u[1], u[0], u[1], 1, 1, 4.5])
            out.append([R_BULL * u[0], R_BULL * u[1], u[0], u[1], 1, -1, 4.0])
    return np.array(out)


MODEL = _model()
_R = rect_matrix()


def _basis(m):
    x, y, nx, ny = m[:, 0] / 170, m[:, 1] / 170, m[:, 2], m[:, 3]
    q = x * nx + y * ny
    return np.stack([nx, ny, x * nx, y * nx, x * ny, y * ny, x * q, y * q], 1)


_B = _basis(MODEL)


def _update(p):
    """The homography that moves board points by the fitted amounts."""
    k = 170.0
    return np.array([[1 + p[2] / k, p[3] / k, p[0]], [p[4] / k, 1 + p[5] / k, p[1]], [-p[6] / k ** 2, -p[7] / k ** 2, 1]])


def align(flat, reach=(13, 7, 4, 3), debug=False):
    """flat: the flattened view (BGR, CROP x CROP). Returns G, which takes true board mm to believed board mm, and a quality dict."""
    f = cv2.GaussianBlur(flat, (0, 0), .8).astype(np.float32)
    sig = np.stack([f.mean(2), f[..., 2] - f[..., 1]], -1)
    G, M = np.eye(3), MODEL
    for it, far in enumerate(reach):
        lim = np.minimum(far, M[:, 6])
        w = 2.5 if it else 3.5  # width of each side of the edge, mm
        n = int(round((far + w + 1) / STEP))
        off = np.arange(-n, n + 1) * STEP
        q = np.stack([M[:, 0, None] + M[:, 2, None] * off, M[:, 1, None] + M[:, 3, None] * off], -1).reshape(-1, 2)
        A = _R @ G
        z = q @ A[:, :2].T + A[:, 2]
        z = (z[:, :2] / z[:, 2:]).astype(np.float32).reshape(len(M), -1, 2)
        s = cv2.remap(sig, z[..., 0], z[..., 1], cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        s = np.where(M[:, 4, None] == 0, s[..., 0], s[..., 1])
        c = np.concatenate([np.zeros((len(M), 1)), np.cumsum(s, 1)], 1)
        gap, wid = int(1 / STEP), int(w / STEP)  # leave out the wire itself
        i = np.arange(gap + wid, len(off) - gap - wid)
        hi = (c[:, i + gap + wid + 1] - c[:, i + gap + 1]) / wid
        lo = (c[:, i - gap] - c[:, i - gap - wid]) / wid
        e = (hi - lo) * M[:, 5, None]
        d = off[i]
        e = np.where(np.abs(d) <= lim[:, None], e, -1e9)
        j = e.argmax(1)
        r = np.arange(len(M))
        v = e[r, j]
        inner = (j > 0) & (j < len(d) - 1)
        l_, r_ = e[r, np.maximum(j - 1, 0)], e[r, np.minimum(j + 1, len(d) - 1)]
        inner &= (l_ > -1e8) & (r_ > -1e8)
        den = l_ - 2 * v + r_
        x = d[j] + np.where(inner & (den < -1e-6), .5 * (l_ - r_) / np.where(den < -1e-6, den, -1) * STEP, 0)
        scale = np.array([np.median(np.maximum(0, v[M[:, 4] == g])) + 2 for g in (0, 1)])[M[:, 4].astype(int)]
        base = np.clip(v / scale, 0, 1.5) * inner  # strong edges count more, ones stuck at the end of the search not at all
        k, p = np.ones(len(M)), np.zeros(8)
        for _ in range(8):
            ww = base * k
            p = np.linalg.solve((_B * ww[:, None]).T @ _B + np.diag([1e-3] * 6 + [.5] * 2), (_B * ww[:, None]).T @ x)
            res = np.abs(_B @ p - x)
            t = max(.35, 1.5 * np.median(res[base > .3]) if (base > .3).any() else 9)
            k = 1 / (1 + (res / t) ** 2) ** 2
        G = G @ _update(p)
        G /= G[2, 2]
    good = (res < 1.0) & (base > .25)
    return G, dict(agree=float(good.mean()), res=float(np.median(res)), moved=float(np.abs(p).max()))
