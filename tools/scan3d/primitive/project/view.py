# 確認用：焼いたテクスチャを写真の視点で点描し、写真と横に並べる。python3 view.py out <tex.jpg> <写真番号...>
import os, sys, ctypes, numpy as np, cv2
sys.path.insert(0, '/home/claude/myfilmcamera/tools/scan3d/primitive/reflect'); sys.path.insert(0, '/home/claude/work')
from c2 import P, K, dist
O = sys.argv[1] + '/'; tx = cv2.imread(O + sys.argv[2])
d = np.load(O + 'samples.npz'); ys, xs, Xm = d['ys'], d['xs'], d['Xm']
M = np.load(O + 'mesh.npz')
box = np.load('/home/claude/pw/box.npy'); Rz = np.load('/home/claude/pw/Rz.npy')
u0, u1, w0, w1, h, yaw = box; c, s = np.cos(yaw), np.sin(yaw); RW = Rz @ np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
MIR = os.environ.get('MIRROR', '0') == '1'
def m2w(X):
    x = X[:, 0] / 1000; x = (u1 - x) if MIR else (u0 + x); return np.c_[x, X[:, 1] / 1000, w1 + X[:, 2] / 1000] @ RW.T
Xw = m2w(Xm); col = tx[ys, xs]
TRI = m2w(M['V'][M['F'].reshape(-1)]).reshape(-1, 3)
lib = ctypes.CDLL('/home/claude/work/libzbuf.so'); D = os.environ['SCAN'] + '/'
rows = []
for k in map(int, sys.argv[3:]):
    ph = P[k]; R, t = ph['R'], ph['t']
    X = (TRI - t) @ R; uv = X @ K.T; tri = np.c_[uv[:, :2] / X[:, 2:3], X[:, 2] * 1000].astype(np.float32).reshape(-1, 9)
    dep = np.full((1080, 1920), 1e9, np.float32); lib.zbuf(tri.ctypes.data_as(ctypes.c_void_p), len(tri), dep.ctypes.data_as(ctypes.c_void_p), 1920, 1080)
    Xc = (Xw - t) @ R; q = Xc @ K.T; u = (q[:, 0] / q[:, 2]).astype(int); v = (q[:, 1] / q[:, 2]).astype(int)
    m = (Xc[:, 2] > 0) & (u >= 0) & (v >= 0) & (u < 1920) & (v < 1080); u, v, z, cc = u[m], v[m], Xc[m, 2] * 1000, col[m]
    ok = z <= dep[v, u] + 1.0
    img = np.zeros((1080, 1920, 3), np.uint8); img[v[ok], u[ok]] = cc[ok]
    img = cv2.morphologyEx(img, cv2.MORPH_CLOSE, np.ones((3, 3), np.uint8))
    ph_ = cv2.undistort(cv2.imread(D + ph['file']), K, dist)
    bb = np.argwhere(dep < 1e8); (y0, x0), (y1, x1) = bb.min(0), bb.max(0); y0, x0 = max(y0 - 30, 0), max(x0 - 30, 0)
    a, b = ph_[y0:y1 + 30, x0:x1 + 30], img[y0:y1 + 30, x0:x1 + 30]
    hh = 500; sc = hh / a.shape[0]; rows.append(cv2.resize(np.hstack([a, b]), None, fx=sc, fy=sc, interpolation=cv2.INTER_AREA))
    print(k, ph['file'])
W = max(r.shape[1] for r in rows); out = np.vstack([cv2.copyMakeBorder(r, 0, 0, 0, W - r.shape[1], cv2.BORDER_CONSTANT) for r in rows])
cv2.imwrite(O + 'cmp.jpg', out)
