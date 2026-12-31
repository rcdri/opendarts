"""Real photos in the same format as the synthetic set: file, H (board mm -> pixel), tips in mm.

* DeepDarts (McNally et al. 2021, CC BY 4.0): used for fine-tuning (train split) and testing (official test split).
* dartscribe (Ercan Akyuerek, CC BY-SA 4.0): test only, never trained on.
"""
import glob
import json
import os
import pickle
import re

import cv2
import numpy as np

from .board import R_DOUBLE_OUT, SECTORS, apply_h

D1_VAL = ["d1_02_06_2020", "d1_02_16_2020", "d1_02_22_2020"]
D1_TEST = ["d1_03_03_2020", "d1_03_19_2020", "d1_03_23_2020", "d1_03_27_2020", "d1_03_28_2020", "d1_03_30_2020", "d1_03_31_2020"]
D2_VAL = ["d2_02_03_2021", "d2_02_05_2021"]
D2_TEST = ["d2_03_03_2020", "d2_02_10_2021", "d2_02_03_2021_2"]
_CAL = np.radians([351, 171, 261, 81])


def deepdarts(root, labels_pkl, size=800):
    import pandas as pd
    df = pd.read_pickle(labels_pkl)
    out = []
    cal = np.stack([np.sin(_CAL), np.cos(_CAL)], 1) * R_DOUBLE_OUT
    for folder, name, xy in zip(df.img_folder, df.img_name, df.xy):
        f = f"{root}/images/{folder}/{name}"
        if not os.path.exists(f):
            continue
        xy = np.array(xy, float)
        if len(xy) < 4 or (xy[:4] <= 0).any():
            continue
        px = xy[:, :2] * size
        H = cv2.getPerspectiveTransform(cal.astype(np.float32), px[:4].astype(np.float32)).astype(float)
        split = "val" if folder in D1_VAL + D2_VAL else "test" if folder in D1_TEST + D2_TEST else "train"
        out.append(dict(file=f, H=H, tips=apply_h(np.linalg.inv(H), px[4:]) if len(px) > 4 else np.zeros((0, 2)), src=folder[:2], split=split))
    return out


_RING = {"DoubleOuter": 1, "DoubleInner": 2, "TrebleOuter": 3, "TrebleInner": 4}


def dartscribe(root, cache=None):
    if cache and os.path.exists(cache):
        return pickle.load(open(cache, "rb"))
    import yaml
    load = getattr(yaml, "CSafeLoader", yaml.SafeLoader)
    out = []
    for y in sorted(glob.glob(f"{root}/boards/*/data.yaml") + glob.glob(f"{root}/throws/*/*/data.yaml")):
        d = yaml.load(open(y), load)
        b = d["board"]
        rr = [b["double_outer_diameter"] / 2, b["double_outer_diameter"] / 2 - b["double_bed_size"], b["treble_outer_diameter"] / 2, b["treble_outer_diameter"] / 2 - b["treble_bed_size"]]
        darts = []  # positions are stored as a fraction of the double ring radius
        for t in d.get("dart_throws") or []:
            q = (t.get("hit") or {}).get("board_position")
            darts.append(None if not q else dict(p=[q["x"] * R_DOUBLE_OUT, q["y"] * R_DOUBLE_OUT], seg=t["hit"]["segment"], mul=t["hit"]["multiplier"], how=t.get("source")))
        for cam in d["cameras"]:
            src, dst = [[0, 0]], [[cam["board_points"]["bull"]["x"], cam["board_points"]["bull"]["y"]]]
            for c in cam["board_points"]["crossings"]:
                left = int(re.match(r"Between(\d+)And", c["radial_wire"]).group(1))
                a = np.radians(9 + 18 * SECTORS.index(left))
                r = rr[_RING[c["ring_wire"]] - 1]
                src.append([r * np.sin(a), r * np.cos(a)])
                dst.append([c["position"]["x"], c["position"]["y"]])
            H, _ = cv2.findHomography(np.array(src), np.array(dst), 0)
            err = np.linalg.norm(apply_h(H, src) - np.array(dst), axis=1).max()
            for f in sorted(glob.glob(os.path.join(os.path.dirname(y), f"*{cam['name']}.jpg"))):
                name = os.path.basename(f)
                src = "ds-" + ("board" if "/boards/" in y else "iphone" if "iphone" in cam["name"] else "ring")
                if name.startswith("takeout"):
                    continue
                k = int(name.split("-")[1]) if name.startswith("throw") else 0
                if len(darts) < k or any(t is None for t in darts[:k]):
                    continue
                out.append(dict(file=f, H=H, fit=float(err), tips=np.array([t["p"] for t in darts[:k]], float).reshape(-1, 2), hits=darts[:k], src=src, split="test", session=y.split("/")[-3]))
    if cache:
        pickle.dump(out, open(cache, "wb"))
    return out


def synthetic(root):
    out = []
    for line in open(f"{root}/labels.jsonl"):
        d = json.loads(line)
        out.append(dict(file=f"{root}/{d['file']}", H=np.array(d["H"]), tips=np.array(d["tips"], float).reshape(-1, 2), vis=np.maximum(np.array(d["vis"]), .8 * np.array(d.get("seen", d["vis"]))), front=np.array(d["vis"]), src="synth", split="train", hand=d["hand"], junk=d["junk"]))
    return out
