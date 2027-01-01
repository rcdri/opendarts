"""Pictures and expected answers that the browser version is tested against:  python -m opendarts_vision.fixtures --models runs/final --out ../app/test/fixtures"""
import argparse
import json
import os

import cv2
import numpy as np

from . import sim
from .evaluate import load
from .textures import make_texture

SCENES = [dict(seed=901, max_tilt=15, darts=3), dict(seed=902, min_tilt=25, max_tilt=45, darts=3), dict(seed=903, min_tilt=45, max_tilt=60, darts=2), dict(seed=904, min_tilt=20, max_tilt=50, darts=3, group=12), dict(seed=905, max_tilt=40, darts=0), dict(seed=906, min_tilt=30, max_tilt=55, darts=3, junk=1.0), dict(seed=907, min_tilt=70, max_tilt=76, darts=2)]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--models", required=True)
    p.add_argument("--out", required=True)
    a = p.parse_args()
    os.makedirs(a.out, exist_ok=True)
    P, out = load(a.models), []
    for k, c in enumerate(SCENES):
        c = dict(c)
        im, lab = sim.render(c.pop("seed"), make_texture(9000 + k), hand_prob=0, spp=5, size_cap=900, **c)
        f = f"scene{k}.jpg"
        cv2.imwrite(f"{a.out}/{f}", im[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 92, cv2.IMWRITE_JPEG_SAMPLING_FACTOR, cv2.IMWRITE_JPEG_SAMPLING_FACTOR_444])
        r = P(cv2.imread(f"{a.out}/{f}"))
        out.append(dict(file=f, H=lab["H"].ravel().tolist(), truth=lab["tips"].tolist(), found=r is not None, mm=r["mm"].tolist() if r else [], conf=r["conf"].tolist() if r else [], got=r["H"].ravel().tolist() if r else None))
        print(f, "truth", lab["tips"].round(1).tolist(), "got", np.round(out[-1]["mm"], 1).tolist())
    json.dump(out, open(f"{a.out}/expected.json", "w"))


if __name__ == "__main__":
    main()
