"""Smoke test on synthetic data. Checks the pipeline runs, not real-world accuracy."""
import json
import tempfile
from pathlib import Path

import numpy as np

import train


def write(path, kind, seed):
    rng = np.random.default_rng(seed)
    t = np.arange(0, 30, 0.0025)
    a = rng.normal(0, 0.05, (len(t), 3)) + [0, 0, 9.81]
    g = rng.normal(0, 0.01, (len(t), 3))
    for start in np.arange(4, 26, 1.0):
        i = int(start / 0.0025)
        s = t[i:i + 80] - t[i]
        if kind == "tap":  # sharp ring along z
            a[i:i + 80, 2] += 6 * np.exp(-s / 0.012) * np.sin(2 * np.pi * 70 * s)
        else:  # sideways jolt
            a[i:i + 80, 0] += 6 * np.exp(-s / 0.08) * np.sin(2 * np.pi * 40 * s)
    with open(path, "w") as f:
        f.write("t_ns,sensor,x,y,z\n")
        for k, when in enumerate(t):
            for name, v in (("a", a[k]), ("g", g[k])):
                f.write(f"{int(when * 1e9)},{name},{v[0]},{v[1]},{v[2]}\n")


with tempfile.TemporaryDirectory() as d:
    for n, (kind, seed) in enumerate([("tap", 1), ("tap", 2), ("none", 3), ("none", 4)]):
        write(Path(d) / f"{kind}_{n}.csv", kind, seed)
    asset = Path(d) / "model.json"
    train.main(d, asset)
    model = {k: np.array(v) for k, v in json.loads(asset.read_text()).items()}
    assert model["w1"].shape == (384, 80)
    taps = np.array(train.windows(Path(d) / "tap_0.csv"))
    nones = np.array(train.windows(Path(d) / "none_2.csv"))
    assert train.predict(model, taps).mean() > 0.9
    assert train.predict(model, nones).mean() < 0.1
    # with cues, only the first impact after each ting is kept
    cued = Path(d) / "tap_cued.csv"
    write(cued, "tap", 5)
    with open(cued, "a") as f:
        for when in (4.7, 8.7, 20.2):  # impacts are at whole seconds
            f.write(f"{int(when * 1e9)},c,0,0,0\n")
    assert len(train.windows(cued)) == 3
    print("PASS")
