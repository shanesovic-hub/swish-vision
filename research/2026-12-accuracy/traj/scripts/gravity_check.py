#!/usr/bin/env python3
"""Physics sanity check: does image-space gravity, expressed in ball widths per s^2, come out near
9.81 m/s^2 / 0.239 m = 41 (ball diameter as the depth cue)? Fits y = a + b t + c t^2 to clean
runs of consecutive single detections above the rim and reports 2c / median(w)."""
import sys, os, glob
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
from show import load

SESS = "/home/claude/research/baseline/app/src/test/resources/sessions"
rows = []
for path in sorted(glob.glob(SESS + "/*.replay.gz")):
    name = os.path.basename(path).replace(".replay.gz", "")
    fr = load(path)
    run = []
    def flush():
        if len(run) >= 7:
            t = np.array([r[0] for r in run]) / 1000.0; t -= t[0]
            x = np.array([r[1] for r in run]); y = np.array([r[2] for r in run]); w = np.array([r[3] for r in run])
            A = np.vstack([np.ones_like(t), t, t * t]).T
            cy, res, *_ = np.linalg.lstsq(A, y, rcond=None)
            cx = np.polyfit(t, x, 1)
            rx = x - np.polyval(cx, t)
            ry = y - A @ cy
            mw = np.median(w)
            rms = np.sqrt(np.mean(rx ** 2 + ry ** 2)) / mw
            # only runs that look ballistic: small residual, moving
            if rms < 0.12 and (abs(cx[0]) + abs(cy[1])) / mw > 3:
                rows.append((name, 2 * cy[2] / mw, rms, len(run), mw / run[0][4]))
    for t, rim, dets in fr:
        if rim is None or len(dets) != 1:
            flush(); run = []; continue
        d = dets[0]
        u = rim[2]; cx = rim[0] + u / 2; top = rim[1]
        above = d[1] < top - 0.2 * u and abs(d[0] - cx) < 4 * u
        if not above or (run and t - run[-1][0] > 70):
            flush(); run = []
            if not above:
                continue
        run.append((t, d[0], d[1], d[2], u))
    flush()

g = np.array([r[1] for r in rows])
print("runs", len(rows))
print("g [ball widths/s^2] percentiles 10/25/50/75/90:", np.percentile(g, [10, 25, 50, 75, 90]).round(1))
wr = np.array([r[4] for r in rows])
print("ball/rim width ratio median", np.median(wr).round(3))
by = {}
for r in rows:
    by.setdefault(r[0], []).append(r[1])
for k, v in by.items():
    print(f"  {k:32s} n={len(v):3d} median g={np.median(v):6.1f}")
