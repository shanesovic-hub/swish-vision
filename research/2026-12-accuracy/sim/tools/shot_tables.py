"""Per-category accuracy for the shot under test (group X of 'single' and 'stale' cases, ball seen near the rim)
from shots.tsv.gz. Usage: python3 -I shot_tables.py shots.tsv.gz"""
import gzip, sys, collections
cols = ['seed','kind','group','type','outcome','truth','status','calls','cam','bins','vis']
by = collections.defaultdict(collections.Counter)
n_all = 0
for ln in gzip.open(sys.argv[1], 'rt'):
    r = dict(zip(cols, ln.rstrip('\n').split('\t')))
    if r['kind'] not in ('single', 'stale') or r['group'] != 'X': continue
    if r['vis'] != 'vis': by[('visibility', 'never seen near the rim')][r['status']] += 1; continue
    n_all += 1
    t = r['type'].replace('_glass', '')
    for key in [('all', 'all'), ('shot type', t), ('outcome', r['outcome']), ('camera preset', r['cam']), ('camera bin', r['bins']),
                ('truth', r['truth']), ('type x camera', t + ' / ' + r['cam'])]:
        by[key][r['status']] += 1
groups = collections.OrderedDict()
for (g, name), c in by.items(): groups.setdefault(g, []).append((name, c))
for g, rows in groups.items():
    print(f'\n**{g}**\n\n| {g} | shots | correct | wrong | no call | duplicate |\n|---|---:|---:|---:|---:|---:|')
    for name, c in sorted(rows, key=lambda x: -sum(x[1].values())):
        n = sum(c.values()); f = lambda s: f'{100*c[s]/n:.1f}%'
        print(f'| {name} | {n} | {f("ok")} | {f("wrong")} | {f("nocall")} | {f("dup")} |')
