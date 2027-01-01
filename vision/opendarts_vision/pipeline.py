"""Photo -> dart scores. This is the reference implementation; app/src/vision mirrors it step by step."""
import cv2
import numpy as np
import torch

from .align import align
from .board import CROP, SECTORS, apply_h, rect_matrix, score, template
from .data import letterbox, number_patch
from .nets import tips_fine

R = rect_matrix()
R_INV = np.linalg.inv(R)
TEMPLATE = torch.from_numpy(template())[None]
LOW = .08     # weakest score map peak worth asking the bodies about
HIDDEN = 24.0  # weight of votes needed to believe in a tip that is out of sight
REACH = 196.0  # ... and only on the scoring part of the board (170 mm, in flattened pixels), because anywhere else it scores nothing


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


# Equivalent ways to look at a board: turned by two numbers at a time, every other one in a mirror.
WAYS = [rot(np.radians(36 * k)) @ np.diag([-1.0 if m else 1.0, 1, 1]) for k, m in ((0, 0), (0, 1), (1, 0), (-1, 1), (4, 0), (5, 1), (-3, 0), (3, 1))]


def vote(looks, near=7):
    """Puts together what several looks at the same picture saw. Sure is what all of them see."""
    out = []
    for c, i, p in sorted(((c, i, tuple(p)) for i, (mm, conf) in enumerate(looks) for p, c in zip(mm, conf)), key=lambda q: -q[0]):
        g = [(np.hypot(g["p"][0] - p[0], g["p"][1] - p[1]), j) for j, g in enumerate(out) if i not in g["by"]]
        d, j = min(g, default=(99, 0))
        if d >= near:
            out.append(dict(p=np.array(p), w=c, by={i}))
            continue
        g = out[j]
        g["w"] += c
        g["by"].add(i)
        g["p"] += (np.array(p) - g["p"]) * c / g["w"]
    out.sort(key=lambda g: -g["w"])
    return np.array([g["p"] for g in out]).reshape(-1, 2), np.array([g["w"] for g in out]) / len(looks)


def ring_turned(flat):
    """Is the 20 on a light sector? That happens when the number ring was turned by an odd number of sectors."""
    f, (side, ring) = flat[1::3, 1::3].astype(np.float32), TEMPLATE[0].numpy()[:, 1::3, 1::3] * 2 - 1
    return bool((side * np.where(ring < 0, f.mean(2), f[..., 1] - f[..., 2])).sum() > 0)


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


# board mm -> the 256 x 256 view of a second look
LOOK = np.array([[256 / 520, 0, 128], [0, -256 / 520, 128], [0, 0, 1.0]])


class Pipeline:
    def __init__(self, board, tip, number=None, thresh=0.3, ways=8):
        self.board, self.tip, self.number, self.thresh, self.ways = board.eval(), tip.eval(), number and number.eval(), thresh, ways

    @staticmethod
    def _t(x):
        return torch.from_numpy(x[..., ::-1].transpose(2, 0, 1).copy())[None].float() / 255 if x.ndim == 3 else torch.from_numpy(x[..., ::-1].transpose(0, 3, 1, 2).copy()).float() / 255

    @torch.no_grad()
    def find_board(self, im, near=None):
        """near: a rough board position. The picture is flattened with it first, which turns a steep view into an easy one."""
        L = letterbox(im.shape) if near is None else LOOK @ np.linalg.inv(near)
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
        gx, gy = np.meshgrid(c, c)
        z = q[2, 0] * gx + q[2, 1] * gy + q[2, 2]
        px, py = (q[0, 0] * gx + q[0, 1] * gy + q[0, 2]) / z, (q[1, 0] * gx + q[1, 1] * gy + q[1, 2]) / z
        m = 6 * max(wd, h) / 256
        valid = (py > m) & (py < h - m) & (px > m) & (px < wd - m) & (z * q[2, 2] > 0)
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

    def decode(self, t, d, thresh=LOW):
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
        keep = conf > thresh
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
        free &= np.hypot(*(v - CROP / 2).T) < REACH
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

    @staticmethod
    def flatten(im, H):
        return cv2.warpPerspective(im, R @ np.linalg.inv(H), (CROP, CROP), flags=cv2.INTER_LINEAR)

    def locate(self, im):
        """Find the board and line it up. When that fails, flatten with what we have and look again."""
        H, best = self.find_board(im), None
        for _ in range(3):
            if H is None:
                break
            K, q = self.refine(im, H)
            if best is None or q["agree"] > best[1]["agree"]:
                best = K, q
            if q["agree"] > .45:
                break
            H = self.find_board(im, H)
        return best

    def refine(self, im, H):
        """From roughly right to exact. Tries a few starting points when the first does not settle."""
        best = None
        for turn, size in ((0, 1), (0, .94), (0, 1.06), (.1, 1), (-.1, 1)):
            K = H @ rot(turn) @ np.diag([size, size, 1])
            for reach in ((13, 7, 4, 3), (5, 3)):
                G, q = align(self.flatten(im, K), reach)
                K = K @ G
            if best is None or q["agree"] > best[1]["agree"]:
                best = K / K[2, 2], q
            if q["agree"] > .55:
                break
        return best

    @torch.no_grad()
    def look(self, im, H, way=0):
        """Tips in board mm, how sure, and the board position with any small slip corrected. A board looks the same in a mirror and
        turned by two numbers, so `way` picks one of the WAYS to look at it. What is seen every way is a dart."""
        x = self.flatten(im, H)
        turn = WAYS[way]
        if ring_turned(x):  # the networks know boards with a dark 20, so look one number further and turn the answer back
            turn = rot(np.radians(18)) @ turn
        if not np.array_equal(turn, np.eye(3)):
            x = self.flatten(im, H @ turn)
        G, q = align(x, (4, 3))
        if q["agree"] < .25:  # too much is covered to measure a slip, so trust what we had
            G = np.eye(3)
        t, body = self.tip(torch.cat([self._t(x), TEMPLATE], 1))
        tips, conf = self.decode(tips_fine(t)[0].numpy(), body[0].numpy())
        mm = apply_h(turn @ np.linalg.inv(G) @ R_INV, tips) if len(tips) else np.zeros((0, 2))
        K = H @ turn @ G @ turn.T
        return mm, conf, K / K[2, 2], q

    def study(self, im, H):
        """Looks at one picture in several ways and lets them vote."""
        looks = [self.look(im, H, w) for w in range(self.ways)]
        mm, conf = vote([(mm, conf) for mm, conf, _, _ in looks])
        keep = conf > self.thresh
        return mm[keep], conf[keep], *looks[0][2:]

    @torch.no_grad()
    def orient(self, im, H, up=(0, -1), sure=False):
        """Where is the 20? There are twenty options, and the colours leave ten: a 20 is dark. Two more clues decide: the printed
        numbers, as far as they can be read, and how boards hang, with the 20 at the top. Missing or ruined numbers simply add
        nothing, so the other clues take over. Some people turn the number ring to wear the board evenly, which can leave the 20
        on a light sector, so numbers that are clearly readable beat the colours too.
        `up` is where the 20 was last time, and `sure` means a person confirmed it. Returns H, how clear the choice was, and
        whether the numbers had a say."""
        votes = np.zeros(20)
        if self.number is not None:
            p = np.stack([cv2.warpPerspective(im, np.linalg.inv(H @ number_patch(k)), (32, 32), flags=cv2.INTER_LINEAR) for k in range(20)])
            lp = torch.log_softmax(self.number(self._t(p)), 1).numpy()
            lp = np.maximum(lp, -4)  # a single confident misread must not win the vote
            votes = np.array([sum(lp[k, SECTORS[(k + r) % 20] - 1] for k in range(20)) for r in range(20)])
        prior = np.zeros(20)
        for r in range(20):
            c, t = apply_h(H @ rot(np.radians(-18 * r)), [[0, 0], [0, 100]])
            d = (t - c) / np.hypot(*(t - c))
            ang = np.degrees(np.arccos(np.clip(d @ np.asarray(up, float), -1, 1)))
            prior[r] = -min(40 if sure else 12, .5 * (ang / (6 if sure else 10)) ** 2) - (r % 2) * (30 if sure else 14)
        v = votes + prior
        r = int(v.argmax())
        s = np.sort(v)
        K = H @ rot(np.radians(-18 * r))
        return K / K[2, 2], float(s[-1] - s[-2]), bool(votes[r] - np.median(votes) > 8)

    def __call__(self, im, H=None, orient=True):
        if H is None:
            q = self.locate(im)
            if q is None or q[1]["agree"] < .2:
                return None
            H = q[0]
            if orient:
                H, _, _ = self.orient(im, H)
        mm, conf, H, q = self.study(im, H)
        return dict(H=H, mm=mm, conf=conf, scores=[score(*m) for m in mm], q=q)
