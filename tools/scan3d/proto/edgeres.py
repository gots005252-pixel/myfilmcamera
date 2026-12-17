"""Per view & per box-edge class residual of snapped silhouette points vs the fitted true box."""
import sys, os, pickle, numpy as np
from scipy.spatial import ConvexHull
hout, pk, floorY = sys.argv[1], sys.argv[2], float(sys.argv[3])
fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
def KK(f):
    w = 3840 if f.startswith('stills') else 1920; s_ = w / WW; return (fx * s_, fy * s_, (cx + .5) * s_ - .5, (cy + .5) * s_ - .5, k1, k2)
K = KK('x')
pf = os.environ.get('POSES', os.path.join(hout, 'poses.txt'))
views = [(l.split()[0], np.array(l.split()[1:10], float).reshape(3, 3), np.array(l.split()[10:13], float)) for l in open(pf) if not l.startswith('K')]
p = np.load(os.environ.get('BOX', os.path.join(hout, 'boxfit.npy')))
x, z, th, sc, dy = p; Wd, D, Hh = .136, .1145, .189; c, s = np.cos(th), np.sin(th)
CORN = []; LAB = []
for iu, u in enumerate((-Wd / 2, Wd / 2)):
    for iw, w in enumerate((-D / 2, D / 2)):
        for iy, y in enumerate((0, Hh)):
            CORN.append([x + u * c - w * s, floorY + dy + y, z + u * s + w * c]); LAB.append((iu, iw, iy))
CORN = np.array(CORN)
def proj(X, Rm, t):
    pc = (X - t) @ Rm; z_ = pc[:, 2]; xx = pc[:, 0] / z_; yy = pc[:, 1] / z_; r2 = xx * xx + yy * yy; d = 1 + K[4] * r2 + K[5] * r2 * r2
    return np.stack([K[0] * xx * d + K[2], K[1] * yy * d + K[3]], 1), z_
cp = dict(pickle.load(open(pk, 'rb')))
ctr = np.array([x, floorY + Hh / 2, z])
rows = []; PT = []
for vi, pts in cp.items():
    f, Rm, t = views[vi]; K = KK(f); uv, zz = proj(CORN, Rm, t)
    h = ConvexHull(uv).vertices; poly = uv[h]; labs = [LAB[i] for i in h]
    a = poly; b = np.roll(poly, -1, 0); ab = b - a
    ap = pts[:, None] - a[None]; tt = np.clip((ap * ab[None]).sum(2) / (ab * ab).sum(1)[None], 0.05, 0.95)
    q = a[None] + tt[..., None] * ab[None]; dist = np.linalg.norm(pts[:, None] - q, axis=2); e = dist.argmin(1); dm = dist.min(1)
    cr = ab[None, :, 0] * ap[..., 1] - ab[None, :, 1] * ap[..., 0]; inside = (cr > 0).all(1) | (cr < 0).all(1)
    sd = np.where(inside, -dm, dm) * np.median(zz) / K[0] * 1000
    el = np.degrees(np.arcsin((t[1] - ctr[1]) / np.linalg.norm(t - ctr))); camh = (t[1] - floorY) * 1000
    for ei in range(len(poly)):
        k = (e == ei) & (dm < 25)
        if k.sum() < 15: continue
        la, lb = labs[ei], labs[(ei + 1) % len(poly)]
        kind = 'top' if la[2] == 1 and lb[2] == 1 else ('bottom' if la[2] == 0 and lb[2] == 0 else 'vertical')
        rows.append((vi, el, camh, kind, float(np.median(sd[k])), int(k.sum())))
        PT.append(np.c_[pts[k], sd[k], np.full(k.sum(), el), np.full(k.sum(), K[0]), np.full(k.sum(), K[2]), np.full(k.sum(), K[3]), np.full(k.sum(), ['top','vertical','bottom'].index(kind))])
import collections, json
segof = {p['file']: p['segment'] for p in json.load(open(os.environ['SCAN'] + '/scan.json'))['photos']}
def segname(f):
    f2 = f.replace('stills/', 'photos/')
    return segof.get(f2, -1)
for kind in ['top', 'vertical', 'bottom']:
    for sg in sorted(set(segof.values())):
        r = [m for v, el, h, k, m, n in rows if k == kind and segname(views[v][0]) == sg]
        if r: print('  seg', sg, kind, 'n', len(r), 'med %+.2f' % np.median(r))
for kind in ['top', 'vertical', 'bottom']:
    r = [(v, el, h, m) for v, el, h, k, m, n in rows if k == kind]
    if not r: continue
    r = np.array([(el, h, m) for v, el, h, m in r])
    print(kind, 'n', len(r), 'signed mm med %+.2f' % np.median(r[:, 2]))
    for lo, hi in [(-30, 0), (0, 10), (10, 25), (25, 45), (45, 90)]:
        k = (r[:, 0] >= lo) & (r[:, 0] < hi)
        if k.sum(): print('   elev %3d..%3d n %3d  med %+.2f  p25 %+.2f p75 %+.2f' % (lo, hi, k.sum(), np.median(r[k, 2]), np.percentile(r[k, 2], 25), np.percentile(r[k, 2], 75)))

PT = np.vstack(PT); rn = np.hypot((PT[:, 0] - PT[:, 5]) / PT[:, 4], (PT[:, 1] - PT[:, 6]) / PT[:, 4])
print('radius-binned residual (all edge kinds; normalized radius = r/f)')
for kind in range(3):
    for lo, hi in [(0, .15), (.15, .3), (.3, .45), (.45, .6), (.6, .9)]:
        k = (PT[:, 7] == kind) & (rn >= lo) & (rn < hi)
        if k.sum() > 30: print('  %s r %.2f-%.2f n %5d med %+.2f' % (['top','vert','bot'][kind], lo, hi, k.sum(), np.median(PT[k, 2])))
