"""How good is it, on photos it never saw?

  python -m opendarts_vision.evaluate --models runs/final --deepdarts DIR --labels labels.pkl [--dartscribe DIR] [--synth DIR]

Everything is measured from the raw photo: find the board, work out its rotation, find the darts, add up the score.
`score` is the share of photos with darts whose total is exactly right, the measure the DeepDarts paper reports as PCS.
Empty boards are counted separately. The board-only photos of dartscribe ("ds-board") have darts nobody labelled, so they only
tell whether the board is found.
"""
import argparse
import json
import os
import zlib
from multiprocessing import Pool

import cv2
import numpy as np

from . import real
from .board import apply_h, score

_P = None


def load(d, thresh=.3, pack=True, ways=8):
    import torch

    from .nets import BoardNet, NumberNet, TipNet, packed, read_net
    from .pipeline import Pipeline
    torch.set_num_threads(1)
    m = []
    for n, c in (("board", BoardNet), ("tip", TipNet), ("number", NumberNet)):
        net, f = c(), f"{d}/{n}/last.pt"
        if os.path.exists(f):
            net = packed(read_net(c, f)) if pack else read_net(c, f)
        elif n == "number":
            net = None
        elif n == "board":
            net = BoardNet()
        m.append(net)
    return Pipeline(m[0], m[1], m[2], thresh, ways)


def _init(d, thresh, given, blind, ways=8):
    global _P, _G
    cv2.setNumThreads(1)
    _P, _G = load(d, thresh, ways=ways), given
    if blind:
        _P.number = None


def angle(H):
    """Viewing angle in degrees: 0 is straight on."""
    e = 1.0
    c, a, b = apply_h(H, [[0, 0], [e, 0], [0, e]])
    s = np.linalg.svd(np.stack([a - c, b - c], 1), compute_uv=False)
    return float(np.degrees(np.arccos(min(1, s[1] / s[0]))))


def one(it):
    im = cv2.imread(it["file"])
    truth = it["tips"]
    beds = [(h["seg"], h["mul"]) for h in it["hits"]] if it.get("hits") and all(h and h["seg"] is not None for h in it["hits"]) else None
    want = beds or [score(*t) for t in truth]
    out = _P(im, it["H"] if _G else None)
    r = dict(src=it["src"], n=len(truth), angle=angle(it["H"]), want=int(sum(w[0] * w[1] for w in want)), found=out is not None, file=it["file"])
    near = [min([np.hypot(*(t - u)) for j, u in enumerate(truth) if j != i], default=999.0) for i, t in enumerate(truth)]
    r["darts"] = [dict(near=float(near[i]), front=float(it["front"][i]) if "front" in it else None, hit=False, same=False, err=None) for i in range(len(truth))]
    if out is None:
        return dict(r, got=None, exact=False, total=False, extra=0, turned=False)
    mm = out["mm"]
    # is the board the right way up?
    q = apply_h(np.linalg.inv(out["H"]) @ it["H"], [[0, 100], [100, 0], [0, 0]])
    r["turned"] = bool(abs(np.degrees(np.arctan2(q[0][0] - q[2][0], q[0][1] - q[2][1]))) > 9)
    r["align"] = float(np.hypot(*(q - [[0, 100], [100, 0], [0, 0]]).T).max())
    D = np.hypot(*(mm[:, None] - truth[None]).transpose(2, 0, 1)) if len(mm) and len(truth) else np.zeros((len(mm), len(truth)))
    used, todo = set(), sorted((D[i, j], i, j) for i in range(len(mm)) for j in range(len(truth)))
    for d, i, j in todo:
        if d < 15 and i not in used and not r["darts"][j]["hit"]:
            used.add(i)
            r["darts"][j].update(hit=True, err=float(d), same=out["scores"][i] == want[j])
    r["extra"] = len(mm) - len(used)
    r["got"], r["want"] = int(sum(s * m for s, m in out["scores"])), int(sum(s * m for s, m in want))
    r["total"] = r["got"] == r["want"]
    r["exact"] = len(mm) == len(truth) and all(x["same"] for x in r["darts"])
    r["conf"] = [float(c) for c in out["conf"]]
    r["tips"] = [dict(at=[float(v) for v in mm[i]], conf=float(out["conf"][i]), real=i in used) for i in range(len(mm))]
    return r


def table(rs, name):
    """Photos without darts are easy to get right, so they never count towards the score. They only show false alarms."""
    R, E = [r for r in rs if r["n"]], [r for r in rs if not r["n"] and r["src"] != "ds-board"]
    D = [d for r in R for d in r["darts"]]
    e = [d["err"] for d in D if d["err"] is not None]
    f = lambda a: f"{100 * np.mean(a):5.1f}%" if len(a) else "   - "
    print(f"{name:26s} photos {len(R):5d}  board {f([r['found'] and not r['turned'] for r in rs])}  score {f([r['total'] for r in R])}  darts found {f([d['hit'] for d in D])}  right bed {f([d['same'] for d in D])}  "
          f"extra/photo {np.mean([r['extra'] for r in R]) if R else 0:.3f}  tip error {np.median(e) if e else 0:.2f} mm" + (f"  | empty boards {len(E)}, seen as empty {f([r['found'] and not r['extra'] for r in E])}" if E else ""), flush=True)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--models", required=True)
    p.add_argument("--deepdarts")
    p.add_argument("--labels")
    p.add_argument("--dartscribe")
    p.add_argument("--cache")
    p.add_argument("--synth", action="append", default=[])
    p.add_argument("--split", default="test")
    p.add_argument("--part", choices=("choose", "report"), help="use only half of the dartscribe photos: one half to choose between models, the other for the numbers we publish")
    p.add_argument("--max", type=int, default=100000, help="photos per source")
    p.add_argument("--given-board", action="store_true", help="use the labelled board position, to test dart finding alone")
    p.add_argument("--no-numbers", action="store_true", help="pretend no number on the board can be read")
    p.add_argument("--thresh", type=float, default=.3)
    p.add_argument("--ways", type=int, default=8, help="how many ways to look at each photo")
    p.add_argument("--workers", type=int, default=4)
    p.add_argument("--out")
    a = p.parse_args()
    items = [d for d in real.deepdarts(a.deepdarts, a.labels) if d["split"] == a.split] if a.deepdarts else []
    ds = real.dartscribe(a.dartscribe, a.cache) if a.dartscribe else []
    items += [d for d in ds if not a.part or (zlib.crc32(os.path.dirname(d["file"]).split(os.sep)[-1].encode()) % 2 == 0) == (a.part == "choose")]
    for s in a.synth:
        items += [dict(d, src=s.rstrip("/").split("/")[-1]) for d in real.synthetic(s)[-400:]]
    by = {}
    for d in items:
        by.setdefault(d["src"], []).append(d)
    items = [d for v in by.values() for d in (v if len(v) <= a.max else [v[i] for i in np.linspace(0, len(v) - 1, a.max).astype(int)])]
    with Pool(a.workers, _init, (a.models, a.thresh, a.given_board, a.no_numbers, a.ways)) as pool:
        rs = list(pool.imap(one, items, chunksize=8))
    for s in by:
        table([r for r in rs if r["src"] == s], s)
    photos = [r for r in rs if r["src"] in ("d1", "d2") or r["src"].startswith("ds")]
    for name, group in (("real photos", photos), ("rendered", [r for r in rs if r not in photos])):
        if not group:
            continue
        print(f"\n{name}, by viewing angle")
        for lo, hi in ((0, 20), (20, 40), (40, 55), (55, 70), (70, 90)):
            g = [r for r in group if lo <= r["angle"] < hi and r["n"]]
            if len(g) >= 10:
                table(g, f"  {lo} to {hi} degrees")
        D = [d for r in group for d in r["darts"]]
        print(f"{name}, by distance to the nearest other dart")
        for lo, hi in ((0, 10), (10, 20), (20, 40), (40, 2000)):
            g = [d for d in D if lo <= d["near"] < hi]
            if len(g) >= 10:
                print(f"  {lo:3d} to {hi if hi < 999 else 'far':>3} mm  darts {len(g):5d}  found {100 * np.mean([d['hit'] for d in g]):5.1f}%  right bed {100 * np.mean([d['same'] for d in g]):5.1f}%")
        D = [d for d in D if d["front"] is not None]
        if D:
            print(f"{name}, by how much of the point and barrel is visible")
            for lo, hi in ((0, .05), (.05, .3), (.3, .7), (.7, 1.01)):
                g = [d for d in D if lo <= d["front"] < hi]
                if len(g) >= 10:
                    print(f"  {100 * lo:3.0f} to {min(100, 100 * hi):3.0f}%  darts {len(g):5d}  found {100 * np.mean([d['hit'] for d in g]):5.1f}%  right bed {100 * np.mean([d['same'] for d in g]):5.1f}%")
    if a.out:
        json.dump(rs, open(a.out, "w"))


if __name__ == "__main__":
    main()
