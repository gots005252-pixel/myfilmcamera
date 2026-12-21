"""プリミティブ当てはめの前段（箱の向き→箱の寸法→前面・背面の正射画像）。
使い方：SCAN=<Scan_dir> python3 run_steps.py   （この後 feat.py / ba.py を import して使う）
出力：Rz.npy（箱の向き）、box.npy（u0,u1,w0,w1,h,yaw）、rect/（前面 w1）、rectb/（背面 w0）
"""
import os
import numpy as np, cv2
from scipy.optimize import minimize

D = os.environ.get('SCAN', 'data/Scan_20261220_231930') + '/'

# 1. 点群（points.ply）の水平な法線から箱の向き（ヨー）を求める
raw = open(D + 'points.ply', 'rb').read(); i = raw.index(b'end_header\n') + 11
dt = np.dtype([('x', '<f4'), ('y', '<f4'), ('z', '<f4'), ('nx', '<f4'), ('ny', '<f4'), ('nz', '<f4'),
               ('r', 'u1'), ('g', 'u1'), ('b', 'u1'), ('q', '<f4')])
a = np.frombuffer(raw[i:], dt); P = np.c_[a['x'], a['y'], a['z']]; N = np.c_[a['nx'], a['ny'], a['nz']]
m = P[:, 1] > 0.004; P, N = P[m], N[m]
hz = np.abs(N[:, 1]) < 0.3
ang = np.arctan2(N[hz, 2], N[hz, 0])
h, e = np.histogram(ang % (np.pi / 2), 90); th = e[h.argmax()] + np.pi / 4 / 90
z4 = np.exp(4j * ang); sel = np.abs(np.angle(z4 * np.exp(-4j * th))) < 0.3
yaw = np.angle(z4[sel].mean()) / 4
c, s = np.cos(yaw), np.sin(yaw); Rz = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]]); np.save('Rz.npy', Rz)
Q = P @ Rz; Nq = N @ Rz
def face(ax, sign): return np.median(Q[Nq[:, ax] * sign > 0.8, ax])
b0 = np.array([face(0, -1), face(0, 1), face(2, -1), face(2, 1), face(1, 1), 0.0])  # u0,u1,w0,w1,h,yaw

# 2. 写真の輪郭エッジ（Canny の距離変換）との一致で箱を最適化。偶数番で当てはめ、奇数番で検証
from common import score  # noqa: E402（Rz.npy を読むので 1 の後）
ev = list(range(0, 146, 2)); od = list(range(1, 146, 2))
res = minimize(lambda b: score(b, ev)[0], b0, method='Nelder-Mead', options={'xatol': 2e-4, 'fatol': 1e-3, 'maxiter': 600})
box = res.x; np.save('box.npy', box)
print('box mm', ((box[1] - box[0]) * 1000).round(1), ((box[3] - box[2]) * 1000).round(1), (box[4] * 1000).round(1))
print('train', score(box, ev), 'test', score(box, od))

# 3. 前面(w1)・背面(w0)を、正面寄り（cos>0.75）の写真から 0.25 mm/px の正射画像に
from common import faces, face_frame, rectify, photos, pose  # noqa: E402
C, F = faces(box)
for face_name, outdir in (('w1', 'rect'), ('w0', 'rectb')):
    os.makedirs(outdir, exist_ok=True); idx = F[face_name]; o, ea, eb, n = face_frame(C, idx)
    for k in range(len(photos)):
        v = pose(photos[k])[1] - C[idx].mean(0)
        if (v @ n) / np.linalg.norm(v) > 0.75:
            cv2.imwrite(f'{outdir}/{k:04d}.png', rectify(k, C, idx)[0])
