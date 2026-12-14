#!/usr/bin/env python3
"""How precisely does one detection box measure the ball's size (the depth cue)?
Within clean free-flight runs above the rim (same depth, give or take), report the spread of w / run-median."""
import sys, os, glob
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
from show import load
SESS = "/home/claude/research/baseline/app/src/test/resources/sessions"
dev = []; runs_mean_sd = []; rimw = []
for path in sorted(glob.glob(SESS + "/*.replay.gz")):
    run = []
    def flush():
        if len(run) >= 6:
            w = np.array(run); m = np.median(w)
            dev.extend(list(w / m - 1))
    for t, rim, dets in load(path):
        if rim is None or len(dets) != 1:
            flush(); run = []; continue
        d = dets[0]; u = rim[2]; cx = rim[0] + u / 2
        rimw.append(u)
        if d[1] < rim[1] - 0.3 * u and abs(d[0] - cx) < 2 * u and (not run or True):
            run.append(d[2])
        else:
            flush(); run = []
    flush()
dev = np.array(dev)
print("per-frame width deviation from run median: sd=%.3f, MAD-sd=%.3f, n=%d" % (dev.std(), 1.4826 * np.median(np.abs(dev)), len(dev)))
print("rim width px: median %.0f, 10-90%%: %s" % (np.median(rimw), np.percentile(rimw, [10, 90]).round(0)))
