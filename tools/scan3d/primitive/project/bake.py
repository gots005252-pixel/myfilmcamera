# 部品の模型（speaker_primitives_3d の three.js から書き出した parts.json）に写真を投影してテクスチャを焼く。
# 使い方: SCAN=<Scan> HOUT=<Harness出力> python3 bake.py <box.npyとRz.npyのあるフォルダ> <出力フォルダ>
# 色の決め方：見える写真ごとに（遮り＝zバッファ、輪郭のそば＝背景の混入を除く）標本を集め、
#   明るい順に並べて重みの下側 10〜50% の平均＝拡散色（映り込みは足し算なので明るい側に出る）、上側 75〜95% − 拡散色＝映り込み。
import os, sys, json, ctypes, numpy as np, cv2, xatlas
sys.path.insert(0, '/home/claude/myfilmcamera/tools/scan3d/primitive/reflect')
from c2 import P, K, dist  # 精密姿勢・歪み
BX, OUT = sys.argv[1], sys.argv[2]; os.makedirs(OUT, exist_ok=True)
D = os.environ['SCAN'] + '/'
box = np.load(BX + '/box.npy'); Rz = np.load(BX + '/Rz.npy')
u0, u1, w0, w1, h, yaw = box
c, s = np.cos(yaw), np.sin(yaw); Ry = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]]); RW = Rz @ Ry
MIRROR = os.environ.get('MIRROR', '0') == '1'

def model2world(X):  # mm（x 右・y 上・z 手前、前面＝0）→ 世界 m
    x = X[:, 0] / 1000; x = (u1 - x) if MIRROR else (u0 + x)
    B = np.c_[x, X[:, 1] / 1000, w1 + X[:, 2] / 1000]; return B @ RW.T

parts = json.load(open('parts.json'))
V, F, pid = [], [], []
for k, p in enumerate(parts):
    a = np.array(p['pos'], np.float32).reshape(-1, 3)
    key = np.round(a, 3); u, inv = np.unique(key, axis=0, return_inverse=True)
    f = inv.reshape(-1, 3); ok = (f[:, 0] != f[:, 1]) & (f[:, 1] != f[:, 2]) & (f[:, 0] != f[:, 2])
    F.append(f[ok] + sum(len(v) for v in V)); V.append(u); pid += [k] * int(ok.sum())
V = np.concatenate(V).astype(np.float32); F = np.concatenate(F).astype(np.uint32); pid = np.array(pid)
print('verts', len(V), 'tris', len(F))

TEX = int(os.environ.get('TEX', 2048))
at = xatlas.Atlas(); at.add_mesh(V, F)
po = xatlas.PackOptions(); po.resolution = TEX; po.padding = 4; po.bilinear = True
co = xatlas.ChartOptions(); co.max_iterations = 2
at.generate(co, po)
vm, Fi, UV = at[0]; Vx = V[vm]; tpid = pid  # xatlas は面の順序を保つ
print('atlas', at.width, at.height, 'utilization', at.utilization)
TW, TH = at.width, at.height
# 面の法線（模型座標）
A, B_, C_ = Vx[Fi[:, 0]], Vx[Fi[:, 1]], Vx[Fi[:, 2]]
Nf = np.cross(B_ - A, C_ - A); Nf /= np.linalg.norm(Nf, axis=1, keepdims=True) + 1e-12

# アトラスの各画素 → 面の番号と重心座標 → 3D 点
tid = np.full((TH, TW), -1, np.int32)
uvp = UV[Fi] * [TW, TH]
for i, t in enumerate(uvp):
    cv2.fillConvexPoly(tid, np.round(t * 16).astype(np.int32), int(i), lineType=cv2.LINE_8, shift=4)
ys, xs = np.nonzero(tid >= 0); T = tid[ys, xs]
p = np.c_[xs + .5, ys + .5]; t0, t1, t2 = uvp[T, 0], uvp[T, 1], uvp[T, 2]
den = (t1[:, 0] - t0[:, 0]) * (t2[:, 1] - t0[:, 1]) - (t2[:, 0] - t0[:, 0]) * (t1[:, 1] - t0[:, 1])
b1 = ((p[:, 0] - t0[:, 0]) * (t2[:, 1] - t0[:, 1]) - (t2[:, 0] - t0[:, 0]) * (p[:, 1] - t0[:, 1])) / den
b2 = ((t1[:, 0] - t0[:, 0]) * (p[:, 1] - t0[:, 1]) - (p[:, 0] - t0[:, 0]) * (t1[:, 1] - t0[:, 1])) / den
b0 = 1 - b1 - b2; bc = np.clip(np.c_[b0, b1, b2], 0, 1); bc /= bc.sum(1, keepdims=True)
Xm = (A[T] * bc[:, :1] + B_[T] * bc[:, 1:2] + C_[T] * bc[:, 2:3])
Xw = model2world(Xm); Nm = Nf[T]
Nw = Nm.copy(); Nw[:, 0] *= (-1 if MIRROR else 1); Nw = Nw @ RW.T
print('texels', len(T))

lib = ctypes.CDLL('/home/claude/work/libzbuf.so')
TRIW = model2world(Vx[Fi.reshape(-1)]).reshape(-1, 3, 3)
KS = 24; N = len(T)
Sc = np.zeros((N, KS, 3), np.uint8); Sw = np.zeros((N, KS), np.float32)
IW, IH = 1920, 1080
for k, ph in enumerate(P):
    R, t = ph['R'], ph['t']
    X = (TRIW.reshape(-1, 3) - t) @ R; uv = X @ K.T; z = X[:, 2]
    tri = np.c_[uv[:, :2] / z[:, None], z * 1000].astype(np.float32).reshape(-1, 9)
    dep = np.full((IH, IW), 1e9, np.float32)
    lib.zbuf(tri.ctypes.data_as(ctypes.c_void_p), len(tri), dep.ctypes.data_as(ctypes.c_void_p), IW, IH)
    bg = dep > 1e8
    if bg.all(): continue
    # 背景（輪郭）からの距離と、奥行きの段（6 mm 超）からの距離
    dsil = cv2.distanceTransform((~bg).astype(np.uint8), cv2.DIST_L2, 3)
    dd = np.where(bg, 0, dep); gx = np.abs(cv2.Sobel(dd, cv2.CV_32F, 1, 0, ksize=3)) / 4; gy = np.abs(cv2.Sobel(dd, cv2.CV_32F, 0, 1, ksize=3)) / 4
    step = ((np.maximum(gx, gy) > 6) & ~bg).astype(np.uint8)
    dstep = cv2.distanceTransform(1 - step, cv2.DIST_L2, 3)
    Xc = (Xw - t) @ R; zc = Xc[:, 2]; q = Xc @ K.T; u = q[:, 0] / q[:, 2]; v = q[:, 1] / q[:, 2]
    ui, vi = np.floor(u).astype(int), np.floor(v).astype(int)
    m = (zc > 0.05) & (ui >= 1) & (vi >= 1) & (ui < IW - 2) & (vi < IH - 2)
    idx = np.nonzero(m)[0]; uu, vv = ui[idx], vi[idx]
    zr = zc[idx] * 1000; dz = dep[vv, uu]
    vis = zr <= dz + 1.5 + 0.004 * zr
    vdir = -Xc[idx] / np.linalg.norm(Xc[idx], axis=1, keepdims=True)
    cosv = np.abs(np.sum((Nw[idx] @ R) * vdir, 1))
    ds, dt_ = dsil[vv, uu], dstep[vv, uu]
    wgt = cosv ** 2 * np.clip((ds - 20) / 40, 0, 1) * np.clip((dt_ - 4) / 8, 0, 1) * (300 / zr) ** 2
    ok = vis & (cosv > 0.25) & (wgt > 1e-3)
    idx, wgt = idx[ok], wgt[ok]
    if len(idx) == 0: continue
    im = cv2.undistort(cv2.imread(D + ph['file']), K, dist)
    n_ = len(idx); pad = (-n_) % 4096
    mx = np.r_[u[idx], np.zeros(pad)].astype(np.float32).reshape(-1, 4096) - .5; my = np.r_[v[idx], np.zeros(pad)].astype(np.float32).reshape(-1, 4096) - .5
    col = cv2.remap(im, mx, my, cv2.INTER_LINEAR).reshape(-1, 3)[:n_]
    slot = Sw[idx].argmin(1); rep = wgt > Sw[idx, slot]
    ii, ss = idx[rep], slot[rep]; Sw[ii, ss] = wgt[rep]; Sc[ii, ss] = col[rep]
    if k % 20 == 0: print('view', k, len(idx), flush=True)

np.savez_compressed(OUT + '/samples.npz', Sc=Sc, Sw=Sw, ys=ys, xs=xs, T=T, Nm=Nm.astype(np.float32), Xm=Xm.astype(np.float32))
np.savez(OUT + '/mesh.npz', V=Vx, F=Fi, UV=UV, pid=tpid, TW=TW, TH=TH)
print('done', (Sw > 0).sum(1).mean())
