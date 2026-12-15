# Net-movement evidence (shadow mode)

One CSV per session: every call, the answer (truth), and the in-app net reader's numbers (net.jsonl).
The net reader never changes calls yet.

## Rule fixed in advance (do not tune it on these files)

Turn an app MAKE into a MISS only when the net reader's vote is MISS (Codex's preset cut-offs:
mesh >= 0.45 with ring and contrast checks, see core/Evidence.kt). Nothing else.

| Session | App right | Errors the rule fixes | Right calls the rule breaks | With the rule |
|---|---|---|---|---|
| Dec 14 2026 (0.1.51, first in-app test) | 204/214 | 10 of 10 | 3 (shots 54, 102, 191: nets visibly moved, mesh 0.48-0.52) | 211/214 |

Dec 9 (computed afterwards from saved JPEG close-ups, not in-app pixels): with 0.1.50 the rule fixed 1 and broke 14.

Ship the rule only after at least two more sessions recorded after Dec 15 2026 show it fixes clearly more than it breaks.
