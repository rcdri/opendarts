"""Dartboard geometry shared by the renderer, training and evaluation. Units are millimetres."""
import numpy as np

SECTORS = [20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5]
R_BULL, R_OUTER_BULL = 6.35, 15.9
# Wire centre to wire centre. The rule book's 8 mm is the gap between the wires; real boards measure about 10 mm.
R_TREBLE_IN, R_TREBLE_OUT = 97.0, 107.0
R_DOUBLE_IN, R_DOUBLE_OUT = 160.0, 170.0

# The flattened view used by the tip network: EXTENT mm either side of the bull, y up in mm, y down in pixels.
CROP = 480
EXTENT = 208.0


def score(x, y):
    """(sector, multiplier) for a tip at x, y mm. Misses are (0, 0); bulls are (25, 1) and (25, 2)."""
    r = float(np.hypot(x, y))
    if r <= R_BULL:
        return 25, 2
    if r <= R_OUTER_BULL:
        return 25, 1
    if r > R_DOUBLE_OUT:
        return 0, 0
    th = np.degrees(np.arctan2(x, y)) % 360
    s = SECTORS[int(((th + 9) % 360) // 18)]
    if R_TREBLE_IN <= r <= R_TREBLE_OUT:
        return s, 3
    if r >= R_DOUBLE_IN:
        return s, 2
    return s, 1


def points(s):
    return s[0] * s[1]


def rect_matrix(size=CROP, extent=EXTENT):
    """3x3 matrix from board mm to flattened-view pixels."""
    k = size / (2 * extent)
    return np.array([[k, 0, size / 2], [0, -k, size / 2], [0, 0, 1]], float)


def apply_h(H, p):
    p = np.asarray(p, float).reshape(-1, 2)
    q = p @ H[:, :2].T + H[:, 2]
    return q[:, :2] / q[:, 2:]


def wire_crossings():
    """81 landmark points: the bull and 20 x 4 ring crossings."""
    a = np.radians(9 + 18 * np.arange(20))
    d = np.stack([np.sin(a), np.cos(a)], 1)
    return np.concatenate([[[0, 0]]] + [d * r for r in (R_DOUBLE_OUT, R_DOUBLE_IN, R_TREBLE_OUT, R_TREBLE_IN)])


def label(x, y):
    s, m = score(x, y)
    return "Miss" if not m else ("Bull" if m == 2 else "25") if s == 25 else " DT"[m - 1].strip() + str(s)


def template(n=CROP):
    """Where the board should be in the flattened view, as two pictures (0..1): dark against light sectors, and the coloured rings.

    The network compares the real picture with this to measure how far off the alignment is. Turning the board by 36 degrees or
    mirroring it does not change it."""
    y, x = np.mgrid[:n, :n].astype(np.float64)
    q = np.linalg.inv(rect_matrix())
    X, Y = x * q[0, 0] + q[0, 2], y * q[1, 1] + q[1, 2]
    r, th = np.hypot(X, Y), np.arctan2(X, Y)
    soft = lambda d: np.clip(d / 1.2 + .5, 0, 1)
    inside = soft(R_DOUBLE_OUT - r) * soft(r - R_OUTER_BULL)
    a = np.clip(np.cos(10 * th) * r / 12, -1, 1) * inside
    ring = np.clip(soft(R_BULL - r) + sum(soft((hi - lo) / 2 - np.abs(r - (hi + lo) / 2)) for lo, hi in ((R_TREBLE_IN, R_TREBLE_OUT), (R_DOUBLE_IN, R_DOUBLE_OUT))), 0, 1)
    return np.stack([(a + 1) / 2, ring]).astype(np.float32)
