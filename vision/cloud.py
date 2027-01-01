"""Render and train on rented machines at https://modal.com. Optional: everything also runs on your own computer, only slower.

  pip install modal aiohttp-socks && modal setup      # or set MODAL_TOKEN_ID and MODAL_TOKEN_SECRET
  modal run cloud.py::render                          # makes the training pictures
  modal volume put opendarts deepdarts.tar /data/     # optional real photos: a tar with deepdarts/ and labels.pkl inside
  modal run cloud.py::train --task tip --minutes 30   # also: --task board, --task number
  modal volume get opendarts /runs ./runs             # fetch the results

You pay Modal for the time used. Every job has a time limit, so a stuck one cannot run up a bill.
"""
import os
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

import modal

HERE = os.path.dirname(os.path.abspath(__file__))
app = modal.App("opendarts")
vol = modal.Volume.from_name("opendarts", create_if_missing=True)
FONTS = ["fonts-dejavu", "fonts-freefont-ttf", "fonts-inter", "fonts-jetbrains-mono", "fonts-liberation", "fonts-crosextra-carlito", "fonts-lato", "fonts-open-sans", "fonts-roboto"]
base = modal.Image.debian_slim(python_version="3.13")
# the renderer is compiled on the machine that runs it, so never send a ready-made one along
code = dict(local_path=HERE, remote_path="/vision", ignore=["**/*.so", "**/__pycache__", "data", "runs"])
draw = base.apt_install("g++", *FONTS).pip_install("numpy", "opencv-python-headless", "pillow").add_local_dir(**code)
learn = base.pip_install("torch", "numpy", "opencv-python-headless", "pillow", "pandas").add_local_dir(**code)

# CARD=H100 CORES=48 modal run ... trains on a faster card, which also needs more processors to keep it fed
CARD, CORES = os.environ.get("CARD", "A10"), int(os.environ.get("CORES", 24))

SETS = {
    "synth": dict(n=80000, args=["--seed", "11"]),
    "steep": dict(n=30000, args=["--seed", "12", "--min-tilt", "50", "--max-tilt", "80"]),
    "worn": dict(n=60000, args=["--seed", "14", "--max-tilt", "76"]),
    "group": dict(n=30000, args=["--seed", "13", "--group", "14", "--darts", "3", "--max-tilt", "70"]),
}
SHARD = 2000


def sh(*a):
    subprocess.run(a, check=True, cwd="/vision")


@app.function(image=draw, volumes={"/vol": vol}, cpu=8, memory=8192, timeout=40 * 60, max_containers=40)
def shard(name: str, k: int):
    """One batch of pictures, kept as a single file because thousands of small ones are slow to share."""
    out = f"/vol/data/{name}-{k:03d}.tar"
    if os.path.exists(out):
        return out
    sh(sys.executable, "-m", "opendarts_vision.generate", "--out", f"/tmp/{name}", "--n", str(SHARD), "--start", str(k * SHARD), "--workers", "16", *SETS[name]["args"])
    os.makedirs("/vol/data", exist_ok=True)
    sh("tar", "-cf", out, "-C", "/tmp", name)
    vol.commit()
    return out


@app.function(image=learn, volumes={"/vol": vol}, gpu=CARD, cpu=CORES, memory=CORES * 2048, timeout=2 * 3600)
def fit(task: str, minutes: float, run: str, init: str, batch: int, lr: float, real_share: float, ramp: int, size: int, width: str, teach: bool):
    files = sorted(f for f in os.listdir("/vol/data") if f.endswith(".tar") and (real_share or f != "deepdarts.tar"))

    def unpack(f):
        d = "/tmp/d" if f == "deepdarts.tar" else f"/tmp/d/{f[:-4]}"
        os.makedirs(d, exist_ok=True)
        sh("tar", "-xf", f"/vol/data/{f}", "-C", d)

    with ThreadPoolExecutor(16) as pool:
        list(pool.map(unpack, files))
    sets = [x for f in files if f != "deepdarts.tar" for x in ("--synth", f"/tmp/d/{f[:-4]}/{f.split('-')[0]}")]
    real = ["--deepdarts", "/tmp/d/deepdarts/deepdarts", "--labels", "/tmp/d/deepdarts/labels.pkl", "--real-share", str(real_share)] if real_share and os.path.exists("/tmp/d/deepdarts") else []
    sh(sys.executable, "-u", "-m", "opendarts_vision.train", task, "--out", f"/vol/runs/{run}/{task}", *sets, *real, *(["--init", f"/vol/runs/{init}/{task}/last.pt"] if init else []),
       "--minutes", str(minutes), "--batch", str(batch), "--lr", str(lr), "--ramp", str(ramp), "--size", str(size), *(["--width", width] if width else []), *(["--teach"] if teach else []), "--workers", str(os.cpu_count() * 3 // 2), "--threads", "3")
    vol.commit()


@app.local_entrypoint()
def render(sets: str = ",".join(SETS)):
    for f in shard.starmap([(name, k) for name in sets.split(",") for k in range(SETS[name]["n"] // SHARD)]):
        print(f)


@app.local_entrypoint()
def train(task: str = "tip", minutes: float = 30, run: str = "cloud", init: str = "", batch: int = 192, lr: float = 6e-3, real_share: float = 0, ramp: int = 0, size: int = 192, width: str = "", teach: bool = False):
    fit.remote(task, minutes, run, init, batch, lr, real_share, ramp, size, width, teach)
