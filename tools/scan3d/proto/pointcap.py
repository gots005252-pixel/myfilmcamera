"""Carve the hull field with local planes fitted to measured surface points (BA points + confident stereo samples).
The hull is an upper bound; where points show the surface lies deeper, cut the field down to the local plane.
usage: pointcap.py <field.npy> <lo.npy> <hull.glb> <sfm_dir> <floorY> <out.glb> [--mvs=npz] [--R=20 --spacing=5 --maxdepth=25]"""
import sys, os, numpy as np, trimesh
from scipy.spatial import cKDTree
from skimage.measure import marching_cubes
A = dict(a[2:].split('=') for a in sys.argv[7:] if a.startswith('--') and '=' in a)
fld = np.load(sys.argv[1]).astype(np.float32); lo = np.load(sys.argv[2]); hm = trimesh.load(sys.argv[3], force='mesh'); hm.merge_vertices()
sd, floorY, outf = sys.argv[4], float(sys.argv[5]), sys.argv[6]
VOX = float(A.get('voxel', 0.0015)); R = float(A.get('R', 20)) / 1000; SP = float(A.get('spacing', 5)) / 1000; MAXD = float(A.get('maxdepth', 25)) / 1000
COSN = np.cos(np.radians(float(A.get('nang', 25)))); MINP = int(A.get('minp', 6)); MAXMAD = float(A.get('maxmad', 1.0)) / 1000
V = np.asarray(hm.vertices); N = np.asarray(hm.vertex_normals)
if ((V - V.mean(0)) * N).sum() < 0: N = -N
# measured points
o = np.loadtxt(os.path.join(sd, 'obs.txt')); key = np.round(o[:, 3:6], 7); uk, inv = np.unique(key, axis=0, return_inverse=True); L = np.bincount(inv.ravel())
Cams = np.array([np.array(l.split()[10:13], float) for l in open(os.path.join(sd, 'poses.txt')) if not l.startswith('K')])
inv = inv.ravel(); order = np.argsort(inv); starts = np.searchsorted(inv[order], np.arange(len(uk)))
ang = np.zeros(len(uk))
for t in range(len(uk)):
    rows = order[starts[t]:starts[t] + L[t]]
    d = Cams[o[rows, 0].astype(int)] - uk[t]; d /= np.linalg.norm(d, axis=1, keepdims=True)
    ang[t] = np.degrees(np.arccos(np.clip((d @ d.T).min(), -1, 1)))
MA = float(A.get('minang', 0))
Q = uk[(L >= int(A.get('minL', 2))) & (ang >= MA) & (uk[:, 1] > floorY + float(A.get('minh', 4)) / 1000)]
if 'mvs' in A:
    z = np.load(A['mvs']); g = (z['s'] > 0.55) & (z['agree'] >= 2) & (z['s'] - z['second'] > 0.05) & (z['tex'] > 1.0)
    Q = np.vstack([Q, z['V'][g] - z['d'][g][:, None] * z['N'][g]])
# associate each point to the hull: nearest vertex; keep points inside (below) the hull along that normal, laterally close
vt = cKDTree(V); dist, j = vt.query(Q)
depth = ((V[j] - Q) * N[j]).sum(1); lat = np.sqrt(np.maximum(dist ** 2 - depth ** 2, 0))
ok = (depth > -0.0015) & (depth < MAXD) & (lat < 0.008)
Q, QN = Q[ok], N[j[ok]]
print('points used', len(Q))
qt = cKDTree(Q)
# anchors: hull vertices subsampled at SP
keyv = np.floor(V / SP).astype(np.int64); _, first = np.unique(keyv, axis=0, return_index=True)
anchors = first[V[first, 1] > floorY + 0.006]
planes = []
for a in anchors:
    ks = qt.query_ball_point(V[a], R)
    if len(ks) < MINP: continue
    ks = np.array(ks); ks = ks[(QN[ks] @ N[a]) > COSN]
    if len(ks) < MINP: continue
    X = Q[ks]; w = np.ones(len(X))
    for _ in range(5):
        c = (w[:, None] * X).sum(0) / w.sum(); _, S, Vt = np.linalg.svd((X - c) * np.sqrt(w)[:, None], full_matrices=False); n = Vt[2]
        if n @ N[a] < 0: n = -n
        r = (X - c) @ n; mad = 1.4826 * np.median(np.abs(r)) + 1e-5; w = (np.abs(r) < 2.5 * mad + 0.0003).astype(float)
        if w.sum() < MINP: break
    if w.sum() < MINP or n @ N[a] < COSN or mad > MAXMAD: continue
    t = (V[a] - c) @ n                         # how far the hull vertex is outside the plane
    if t < float(A.get('mint', 0.5)) / 1000 or t > float(A.get('maxcut', 25)) / 1000: continue
    if V[a, 1] < floorY + float(A.get('anchormin', 0)) / 1000: continue
    planes.append((V[a], N[a], c, n, t))
print('planes', len(planes), 'depth mm med %.2f max %.2f' % (np.median([p[4] for p in planes]) * 1000, max(p[4] for p in planes) * 1000) if planes else '')
nx, ny, nz = fld.shape
RL = float(A.get('rl', 0.6)) * SP + VOX       # lateral radius of each cut
cnt = np.zeros(fld.shape, np.int16)
for v, nv, c, n, t in planes:
    # voxels in a cylinder around v along n, from plane (inside 1 mm) up to the hull (+2 mm)
    ext = RL + t + 0.004
    i0 = np.maximum(np.floor((v - ext - lo) / VOX).astype(int), 0); i1 = np.minimum(np.ceil((v + ext - lo) / VOX).astype(int) + 1, [nx, ny, nz])
    gx, gy, gz = np.meshgrid(*[lo[k] + np.arange(i0[k], i1[k]) * VOX for k in range(3)], indexing='ij')
    P = np.stack([gx, gy, gz], -1)
    s = (P - c) @ n                                   # + outside the plane
    lt = np.linalg.norm((P - v) - ((P - v) @ nv)[..., None] * nv, axis=-1)
    sel = (lt < RL) & (s > -0.001) & (s < t + 0.004)
    sub = fld[i0[0]:i1[0], i0[1]:i1[1], i0[2]:i1[2]]
    cap = -s * 1000 + float(A.get('margin', 0.3))
    sub[sel] = np.minimum(sub[sel], cap[sel])
    fld[i0[0]:i1[0], i0[1]:i1[1], i0[2]:i1[2]] = sub
v_, f_, _, _ = marching_cubes(fld, 0.0, spacing=(VOX, VOX, VOX)); v_ = v_ + lo
mm = trimesh.Trimesh(v_, f_[:, ::-1], process=False); mm = max(mm.split(only_watertight=False), key=lambda p: len(p.faces))
mm.export(outf); np.save(outf + '.field.npy', fld)
