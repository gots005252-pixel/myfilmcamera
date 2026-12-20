"""貼り付けの破綻の原因切り分け（調査用）。
usage: python3 -I diag_tex.py <Scan_dir> <harness_out> <out_dir>
三角形ごとに：使った写真すべてでの平均色（Lab）、アトラスの色、見え方の角度、形の誤差（箱からの距離）を出し、
「アトラスの色が多数の写真の中央値からどれだけずれるか」を、明るさだけのずれと色・模様のずれに分けて原因ごとに集計する。
"""
import sys, os, json
import numpy as np, cv2
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, rot_of

scan, hout, outd = sys.argv[1:4]
os.makedirs(outd, exist_ok=True)
pos, idx, uv, col, tex = load_glb(os.path.join(hout, 'textured.glb'))
nt = len(idx)
# 位置で頂点をまとめる（切れ端の境で複製されている）
key = np.round(pos * 1e6).astype(np.int64)
_, vid = np.unique(key, axis=0, return_inverse=True); vid = vid.ravel()
F = vid[idx]
P = np.zeros((vid.max() + 1, 3)); P[vid] = pos
# 切れ端の番号＝UV の頂点のつながり
import scipy.sparse as sp, scipy.sparse.csgraph as cg
e = np.r_[idx[:, [0, 1]], idx[:, [1, 2]], idx[:, [2, 0]]]
A = sp.coo_matrix((np.ones(len(e)), (e[:, 0], e[:, 1])), shape=(len(pos),) * 2)
_, vc = cg.connected_components(A, directed=False)
chart = vc[idx[:, 0]]
# 三角形の法線・重心・面積
a, b, c = P[F[:, 0]], P[F[:, 1]], P[F[:, 2]]
n = np.cross(b - a, c - a); area = np.linalg.norm(n, axis=1) / 2; n /= np.linalg.norm(n, axis=1, keepdims=True) + 1e-12
cen = (a + b + c) / 3
if np.mean(np.sum((cen - cen.mean(0)) * n, 1) > 0) < 0.5: n = -n
# アトラスの色（三角形の UV 内の平均）
th, tw = tex.shape[:2]
tex_lab = cv2.cvtColor(tex, cv2.COLOR_BGR2Lab).astype(np.float32)
def tri_mean(img, pts):
    x0, y0 = np.floor(pts.min(0)).astype(int); x1, y1 = np.ceil(pts.max(0)).astype(int) + 1
    x0 = max(x0, 0); y0 = max(y0, 0); x1 = min(x1, img.shape[1]); y1 = min(y1, img.shape[0])
    if x1 - x0 < 1 or y1 - y0 < 1: return None
    m = np.zeros((y1 - y0, x1 - x0), np.uint8); cv2.fillConvexPoly(m, np.round((pts - [x0, y0]) * 4).astype(np.int32), 1, shift=2)
    if m.sum() == 0: return None
    return img[y0:y1, x0:x1][m > 0].mean(0)
atl = np.full((nt, 3), np.nan)
for t in range(nt):
    q = np.c_[uv[idx[t], 0] * tw, uv[idx[t], 1] * th]
    r = tri_mean(tex_lab, q)
    if r is not None: atl[t] = r
# 写真（仕上げに使った 90 枚、同時の調整の姿勢）
K = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
W, H = 960, 540; s = W / K[6]
fx, fy, cx, cy, k1, k2 = K[0] * s, K[1] * s, (K[2] + .5) * s - .5, (K[3] + .5) * s - .5, K[4], K[5]
views = []
for ln in open(os.path.join(hout, 'poses.txt')):
    q = ln.split()
    if q[0] == "K": continue
    views.append((q[0], rot_of([float(x) for x in q[1:10]]), np.array([float(x) for x in q[10:13]])))
nv = len(views)
VL = np.full((nt, nv, 3), np.nan, np.float32); VC = np.zeros((nt, nv), np.float32); VA = np.zeros((nt, nv), np.float32)
for k, (fn, R, tc) in enumerate(views):
    im = cv2.resize(cv2.imread(os.path.join(scan, fn)), (W, H), interpolation=cv2.INTER_AREA)
    lab = cv2.cvtColor(im, cv2.COLOR_BGR2Lab).astype(np.float32)
    pc = (P - tc) @ R; z = pc[:, 2]
    x = pc[:, 0] / np.maximum(z, 1e-6); y = pc[:, 1] / np.maximum(z, 1e-6); r2 = x * x + y * y; d = 1 + k1 * r2 + k2 * r2 * r2
    u = fx * x * d + cx; v = fy * y * d + cy
    UV = np.stack([u, v], 1)
    ok = (z[F] > 0.03).all(1)
    zt = z[F].mean(1)
    idb = np.full((H, W), -1, np.int32)
    for t in np.argsort(-zt):
        if not ok[t]: continue
        cv2.fillConvexPoly(idb, np.round(UV[F[t]] * 4).astype(np.int32), int(t), shift=2)
    cnt = np.bincount(idb[idb >= 0], minlength=nt)
    view = tc - cen; view /= np.linalg.norm(view, axis=1, keepdims=True)
    cs = np.sum(view * n, 1)
    pa = np.abs((UV[F[:, 1], 0] - UV[F[:, 0], 0]) * (UV[F[:, 2], 1] - UV[F[:, 0], 1]) - (UV[F[:, 2], 0] - UV[F[:, 0], 0]) * (UV[F[:, 1], 1] - UV[F[:, 0], 1])) / 2
    inside = ok & (UV[F][:, :, 0].min(1) > 2) & (UV[F][:, :, 1].min(1) > 2) & (UV[F][:, :, 0].max(1) < W - 3) & (UV[F][:, :, 1].max(1) < H - 3)
    vis = inside & (cs > 0.2) & (cnt >= np.maximum(0.6 * pa, 1))
    sums = np.zeros((nt, 3))
    m = idb >= 0
    for ch in range(3): sums[:, ch] = np.bincount(idb[m], weights=lab[..., ch][m], minlength=nt)
    mc = sums / np.maximum(cnt, 1)[:, None]
    VL[vis, k] = mc[vis]; VC[vis, k] = cs[vis]; VA[vis, k] = pa[vis]
    print('view', k, fn, 'vis', vis.sum(), flush=True)
np.savez_compressed(os.path.join(outd, 'diag.npz'), VL=VL, VC=VC, VA=VA, atl=atl, chart=chart, cen=cen, n=n, area=area, F=F, P=P)
print('saved')
