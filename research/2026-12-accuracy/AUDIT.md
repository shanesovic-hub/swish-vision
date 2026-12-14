# Phase 1 — Benchmark audit (Swish Vision tracker, Dec 13 2026)

Baseline frozen at commit 2e478c9 (app 0.1.49), read-only copy in `baseline/`.

## Benchmark reproduced
19 recorded sessions, 2153 shots: **2054 right (95.4%)**, 3 extra calls, every session at or above its floor.

## The answer keys are the weak point
| Source of the right answers | Sessions | Shots |
|---|---|---|
| The player's Wrong call / Undo / +Make / +Miss taps; everything else assumed correct | 18 | 1968 |
| Each shot judged from rim close-up pictures (Dec 9, shots 1–182) + 3 uncalled makes | 1 | 185 |

On Dec 9, where every shot was checked from close-ups, the app on the day made 12 errors in 182 shots and the player corrected **1** of them. If the other sessions were corrected at a similar rate, their answer keys miss most of the errors, and 95.4% overstates real accuracy. The player's own estimate on bad days is 1 in 5 wrong.

## Error inventory (shipped tracker, 19 sessions)
| Error | Count |
|---|---|
| Miss called a make | 55 |
| Shot with no call — it was a miss | 20 |
| Make called a miss | 14 |
| Shot with no call — it was a make | 6 |
| Nothing there (or untracked), called a miss | 4 |
| **Total** | **99** |

By the tracker's own reason for the wrong call: "came out under the net" 19, "went through the ring" 17, "reappeared under the net" 14 (all misses called makes); "crossed outside the ring" 8 + "came down beside the rim" 4 + "in front of the rim" 2 (makes called misses). Full list: `inventory_raw.tsv`.

## Held-out check (shots never used for tuning)
48 random shots from Dec 9 shots 183–400, judged blind from the review sheets (app's calls hidden; 9 skipped as not judgeable, 4 only "leaning"):

| Tracker | Right (confident labels) | 95% range |
|---|---|---|
| Shipped 0.1.49 | 33/35 (94%) | 81–98% |
| Before ChatGPT's changes | 31/35 (89%) | 74–95% |

Caveats: sheet pictures are low resolution; the sheets show the old tracker's phase ("IN?"), which may have nudged judgments; skipped shots are probably the hardest; uncalled shots weren't sampled. Treat as rough.

## Net reader (ChatGPT's NetTexture) on all Dec 9 close-ups
- With its pre-set cutoffs on 157 shots it never saw: "net moved" 69/69 makes (never wrong), "net steady" 48/58 misses (10 were makes), 30 unsure or skipped.
- Ranking power (AUC) of lower-net change for make vs miss: 0.94–0.97 for every time window tried.
- Combined with the shipped tracker under 5-fold cross-validation on the 169 judged shots: **164/169 vs 165/169 for the tracker alone** — no gain on this session (the tracker was already tuned on these shots, so this test can't show a gain; it needs fresh sessions).
