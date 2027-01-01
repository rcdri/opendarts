"""python -m opendarts_vision.train tip|board|number --out runs/x --minutes 40 --synth DIR [--synth DIR] [--deepdarts DIR --labels labels.pkl] [--init ckpt]"""
import argparse
import copy
import json
import math
import os
import time

import numpy as np
import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader

from . import data, real
from .nets import BoardNet, NumberNet, TipNet, tips_fine


@torch.no_grad()
def teach(d, tips, has):
    """Photos come without an outline of each dart, but every dart part has to point at a labelled tip. So let the averaged
    network mark the darts, keep what points at a tip, and call the rest a mistake. Returns target, votes and weight."""
    n = d.shape[-1]
    p, v = torch.sigmoid(d[:, :1].float()), d[:, 1:].float() * 32
    c = (torch.arange(n, device=d.device) + .5) * 4
    at = torch.stack(torch.meshgrid(c, c, indexing="xy"))[None]
    to = at + v
    g = (to / (2 * n) - 1).permute(0, 2, 3, 1)  # -1 to 1 across the crop
    tip = F.grid_sample(tips, g, mode="nearest", padding_mode="border", align_corners=False)
    inside = (g.abs() < .97).all(3)[:, None]
    good = (tip - to).norm(dim=1, keepdim=True) < 9 + .15 * v.norm(dim=1, keepdim=True)
    on = p > .5
    w = torch.where(on, torch.where(good, 1.0, inside * 1.0), (p < .1) * 1.0) * (~has)[:, None, None, None]
    return (on & good).float(), (tip - at) / 32, w


def tip_loss(out, b, guide=None):
    (t, d), (_, heat, keep, off, om, bm, bv, bw, has, tips) = out, b
    t = tips_fine(t.float())
    p = torch.sigmoid(t[:, :1]).clamp(1e-5, 1 - 1e-5)
    pos = (heat == 1).float()
    lp = -(pos * (1 - p) ** 2 * p.log() + (1 - pos) * (1 - heat) ** 4 * p ** 2 * (1 - p).log()) * keep
    n = pos.sum().clamp(min=1)
    l_heat = lp.sum() / n
    l_off = (F.smooth_l1_loss(t[:, 1:], off, reduction="none", beta=.1) * om).sum() / om.sum().clamp(min=1)
    has = has[:, None, None, None]
    bp = torch.sigmoid(d[:, :1]).clamp(1e-5, 1 - 1e-5)
    bl = -(bm * (1 - bp) ** 2 * bp.log() + .5 * (1 - bm) * bp ** 2 * (1 - bp).log()) * has
    l_body = bl.sum() / (bm * has).sum().clamp(min=1)
    nd = bw.sum().clamp(min=1)
    l_vote = (F.smooth_l1_loss(d[:, 1:], bv, reduction="none", beta=.1) * bw).sum() / nd
    if guide is not None:
        y, v, w = teach(guide, tips, b[8] > 0)
        bl = -(y * (1 - bp) ** 2 * bp.log() + (1 - y) * bp ** 2 * (1 - bp).log()) * w
        l_body = l_body + .5 * bl.sum() / (y * w).sum().clamp(min=50)
        l_vote = l_vote + .5 * (F.smooth_l1_loss(d[:, 1:], v, reduction="none", beta=.1) * y * w).sum() / (y * w).sum().clamp(min=50)
    return l_heat + 2 * l_off + 2 * l_body + l_vote, dict(body=l_body.item(), vote=l_vote.item(), heat=l_heat.item(), off=l_off.item())


def board_loss(o, b):
    _, mask, heat = b
    l1 = F.binary_cross_entropy_with_logits(o[:, :1], mask)
    p = torch.sigmoid(o[:, :1])
    dice = 1 - (2 * (p * mask).sum((1, 2, 3)) + 1) / (p.sum((1, 2, 3)) + mask.sum((1, 2, 3)) + 1)
    l2 = F.binary_cross_entropy_with_logits(o[:, 1:], heat, pos_weight=torch.tensor(20.0, device=o.device))
    return l1 + dice.mean() + 4 * l2, dict(mask=l1.item(), dice=dice.mean().item(), bull=l2.item())


def number_loss(o, b):
    y = b[1].flatten()
    return F.cross_entropy(o, y, label_smoothing=.02), dict(acc=(o.argmax(1) == y).float().mean().item())


def main():
    p = argparse.ArgumentParser()
    p.add_argument("task", choices=["tip", "board", "number"])
    p.add_argument("--out", required=True)
    p.add_argument("--synth", action="append", default=[])
    p.add_argument("--deepdarts")
    p.add_argument("--labels")
    p.add_argument("--real-share", type=float, default=.35)
    p.add_argument("--init")
    p.add_argument("--minutes", type=float, default=30)
    p.add_argument("--lr", type=float, default=4e-3)
    p.add_argument("--batch", type=int, default=24)
    p.add_argument("--workers", type=int, default=2)
    p.add_argument("--threads", type=int, default=3)
    p.add_argument("--size", type=int, default=192)
    p.add_argument("--focus", type=float, default=.85, help="share of crops placed around a dart")
    p.add_argument("--ramp", type=int, default=0, help="camera damage builds up over this many samples")
    p.add_argument("--teach", action="store_true", help="learn dart bodies from photos too; needs --init with a network that knows rendered ones")
    p.add_argument("--width", help="layer sizes of the dart finder, such as 16,32,56,96,128")
    p.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    a = p.parse_args()
    os.makedirs(a.out, exist_ok=True)
    torch.manual_seed(0)
    torch.set_num_threads(a.threads)
    synth = [d for s in a.synth for d in real.synthetic(s)]
    rl = [d for d in real.deepdarts(a.deepdarts, a.labels) if d["split"] == "train"] if a.deepdarts else []
    if a.task != "tip" and rl:  # these tasks have few distinct real boards, so a sprinkle is enough
        synth = synth + rl[::4]
    items, w = synth, None
    if a.task == "tip" and rl:
        n2 = sum(d["src"] == "d2" for d in rl)
        items = synth + rl
        w = [(1 - a.real_share) / len(synth)] * len(synth) + [a.real_share / 2 / (n2 if d["src"] == "d2" else len(rl) - n2) for d in rl]
    N = 10 ** 9 // 8
    ds = {"tip": lambda: data.TipData(items, N, a.size, weights=w, focus=a.focus, ramp=a.ramp), "board": lambda: data.BoardData(items, N), "number": lambda: data.NumberData(items, N)}[a.task]()
    torch.backends.cudnn.benchmark = True
    w = tuple(map(int, a.width.split(","))) if a.width and a.task == "tip" else None
    cls = {"tip": TipNet, "board": BoardNet, "number": NumberNet}[a.task]
    net = cls(w) if w else cls()
    loss = {"tip": tip_loss, "board": board_loss, "number": number_loss}[a.task]
    if a.init:
        net.load_state_dict(torch.load(a.init, map_location="cpu")["model"])
    net = net.to(a.device, memory_format=torch.channels_last)
    ema = copy.deepcopy(net).eval()
    dec = [q for q in net.parameters() if q.ndim > 1]
    opt = torch.optim.AdamW([dict(params=dec, weight_decay=.02), dict(params=[q for q in net.parameters() if q.ndim <= 1], weight_decay=0)], lr=a.lr)
    dl = DataLoader(ds, a.batch, num_workers=a.workers, prefetch_factor=4, shuffle=False, pin_memory=a.device != "cpu")
    pairs = list(zip(ema.state_dict().values(), net.state_dict().values()))
    slow, now = zip(*[q for q in pairs if q[0].dtype.is_floating_point])
    t0, k, avg = time.time(), 0, {}
    print(json.dumps(dict(items=len(items), real=len(rl))), flush=True)
    for b in dl:
        q = (time.time() - t0) / 60 / a.minutes
        if q >= 1:
            break
        lr = a.lr * (min(1, k / 200) * (0.02 + 0.98 * .5 * (1 + math.cos(math.pi * q))))
        for g in opt.param_groups:
            g["lr"] = lr
        b = [q.to(a.device, non_blocking=True) for q in b]
        x = b[0].float().div_(255)
        if a.task == "number":
            x = x.flatten(0, 1)
        net.train()
        x = x.to(memory_format=torch.channels_last)
        more = ()
        if a.teach and a.task == "tip" and rl:
            with torch.no_grad():
                more = (ema(x)[1],)
        l, m = loss(net(x), b, *more)
        opt.zero_grad()
        l.backward()
        torch.nn.utils.clip_grad_norm_(net.parameters(), 10)
        opt.step()
        k += 1
        e = min(.998, (1 + k) / (20 + k))
        with torch.no_grad():
            torch._foreach_lerp_(slow, now, 1 - e)
            for u, v in pairs:
                if not u.dtype.is_floating_point:
                    u.copy_(v)
        for n, v in dict(m, loss=l.item()).items():
            avg[n] = v if n not in avg else avg[n] * .98 + v * .02
        if k % 200 == 0:
            print(f"step {k} {q * 100:.0f}% {k * a.batch / (time.time() - t0):.1f}/s " + " ".join(f"{n}={v:.4f}" for n, v in avg.items()), flush=True)
            torch.save(dict(model={n: v.cpu() for n, v in ema.state_dict().items()}, step=k, w=w), f"{a.out}/last.pt")
    torch.save(dict(model={n: v.cpu() for n, v in ema.state_dict().items()}, step=k, w=w), f"{a.out}/last.pt")
    print("TRAIN_DONE", k, flush=True)


if __name__ == "__main__":
    main()
