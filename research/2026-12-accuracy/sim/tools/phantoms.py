"""Phantom calls per non-shot event / retrieval kind. Usage: python3 -I phantoms.py stats.tsv"""
import sys, collections
st = {}
for ln in open(sys.argv[1]):
    k, v = ln.rstrip('\n').split('\t'); st[k] = int(v)
ev = collections.Counter(); ph = collections.Counter()
for k, v in st.items():
    p = k.split('.')
    if p[0] == 'events' and p[1] in ('nonshot', 'single'):
        ev[(p[1], '.'.join(p[3:]))] += v
    if p[0] == 'phantom' and len(p) >= 4 and p[1] in ('nonshot', 'single'):
        ph[(p[1], '.'.join(p[2:-1]))] += v
print('| case | activity | events | phantom calls | per 1000 events |\n|---|---|---:|---:|---:|')
for key in sorted(ev, key=lambda k: (k[0], -ev[k])):
    if key[0] == 'single' and not key[1].startswith('rebound'): continue
    n = ev[key]; c = ph[key]
    print(f'| {key[0]} | {key[1]} | {n} | {c} | {1000*c/n:.1f} |')
others = {k: v for k, v in ph.items() if k not in ev}
for k, v in sorted(others.items(), key=lambda x: -x[1])[:8]: print(f'| {k[0]} | (call during: {k[1]}) | - | {v} | - |')
