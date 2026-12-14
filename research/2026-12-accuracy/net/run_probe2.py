"""Run from the original kit root. Usage: python3 /path/to/net/run_probe.py /path/to/net.jar"""
import csv
import io
import json
import struct
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image
from scipy.ndimage import map_coordinates

p = Path("examples/dec9")
meta = {r["id"]: r for r in map(json.loads, (p/"raw/rim.jsonl").read_text().splitlines())}
paths = sorted((p/"rim_closeups").glob("*.jpg"))
assert paths, "Run this script from the tracking kit directory."
data = io.BytesIO()
data.write(struct.pack(">i", len(paths)))
for path in paths:
    shot = int(path.name.split("_")[0])
    r = meta[shot]
    sheet = np.asarray(Image.open(path).convert("L"), dtype=float)
    W, H = r["tile"]
    frames = r["f"]
    _, x, y, w, h = frames[0]
    u = w / 2.1  # ReviewRecorder.keepRim, assumes unclipped crops
    yy, xx = np.mgrid[-10:48, -30:31] / 48.
    xx = x + w / 2 + xx * u
    yy = y + .85 * u + yy * u
    # Only first four quiet reference frames and the specified post-call window.
    keep = [i for i, f in enumerate(frames) if i < 4 or -600 <= f[0] - r["t0"] <= 1000]
    data.write(struct.pack(">ii", shot, len(keep)))
    for i in keep:
        t, left, top, cw, ch = frames[i]
        scale = min(W/cw, H/ch)
        a = (xx - left - cw/2)*scale + W/2
        b = (yy - top - ch/2)*scale + H/2
        # Never sample from a neighboring tile, caption, border or printed time.
        if a.min() < 5 or a.max() >= W-5 or b.min() < 5 or b.max() >= H-20:
            tile = np.zeros(xx.shape)
        else:
            a += W*(i % r["cols"])
            b += 30 + H*(i // r["cols"])
            tile = map_coordinates(sheet, [b, a], order=1)
        data.write(struct.pack(">i", int(frames[i][0] - r["t0"]))); data.write(tile.astype(">f4").tobytes())
sys.stdout.buffer.write(subprocess.run(["java", "-jar", sys.argv[1]], input=data.getvalue(), stdout=subprocess.PIPE, check=True).stdout); sys.exit(0)
# Attach labels only after all measurements have been produced.
with (p/"calls_judged_from_closeups.csv").open() as f:
    labels = {int(r["shot"]): r["claude_call"] for r in csv.DictReader(f) if r["shot"].isdigit()}
out = csv.writer(sys.stdout, lineterminator="\n")
rows = csv.DictReader(io.StringIO(result.stdout.decode()))
out.writerow(rows.fieldnames + ["visual_label", "signal"])
for r in rows:
    valid = int(r["frames"]) >= 3 and float(r["ring_similarity"]) >= .55 and float(r["reference_contrast"]) >= 4
    hem = float(r["hem_similarity"])
    signal = "abstain" if not valid else "moved" if hem < .30 else "steady" if hem >= .45 else "uncertain"
    out.writerow(list(r.values()) + [labels[int(r["shot"])], signal])
