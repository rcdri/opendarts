"""Photo -> dart scores. This is the reference implementation; app/src/vision mirrors it step by step."""
import cv2
import numpy as np
import torch

from .board import CROP, SECTORS, apply_h, rect_matrix, score, template
from .data import letterbox, number_patch
from .nets import tips_fine

R = rect_matrix()
R_INV = np.linalg.inv(R)
TEMPLATE = torch.from_numpy(template())[None]
LOW = .08     # weakest score map peak worth asking the bodies about
HIDDEN = 6.0  # weight of votes needed to believe in a tip that is out of sight


def fit_ellipse(p):
    """Robust a x^2 + b xy + c y^2 + d x + e y = 1 fit. Returns centre and the 2x2 shape matrix M, (x-c)' M (x-c) = 1."""
    m, s = p.mean(0), max(1e-6, p.std())
    q = (p - m) / s
    A = np.stack([q[:, 0] ** 2, q[:, 0] * q[:, 1], q[:, 1] ** 2, q[:, 0], q[:, 1]], 1)
    w = np.ones(len(q))
    for _ in range(12):
        W = A * w[:, None]
        v = np.linalg.solve(W.T @ A + 1e-9 * np.eye(5), W.sum(0))
        a, b, c, d, e = v
        res = A @ v - 1
        g = np.hypot(2 * a * q[:, 0] + b * q[:, 1] + d, b * q[:, 0] + 2 * c * q[:, 1] + e)
        r = np.abs(res) / np.maximum(g, 1e-6)
        k = max(.012, np.median(r) * 1.5)
        w = 1 / (1 + (r / k) ** 2) / np.maximum(g, 1e-6) ** 2
    Q = np.array([[a, b / 2], [b / 2, c]])
    ctr = -np.linalg.solve(2 * Q, [d, e])
    f = 1 + ctr @ Q @ ctr
    M = Q / f
    if np.linalg.eigvalsh(M)[0] <= 0:
        return None
    return ctr * s + m, M / s ** 2


def sqrtm2(M):
    t, d = np.trace(M), np.sqrt(np.linalg.det(M))
    return (M + d * np.eye(2)) / np.sqrt(t + 2 * d)


def homography_from_disc(ctr, M, bull, radius=170.0):
    """The outline of a disc plus the image of its centre fix the homography up to a rotation of the disc."""
    W = sqrtm2(M)
    b = W @ (np.asarray(bull) - ctr)
    n = np.hypot(*b)
    if n > .85:
        b, n = b * .85 / n, .85
    u = b / n if n > 1e-6 else np.array([1.0, 0])
    B = np.array([[u[0], u[1], 0], [-u[1], u[0], 0], [0, 0, 1.0]])
    T = np.array([[1, 0, n], [0, np.sqrt(1 - n * n), 0], [n, 0, 1.0]])
    Wi = np.eye(3)
    Wi[:2, :2] = np.linalg.inv(W)
    Wi[:2, 2] = ctr
    H = Wi @ B.T @ T @ B @ np.diag([1 / radius, -1 / radius, 1])  # board y is up, image y is down
    return H / H[2, 2]


def rot(a):
    """Rotate board coordinates clockwise by a radians."""
    return np.array([[np.cos(a), np.sin(a), 0], [-np.sin(a), np.cos(a), 0], [0, 0, 1.0]])


_TH = np.radians(np.arange(0, 360, 1.5))
_RS = np.array([44, 56, 68, 80, 118, 128, 138, 148, 102, 165.0])


def colour_phase(im, H):
    """Rotation (mod 36 degrees) from the dark/light and red/green pattern."""
    g = np.stack([np.outer(_RS, np.sin(_TH)), np.outer(_RS, np.cos(_TH))], -1).reshape(-1, 2)
    p = np.round(apply_h(H, g)).astype(int)
    ok = (p[:, 0] >= 0) & (p[:, 1] >= 0) & (p[:, 0] < im.shape[1]) & (p[:, 1] < im.shape[0])
    v = np.zeros((len(g), 3))
    v[ok] = im[p[ok, 1], p[ok, 0]]
    ok, v = ok.reshape(len(_RS), -1), v.reshape(len(_RS), -1, 3)
    e = np.exp(1j * 10 * _TH)
    s = 0
    for i, r in enumerate(_RS):
        x = (v[i, :, 0] - v[i, :, 1]) * 2 if i >= 8 else -v[i].mean(1)
        if ok[i].sum() < 60:
            continue
        x = np.where(ok[i], x - x[ok[i]].mean(), 0)
        s = s + (x * e).sum() / ok[i].sum()
    return np.angle(s) / 10, abs(s)


def fit_homography(a, b, w):
    """Weighted least squares homography a -> b with two rounds of outlier down-weighting."""
    m, s = 240.0, 240.0
    a, b = (a - m) / s, (b - m) / s
    n = len(a)
    X = np.zeros((2 * n, 8))
    X[:n, 0:2], X[:n, 2], X[:n, 6:8] = a, 1, -a * b[:, :1]
    X[n:, 3:5], X[n:, 5], X[n:, 6:8] = a, 1, -a * b[:, 1:]
    y = np.concatenate([b[:, 0], b[:, 1]])
    k = np.ones(n)
    for _ in range(4):
        ww = np.concatenate([w * k] * 2)[:, None]
        h = np.linalg.solve((X * ww).T @ X + 1e-7 * np.eye(8), (X * ww).T @ y)
        r = np.hypot(*(np.split(X @ h - y, 2))) * s
        k = 1 / (1 + (r / 1.5) ** 2)
    H = np.append(h, 1).reshape(3, 3)
    N = np.array([[1 / s, 0, -m / s], [0, 1 / s, -m / s], [0, 0, 1]])
    H = np.linalg.inv(N) @ H @ N
    return H / H[2, 2], float(np.average(r, weights=w * k))


def crossings(mask, valid):
    """Sub-cell points where the mask passes 0.5."""
    out = []
    g = mask.shape[0]
    for ax in (0, 1):
        a, b = (mask[:-1], mask[1:]) if ax == 0 else (mask[:, :-1], mask[:, 1:])
        va, vb = (valid[:-1], valid[1:]) if ax == 0 else (valid[:, :-1], valid[:, 1:])
        y, x = np.nonzero(((a > .5) != (b > .5)) & va & vb)
        t = (.5 - a[y, x]) / (b[y, x] - a[y, x])
        out.append(np.stack([x + (t if ax == 1 else 0), y + (t if ax == 0 else 0)], 1))
    return (np.concatenate(out) + .5) * (256 / g)


class Pipeline:
    def __init__(self, board, tip, number=None, thresh=0.35):
        self.board, self.tip, self.number, self.thresh = board.eval(), tip.eval(), number and number.eval(), thresh

    @staticmethod
    def _t(x):
        return torch.from_numpy(x[..., ::-1].transpose(2, 0, 1).copy())[None].float() / 255 if x.ndim == 3 else torch.from_numpy(x[..., ::-1].transpose(0, 3, 1, 2).copy()).float() / 255

    @torch.no_grad()
    def find_board(self, im):
        L = letterbox(im.shape)
        x = cv2.warpPerspective(im, L, (256, 256), flags=cv2.INTER_AREA)
        o = torch.sigmoid(self.board(self._t(x)))[0].numpy()
        mask, heat = o
        iy, ix = np.unravel_index(heat.argmax(), heat.shape)
        if heat[iy, ix] < .15:
            return None
        y0, x0 = max(0, iy - 2), max(0, ix - 2)
        w = heat[y0:iy + 3, x0:ix + 3]
        yy, xx = np.mgrid[y0:y0 + w.shape[0], x0:x0 + w.shape[1]]
        bull = (np.array([(w * xx).sum(), (w * yy).sum()]) / w.sum() + .5) * 4
        # ignore outline points that touch the edge of the photo
        c = (np.arange(64) + .5) * 4
        h, wd = im.shape[:2]
        q = np.linalg.inv(L)
        px, py = c * q[0, 0] + q[0, 2], c * q[1, 1] + q[1, 2]
        m = 6 * q[0, 0]
        valid = np.outer((py > m) & (py < h - m), (px > m) & (px < wd - m))
        p = crossings(mask, valid)
        if len(p) < 12:
            return None
        e = fit_ellipse(p)
        if e is None:
            return None
        H = np.linalg.inv(L) @ homography_from_disc(*e, bull)
        ph, amp = colour_phase(im, H)
        H = H @ rot(ph)
        # start with the dark sector closest to the top of the picture as 20
        up = [(apply_h(H @ rot(np.radians(36 * k)), [[0, 100]])[0] - apply_h(H, [[0, 0]])[0]) for k in range(10)]
        k = int(np.argmin([v[1] / np.hypot(*v) for v in up]))
        H = H @ rot(np.radians(36 * k))
        return H / H[2, 2]

    def decode(self, t, d):
        """Tips from the score map, backed up by the votes of the dart bodies."""
        s = 1 / (1 + np.exp(-t[0]))
        pk = (s >= cv2.dilate(s, np.ones((3, 3)))) & (s > LOW)
        y, x = np.nonzero(pk)
        tips = np.stack([(x + t[1][y, x] + .5) * 2, (y + t[2][y, x] + .5) * 2], 1)
        conf = s[y, x].astype(float)
        by, bx = np.nonzero(d[0] > 0)
        far = np.hypot(d[1][by, bx], d[2][by, bx]) * 32
        v = np.stack([(bx + .5) * 4 + d[1][by, bx] * 32, (by + .5) * 4 + d[2][by, bx] * 32], 1)
        w = 1 / (1 + (far / 40) ** 2)  # cells near the tip know best
        # support: how much body points at this tip
        sup = np.array([(w * (np.hypot(*(v - q).T) < 7 + .12 * far)).sum() for q in tips]) if len(tips) else np.zeros(0)
        conf = conf * (.5 + .5 * np.minimum(1, sup / 3))
        keep = conf > self.thresh
        tips, conf = tips[keep], conf[keep]
        order = np.argsort(-conf)
        ok = []
        for i in order:  # the same dart twice
            if all(np.hypot(*(tips[i] - tips[j])) > 3.2 for j in ok):
                ok.append(i)
        tips, conf = tips[ok], conf[ok]
        # bodies whose tip nobody saw: a tight bundle of votes with no tip nearby
        free = np.ones(len(v), bool)
        for q in tips:
            free &= np.hypot(*(v - q).T) > 9 + .2 * far
        for _ in range(3):
            if (w * free).sum() < HIDDEN:
                break
            fv, fw = v[free], w[free]
            m = np.array([(fw * (np.hypot(*(fv - q).T) < 7)).sum() for q in fv[:: max(1, len(fv) // 80)]])
            q = fv[:: max(1, len(fv) // 80)][m.argmax()]
            if m.max() < HIDDEN:
                break
            near = np.hypot(*(fv - q).T) < 7
            q = (fv[near] * fw[near, None]).sum(0) / fw[near].sum()
            tips, conf = np.vstack([tips, q]), np.append(conf, .3)
            free &= np.hypot(*(v - q).T) > 9 + .2 * far
        # the line each dart makes across the flattened board: from the tip towards the flight
        c = np.stack([(bx + .5) * 4, (by + .5) * 4], 1)
        self.axes = np.zeros((len(tips), 2))
        for i, q in enumerate(tips):
            e = c - q
            n = np.hypot(*e.T)
            m = (np.hypot(*(v - q).T) < 7 + .12 * far) & (n > 6)
            if m.sum() >= 3:
                u = (e[m] / n[m, None]).sum(0)
                self.axes[i] = u / max(1e-6, np.hypot(*u))
        return tips, conf

    @torch.no_grad()
    def look(self, im, H):
        """One pass over the flattened view: tips in flattened pixels, and the alignment correction G."""
        x = cv2.warpPerspective(im, R @ np.linalg.inv(H), (CROP, CROP), flags=cv2.INTER_LINEAR)
        t, f, body = self.tip(torch.cat([self._t(x), TEMPLATE], 1))
        t, f = tips_fine(t)[0].numpy(), f[0].numpy()
        g = f.shape[1]
        c = (np.stack(np.meshgrid(np.arange(g), np.arange(g)), -1).reshape(-1, 2) + .5) * 16
        d = f[:2].reshape(2, -1).T * 16
        w = np.exp(-np.clip(f[2].reshape(-1), -4, 4)) ** 2
        w *= np.hypot(c[:, 0] - 240, c[:, 1] - 240) < 225
        G, res = fit_homography(c, c + d, w)
        tips, conf = self.decode(t, body[0].numpy())
        return tips, conf, G, dict(res=res, shift=float(np.abs(d)[w > 0].mean()), conf=float(np.average(np.exp(np.clip(f[2].reshape(-1), -4, 4)), weights=w > 0)))

    def refine(self, im, H, n=2):
        for _ in range(n):
            _, _, G, q = self.look(im, H)
            H = H @ R_INV @ np.linalg.inv(G) @ R
            H = H / H[2, 2]
        return H, q

    @torch.no_grad()
    def orient(self, im, H):
        """Vote on which of the ten colour-compatible rotations matches the printed numbers."""
        p = np.stack([cv2.warpPerspective(im, np.linalg.inv(H @ number_patch(k)), (32, 32), flags=cv2.INTER_LINEAR) for k in range(20)])
        lp = torch.log_softmax(self.number(self._t(p)), 1).numpy()
        lp = np.maximum(lp, -4)  # a single confident misread must not win the vote
        v = np.array([sum(lp[k, SECTORS[(k + 2 * r) % 20] - 1] for k in range(20)) for r in range(10)])
        r = int(v.argmax())
        s = np.sort(v)
        return H @ rot(np.radians(-36 * r)), float(s[-1] - s[-2]), r

    def __call__(self, im, H=None, orient=True):
        if H is None:
            H = self.find_board(im)
            if H is None:
                return None
            H, _ = self.refine(im, H, 2)
            if orient and self.number is not None:
                H2, margin, _ = self.orient(im, H)
                if margin > 4:
                    H = H2
        tips, conf, G, q = self.look(im, H)
        mm = apply_h(R_INV @ G, tips) if len(tips) else np.zeros((0, 2))
        return dict(H=H @ R_INV @ np.linalg.inv(G) @ R, mm=mm, conf=conf, scores=[score(*m) for m in mm], q=q)
