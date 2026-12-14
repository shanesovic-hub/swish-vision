# Experiment leaderboard

Every variant tried, including failures. `cv` = sum over the 19 sessions of the held-out session's right calls when the
variant's parameters were chosen on the other 18 (leave-one-session-out). `full` = right calls on all 19 with the
parameters chosen on all 19. `<floor` = sessions below their RealSessions FLOORS (right count or extra calls).
Baseline = 2054 right of 2153 with 0 sessions below floor (every session sits exactly at its floor).
`driveway_two` = the independently judged session (full-19 parameters), `xN` = extra calls.

| # | variant | kind | cv right | d cv | cv <floor | full right | full <floor | extras | driveway_two | params chosen on all 19 |
|---|---|---|---|---|---|---|---|---|---|---|
| 1 | SO look=0 R1b MHT re-judge, positive evidence only | second opinion (b) | 2055 | +1 | 0 | 2056 | 0 | 3 | 182/185 x1 | L=0 R1j=1.0 tol=-0.05 exit=0.3 ff=0.8 needExit onlyToMake |
| 2 | SO look=0 ALL families (per-family LOSO choice) | second opinion (b) | 2055 | +1 | 0 | 2057 | 0 | 3 | 182/185 x1 | L=0 R1j=1.0 tol=-0.05 exit=0.3 ff=0.8 needExit onlyToMake R2v=1.1 |
| 3 | Baseline ShotTracker (reference) | baseline | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | - |
| 4 | SO look=0, rules off (= baseline, latency only) | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | (fixed) |
| 5 | SO look=0 R1 MHT wrong-ball re-judge | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=0 |
| 6 | SO look=0 R2 net deceleration | second opinion (b) | 2054 | +0 | 0 | 2055 | 0 | 3 | 181/185 x1 | L=0 R2v=1.1 |
| 7 | SO look=0 R3 size depth cue | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=0 |
| 8 | SO look=0 R4 crossing geometry | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=0 |
| 9 | SO look=0 R5 rebound after call | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=0 |
| 10 | SO look=400, rules off (= baseline, latency only) | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | (fixed) |
| 11 | SO look=400 R1 MHT wrong-ball re-judge | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 12 | SO look=400 R5 rebound after call | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 13 | SO look=800, rules off (= baseline, latency only) | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | (fixed) |
| 14 | SO look=800 R1 MHT wrong-ball re-judge | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 15 | SO look=800 R3 size depth cue | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 16 | SO look=800 R5 rebound after call | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 17 | SO look=1200, rules off (= baseline, latency only) | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | (fixed) |
| 18 | SO look=1200 R1 MHT wrong-ball re-judge | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 19 | SO look=1200 R3 size depth cue | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 20 | SO look=1200 R5 rebound after call | second opinion (b) | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 21 | Fill-in: baseline + TrajOnly calls where baseline silent | replacement as gap filler | 2054 | +0 | 0 | 2054 | 0 | 3 | 181/185 x1 | off |
| 22 | GBM learned flip, look=0 (nested LOSO threshold) | learned second opinion (offline probe) | 2054 | +0 | 0 | - | - | 3 | - | - |
| 23 | GBM learned flip, look=400 (nested LOSO threshold) | learned second opinion (offline probe) | 2054 | +0 | 0 | - | - | 3 | - | - |
| 24 | GBM learned flip, look=800 (nested LOSO threshold) | learned second opinion (offline probe) | 2054 | +0 | 0 | - | - | 3 | - | - |
| 25 | SO look=400 R2 net deceleration | second opinion (b) | 2053 | -1 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 26 | SO look=400 R4 crossing geometry | second opinion (b) | 2053 | -1 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 27 | SO look=800 R2 net deceleration | second opinion (b) | 2053 | -1 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 28 | SO look=1200 R2 net deceleration | second opinion (b) | 2053 | -1 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 29 | SO look=400 R1b MHT re-judge, positive evidence only | second opinion (b) | 2052 | -2 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 30 | SO look=800 R1b MHT re-judge, positive evidence only | second opinion (b) | 2052 | -2 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 31 | SO look=1200 R1b MHT re-judge, positive evidence only | second opinion (b) | 2052 | -2 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 32 | SO look=800 R4 crossing geometry | second opinion (b) | 2052 | -2 | 2 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 33 | SO look=1200 R4 crossing geometry | second opinion (b) | 2052 | -2 | 2 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 34 | SO look=400 R3 size depth cue | second opinion (b) | 2050 | -4 | 1 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 35 | SO look=800 ALL families (per-family LOSO choice) | second opinion (b) | 2050 | -4 | 3 | 2054 | 0 | 3 | 181/185 x1 | L=800 |
| 36 | SO look=1200 ALL families (per-family LOSO choice) | second opinion (b) | 2050 | -4 | 3 | 2054 | 0 | 3 | 181/185 x1 | L=1200 |
| 37 | SO look=400 ALL families (per-family LOSO choice) | second opinion (b) | 2047 | -7 | 2 | 2054 | 0 | 3 | 181/185 x1 | L=400 |
| 38 | TrajOnly full replacement (MHT + physics judge) | full replacement (a) | 1838 | -216 | 19 | 1838 | 19 | 29 | 162/185 x19 | tol=-0.15 exit=0.45 ff=9.0 decide=250 reacq=1.0 crossGap=700 |

Notes
- SO = second opinion: baseline ShotTracker unchanged, each call held `look` ms while the multi-hypothesis Kalman tracker
  keeps running, then possibly overridden. Calls keep the baseline's decision time; announcement latency = look.
- R1/R1b: baseline decided on a detection >= R1j U off the most likely track -> physics judgement of that track
  (R1b: only when the track was actually seen below the box, and only MISS->MAKE).
- R2 net deceleration, R3 size/depth cue, R4 fitted crossing geometry, R5 rebound after the call. ALL = each family's
  grid point chosen per fold on the 18 training sessions, then combined.
- TrajOnly: shots found and judged from the trajectory tracker alone (no ShotTracker). Fill-in: baseline + TrajOnly
  calls where the baseline was silent.
- GBM: gradient-boosted trees on the 45 trajectory features + baseline reason, predicting 'baseline call is wrong';
  threshold chosen by an inner LOSO on the 18 training sessions (scripts/gbm_nested.py).
- Full per-grid-point, per-session numbers: so_grid_detail.tsv, trajonly_detail.tsv.
