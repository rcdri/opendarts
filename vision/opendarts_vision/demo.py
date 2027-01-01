"""Pictures for the app's demo mode, a fixed camera while darts land one by one:  python -m opendarts_vision.demo --out ../app/public/demo"""
import argparse
import json
import os

import cv2

from . import sim
from .board import label
from .textures import make_texture


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--out", required=True)
    p.add_argument("--seed", type=int, default=101)
    p.add_argument("--turns", default="5,4,6,2,3")
    p.add_argument("--texture", type=int, default=9105)
    p.add_argument("--spp", type=int, default=7)
    a = p.parse_args()
    os.makedirs(a.out, exist_ok=True)
    names = []
    for s in map(int, a.turns.split(",")):
        for k in range(4):
            im, lab = sim.render(a.seed, make_texture(a.texture), show=k, throws=s, darts=3, junk=.35, hand_prob=0, min_tilt=18, max_tilt=46, spp=a.spp, size_cap=1000)
            names.append(f"{s}-{k}.jpg" if k else "empty.jpg")
            cv2.imwrite(f"{a.out}/{names[-1]}", im[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 78])
        print(s, im.shape, [label(*t) for t in lab["tips"]])
    json.dump(names, open(f"{a.out}/list.json", "w"))


if __name__ == "__main__":
    main()
