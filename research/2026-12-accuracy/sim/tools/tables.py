"""Markdown tables from a fuzz stats.tsv. Usage: python3 -I tables.py stats.tsv"""
import sys, collections
st = {}
for ln in open(sys.argv[1]):
    k, v = ln.rstrip('\n').split('\t'); st[k] = int(v)

def table(prefix, title, vis='vis'):
    rows = collections.defaultdict(lambda: collections.Counter())
    for k, v in st.items():
        p = f'shot.{vis}.{prefix}.'
        if k.startswith(p):
            rest = k[len(p):]
            name, status = rest.rsplit('.', 1) if '.' in rest else (prefix, rest)
            rows[name][status] += v
    print(f'\n**{title}**\n')
    print('| category | shots | correct | wrong | no call | duplicate |')
    print('|---|---:|---:|---:|---:|---:|')
    for name in sorted(rows, key=lambda n: -sum(rows[n].values())):
        c = rows[name]; n = sum(c.values())
        f = lambda s: f'{100*c[s]/n:.1f}%'
        print(f'| {name} | {n} | {f("ok")} | {f("wrong")} | {f("nocall")} | {f("dup")} |')

table('all', 'All shots (ball seen within 1.5 U of the rim)')
table('noise', 'By detector-noise class')
table('type', 'By shot type')
table('outcome', 'By physical outcome')
table('cam', 'By camera preset')
table('bins', 'By camera azimuth / height / distance bin')
table('truth', 'By ground truth')
table('case', 'By case kind and role (X = the shot under test, E = earlier shot, B = second shooter)')
table('all', 'Shots never seen near the rim (excluded above)', vis='invis')
print('\n**Confusion (single-call shots)**\n')
for k, v in sorted(st.items()):
    if k.startswith('shot.vis.confusion.'): print(f'- {k[len("shot.vis.confusion."):]}: {v}')
