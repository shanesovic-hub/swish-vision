# Swish Vision shot tracking: accuracy research report (Dec 14 2026)

Goal set: >99% end-to-end shot tracking accuracy from one Android phone, independently checked.
**Result: not reached, and the evidence available can't show it.** Below is what was measured, what was tried, what was learned and what's missing. Every number comes from a run saved under `research/`. No ground truth, scoring rule or floor was changed.

## 1. Where accuracy really stands

| Measure | Result | How strong is the evidence? |
|---|---|---|
| Benchmark: 19 recorded sessions, shipped tracker 0.1.49 | 2054/2153 = 95.4%, 3 extra calls | Weak. 18 of 19 answer keys are the app's own calls plus the player's corrections. |
| Dec 9 shots 1–182, each judged from close-ups (the app on the day) | 170/182 = 93.4% | Good, but the 0.1.49 tracker was tuned on these shots. |
| Dec 9 shots 183–400, never used for tuning, 35 random shots judged blind from review sheets | 0.1.49: 33/35 = 94% (95% range 81–98%). Older tracker: 31/35 = 89% | Rough. Low-resolution sheets; 9 unjudgeable shots skipped (likely the hardest). |
| Player corrections on Dec 9 | Corrected 1 of the 12 real errors | Shows the corrected-only answer keys hide most errors. |

So a fair estimate for a hard day (two players, low front-left camera, bright sky) is **about 90–95% right per shot, with uncertainty**. The 99% target can't be confirmed or ruled out until there are more independently judged sessions (§6).

Error inventory on the benchmark (shipped tracker, 99 errors):

| Error | Count |
|---|---|
| Miss called a make | 55 |
| Shot with no call, it was a miss | 20 |
| Make called a miss | 14 |
| Shot with no call, it was a make | 6 |
| Call on a non-shot | 4 |

The biggest group is balls that drop just in front of, beside or behind the net and get called makes ("came out under the net", "went through the ring", "reappeared under the net"). Details are in `AUDIT.md` and `inventory_raw.tsv`.

## 2. Leaderboard (all 19 sessions; cross-validated = each session scored with settings chosen on the other 18)

| # | Approach | Cross-validated | All 19 | Sessions below floor | Held-out sessions (calls changed) | Verdict |
|---|---|---|---|---|---|---|
| 0 | Shipped tracker 0.1.49 (baseline) | 2054 | 2054 | 0 | – | – |
| 1 | **Physical-link fix** (this report, §4) | n/a (settings fixed before testing) | **2064** | **4** | Dec 8: 0 outcome changes; Dec 9 new part: 1 MISS removed | Best candidate; blocked by floors (§4) |
| 2 | Trajectory second opinion (Kalman, multiple hypotheses), best of ~37 variants | 2055 | 2057 | 0 | 0 on new data | Within noise; not shipped |
| 3 | Gradient-boosted second opinion | 2054 (never flips) | – | 0 | – | No gain |
| 4 | Net-motion reader (ChatGPT NetTexture) as an override, Dec 9 only | 164/169 vs 165/169 | – | – | Unseen Dec 9: "net moved" 69/69 makes right | Strong signal; can't show a gain until fresh sessions |
| 5 | Trajectory model replacing the tracker | 1838 | 1838 | 19 | – | Much worse |
| 6 | Fill in calls where the tracker was silent | 2054 (cross-validation turns it off) | 2054 | 0 | – | No gain |

The trajectory leaderboard with all 38 rows is `traj/results/leaderboard.md`.

## 3. Simulator and invariants

A deterministic physics simulator (`sim/`) covers ball, rim, net, backboard and floor; a pinhole camera; a detector model with gaps, blur and false detections; and players dribbling, rebounding, passing and holding the ball up. It ran 3,000,000 random cases (838M frames), plus 600,000 clean cases and two 2-hour sessions. All 539 failures were shrunk to minimal reproductions (median 4 frames) and saved with their seeds.

The simulated world is **harsher than reality**: near-rim detection gaps over 100 ms happen 14% of the time vs 1.8% in the real replays. So its accuracy figures (84.5%) only compare categories; they aren't real accuracy.

| Invariant | Shipped tracker |
|---|---|
| Returns to idle when detections stop | Pass (0 of 149,803) |
| Memory stays bounded over 2 hours | Pass |
| One shot gives one result | Fail, 0.5% of shots |
| Dribbling or carrying gives no shot | Fail |
| Retrieving a rebound gives no shot | Fail |
| Net movement alone gives no shot | Fail, 31 per 1000 net-swing events |
| A second ball can't take over a shot | Fail, 11,162 of 360,147 cases |
| Stale state doesn't change the next shot | Fail, rare (331 of 600,585) |

Genuine bugs found:
1. **Any sighting above the ring is linked to the next sighting below it**, however far apart they are or whatever object it is. This is the largest source of phantom calls, and the 1.2 s cooldown then hides the real shot.
2. Net detections alone can produce a "vanished into the net" MAKE.
3. Nothing but the 1.2 s cooldown stops a rebound being counted as a second shot.
4. A stale ARMED state (up to 3 s) can carry into the next shot.
5. A flickering static false detection is never recognized as static.
6. A ball held up near the rim and lowered by hand gets called a MISS.

`sim/SimRegression.kt` turns these into 8 checks under both camera configurations. All 16 fail on the shipped tracker.

## 4. The physical-link fix (bug 1)

**Change:** a ball seen above the ring is linked to a ball seen below it only if one ball could have travelled between them: distance ≤ (0.3 + 15 × seconds) rim widths, and size ratio 0.55–1.8. Otherwise the shot is treated as lost at the rim and the tracker waits for a believable exit. The constants were set from physics before any test was run and were not tuned. Patch: `fix1/link_fix.patch`.

| Test | Shipped | With fix |
|---|---|---|
| Simulator, 500k cases: phantom calls | 27,860 | **15,418 (−45%)** |
| Simulator: shots right / wrong / no call / double-counted | 375,367 / 37,545 / 60,554 / 2,373 | **382,174 / 36,481 / 56,057 / 1,127** |
| Simulator: invariant violations | worse on 8 of 9 counters | better on 8 of 9 (stale state 41 → 47) |
| Simulator regression checks passing | 0/16 | 6/16 |
| Real benchmark, 19 sessions | 2054 | **2064 (+10)** |
| Sessions below their floor | 0 | 4 |
| Dec 8 (held out) | – | 0 make/miss changes |
| Dec 9 after shot 182 (held out) | – | 1 MISS call removed (#386), nothing else |

**Why it isn't shipped:** it breaks the floors in 4 sessions, and the rules say floors don't move. When I checked the losses, several of the old "right" calls were right by accident, caused by the very bug being fixed:
- Dec 9 #182 and #34: the close-ups show the old MISS was called **before the ball reached the rim** (a stray detection linked to another object). The real shot came after, inside the cooldown. Both shots were already marked "uncertain" in the answer key.
- Nov 11 (16:54), two shots: the old MISS came from linking the ball sitting on the rim to a second ball on the floor about 3 rim widths away. In the replay the ball then drops straight down the middle of the net, which looks like a make. There are no pictures from that session to confirm it.
- Held-out Dec 9 #386: the old MISS was called while the ball was still rising past the backboard. With the fix, that shot gets no call.

**What would settle it:** one or two new sessions with close-ups (0.1.47+ records them for every shot), judged shot by shot. If the fix is at least as good there, it ships.

## 5. Why one phone tops out where it does (trajectory research)

- The hard errors are balls dropping just in front of or behind the net. From one phone the only depth clue is apparent size. A ball in front of the rim looks about 3.5–5.5% bigger, but one detection box's size is only measured to about 3.3%. (That estimate assumes a typical phone lens; it wasn't measured.)
- Frames are analysed every 66–100 ms outdoors, and the ball is detected in only 23–67% of frames near the rim. Rim contact, a roll and the drop fit into 2–5 sightings.
- The best ball-flight cue, slowing in the net, ranks misses above makes with AUC 0.80. For in-line balls the true-miss rate is under 3%, so overriding on that cue is right only 20–25% of the time.
- The net itself moving is a much stronger signal (AUC about 0.96 on Dec 9 close-ups), but the tracker's detection stream doesn't contain it. It needs rim-crop pixels on the phone.

## 6. What's missing, and the experiments to get it

| Missing | Why it matters | Experiment |
|---|---|---|
| Independently judged sessions beyond Dec 9 | Every accuracy claim and every candidate fix is limited by answer keys built on the app's own calls | Record 2–3 sessions on 0.1.49 (close-ups are automatic) and send the review zips. Every shot gets judged from close-ups and becomes a new held-out test. |
| Net movement on the phone | Strongest make/miss signal found (AUC ~0.96) | Run the net reader in "log only" mode in the app, then cross-validate it on those new sessions before it ever changes a call. |
| Audio | A swish or rim clank separates exactly the in-line cases one camera can't | Record the microphone alongside close-ups (log only) and measure separation offline. |
| Second angle as a referee | Removes the depth ambiguity for labelling | A spare phone recording side-on, used only to judge shots, not in normal use. |
| On-phone speed and heat | Frame rate near the rim limits what any method can see | A debug screen that logs analysed frames per second and phone temperature over a session. |
| 99% confidence | Showing 99% with a 95% range that stays above 98% takes about 600+ judged shots with ≤3 errors | Gather the sessions above. |

## 7. Files

- `AUDIT.md`: Phase 1 benchmark audit
- `inventory_raw.tsv`: every benchmark error with its reason
- `heldout_label/`: blind held-out sample and montages
- `sim/`: simulator source, `SimRegression.kt`, run tables, failure index and shrunk reproductions
- `traj/`: trajectory model source, scripts and leaderboard
- `fix1/link_fix.patch`: the physical-link fix
- `net/`: net-reader probes
