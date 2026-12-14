#!/usr/bin/env python3
"""The hard cases: balls that come down in line with the net (seen below the box within 0.45 U of the rim centre).
How well does each trajectory cue separate truth MAKE from truth MISS there? (AUC 0.5 = no information.)"""
import numpy as np, pandas as pd
from sklearn.metrics import roc_auc_score
df = pd.read_csv("/home/claude/research/traj/results/features.csv")
d = df[(df.look == 800) & (df.want != "none")].copy()
hard = d[(d.exitX <= 0.45)]
print(f"calls whose ball was seen exiting within 0.45 U of the rim centre: {len(hard)} (truth MAKE {int((hard.want=='MAKE').sum())}, MISS {int((hard.want=='MISS').sum())})")
cues = {"wPostRatio": "size below ring / approach size (depth)", "wNetRatio": "size in net zone / approach (depth)",
        "wPostMaxRatio": "max size below ring / approach", "vRatio": "fall ring->exit vs free fall (net drag)",
        "vyPostRatio": "fall speed under ring vs free fall", "postRes": "deviation from approach parabola after ring",
        "scoreNetRatio": "detector confidence in net zone / approach (occlusion)", "aspectNet": "box h/w in net zone (occlusion)",
        "spreadOut": "d|x|/dy under the ring (funnel vs spread)", "dwell": "time rolling on the rim", "xPred": "|predicted crossing x|",
        "exitX": "|exit x|", "nNet": "sightings in the net zone"}
for name, sub in [("all 19 sessions", hard), ("driveway_two only", hard[hard.session == "driveway_two_2026-12-09"])]:
    print(f"\n{name}: n={len(sub)} MAKE={int((sub.want=='MAKE').sum())} MISS={int((sub.want=='MISS').sum())}")
    yv = (sub.want == "MISS").astype(int)
    for c, desc in cues.items():
        v = sub[c].abs() if c in ("xPred",) else sub[c]
        m = v.notna()
        if yv[m].nunique() < 2: continue
        auc = roc_auc_score(yv[m], v[m])
        print(f"  {c:14s} AUC(MISS high)={auc:.2f}  coverage={m.mean():.2f}  MAKE median={v[m & (yv==0)].median():.3f}  MISS median={v[m & (yv==1)].median():.3f}   {desc}")
