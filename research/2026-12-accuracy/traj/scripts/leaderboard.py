#!/usr/bin/env python3
"""Collects every variant's results (from the Kotlin experiment TSVs and the nested GBM logs) into results/leaderboard.md."""
import re, os
import pandas as pd
R = "/home/claude/research/traj/results"
rows = []
rows.append(dict(variant="Baseline ShotTracker (reference)", family="baseline", cv=2054, cvb=0, full=2054, fullb=0, extra=3, two="181/185 x1", chosen="-", note="RealSessions.score, 2153 truth entries"))
for f, fam in [("so_leaderboard.tsv", "second opinion (b)"), ("trajonly_leaderboard.tsv", "full replacement (a)"), ("fillin_leaderboard.tsv", "replacement as gap filler")]:
    d = pd.read_csv(os.path.join(R, f), sep="\t")
    for r in d.itertuples():
        rows.append(dict(variant=r.variant, family=fam, cv=r.cv_right, cvb=r.cv_below_floor, full=r.full_right, fullb=r.full_below_floor,
                         extra=r.full_extra, two=getattr(r, "_7"), chosen=r.chosen_on_all_19, note=""))
for look in (0, 400, 800):
    p = os.path.join(R, f"gbm_nested_{look}.txt")
    if not os.path.exists(p): continue
    m = re.search(r"cv_right=(\d+) \(net ([+-]\d+)\), sessions below floor=(\d+)", open(p).read())
    if m:
        rows.append(dict(variant=f"GBM learned flip, look={look} (nested LOSO threshold)", family="learned second opinion (offline probe)",
                         cv=int(m.group(1)), cvb=int(m.group(3)), full=None, fullb=None, extra=3, two="-", chosen="-",
                         note="flips at baseline timestamps; no full-19 fit (a model fit on all 19 has no honest score)"))
df = pd.DataFrame(rows)
df["d_cv"] = df.cv - 2054
df = df.sort_values(["d_cv", "cvb"], ascending=[False, True])
out = ["# Experiment leaderboard", "",
       "Every variant tried, including failures. `cv` = sum over the 19 sessions of the held-out session's right calls when the",
       "variant's parameters were chosen on the other 18 (leave-one-session-out). `full` = right calls on all 19 with the",
       "parameters chosen on all 19. `<floor` = sessions below their RealSessions FLOORS (right count or extra calls).",
       "Baseline = 2054 right of 2153 with 0 sessions below floor (every session sits exactly at its floor).",
       "`driveway_two` = the independently judged session (full-19 parameters), `xN` = extra calls.", "",
       "| # | variant | kind | cv right | d cv | cv <floor | full right | full <floor | extras | driveway_two | params chosen on all 19 |",
       "|---|---|---|---|---|---|---|---|---|---|---|"]
for i, r in enumerate(df.itertuples(), 1):
    full = "-" if pd.isna(r.full) else int(r.full)
    fb = "-" if pd.isna(r.fullb) else int(r.fullb)
    out.append(f"| {i} | {r.variant} | {r.family} | {r.cv} | {r.d_cv:+d} | {r.cvb} | {full} | {fb} | {r.extra} | {r.two} | {r.chosen} |")
out += ["", "Notes",
        "- SO = second opinion: baseline ShotTracker unchanged, each call held `look` ms while the multi-hypothesis Kalman tracker",
        "  keeps running, then possibly overridden. Calls keep the baseline's decision time; announcement latency = look.",
        "- R1/R1b: baseline decided on a detection >= R1j U off the most likely track -> physics judgement of that track",
        "  (R1b: only when the track was actually seen below the box, and only MISS->MAKE).",
        "- R2 net deceleration, R3 size/depth cue, R4 fitted crossing geometry, R5 rebound after the call. ALL = each family's",
        "  grid point chosen per fold on the 18 training sessions, then combined.",
        "- TrajOnly: shots found and judged from the trajectory tracker alone (no ShotTracker). Fill-in: baseline + TrajOnly",
        "  calls where the baseline was silent.",
        "- GBM: gradient-boosted trees on the 45 trajectory features + baseline reason, predicting 'baseline call is wrong';",
        "  threshold chosen by an inner LOSO on the 18 training sessions (scripts/gbm_nested.py).",
        "- Full per-grid-point, per-session numbers: so_grid_detail.tsv, trajonly_detail.tsv."]
open(os.path.join(R, "leaderboard.md"), "w").write("\n".join(out) + "\n")
print("\n".join(out))
