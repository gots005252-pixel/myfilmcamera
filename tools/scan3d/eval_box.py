"""Fit the known cuboid (W x D x H, bottom on floor, vertical = +Y) to a mesh and report mm deviations.
usage: eval_box.py model.glb floorY [--W=136 --D=114.5 --H=189] [--png=out.png]"""
import sys, numpy as np, trimesh, cv2
from scipy.optimize import minimize
args = dict(a[2:].split('=') for a in sys.argv[3:] if a.startswith('--'))
RAD = float(args.get('r', 4)) / 1000; W = float(args.get('W', 136)) / 1000; D = float(args.get('D', 114.5)) / 1000; H = float(args.get('H', 189)) / 1000
m = trimesh.load(sys.argv[1], force='mesh'); f = float(sys.argv[2])
P, fi = trimesh.sample.sample_surface_even(m, 60000, seed=1) if hasattr(trimesh.sample, 'sample_surface_even') else trimesh.sample.sample_surface(m, 60000)
P = np.asarray(P); P = P[P[:, 1] > f + 0.004]
def sd(P, x, z, th):
    c, s = np.cos(th), np.sin(th)
    q = P - [x, 0, z]; u = q[:, 0] * c + q[:, 2] * s; w = -q[:, 0] * s + q[:, 2] * c; y = q[:, 1] - f - H / 2
    d = np.abs(np.stack([u, y, w], 1)) - [W / 2 - RAD, H / 2 - RAD, D / 2 - RAD]
    out = np.linalg.norm(np.maximum(d, 0), axis=1); inn = np.minimum(d.max(1), 0)
    return out + inn - RAD, u, y, w, d.argmax(1), np.sign(np.stack([u, y, w], 1))
# init from min-area rect of mid section
mid = P[np.abs(P[:, 1] - (f + 0.09)) < 0.01]
r = cv2.minAreaRect(mid[:, [0, 2]].astype(np.float32)); (cx, cz), (a, b), ang = r
best = None
for th0 in np.radians(ang) + np.array([0, np.pi / 2]):
    for trial in range(1):
        res = minimize(lambda p: np.mean(np.sqrt(sd(P, *p)[0] ** 2 + 0.002 ** 2)), [cx, cz, th0], method='Nelder-Mead', options=dict(xatol=1e-5, fatol=1e-7, maxiter=800))
        if best is None or res.fun < best.fun: best = res
x, z, th = best.x
c, s = np.cos(th), np.sin(th)
d, u, y, w, ax, sg = sd(P, x, z, th)
names = {(0, 1): '+W', (0, -1): '-W', (1, 1): 'top', (2, 1): '+D', (2, -1): '-D'}
face = [names.get((a, int(s[a])), 'bot') for a, s in zip(ax, sg)]
face = np.array(face)
print('fit x %.1f z %.1f th %.1f deg' % (x * 1000, z * 1000, np.degrees(th)))
rows = []
for fn in ['+W', '-W', '+D', '-D', 'top']:
    k = face == fn
    if k.sum() < 50: continue
    dd = d[k] * 1000
    rows.append((fn, k.sum(), np.median(dd), np.percentile(np.abs(dd), 90)))
    print('%-4s n %5d  signed med %+6.2f  |d| med %5.2f p90 %5.2f  in3 %.2f' % (fn, k.sum(), np.median(dd), np.median(np.abs(dd)), np.percentile(np.abs(dd), 90), np.mean(np.abs(dd) < 3)))
# front = face with largest positive median among +-D,+-W (protrusion); report all-but-front
meds = {r[0]: r[2] for r in rows if r[0] != 'top'}
# back panel recess model (HANDOFF: back plate recessed 5-6 mm): applied to the face opposite the front

fn_world = {'+W': np.array([c, s]), '-W': -np.array([c, s]), '+D': np.array([-s, c]), '-D': -np.array([-s, c])}
if 'front' in args:
    fv = np.array([float(v) for v in args['front'].split(',')]); front = max(fn_world, key=lambda k: fn_world[k] @ fv)
else:
    front = max(meds, key=meds.get)
print('front face %s world dir %s' % (front, np.round(fn_world[front], 3)))
back = {'+W': '-W', '-W': '+W', '+D': '-D', '-D': '+D'}[front]
REC = float(args.get('recess', 5.5)) / 1000; BAND = 0.015
yy0 = y + H / 2
ext = {'+W': W / 2, '-W': W / 2, '+D': D / 2, '-D': D / 2}
lateral = np.abs(w) if back in ('+W', '-W') else np.abs(u)
lat_half = D / 2 if back in ('+W', '-W') else W / 2
center = (face == back) & (lateral < lat_half - BAND) & (yy0 > BAND) & (yy0 < H - BAND)
bandm = (face == back) & ~center
d = d + np.where(center, REC, 0.0)
if REC > 0:
    db = d[center] * 1000
    print('BACK(recess %.1f) center n %d signed med %+.2f |d| med %.2f p90 %.2f in3 %.2f' % (REC * 1000, center.sum(), np.median(db), np.median(np.abs(db)), np.percentile(np.abs(db), 90), np.mean(np.abs(db) < 3)))
k = (face != front) & ~bandm
dd = d[k] * 1000
print('EXCL %s: |d| med %.2f p90 %.2f p95 %.2f in3 %.3f signed med %+.2f' % (front, np.median(np.abs(dd)), np.percentile(np.abs(dd), 90), np.percentile(np.abs(dd), 95), np.mean(np.abs(dd) < 3), np.median(dd)))
# reverse: box surface -> mesh distance (missing parts), excluding front & bottom
g = np.random.default_rng(0); n = 40000
pts = []
for fn, (aa, sgn) in {'+W': (0, 1), '-W': (0, -1), '+D': (2, 1), '-D': (2, -1), 'top': (1, 1)}.items():
    if fn == front: continue
    U = g.uniform(-W / 2, W / 2, n); Y = g.uniform(-H / 2, H / 2, n); Wd = g.uniform(-D / 2, D / 2, n)
    if aa == 0: U[:] = sgn * W / 2
    if aa == 1: Y[:] = H / 2
    if aa == 2: Wd[:] = sgn * D / 2
    X = x + U * c - Wd * s; Z = z + U * s + Wd * c
    pts.append(np.stack([X, Y + f + H / 2, Z], 1))
B = np.vstack(pts)
from scipy.spatial import cKDTree
MS = np.asarray(trimesh.sample.sample_surface(m, 400000, seed=2)[0])
dist = cKDTree(MS).query(B[::4])[0]
print('REV box->mesh |d| med %.2f p90 %.2f in3 %.3f' % (np.median(dist) * 1000, np.percentile(dist, 90) * 1000, np.mean(dist < 0.003)))
if 'png' in args:
    S = 600; k2 = 1500; img = np.full((S, S, 3), 255, np.uint8)
    def to(p): return (int(S / 2 + (p[0] - x) * k2 * 2), int(S / 2 + (p[1] - z) * k2 * 2))
    for hh, col in [(0.03, (255, 0, 0)), (0.09, (0, 160, 0)), (0.16, (0, 0, 255))]:
        seg = trimesh.intersections.mesh_plane(m, [0, 1, 0], [0, f + hh, 0])
        for a_, b_ in seg: cv2.line(img, to(a_[[0, 2]]), to(b_[[0, 2]]), col, 1)
    corners = [(-W / 2, -D / 2), (W / 2, -D / 2), (W / 2, D / 2), (-W / 2, D / 2)]
    cc = [to((x + u_ * c - w_ * s, z + u_ * s + w_ * c)) for u_, w_ in corners]
    cv2.polylines(img, [np.array(cc)], True, (0, 0, 0), 1)
    cv2.imwrite(args['png'], img)

# ERRMAP: where are the large errors (excluding front)
kk = (face != front)
big = kk & (np.abs(d) > 0.003)
yy = (y + H / 2) * 1000
edge_dist = np.minimum(W / 2 - np.abs(u), D / 2 - np.abs(w)) * 1000
print('ERR>3mm share %.3f; by height:' % (big.sum() / kk.sum()), [ (lo_, round(float(big[(yy>=lo_)&(yy<lo_+30)].sum()/max(1,kk[(yy>=lo_)&(yy<lo_+30)].sum())),3)) for lo_ in range(0, 200, 30)])
print('   by distance to vertical edge (mm):', [ (lo_, round(float(big[(edge_dist>=lo_)&(edge_dist<lo_+5)&(yy<180)].sum()/max(1,kk[(edge_dist>=lo_)&(edge_dist<lo_+5)&(yy<180)].sum())),3)) for lo_ in range(0, 40, 5)])
print('   signed of big errors med %+.2f' % (np.median(d[big]) * 1000 if big.any() else 0))
