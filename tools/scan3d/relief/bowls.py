"""ホーンの左右の壁＝向き合ったお椀（楕円体の一部、左右は鏡写し）を、斜め・側面を含む多数の写真での一致で決める（試作）。
z = zc − c·sqrt(1 − ((r−xc)/a)² − ((y−yc)/b)²)、r＝軸からの距離。c>0 でお椀の内側（へこみ）、c<0 で膨らみ（写真で決まる）。
判定：模型の上の点を各写真に投影（向きが裏・他の壁に遮られる写真は除く）し、細かい帯域の局所 ZNCC（窓 3 mm）の組の平均。
使い方: python3 -I bowls.py <Scan_dir> <Harness 出力> <平面番号> [--views=24] [--render]
前提: part.py（part<pi>.npz）。出力: mrf<pi>.npy の壁を置き換え、bowls<pi>.png（斜めの写真と模型の見え方の比較）"""
import sys, numpy as np, cv2
from scipy.optimize import least_squares, minimize
S, O, pi = sys.argv[1], sys.argv[2], int(sys.argv[3])
NV = int(next((a.split('=')[1] for a in sys.argv if a.startswith('--views=')), 24))
P = np.load(f'{O}/part{pi}.npz'); mm = float(P['mm']); bx0, by0, bx1, by1 = P['box']; AX = float(P['ax'])
walls, outer, mouth, h = P['walls'], P['outer'], P['mouth'], P['h']
g = [float(x) for x in open(f'{O}/geo{pi}.txt').read().split()]
o, e1, e2, n = np.array(g[0:3]), np.array(g[3:6]), np.array(g[6:9]), np.array(g[9:12])
fx, fy, cx, cy, k1, k2, W0 = [float(x) for x in open(f'{O}/intr.txt').read().split()]
base = np.load(f'{O}/mrfbase{pi}.npy')  # 板の傾き（mm 単位の高さ＝面からの高さ − 傾き）
# 0.5 mm の格子（範囲の座標、mm）
st = 2; hs = h[::st, ::st]; ws = walls[::st, ::st]; os_ = outer[::st, ::st]; ms = mouth[::st, ::st]; GH, GW = hs.shape
gy, gx = np.mgrid[0:GH, 0:GW] * st
Xmm = (gx + bx0 + 0.5) * mm; Ymm = (gy + by0 + 0.5) * mm; Rr = np.abs(gx - AX) * mm; Yc = Ymm
def model(th):
    xc, yc, a, b, zc, c = th
    q = 1 - ((Rr - xc) / a) ** 2 - ((Yc - yc) / b) ** 2
    return zc - c * np.sqrt(np.clip(q, 0, None))
def to3d(z):  # 高さ（板＝0、mm）→ 世界座標 [m]。mrf は面の高さから板の傾きを引いたもの
    zp = z + Xmm * base[0] + Ymm * base[1] + base[2]
    return o + (Xmm / 1000)[..., None] * e1 + (Ymm / 1000)[..., None] * e2 + (zp / 1000)[..., None] * n
# 写真：範囲の中心から見て、正面〜 75° まで、方位を均等に
poses = []
for line in open(f'{O}/poses.txt'):
    p = line.split()
    if len(p) == 13: poses.append((p[0], np.array(p[1:10], float).reshape(3, 3), np.array(p[10:13], float)))
C0 = to3d(np.zeros_like(hs))[GH // 2, GW // 2]
cand = []
for f, R, t in poses:
    v = t - C0; d = np.linalg.norm(v); tilt = np.degrees(np.arccos(n @ v / d)); az = np.arctan2(e2 @ v, e1 @ v)
    if tilt < 75: cand.append((tilt, az, f, R, t))
cand.sort(key=lambda q: q[0]); pick = cand[:4]  # 正面寄り 4 枚＋方位ごと
for k in range(NV - 4):
    a0 = -np.pi + 2 * np.pi * k / (NV - 4)
    rest = [q for q in cand if q not in pick and q[0] > 20]
    if rest: pick.append(min(rest, key=lambda q: abs(np.angle(np.exp(1j * (q[1] - a0)))) + q[0] / 400))
ims = []
for tilt, az, f, R, t in pick:
    im = cv2.imread(f'{S}/{f}', cv2.IMREAD_GRAYSCALE); s = im.shape[1] / W0
    K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
    u = cv2.undistort(im, K, np.array([k1, k2, 0, 0])).astype(np.float32)
    ims.append((u - cv2.GaussianBlur(u, (0, 0), 2.5), K, R, t, f, tilt, u))
print('views', len(ims), 'tilt', ' '.join('%.0f' % q[5] for q in ims))
WIN = int(3 / (mm * st)) | 1
def score(z, mask, retmap=False):
    X = to3d(z); nrm = np.cross(np.gradient(X, axis=1), np.gradient(X, axis=0)); nrm /= np.linalg.norm(nrm, axis=-1, keepdims=True) + 1e-12
    if (nrm @ n).mean() < 0: nrm = -nrm
    smp = []
    for hp, K, R, t, f, tilt, _ in ims:
        Xc = (X - t) @ R; mx = (K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]).astype(np.float32); my = (K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]).astype(np.float32)
        vdir = t - X; vdir /= np.linalg.norm(vdir, axis=-1, keepdims=True)
        vis = ((nrm * vdir).sum(-1) > 0.15) & (mx > 2) & (my > 2) & (mx < hp.shape[1] - 3) & (my < hp.shape[0] - 3)
        # 遮り：点から写真へ 1〜25 mm 進んだ所が模型の高さより下なら遮られている（高さの地図で行進）
        for dd in (1, 2, 4, 7, 11, 16, 25):
            Y = X + vdir * dd / 1000; d_ = Y - o
            uu = (d_ @ e1) * 1000 / mm / st - bx0 / st - 0.5; vv = (d_ @ e2) * 1000 / mm / st - by0 / st - 0.5; hh = (d_ @ n) * 1000
            zz = cv2.remap(z.astype(np.float32), uu.astype(np.float32), vv.astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
            zz = zz + (uu * st + bx0 + .5) * mm * base[0] + (vv * st + by0 + .5) * mm * base[1] + base[2]
            vis &= ~((hh < zz - 0.3) & (uu > 0) & (vv > 0) & (uu < GW - 1) & (vv < GH - 1))
        smp.append((cv2.remap(hp, mx, my, cv2.INTER_LINEAR), vis & mask))
    bf = lambda a: cv2.boxFilter(a.astype(np.float32), -1, (WIN, WIN), normalize=False)
    tot, cnt = np.zeros(z.shape, np.float32), np.zeros(z.shape, np.float32)
    for i in range(len(smp)):
        for j in range(i + 1, len(smp)):
            m = (smp[i][1] & smp[j][1]).astype(np.float32); x = smp[i][0] * m; y = smp[j][0] * m
            c = bf(m); sx, sy = bf(x), bf(y); vx = bf(x * x) - sx * sx / np.maximum(c, 1); vy = bf(y * y) - sy * sy / np.maximum(c, 1)
            zn = (bf(x * y) - sx * sy / np.maximum(c, 1)) / np.sqrt(np.maximum(vx * vy, 1e-6))
            ok = (c >= WIN * WIN * 0.6) & (vx > c * 1) & (vy > c * 1) & (m > 0)
            tot += np.where(ok, zn, 0); cnt += ok
    mp = np.where(cnt > 0, tot / np.maximum(cnt, 1), np.nan)
    v = np.nanmean(mp[mask]) if np.isfinite(mp[mask]).any() else -1
    cov = np.isfinite(mp[mask]).mean()
    return (v, cov, mp) if retmap else v * min(1, cov / 0.6)
# 1) 照合の高さへの当てはめ（初期値、soft L1）。壁の縁 1 mm は除く
core = cv2.erode(ws.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool) & (gx < AX)
core = core | (cv2.erode(ws.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool) & (gx > AX))
best0 = None
for sgn in (1, -1):  # お椀の内側／膨らみの両方から
    th0 = [8, float(np.median(Yc[core])), 18, 22, 10, 12 * sgn]
    r = least_squares(lambda th: (model(th) - hs)[core], th0, loss='soft_l1', f_scale=1.0,
                      bounds=([0, Yc.min(), 4, 4, -30, -60], [30, Yc.max(), 80, 80, 40, 60]))
    if best0 is None or r.cost < best0.cost: best0 = r
th_fit = best0.x
print('fit to matched heights: xc %.1f yc %.1f a %.1f b %.1f zc %.1f c %.1f  median|e| %.2f mm' % (*th_fit, np.median(np.abs(best0.fun))))
# 2) 写真の一致で詰める（Nelder–Mead、お椀／膨らみの両方から）
wm = ws.copy()
base_scores = {}
for nm, z in (('matched (mrf raw)', hs), ('part.py poly', np.nan_to_num(np.load(f'{O}/mrf{pi}.npy')[by0:by1, bx0:bx1][::st, ::st])), ('ellipsoid fit to matched', model(th_fit))):
    v, cov, _ = score(np.where(wm, z, hs), wm, True); base_scores[nm] = v; print('photo consistency %-26s %.4f (coverage %.0f%%)' % (nm, v, cov * 100))
obj = lambda th: -score(np.where(wm, model(th), hs), wm)
best = None
for start in (th_fit, np.r_[th_fit[:5], -th_fit[5]]):
    r = minimize(obj, start, method='Nelder-Mead', options=dict(maxfev=400, xatol=0.1, fatol=1e-4, initial_simplex=np.array(start) + np.diag([2, 2, 4, 4, 2, 4]) * np.r_[0, np.ones(6)][:, None][1:].T.repeat(1, 0) if False else None))
    if best is None or r.fun < best.fun: best = r
th = best.x; zb = model(th); v, cov, mp = score(np.where(wm, zb, hs), wm, True)
print('optimized: xc %.1f yc %.1f a %.1f b %.1f zc %.1f c %.1f (%s)  photo consistency %.4f (coverage %.0f%%)' % (*th, 'bowl interior' if th[5] > 0 else 'dome', v, cov * 100))
np.save(f'{O}/bowls{pi}_theta.npy', th)
# 置き換え：壁だけ、0.25 mm に戻して
full = cv2.resize(zb.astype(np.float32), (walls.shape[1], walls.shape[0]), interpolation=cv2.INTER_LINEAR)
raw = np.load(f'{O}/mrf{pi}.npy'); new = raw.copy(); sub = new[by0:by1, bx0:bx1]
wgt = cv2.GaussianBlur(walls.astype(np.float32), (0, 0), 0.5 / mm); sub[:] = wgt * full + (1 - wgt) * sub
if '--keep' not in sys.argv: np.save(f'{O}/mrf{pi}.npy', new)
# 3) 斜めの写真と模型の見え方：正射画像を模型の上に貼り、同じ写真の視点で描いて並べる
if '--render' in sys.argv:
    tex = cv2.imread(f'{O}/ortho{pi}.png')[by0:by1, bx0:bx1][::st, ::st]
    zr = np.where(os_, np.where(wm, zb, hs), hs)
    X = to3d(zr); tiles = []
    for hp, K, R, t, f, tilt, u in sorted(ims, key=lambda q: -q[5])[:4]:
        Xc = (X - t) @ R; mx = K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]; my = K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]
        x0, y0, x1, y1 = int(mx.min()), int(my.min()), int(mx.max()) + 1, int(my.max()) + 1
        ph = cv2.cvtColor(np.clip(u[max(0, y0):y1, max(0, x0):x1], 0, 255).astype(np.uint8), cv2.COLOR_GRAY2BGR)
        rd = np.zeros_like(ph); zb_ = np.full(ph.shape[:2], 1e9)
        order = np.argsort(-Xc[..., 2].ravel())  # 遠い順に塗る（簡易の z バッファ）
        px = (mx.ravel() - max(0, x0)).astype(int); py = (my.ravel() - max(0, y0)).astype(int); col = tex.reshape(-1, 3)
        okk = (px >= 0) & (py >= 0) & (px < ph.shape[1]) & (py < ph.shape[0])
        for k_ in order[okk[order]]:
            cv2.circle(rd, (px[k_], py[k_]), max(1, int(st * mm / 1000 * K[0, 0] / Xc.ravel()[2::3][k_] if False else 2)), col[k_].tolist(), -1)
        sz = (240, int(240 * ph.shape[0] / max(1, ph.shape[1])))
        t_ = np.hstack([cv2.resize(ph, sz), cv2.resize(rd, sz)]); cv2.putText(t_, '%s tilt %.0f: photo | model' % (f[-8:-4], tilt), (3, 14), 0, 0.45, (0, 0, 255), 1)
        tiles.append(cv2.resize(t_, (480, 240)))
    cv2.imwrite(f'{O}/bowls{pi}.png', np.vstack(tiles))
