"""Train the tap model from recordings and write it into the app's assets.

    python train.py recordings

Files named tap_*.csv hold deliberate taps; none_*.csv hold none. In tap files
with cue rows (the app's tings), only the sharpest impact after each cue counts,
because while walking the first one is often a footstep.
Needs numpy. The trigger and features must stay identical to TapDetector.java.
"""
import csv
import json
import sys
from pathlib import Path

import numpy as np

TRIGGER = 1.5
PRE, POST = 80_000_000, 170_000_000
DEAD = 110_000_000  # ignore one impact's ringing
POINTS = 64
SMOOTH = 8  # half-width of the motion filter, in points
TRIM = 3_000_000_000  # drop button presses at the start and end of a recording
REACT = (150_000_000, 1_500_000_000)  # a cued tap lands this long after its ting
ASSET = Path(__file__).resolve().parent.parent / "app/src/main/assets/tap_model.json"


def load(path):
    rows = {"a": [], "g": [], "c": []}
    with open(path, newline="") as f:
        for r in csv.DictReader(f):
            try:
                rows[r["sensor"]].append((int(r["t_ns"]), float(r["x"]), float(r["y"]), float(r["z"])))
            except (KeyError, TypeError, ValueError):
                pass  # a line cut off when recording stopped
    return [(np.array([s[0] for s in rows[k]], np.int64),
             np.array([s[1:] for s in rows[k]], np.float64)) for k in "agc"]


def highpass(c):
    """Removes slow motion (gravity, walking, arm swing) from one channel."""
    padded = np.pad(c, SMOOTH, mode="edge")
    return c - np.convolve(padded, np.ones(2 * SMOOTH + 1) / (2 * SMOOTH + 1), "valid")


def windows(path):
    (ta, a), (tg, g), (cues, _) = load(path)
    answered = {}  # cue -> (sharpness, position in out)
    if len(ta) < 2 or len(tg) < 2:
        return []
    jerk = np.linalg.norm(np.diff(a, axis=0), axis=1)
    out, last = [], -DEAD
    for i in np.flatnonzero(jerk > TRIGGER) + 1:
        t0 = ta[i]
        if t0 - last < DEAD:
            continue
        if t0 + POST > ta[-1]:
            break
        last = t0
        if t0 < ta[0] + TRIM or t0 > ta[-1] - TRIM:
            continue
        if len(cues):
            k = np.searchsorted(cues, t0 - REACT[0], side="right") - 1
            if k < 0 or t0 - cues[k] > REACT[1]:
                continue  # not the tap a ting asked for: neither positive nor negative
            sharpness = jerk[(ta[1:] >= t0) & (ta[1:] < t0 + 40_000_000)].max()
            if k in answered and sharpness <= answered[k][0]:
                continue
        grid = np.array([-PRE + (PRE + POST) * k // (POINTS - 1) for k in range(POINTS)])
        channels = [np.interp(grid, t - t0, v[:, c]) for t, v in ((ta, a), (tg, g)) for c in range(3)]
        features = np.concatenate([highpass(c) for c in channels])
        if len(cues) and k in answered:
            answered[k] = (sharpness, answered[k][1])
            out[answered[k][1]] = features
            continue
        if len(cues):
            answered[k] = (sharpness, len(out))
        out.append(features)
    return out


def fit(x, y, hidden=16, epochs=300, lr=0.003, decay=0.01, seed=0):
    rng = np.random.default_rng(seed)
    mean, std = x.mean(0), x.std(0) + 0.1
    x = (x - mean) / std
    p = [rng.normal(0, 1 / np.sqrt(x.shape[1]), (x.shape[1], hidden)), np.zeros(hidden),
         rng.normal(0, 1 / np.sqrt(hidden), hidden), np.zeros(1)]
    m, v = [np.zeros_like(q) for q in p], [np.zeros_like(q) for q in p]
    # weight classes so that many non-taps don't drown the taps
    weight = np.where(y == 1, 0.5 / y.mean(), 0.5 / (1 - y.mean()))
    step = 0
    for _ in range(epochs):
        order = rng.permutation(len(x))
        for batch in np.array_split(order, max(1, len(x) // 32)):
            w1, b1, w2, b2 = p
            h = x[batch] @ w1 + b1
            r = np.maximum(h, 0)
            prob = 1 / (1 + np.exp(-np.clip(r @ w2 + b2, -30, 30)))
            d = (prob - y[batch]) * weight[batch] / len(batch)
            dh = np.outer(d, w2) * (h > 0)
            grads = [x[batch].T @ dh + decay * w1, dh.sum(0), r.T @ d + decay * w2, np.array([d.sum()])]
            step += 1
            for i, grad in enumerate(grads):
                m[i] = 0.9 * m[i] + 0.1 * grad
                v[i] = 0.999 * v[i] + 0.001 * grad ** 2
                p[i] = p[i] - lr * (m[i] / (1 - 0.9 ** step)) / (np.sqrt(v[i] / (1 - 0.999 ** step)) + 1e-8)
    w1, b1, w2, b2 = p
    return {"mean": mean, "std": std, "w1": w1, "b1": b1, "w2": w2, "b2": float(b2[0])}


def fit_ensemble(x, y, count=5):
    """Averages several networks. They share mean and std, so they merge into one wider one."""
    models = [fit(x, y, seed=s) for s in range(count)]
    return {"mean": models[0]["mean"], "std": models[0]["std"],
            "w1": np.hstack([m["w1"] for m in models]),
            "b1": np.concatenate([m["b1"] for m in models]),
            "w2": np.concatenate([m["w2"] for m in models]) / count,
            "b2": float(np.mean([m["b2"] for m in models]))}


def predict(model, x):
    h = np.maximum((x - model["mean"]) / model["std"] @ model["w1"] + model["b1"], 0)
    return h @ model["w2"] + model["b2"] > 1.4  # same threshold as TapModel.java


def main(folder, asset=ASSET):
    sessions = {}
    for label in ("tap", "none"):
        sessions[label] = []
        for path in sorted(Path(folder).glob(f"{label}_*.csv")):
            w = windows(path)
            print(f"{path.name}: {len(w)} impacts")
            if w:
                sessions[label].append(w)
    if not all(sessions.values()):
        sys.exit("Need at least one tap_ and one none_ recording with impacts.")

    def stack(tap, none):
        x = [w for s in tap for w in s]
        n = len(x)
        x += [w for s in none for w in s]
        return np.array(x), np.r_[np.ones(n), np.zeros(len(x) - n)]

    # honest score: test on whole recordings the model never saw
    if min(len(s) for s in sessions.values()) >= 2:
        model = fit_ensemble(*stack(sessions["tap"][:-1], sessions["none"][:-1]))
        x, y = stack(sessions["tap"][-1:], sessions["none"][-1:])
        hit = predict(model, x)
        print(f"held-out: caught {hit[y == 1].sum()}/{int((y == 1).sum())} taps, "
              f"{hit[y == 0].sum()}/{int((y == 0).sum())} false triggers")
    else:
        print("Record at least 2 sessions of each kind to get an accuracy estimate.")

    model = fit_ensemble(*stack(sessions["tap"], sessions["none"]))
    asset.parent.mkdir(parents=True, exist_ok=True)
    asset.write_text(json.dumps({k: np.asarray(v).tolist() for k, v in model.items()}))
    print(f"wrote {asset}. Rebuild the app.")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "recordings")
