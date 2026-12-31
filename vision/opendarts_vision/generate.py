"""Render a labelled synthetic dataset:  python -m opendarts_vision.generate --out data/synth --n 12000

Each picture gets a .png next to it that says which dart every pixel belongs to. With --ids-only just those are (re)made."""
import argparse
import json
import os
from multiprocessing import Pool

import cv2

from . import sim, textures

_T, _A = {}, None


def _init(a):
    global _A
    _A = a
    os.environ["OMP_NUM_THREADS"] = "1"


def _one(i):
    path = f"{_A.out}/{i // 1000:03d}/{i:06d}.jpg"
    os.makedirs(os.path.dirname(path), exist_ok=True)
    kw = dict(spp=_A.spp, min_tilt=_A.min_tilt, max_tilt=_A.max_tilt, group=_A.group, darts=_A.darts)
    if not _A.ids_only or os.path.exists(path):
        cv2.imwrite(path[:-3] + "png", sim.dart_ids(_A.seed * 1_000_003 + i, **kw), [cv2.IMWRITE_PNG_COMPRESSION, 3])
    if _A.ids_only:
        return None
    t = i % _A.textures
    if t not in _T:
        if len(_T) > 60:
            _T.clear()
        _T[t] = textures.make_texture(_A.seed + t)
    im, lab = sim.render(_A.seed * 1_000_003 + i, _T[t], **kw)
    cv2.imwrite(path, im[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 92])
    return json.dumps(dict(file=os.path.relpath(path, _A.out), H=lab["H"].round(8).tolist(), tips=lab["tips"].round(3).tolist(),
                           vis=lab["vis"].round(2).tolist(), seen=lab["seen"].round(2).tolist(), junk=round(lab["junk"], 2), tilt=round(lab["tilt"], 1), hand=lab["hand"]))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--out", required=True)
    p.add_argument("--n", type=int, default=12000)
    p.add_argument("--start", type=int, default=0)
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--textures", type=int, default=600)
    p.add_argument("--spp", type=int, default=3)
    p.add_argument("--min-tilt", type=float, default=0)
    p.add_argument("--max-tilt", type=float, default=64)
    p.add_argument("--group", type=float, default=0, help="tight groups: largest spread in mm")
    p.add_argument("--darts", type=int, default=-1)
    p.add_argument("--ids-only", action="store_true")
    p.add_argument("--workers", type=int, default=os.cpu_count())
    a = p.parse_args()
    os.environ["OMP_NUM_THREADS"] = "1"
    sim.build()
    os.makedirs(a.out, exist_ok=True)
    with Pool(a.workers, _init, (a,)) as pool, open(f"{a.out}/labels.jsonl", "a") as f:
        for k, line in enumerate(pool.imap_unordered(_one, range(a.start, a.start + a.n), chunksize=8)):
            if line:
                f.write(line + "\n")
                f.flush()
            if k % 500 == 0:
                print(k, flush=True)


if __name__ == "__main__":
    main()
