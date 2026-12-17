"""Cap the up-facing, silhouette-untight part of the hull ("roof") with a height field fitted to measured surface points.
usage: heightcap.py <field.npy> <lo.npy> <hull.glb> <frac.npy> <mvs.npz> <sfm_dir> <floorY> <out.glb> [--R=25 --voxel=0.0015]"""
import sys, os, numpy as np, trimesh
from scipy.spatial import cKDTree
from skimage.measure import marching_cubes
A = dict(a[2:].split('=') for a in sys.argv[9:] if a.startswith('--') and '=' in a)
fld = np.load(sys.argv[1]); lo = np.load(sys.argv[2]); hm = trimesh.load(sys.argv[3], force='mesh'); hm.merge_vertices()
fr = np.load(sys.argv[4]); z = np.load(sys.argv[5]); sd = sys.argv[6]; floorY = float(sys.argv[7]); outf = sys.argv[8]
VOX = float(A.get('voxel', 0.0015)); R = float(A.get('R', 25)) / 1000; UP = float(A.get('up', 0.5)); TF = float(A.get('tfrac', 0.5))
V = np.asarray(hm.vertices); N = np.asarray(hm.vertex_normals)
if ((V - V.mean(0)) * N).sum() < 0: N = -N
roof = (N[:, 1] > UP) & (fr < TF) & (V[:, 1] > floorY + 0.02)
print('roof vertices %d (%.2f)' % (roof.sum(), roof.mean()))
# measured points facing up
good = (z['s'] > 0.55) & (z['agree'] >= 2) & (z['s'] - z['second'] > 0.05) & (z['tex'] > 1.0) & (z['N'][:, 1] > UP)
Q = z['V'][good] - z['d'][good][:, None] * z['N'][good]
if 'ba' in A:
    o = np.loadtxt(os.path.join(sd, 'obs.txt')); key = np.round(o[:, 3:6], 7); uk, inv = np.unique(key, axis=0, return_inverse=True); L = np.bincount(inv.ravel())
    Q = np.vstack([Q, uk[(L >= 3)]])
# keep points lying under the roof (within the roof footprint, below the hull roof, not more than 30 mm below)
rt = cKDTree(V[roof][:, [0, 2]])
d_, j_ = rt.query(Q[:, [0, 2]])
below = V[roof][j_, 1] - Q[:, 1]
Q = Q[(d_ < 0.004) & (below > -0.002) & (below < 0.03)]
print('measured points under the roof', len(Q))
qt = cKDTree(Q[:, [0, 2]])
# height field on the voxel columns of the roof footprint
nx, ny, nz = fld.shape
xs = lo[0] + np.arange(nx) * VOX; zs = lo[2] + np.arange(nz) * VOX
X, Z = np.meshgrid(xs, zs, indexing='ij')
inroof = (rt.query(np.c_[X.ravel(), Z.ravel()])[0] < 0.003).reshape(nx, nz)
Hf = np.full((nx, nz), np.inf)
for (i, k) in zip(*np.nonzero(inroof)):
    ks = qt.query_ball_point([X[i, k], Z[i, k]], R)
    if len(ks) < 4: continue
    P = Q[ks]; Am = np.c_[P[:, 0] - X[i, k], P[:, 2] - Z[i, k], np.ones(len(P))]; w = np.ones(len(P))
    for _ in range(4):
        c, *_ = np.linalg.lstsq(Am * w[:, None], P[:, 1] * w, rcond=None); r = P[:, 1] - Am @ c
        s_ = 1.4826 * np.median(np.abs(r)) + 0.0003; w = (np.abs(r) < 2.5 * s_).astype(float)
        if w.sum() < 4: break
    if w.sum() >= 4: Hf[i, k] = c[2]
print('roof columns %d, with height %d' % (inroof.sum(), np.isfinite(Hf).sum()))
ys = lo[1] + np.arange(ny) * VOX
cap = (Hf[:, None, :] - ys[None, :, None]) * 1000 + float(A.get('margin', 0.3))
f2 = np.where(np.isfinite(cap), np.minimum(fld, cap), fld).astype(np.float32)
v, f, _, _ = marching_cubes(f2, 0.0, spacing=(VOX, VOX, VOX)); v = v + lo
mm = trimesh.Trimesh(v, f[:, ::-1], process=False); mm = max(mm.split(only_watertight=False), key=lambda p: len(p.faces))
mm.export(outf); np.save(outf + '.field.npy', f2)
