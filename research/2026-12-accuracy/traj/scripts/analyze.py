#!/usr/bin/env python3
"""Exploratory: how do trajectory features differ between the baseline's right and wrong calls?"""
import sys
import pandas as pd, numpy as np
pd.set_option("display.width", 250); pd.set_option("display.max_columns", 40); pd.set_option("display.max_rows", 200)
df = pd.read_csv("/home/claude/research/traj/results/features.csv")
look = int(sys.argv[1]) if len(sys.argv) > 1 else 800
d = df[df.look == look].copy()
d["wrong"] = d.call != d.want
print("calls", len(d), "wrong", d.wrong.sum())
print(pd.crosstab([d.call, d.want], d.wrong))
cols = ["nA", "xPred", "xPredSd", "extrap", "fitRes", "gRatio", "wA", "xObs", "crossSeen", "bounce", "nCollRim", "exitX", "exitDt",
        "wPostRatio", "vRatio", "maxAbsXPost", "gap", "nPost", "lastY", "lastX", "vyCross", "llrWin", "nTracksNear", "postRes", "dtCrossCall", "nWin"]
for call in ["MAKE", "MISS"]:
    s = d[d.call == call]
    print(f"\n=== baseline {call}: medians (and non-missing fraction) right vs wrong")
    rows = []
    for c in cols:
        r = s[~s.wrong][c]; w = s[s.wrong][c]
        rows.append((c, r.median(), r.notna().mean(), w.median(), w.notna().mean()))
    print(pd.DataFrame(rows, columns=["feat", "right_med", "right_has", "wrong_med", "wrong_has"]).round(3).to_string(index=False))
if len(sys.argv) > 2:
    s = d[d.wrong]
    print(s[["session", "t", "call", "why", "want"] + cols].round(2).to_string())
