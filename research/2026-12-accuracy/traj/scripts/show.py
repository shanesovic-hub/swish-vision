#!/usr/bin/env python3
"""Print the detection stream around a time, in rim widths relative to the rim centre/ring line.
usage: show.py <session-name-or-replay-path> <t_ms> [before_ms] [after_ms]"""
import gzip, sys, os

SESS = "/home/claude/research/baseline/app/src/test/resources/sessions"

def load(path):
    out = []
    with gzip.open(path, "rt") as f:
        for ln in f:
            if not ln.strip():
                continue
            head, _, rest = ln.partition("|")
            h = head.split()
            t = int(h[0]); rim = [float(v) for v in h[1:5]]
            dets = []
            for d in rest.strip().split(";"):
                d = d.strip()
                if d:
                    dets.append([float(v) for v in d.split()])
            out.append((t, rim if rim[2] > 0 else None, dets))
    return out

if __name__ == "__main__":
    src = sys.argv[1]
    path = src if os.path.exists(src) else os.path.join(SESS, src + ".replay.gz")
    t0 = int(sys.argv[2]); b = int(sys.argv[3]) if len(sys.argv) > 3 else 2500; a = int(sys.argv[4]) if len(sys.argv) > 4 else 800
    for t, rim, dets in load(path):
        if t0 - b <= t <= t0 + a:
            if rim is None:
                print(t - t0, "norim", dets); continue
            u = rim[2]; cx = rim[0] + u / 2; ring = rim[1] + 0.25 * rim[3]; bot = rim[1] + rim[3]
            s = " ".join(f"[x{(d[0]-cx)/u:+.2f} y{(d[1]-ring)/u:+.2f} w{d[2]/u:.2f} h{d[3]/u:.2f} s{d[4]:.2f}]" for d in dets)
            print(f"{t - t0:+6d} rimW{u:.0f} bot{(bot-ring)/u:.2f} {s}")
