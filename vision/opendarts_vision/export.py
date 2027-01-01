"""Pack trained networks for the browser engine:  python -m opendarts_vision.export --board a.pt --tip b.pt --number c.pt --out ../app/public/models

File layout: 'ODN1', uint32 header length, JSON header, then int8 weights (one float32 scale per output channel) and float32 biases."""
import argparse
import json
import os
import struct

import numpy as np
import torch
from torch import fx, nn

from .nets import BoardNet, NumberNet, TipNet, fuse


def lower(model, shape):
    """Trace a fused model into the engine's few operations."""
    gm = fx.symbolic_trace(fuse(model))
    mods, val, ops, blob = dict(gm.named_modules()), {}, [], bytearray()
    n = [1]

    def new():
        n[0] += 1
        return n[0] - 1

    def put(a):
        while len(blob) % 4:
            blob.append(0)
        o = len(blob)
        blob.extend(a.tobytes())
        return o

    users = {k: list(k.users) for k in gm.graph.nodes}
    ups, outs = {}, None
    for nd in gm.graph.nodes:
        t = str(nd.target)
        if nd.op == "placeholder":
            val[nd] = 0
        elif nd.op == "call_module" and isinstance(mods[t], nn.Conv2d):
            m = mods[t]
            w = m.weight.detach().numpy()
            sc = np.maximum(np.abs(w).reshape(len(w), -1).max(1), 1e-8) / 127
            q = np.clip(np.round(w / sc[:, None, None, None]), -127, 127).astype(np.int8)
            o = new()
            ops.append(dict(op="conv", a=val[nd.args[0]], o=o, ci=m.in_channels, co=m.out_channels, k=m.kernel_size[0], s=m.stride[0], p=m.padding[0], g=m.groups, relu=0, w=put(q), sc=put(sc.astype("<f4")), b=put(m.bias.detach().numpy().astype("<f4"))))
            val[nd] = o
        elif nd.op == "call_module" and isinstance(mods[t], nn.ReLU) or nd.op == "call_function" and nd.target is torch.relu:
            src = nd.args[0]
            c = next(x for x in ops if x["o"] == val[src])
            assert c["op"] == "conv" and len(users[src]) == 1
            c["relu"] = 1
            val[nd] = val[src]
        elif nd.op == "call_module" and isinstance(mods[t], nn.Identity):
            val[nd] = val[nd.args[0]]
        elif nd.op == "call_function" and "interpolate" in t:
            ups[nd] = val[nd.args[0]]
        elif nd.op == "call_function" and nd.target.__name__ in ("add",):
            a, b = nd.args
            up_b = b in ups
            keep = a
            o = val[keep]
            if len(users[keep]) > 1:  # someone else still needs it
                c = new()
                ops.append(dict(op="copy", a=o, o=c))
                o = c
            ops.append(dict(op="upadd" if up_b else "add", a=o, b=ups[b] if up_b else val[b], o=o))
            val[nd] = o
        elif nd.op == "call_function" and nd.target.__name__ in ("mul", "sub"):
            val[nd] = val[nd.args[0]]  # x * 2 - 1 is done while warping
        elif nd.op == "call_method" and t == "flatten":
            val[nd] = val[nd.args[0]]
        elif nd.op == "output":
            a = nd.args[0]
            outs = [val[x] for x in a] if isinstance(a, (tuple, list)) else [val[a]]
        else:
            raise ValueError((nd.op, t))
    return dict(ops=ops, outs=outs, input=list(shape)), bytes(blob)


def save(model, shape, path):
    head, blob = lower(model, shape)
    h = json.dumps(head, separators=(",", ":")).encode()
    h += b" " * (-(8 + len(h)) % 4)
    with open(path, "wb") as f:
        f.write(b"ODN1" + struct.pack("<I", len(h)) + h + blob)
    return os.path.getsize(path)


def load(cls, path):
    m = cls()
    m.load_state_dict(torch.load(path)["model"])
    return m.eval()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--models", required=True, help="folder with board, tip and number inside")
    p.add_argument("--out", required=True)
    a = p.parse_args()
    os.makedirs(a.out, exist_ok=True)
    for name, cls, shape in (("board", BoardNet, (3, 256, 256)), ("tip", TipNet, (5, 480, 480)), ("number", NumberNet, (3, 32, 32))):
        ck = f"{a.models}/{name}/last.pt"
        if os.path.exists(ck):
            print(name, save(load(cls, ck), shape, f"{a.out}/{name}.odn"), "bytes")


if __name__ == "__main__":
    main()
