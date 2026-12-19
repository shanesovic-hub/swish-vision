# Net-movement evidence (shadow mode)

One CSV per session: every call, the answer (truth), and the in-app net reader's numbers (net.jsonl).
The net reader never changes calls yet.

## Rule fixed in advance (do not tune it on these files)

Turn an app MAKE into a MISS only when the net reader's vote is MISS (Codex's preset cut-offs:
mesh >= 0.45 with ring and contrast checks, see core/Evidence.kt). Nothing else.

| Session | App right | Errors the rule fixes | Right calls the rule breaks | With the rule |
|---|---|---|---|---|
| Dec 14 2026 (0.1.51, first in-app test) | 204/214 | 10 of 10 | 3 (shots 54, 102, 191: nets visibly moved, mesh 0.48-0.52) | 211/214 |

### Guarded rule (Codex, Dec 15: plain rule + every sample 0.30-1 + coverage checks; logged live from 0.1.52)

| Session | App right | Errors fixed | Right calls broken | With the rule | Note |
|---|---|---|---|---|---|
| Dec 14 2026 | 204/214 | 10 of 10 | 0 | 214/214 | in-sample: the guards were chosen on this session |
| Dec 16 2026 (0.1.52, first fresh test) | 165/172 | 2 of 5 (59, 103) | 0 | 167/172 | 89 vote uncertain; 93 and 154 the net moved although the player marked them misses |

| Dec 19 2026 (0.1.52, second fresh test) | 213/223 | 6 of 10 (28, 94, 97, 217, 218, 224) | 1 (208: clean swish, net settled before the 100 ms window) | 218/223 | 152, 159 uncertain; 2, 207 no reading |

Plain rule on Dec 16: fixes 2, breaks 1 (shot 4 is the disputed one: kept as MISS). Plain rule on Dec 19: fixes 6, breaks 2.

Fresh sessions so far (Dec 16 + Dec 19): guarded rule fixes 8, breaks 1.

Dec 9 (computed afterwards from saved JPEG close-ups, not in-app pixels): with 0.1.50 the rule fixed 1 and broke 14.

Ship the rule only after at least two more sessions recorded after Dec 15 2026 show it fixes clearly more than it breaks.
