#!/usr/bin/env python3
"""動画のコマ（im/*.jpg）と COLMAP の結果（sp/N）から、机を y=0・上を +y・メートルにそろえた poses.npz を作る。
  python3 video_poses.py <sp/N> <im> <poses.npz> <縮尺：基準の長さ m> <基準の 2 点を写したコマ> x1 y1 x2 y2   （2 点は机とほぼ同じ高さの物の端）"""
import sys, numpy as np, pycolmap
r = pycolmap.Reconstruction(sys.argv[1]); L = float(sys.argv[4]); ref = sys.argv[5]; q = np.array(list(map(float, sys.argv[6:10]))).reshape(2, 2)
P = np.array([p.xyz for p in r.points3D.values() if p.track.length() >= 4 and p.error < 1.2]); cam = list(r.cameras.values())[0]; f, cx, cy, k = cam.params
ims = sorted(r.images.values(), key=lambda i: i.name); T = [i.cam_from_world() for i in ims]; R = [t.rotation.matrix().T for t in T]; C = [-a @ t.translation for a, t in zip(R, T)]
rng = np.random.default_rng(0); best = (0, None); sc = np.median(np.linalg.norm(P - np.median(P, 0), axis=1))
for _ in range(3000):
    a, b, c = P[rng.choice(len(P), 3, False)]; n = np.cross(b - a, c - a); l = np.linalg.norm(n)
    if l < 1e-9: continue
    n /= l; m = (abs((P - a) @ n) < .012 * sc)
    if m.sum() > best[0]: best = (m.sum(), m)
A = P[best[1]]; o = A.mean(0); n = np.linalg.svd(A - o)[2][2]
if (np.mean(C, 0) - o) @ n < 0: n = -n
# 机は、いちばん点の多い面（厚みのある物の上面のことがある）から下に平行な面があれば、そちら
h = (P - o) @ n; b = np.histogram(h, np.arange(-.6 * sc, .1 * sc, .01 * sc)); low = b[1][:-1][b[0] > .15 * b[0].max()].min() + .015 * sc
i = [x.name for x in ims].index(ref); X = []
for u in q: d = R[i] @ np.array([(u[0] - cx) / f, (u[1] - cy) / f, 1]); X.append(C[i] + d * ((o - C[i]) @ n) / (d @ n))
s = L / np.linalg.norm(X[0] - X[1]); ex = X[1] - X[0]; ex -= ex @ n * n; ex /= np.linalg.norm(ex); M = np.stack([ex, n, np.cross(ex, n)]); c0 = (X[0] + X[1]) / 2 + low * n
np.savez(sys.argv[3], names=[x.name for x in ims], R=np.array([M @ a for a in R]), t=np.array([s * M @ (c - c0) for c in C]), K=[f, f, cx, cy], k=k, P=(P - c0) @ M.T * s)
Z = np.load(sys.argv[3]); print('机の点', best[0], '/', len(P), 'カメラの高さ', np.round(Z['t'][:, 1].min(), 3), np.round(Z['t'][:, 1].max(), 3), '点の高さ 5/50/95%', np.round(np.percentile(Z['P'][:, 1], [5, 50, 95]), 3))
