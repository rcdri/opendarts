"""Python bindings for the dartsim ray tracer."""
import ctypes as C
import os
import subprocess

import numpy as np

_DIR = os.path.join(os.path.dirname(__file__), "..", "renderer")
_LIB = None


class Config(C.Structure):
    _fields_ = [("darts", C.c_int32), ("junk", C.c_float), ("min_tilt", C.c_float), ("max_tilt", C.c_float), ("spp", C.c_int32), ("hand_prob", C.c_float), ("size_cap", C.c_int32), ("group", C.c_float), ("show", C.c_int32), ("throws", C.c_int32)]


class Labels(C.Structure):
    _fields_ = [("w", C.c_int32), ("h", C.c_int32), ("n", C.c_int32), ("H", C.c_float * 9), ("tips", C.c_float * 32), ("junk", C.c_float), ("tilt", C.c_float), ("hand", C.c_float)]


def build():
    src, lib = os.path.join(_DIR, "dartsim.cpp"), os.path.join(_DIR, "libdartsim.so")
    if not os.path.exists(lib) or os.path.getmtime(lib) < os.path.getmtime(src):
        subprocess.check_call(["g++", "-O3", "-march=native", "-ffast-math", "-fopenmp", "-shared", "-fPIC", "-o", lib, src])
    return lib


def _lib():
    global _LIB
    if _LIB is None:
        _LIB = C.CDLL(build())
        _LIB.ds_render.argtypes = [C.c_uint64, C.POINTER(Config), C.c_void_p, C.c_int, C.c_void_p, C.POINTER(Labels)]
        _LIB.ds_ids.argtypes = [C.c_uint64, C.POINTER(Config), C.c_void_p, C.POINTER(C.c_int32), C.POINTER(C.c_int32)]
    return _LIB


def dart_ids(seed, darts=-1, junk=-1.0, min_tilt=0.0, max_tilt=64.0, spp=3, hand_prob=0.06, size_cap=0, group=0.0, show=-1, throws=0):
    """Per-pixel dart index + 1 for the same seed and settings as render()."""
    cfg, w, h = Config(darts, junk, min_tilt, max_tilt, spp, hand_prob, size_cap, group, show, throws), C.c_int32(), C.c_int32()
    buf = np.empty(1024 * 1024, np.uint8)
    _lib().ds_ids(seed, C.byref(cfg), buf.ctypes.data, C.byref(w), C.byref(h))
    return buf[:w.value * h.value].reshape(h.value, w.value).copy()


def render(seed, tex, darts=-1, junk=-1.0, min_tilt=0.0, max_tilt=64.0, spp=3, hand_prob=0.06, size_cap=0, group=0.0, show=-1, throws=0):
    """Returns (rgb image, dict). The dict has H (board mm -> pixel), tips (n x 2 mm) and visibility per tip."""
    cfg, lab = Config(darts, junk, min_tilt, max_tilt, spp, hand_prob, size_cap, group, show, throws), Labels()
    buf = np.empty(1024 * 1024 * 3, np.uint8)
    _lib().ds_render(seed, C.byref(cfg), tex.ctypes.data if tex is not None else None, 0 if tex is None else tex.shape[0], buf.ctypes.data, C.byref(lab))
    t = np.array(lab.tips[:lab.n * 4], np.float32).reshape(-1, 4)
    return buf[:lab.w * lab.h * 3].reshape(lab.h, lab.w, 3).copy(), dict(H=np.array(lab.H, np.float64).reshape(3, 3), tips=t[:, :2], vis=t[:, 2], seen=t[:, 3], junk=lab.junk, tilt=lab.tilt, hand=bool(lab.hand))
