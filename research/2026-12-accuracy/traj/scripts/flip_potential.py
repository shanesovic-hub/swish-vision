#!/usr/bin/env python3
"""Upper-bound style probe (exploratory, not a shipped method): with leave-one-session-out training, can a flexible
model on the trajectory features find baseline calls to flip with precision > 50%?  Net gain = flips that fix a
wrong call minus flips that break a right one.  Per-session nets are also shown (a negative one breaks the floor)."""
import sys
import numpy as np, pandas as pd
from sklearn.ensemble import HistGradientBoostingClassifier
from sklearn.linear_model import LogisticRegression

df = pd.read_csv("/home/claude/research/traj/results/features.csv")
look = int(sys.argv[1]) if len(sys.argv) > 1 else 800
model = sys.argv[2] if len(sys.argv) > 2 else "gbm"
d = df[(df.look == look) & (df.want != "none")].copy()  # extras/none: flipping does not change them
d["y"] = (d.call != d.want).astype(int)
feats = ["xPred", "xPredSd", "extrap", "fitRes", "gRatio", "wA", "xObs", "crossSeen", "bounce", "nCollRim", "exitX", "exitDt",
         "wPostRatio", "wPostMaxRatio", "vRatio", "maxAbsXPost", "gap", "nPost", "lastY", "lastX", "vyCross", "vxCross", "llrWin",
         "nTracksNear", "postRes", "dtCrossCall", "nA", "nWin", "spreadOut", "vyPost", "vyPostRatio", "dwell", "exitSide", "nBelow", "baseJump", "baseY", "scoreNet", "scoreNetRatio", "aspectNet", "nNet", "wNetRatio"]
whys = sorted(d.why.unique())
for w in whys:
    d["why_" + w] = (d.why == w).astype(int)
d["isMake"] = (d.call == "MAKE").astype(int)
X = d[feats + ["isMake"] + ["why_" + w for w in whys]].values
y = d.y.values
sess = d.session.values
p = np.zeros(len(d))
for s in np.unique(sess):
    tr = sess != s
    if model == "gbm":
        m = HistGradientBoostingClassifier(max_iter=200, learning_rate=0.05, max_leaf_nodes=8, min_samples_leaf=10, random_state=0)
        m.fit(X[tr], y[tr])
    else:
        Xf = np.nan_to_num(X)
        mu, sd = Xf[tr].mean(0), Xf[tr].std(0) + 1e-6
        m = LogisticRegression(C=0.3, max_iter=2000, class_weight=None)
        m.fit((Xf[tr] - mu) / sd, y[tr]); X_te = (Xf - mu) / sd
    p[~tr] = m.predict_proba(X[~tr] if model == "gbm" else X_te[~tr])[:, 1]
d["p"] = p
print(f"look={look} model={model} wrong={y.sum()} of {len(y)}")
for th in [0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9]:
    f = d[d.p > th]
    fix = f.y.sum(); brk = len(f) - fix
    per = f.groupby("session").y.agg(lambda v: v.sum() - (len(v) - v.sum()))
    print(f"  th={th:.1f} flips={len(f):3d} fix={fix:3d} break={brk:3d} net={fix - brk:+d} sessions_negative={int((per < 0).sum())}")
