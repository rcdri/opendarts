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

import modal

HERE = os.path.dirname(os.path.abspath(__file__))
app = modal.App("opendarts")
vol = modal.Volume.from_name("opendarts", create_if_missing=True)
# the renderer is compiled on the machine that runs it, so never send a ready-made one along
image = modal.Image.debian_slim(python_version="3.13").apt_install("g++").pip_install("torch", "numpy", "opencv-python-headless").add_local_dir(HERE, "/vision", ignore=["**/*.so", "**/__pycache__", "data", "runs"])

SETS = {
    "synth": dict(n=40000, args=["--seed", "11"]),
    "steep": dict(n=12000, args=["--seed", "12", "--min-tilt", "50", "--max-tilt", "80"]),
    "group": dict(n=14000, args=["--seed", "13", "--group", "14", "--darts", "3", "--max-tilt", "70"]),
}
SHARD = 2000


def sh(*a):
    subprocess.run(a, check=True, cwd="/vision")


@app.function(image=image, volumes={"/vol": vol}, cpu=8, memory=8192, timeout=40 * 60, max_containers=10)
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


@app.function(image=image, volumes={"/vol": vol}, gpu="L4", cpu=8, memory=24576, timeout=3 * 3600)
def fit(task: str, minutes: float, run: str, init: str, batch: int, lr: float, real_share: float, ramp: int):
    sets = []
    for f in sorted(os.listdir("/vol/data")):
        d = f"/tmp/d/{f[:-4]}"
        os.makedirs(d, exist_ok=True)
        sh("tar", "-xf", f"/vol/data/{f}", "-C", d)
        if f != "deepdarts.tar":
            sets += ["--synth", f"{d}/{f.split('-')[0]}"]
    real = ["--deepdarts", "/tmp/d/deepdarts/deepdarts", "--labels", "/tmp/d/deepdarts/labels.pkl", "--real-share", str(real_share)] if real_share and os.path.exists("/tmp/d/deepdarts") else []
    sh(sys.executable, "-u", "-m", "opendarts_vision.train", task, "--out", f"/vol/runs/{run}/{task}", *sets, *real, *(["--init", f"/vol/runs/{init}/{task}/last.pt"] if init else []),
       "--minutes", str(minutes), "--batch", str(batch), "--lr", str(lr), "--ramp", str(ramp), "--workers", "15", "--threads", "2")
    vol.commit()


@app.local_entrypoint()
def render():
    for f in shard.starmap([(name, k) for name, s in SETS.items() for k in range(s["n"] // SHARD)]):
        print(f)


@app.local_entrypoint()
def train(task: str = "tip", minutes: float = 30, run: str = "cloud", init: str = "", batch: int = 96, lr: float = 6e-3, real_share: float = 0, ramp: int = 0):
    fit.remote(task, minutes, run, init, batch, lr, real_share, ramp)
