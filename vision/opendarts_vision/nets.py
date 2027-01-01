"""The three tiny networks. Only these layers are used, so the browser engine stays tiny:
conv (plain, depthwise or 1x1), ReLU, add, and nearest 2x upsampling."""
import torch
from torch import nn


class ConvBN(nn.Sequential):
    def __init__(self, i, o, k=1, s=1, g=1, act=True):
        super().__init__(nn.Conv2d(i, o, k, s, k // 2, groups=g, bias=False), nn.BatchNorm2d(o), *([nn.ReLU(inplace=True)] if act else []))


class Sep(nn.Module):
    """Depthwise + pointwise, with a skip."""

    def __init__(self, c, k=5):
        super().__init__()
        self.dw, self.pw = ConvBN(c, c, k, 1, c), ConvBN(c, c)

    def forward(self, x):
        return x + self.pw(self.dw(x))


class MB(nn.Module):
    """Inverted bottleneck."""

    def __init__(self, i, o, s=1, e=2, k=5):
        super().__init__()
        self.ex, self.dw, self.pj = ConvBN(i, i * e), ConvBN(i * e, i * e, k, s, i * e), ConvBN(i * e, o, act=False)
        self.skip = s == 1 and i == o

    def forward(self, x):
        y = self.pj(self.dw(self.ex(x)))
        return x + y if self.skip else y


def up(x):
    return nn.functional.interpolate(x, scale_factor=2, mode="nearest")


class TipNet(nn.Module):
    """Flattened board (RGB plus the two template pictures, 5 x H x W, 0..1) -> tips at stride 2 [score, dx, dy] and dart bodies at stride 4.

    The tip head packs four sub-cells into channels at stride 4 (4 scores, 4 dx, 4 dy), so darts a few mm apart stay separate.
    The second output marks dart bodies, and every body cell points at its own tip: [score, dx, dy] in units of 32 px.
    The template says where the wires are, so the network can tell them from darts."""

    def __init__(self, w=(12, 24, 40, 72, 96)):
        super().__init__()
        a, b, c, d, e = w
        self.w = w
        self.stem = ConvBN(5, a, 3, 2)
        self.s4 = nn.Sequential(ConvBN(a, b, 3, 2), Sep(b), Sep(b))
        self.s8 = nn.Sequential(MB(b, c, 2, 3), MB(c, c), MB(c, c))
        self.s16 = nn.Sequential(MB(c, d, 2, 3), MB(d, d), MB(d, d), MB(d, d))
        self.s32 = nn.Sequential(MB(d, e, 2, 2), MB(e, e))
        self.l16, self.f16 = ConvBN(e, d), Sep(d)
        self.l8, self.f8 = ConvBN(d, c), Sep(c)
        self.u4, self.l4, self.f4 = ConvBN(c, 32), ConvBN(b, 32), nn.Sequential(Sep(32), Sep(32))
        self.tip = nn.Conv2d(32, 12, 1)
        self.body = nn.Conv2d(32, 3, 1)
        with torch.no_grad():
            self.body.bias[:1] = -3.0
            self.tip.bias[:4] = -5.0
            self.tip.bias[4:] = 0

    def forward(self, x):
        x = self.stem(x * 2 - 1)
        p4 = self.s4(x)
        p8 = self.s8(p4)
        p16 = self.s16(p8)
        p16 = self.f16(p16 + up(self.l16(self.s32(p16))))
        p8 = self.f8(p8 + up(self.l8(p16)))
        p4 = self.f4(self.l4(p4) + up(self.u4(p8)))
        return self.tip(p4), self.body(p4)


class BoardNet(nn.Module):
    """Camera frame, letterboxed to 256 x 256 -> stride 4 maps [scoring area, bull]."""

    def __init__(self, w=(12, 20, 32, 56, 80)):
        super().__init__()
        a, b, c, d, e = w
        self.stem = ConvBN(3, a, 3, 2)
        self.s4 = nn.Sequential(ConvBN(a, b, 3, 2), Sep(b))
        self.s8 = nn.Sequential(MB(b, c, 2, 2), MB(c, c))
        self.s16 = nn.Sequential(MB(c, d, 2, 2), MB(d, d), MB(d, d))
        self.s32 = nn.Sequential(MB(d, e, 2, 2), MB(e, e), MB(e, e))
        self.l16, self.f16 = ConvBN(e, d), Sep(d)
        self.l8, self.f8 = ConvBN(d, c), Sep(c)
        self.u4, self.l4, self.f4 = ConvBN(c, 24), ConvBN(b, 24), Sep(24)
        self.out = nn.Conv2d(24, 2, 1)

    def forward(self, x):
        x = self.stem(x * 2 - 1)
        p4 = self.s4(x)
        p8 = self.s8(p4)
        p16 = self.s16(p8)
        p16 = self.f16(p16 + up(self.l16(self.s32(p16))))
        p8 = self.f8(p8 + up(self.l8(p16)))
        return self.out(self.f4(self.l4(p4) + up(self.u4(p8))))


class NumberNet(nn.Module):
    """One 32 x 32 patch of the number ring -> logits for 1..20 plus 'cannot tell'. Ends in a stride-16 conv instead of a dense layer."""

    def __init__(self):
        super().__init__()
        self.f = nn.Sequential(ConvBN(3, 16, 3, 2), ConvBN(16, 32, 3, 2), Sep(32, 3), MB(32, 48, 2, 2, 3), MB(48, 48, 1, 2, 3), MB(48, 64, 2, 2, 3))
        self.mix, self.out = nn.Conv2d(64, 64, 2, 2, groups=64), nn.Conv2d(64, 21, 1)

    def forward(self, x):
        return self.out(torch.relu(self.mix(self.f(x * 2 - 1)))).flatten(1)


def tips_fine(t):
    """(B, 12, h, w) -> (B, 3, 2h, 2w)"""
    return nn.functional.pixel_shuffle(t, 2)


def fuse(model):
    """Fold batch norm into the convolutions, for export."""
    model = model.eval()
    for m in model.modules():
        if isinstance(m, ConvBN) and isinstance(m[1], nn.BatchNorm2d):
            c = torch.nn.utils.fusion.fuse_conv_bn_eval(m[0], m[1])
            m[0], m[1] = c, nn.Identity()
    return model


def to_bytes(w):
    """Weights as whole numbers from -127 to 127, with one scale per output channel. This is what the app stores."""
    sc = w.abs().flatten(1).max(1).values.clamp(min=1e-8) / 127
    return (w / sc[:, None, None, None]).round().clamp(-127, 127).to(torch.int8), sc


def packed(model):
    """The same network with its weights rounded the way the app stores them, so that measurements describe the app."""
    model = fuse(model)
    with torch.no_grad():
        for m in model.modules():
            if isinstance(m, nn.Conv2d):
                q, sc = to_bytes(m.weight)
                m.weight.copy_(q * sc[:, None, None, None])
    return model


def count(model, shape):
    macs = [0]
    hs = [m.register_forward_hook(lambda m, i, o: macs.__setitem__(0, macs[0] + o.shape[2] * o.shape[3] * m.weight.numel())) for m in model.modules() if isinstance(m, nn.Conv2d)]
    with torch.no_grad():
        model.eval()(torch.zeros(1, *shape))
    [h.remove() for h in hs]
    return sum(p.numel() for p in model.parameters()), macs[0]


def read_net(cls, path):
    """A trained network from its file. Files remember the layer sizes when they are not the usual ones."""
    c = torch.load(path, map_location="cpu")
    net = cls(tuple(c["w"])) if c.get("w") else cls()
    net.load_state_dict(c["model"])
    return net.eval()
