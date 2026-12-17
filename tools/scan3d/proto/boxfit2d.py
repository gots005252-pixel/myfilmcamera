"""Fit the TRUE-size box (scaled by s) to snapped silhouette edge points in all views.
usage: boxfit2d.py <harness_out> <cpts.pkl> <floorY> [--free]"""
import sys, os, pickle, numpy as np
from scipy.optimize import least_squares
hout, pk, floorY = sys.argv[1], sys.argv[2], float(sys.argv[3])
fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
IMW = 1920; s_ = IMW / WW; K = (fx * s_, fy * s_, (cx + .5) * s_ - .5, (cy + .5) * s_ - .5, k1, k2)
views = []
for ln in open(os.environ.get('POSES', os.path.join(hout, 'poses.txt'))):
    a = ln.split()
    if a[0] == 'K': continue
    views.append((np.array([float(x) for x in a[1:10]]).reshape(3, 3), np.array([float(x) for x in a[10:13]])))
cp = pickle.load(open(pk, 'rb'))
rng = np.random.default_rng(0)
data = []
for vi, pts in cp:
    if len(pts) < 50: continue
    pts = pts[rng.choice(len(pts), min(300, len(pts)), replace=False)]
    data.append((vi, pts))
W0, D0, H0 = 0.136, 0.1145, 0.189
DK = [0.0, 0.0, 0.0]
def proj(X, Rm, t):
    pc = (X - t) @ Rm; z = pc[:, 2]; x = pc[:, 0] / z; y = pc[:, 1] / z; r2 = x * x + y * y; d = 1 + (K[4] + DK[1]) * r2 + (K[5] + DK[2]) * r2 * r2
    f = 1 + DK[0]
    return np.stack([K[0] * f * x * d + K[2], K[1] * f * y * d + K[3]], 1), z
def corners(p):
    x, z, th, sc, dy = p[:5]
    W, D, H = (W0 * sc, D0 * sc, H0 * sc) if len(p) == 5 else (p[5], p[6], p[7])
    c, s = np.cos(th), np.sin(th); out = []
    for u in (-W / 2, W / 2):
        for w in (-D / 2, D / 2):
            for y in (0, H):
                out.append([x + u * c - w * s, floorY + dy + y, z + u * s + w * c])
    return np.array(out)
def hull2(P):
    from scipy.spatial import ConvexHull
    h = ConvexHull(P); return P[h.vertices]
def segdist(pts, poly):
    a = poly; b = np.roll(poly, -1, 0); ab = b - a
    ap = pts[:, None, :] - a[None]; t = np.clip((ap * ab[None]).sum(2) / (ab * ab).sum(1)[None], 0, 1)
    q = a[None] + t[..., None] * ab[None]; d = np.linalg.norm(pts[:, None] - q, axis=2).min(1)
    cr = ab[None, :, 0] * ap[..., 1] - ab[None, :, 1] * ap[..., 0]
    inside = (cr > 0).all(1) | (cr < 0).all(1)
    return np.where(inside, -d, d)   # + = edge point outside the box outline
def res(p, per=False):
    C = corners(p); out = []; pv = []
    for vi, pts in data:
        Rm, t = views[vi]; uv, z = proj(C, Rm, t)
        r = segdist(pts, hull2(uv)) * np.median(z) / K[0] * 1000   # mm
        out.append(r); pv.append(np.median(r))
    return (np.concatenate(out), pv) if per else np.concatenate(out)
import trimesh
# init from 3D eval fit
p0 = [float(v) for v in sys.argv[4].split(',')] if len(sys.argv) > 4 and ',' in sys.argv[4] else None
best = None
for th in np.radians(np.arange(0, 180, 15)):
    r = least_squares(res, [p0[0] if p0 else 0, p0[1] if p0 else 0, th, 1.0, 0.0], loss='soft_l1', f_scale=1.0, x_scale=[0.01, 0.01, 0.1, 0.01, 0.002])
    if best is None or r.cost < best.cost: best = r
p = best.x
rr, pv = res(p, True)
np.save('/tmp/pv.npy', np.array([(vi, m) for (vi, _), m in zip(data, pv)]))
print('box fit x %.1f z %.1f th %.1f  SCALE %.4f  floor dy %+.2f mm' % (p[0] * 1000, p[1] * 1000, np.degrees(p[2]), p[3], p[4] * 1000))
print('residual mm: med %.2f |med| %.2f p90 %.2f in1 %.2f' % (np.median(rr), np.median(np.abs(rr)), np.percentile(np.abs(rr), 90), np.mean(np.abs(rr) < 1)))
print('per-view median (mm):', np.round(np.percentile(pv, [10, 50, 90]), 2))
if '--free' in sys.argv:
    q0 = list(p[:3]) + [1.0, p[4], W0 * p[3], D0 * p[3], H0 * p[3]]
    def res2(q): return res(np.array(q))
    r = least_squares(res2, q0, loss='soft_l1', f_scale=1.0, x_scale=[0.01, 0.01, 0.1, 1, 0.002, 0.01, 0.01, 0.01])
    q = r.x; print('free dims W %.1f D %.1f H %.1f  dy %+.2f' % (q[5] * 1000, q[6] * 1000, q[7] * 1000, q[4] * 1000))
np.save(os.environ.get('BOXOUT', hout + '/boxfit.npy'), p)
if '--intr' in sys.argv:
    def res3(q):
        DK[0], DK[1], DK[2] = q[5], q[6], q[7]; return res(np.array(q[:5]))
    r = least_squares(res3, list(p) + [0, 0, 0], loss='soft_l1', f_scale=1.0, x_scale=[0.01, 0.01, 0.1, 0.01, 0.002, 0.002, 0.01, 0.01])
    q = r.x; DK[:] = q[5:]
    rr, pv = res(np.array(q[:5]), True)
    print('INTR fit: dfx %+.4f dk1 %+.4f dk2 %+.4f scale %.4f dy %+.2f' % (q[5], q[6], q[7], q[3], q[4] * 1000))
    print('  residual mm: med %.2f |med| %.2f p90 %.2f ; per-view med p10/50/90' % (np.median(rr), np.median(np.abs(rr)), np.percentile(np.abs(rr), 90)), np.round(np.percentile(pv, [10, 50, 90]), 2))
