"""Simple statistics of replay files (real or simulated), for the realism check.
Usage: python3 -I replay_stats.py file1.replay.gz [file2 ...]
Stats are computed only on frames with a rim box, and only for detections inside the
6U crop around the rim (same region the app analyses)."""
import gzip, sys, math
import numpy as np

def load(path):
    op = gzip.open if path.endswith('.gz') else open
    with op(path, 'rt') as f:
        for ln in f:
            if not ln.strip(): continue
            a, _, b = ln.partition('|')
            h = a.split()
            t = int(h[0]); rim = [float(v) for v in h[1:5]]
            dets = []
            for d in b.split(';'):
                d = d.split()
                if len(d) >= 5: dets.append([float(v) for v in d[:5]])
            yield t, rim, dets

def stats(paths):
    dts=[]; nd=[]; wr=[]; hr=[]; aspect=[]; speeds=[]; fall_under=[]; gaps=[]; scores=[]; rimw=[]; rimhw=[]
    for p in paths:
        prev_t=None; last=None; last_seen=None
        for t, rim, dets in load(p):
            if rim[2] <= 0: prev_t=None; last=None; continue
            rx, ry, rw, rh = rim; cx0 = rx+rw/2
            rimw.append(rw); rimhw.append(rh/rw)
            if prev_t is not None: dts.append(t-prev_t)
            prev_t=t
            near=[d for d in dets if abs(d[0]-cx0) < 3*rw and ry-2.5*rw < d[1] < ry+3.5*rw]
            nd.append(len(near))
            for d in near:
                scores.append(d[4])
                # size at rim height only (ball roughly at rim depth)
                if abs(d[0]-cx0) < 1.5*rw and ry-1.5*rw < d[1] < ry:
                    wr.append(d[2]/rw); hr.append(d[3]/rw); aspect.append(d[3]/max(1,d[2]))
            if near:
                b = min(near, key=lambda d: (d[0]-cx0)**2+(d[1]-ry)**2)
                if last is not None and 0 < t-last[0] <= 70:
                    dt=(t-last[0])/1000
                    v=math.hypot(b[0]-last[1], b[1]-last[2])/rw/dt
                    if abs(b[0]-cx0)<2*rw and abs(b[1]-ry)<3*rw: speeds.append(v)
                    if abs(b[0]-cx0)<0.5*rw and ry+rh < b[1] < ry+rh+1.0*rw and b[1]>last[2]:
                        fall_under.append((b[1]-last[2])/rw/dt)
                close = abs(b[0]-cx0) < 1.5*rw and ry-2*rw < b[1] < ry+rh+1.0*rw
                if last_seen is not None and close and t-last_seen>0 and t-last_seen < 2000: gaps.append(t-last_seen)
                last=(t,b[0],b[1]); last_seen=t if close else None
    q=lambda a,ps=(5,25,50,75,95): ' '.join(f'p{p}={np.percentile(a,p):.3g}' for p in ps) if len(a) else 'n/a'
    print(f'files={len(paths)} frames={len(nd)}')
    print(f'rim w px: {q(rimw)} ; rim h/w: {q(rimhw)}')
    print(f'frame interval ms: {q(dts)} ; fps median={1000/np.median(dts):.1f}' if dts else '')
    print(f'detections/frame (near rim): mean={np.mean(nd):.3f} frac0={np.mean(np.array(nd)==0):.3f} frac>=2={np.mean(np.array(nd)>=2):.3f}')
    print(f'ball w / rim w (above rim, within 1.5U): n={len(wr)} {q(wr)}')
    print(f'ball h / rim w (same): {q(hr)} ; h/w aspect {q(aspect)}')
    print(f'frame-to-frame speed near rim (U/s): n={len(speeds)} {q(speeds)}')
    print(f'fall speed just under the rim box, centred (U/s): n={len(fall_under)} {q(fall_under)}')
    print(f'gaps between consecutive sightings within 1.5U of the rim (ms): {q(gaps,(50,90,99))} frac>100ms={np.mean(np.array(gaps)>100):.3f}' if gaps else '')
    print(f'scores: {q(scores)}')

if __name__=='__main__':
    stats(sys.argv[1:])
