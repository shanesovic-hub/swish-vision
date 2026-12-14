#!/usr/bin/env python3
"""Learned second opinion (offline probe): gradient-boosted trees on the trajectory features predict whether the
baseline call is wrong; flip it when p > threshold. Fully nested leave-one-session-out: for each held-out session
the threshold is chosen by an inner LOSO over the other 18 (max net fixes with no training session going net
negative, i.e. below its floor), then the model is trained on all 18 and applied to the held-out session.
Flips keep the baseline's timestamps, so the right-count change is exact under the RealSessions matching rules
(matching uses times only; extras are unchanged). Floors: every session's baseline right count equals its floor,
so a session is below floor iff its net change is negative."""
import sys
import numpy as np, pandas as pd
from sklearn.ensemble import HistGradientBoostingClassifier

look = int(sys.argv[1]) if len(sys.argv) > 1 else 0
df = pd.read_csv("/home/claude/research/traj/results/features.csv")
d = df[df.look == look].copy().reset_index(drop=True)
skip = ["session", "t", "call", "why", "kind", "want", "look"]
feats = [c for c in d.columns if c not in skip]
for w in sorted(d.why.unique()):
    d["why_" + w] = (d.why == w).astype(int)
d["isMake"] = (d.call == "MAKE").astype(int)
cols = feats + ["isMake"] + [c for c in d.columns if c.startswith("why_")]
X = d[cols].values.astype(float)
y = (d.call != d.want).values.astype(int)
gain = np.where(d.want == "none", 0, np.where(d.call != d.want, 1, -1))  # effect of flipping this call
sess = d.session.values
names = sorted(set(sess))
TH = [0.5, 0.6, 0.7, 0.8, 0.9, 1.01]  # 1.01 = never flip

def fit(mask):
    m = HistGradientBoostingClassifier(max_iter=120, learning_rate=0.06, max_leaf_nodes=8, min_samples_leaf=10, random_state=0)
    m.fit(X[mask], y[mask]); return m

def choose(train):
    p = np.zeros(len(d))
    for s in train:
        m = fit(np.isin(sess, [t for t in train if t != s]))
        idx = sess == s; p[idx] = m.predict_proba(X[idx])[:, 1]
    best, bestv = 1.01, 0
    for th in TH:
        per = {s: gain[(sess == s) & (p > th)].sum() for s in train}
        if min(per.values()) < 0: continue
        v = sum(per.values())
        if v > bestv: best, bestv = th, v
    return best

total = 0; below = 0; log = []
for s in names:
    train = [t for t in names if t != s]
    th = choose(train)
    m = fit(np.isin(sess, train))
    idx = sess == s
    p = m.predict_proba(X[idx])[:, 1]
    net = int(gain[idx][p > th].sum()); nflip = int((p > th).sum())
    total += net; below += net < 0
    log.append(f"{s}: th={th} flips={nflip} net={net:+d}")
    print(log[-1], flush=True)
print(f"look={look} nested-LOSO GBM: cv_right={2054 + total} (net {total:+d}), sessions below floor={below}")
