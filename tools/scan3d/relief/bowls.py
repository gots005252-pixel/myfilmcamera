"""ホーンの左右の壁＝向き合ったお椀（左右は鏡写し）と、その上下の台形を、斜め・側面を含む多数の写真での一致で決める（試作）。
お椀（実物の確認、利用者 2026-12-21）：外側（枠の左右の縁）が板に垂直な平らな D 字形の面で、そこから中央の口へ曲面で下がる＝
中心を外側の面に置いた楕円体の半分 z = z0 + c·sqrt(1 − ((xo−r)/a)² − ((y−yc)/b)²)（r ≤ xo、r＝軸からの距離、c>0 で板より手前）。
口の上下の台形（ホーンとお椀に挟まれた部分）は平らな斜面＝上下それぞれ平面を照合の高さに Huber で当てる。
お椀は滑面（実物、利用者 2026-12-21）：写真の模様は艶の映り込み（見る向きで動く）で、表面の模様ではない。
判定：斜めの写真での模型の輪郭（奥行きの段）と写真のエッジの距離だけ。模様の一致（局所 ZNCC）は映り込みどうしを合わせてしまうので
--zncc のときだけ加える（旧方式）。テクスチャ：壁は各写真の明るさの下位 25%（映り込みを外した地の色）を 4 mm でならした一様な色。
使い方: python3 -I bowls.py <Scan_dir> <Harness 出力> <平面番号> [--views=24] [--theta=xo,yc,a,b,z0,c] [--keep] [--render] [--zncc]
前提: part.py（part<pi>.npz）。出力: mrf<pi>.npy の壁を置き換え、tex<pi>.png（正射画像の壁を滑面の色に）、bowls<pi>.png（斜めの写真と模型の見え方の比較）"""
import sys, numpy as np, cv2
from scipy.optimize import least_squares, minimize
S, O, pi = sys.argv[1], sys.argv[2], int(sys.argv[3])
NV = int(next((a.split('=')[1] for a in sys.argv if a.startswith('--views=')), 24))
P = np.load(f'{O}/part{pi}.npz'); mm = float(P['mm']); bx0, by0, bx1, by1 = P['box']; AX = float(P['ax'])
walls, outer, mouth, h = P['walls'], P['outer'], P['mouth'], P['h']
# 口（奥の暗い溝）の上下の端：正面の画像の中央 4 mm の列の明るさが、外形の中の明るい所（90 パーセンタイル）の 0.3 倍未満で続く行。
# part.py の口は上下の台形（平らな斜面、映り込みで明るい）に食い込むので、そこを台形として壁に戻す
_g = cv2.cvtColor(cv2.imread(f'{O}/ortho{pi}.png'), cv2.COLOR_BGR2GRAY)[by0:by1, bx0:bx1].astype(np.float32)
_a = int(round(AX)); _w = int(2 / mm); prof = np.median(_g[:, max(0, _a - _w):_a + _w + 1], 1)
_ro = np.nonzero(outer.any(1))[0]; thr = 0.3 * np.percentile(prof[_ro], 90); _rm = np.nonzero(mouth.any(1))[0]
yc_m = int(np.median(_rm)); dark = prof < thr; y_t = yc_m; y_b = yc_m
while y_t > 0 and dark[y_t - 1]: y_t -= 1
while y_b < len(dark) - 1 and dark[y_b + 1]: y_b += 1
cut = mouth & ((np.arange(mouth.shape[0]) < y_t) | (np.arange(mouth.shape[0]) > y_b))[:, None]
print('mouth rows %d..%d -> %d..%d (dark < %.0f), %.1f cm2 returned to the trapezoids' % (_rm.min(), _rm.max(), y_t, y_b, thr, cut.sum() * mm * mm / 100))
mouth = mouth & ~cut; walls = outer & ~cv2.dilate(mouth.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool)
g = [float(x) for x in open(f'{O}/geo{pi}.txt').read().split()]
o, e1, e2, n = np.array(g[0:3]), np.array(g[3:6]), np.array(g[6:9]), np.array(g[9:12])
fx, fy, cx, cy, k1, k2, W0 = [float(x) for x in open(f'{O}/intr.txt').read().split()]
base = np.load(f'{O}/mrfbase{pi}.npy')  # 板の傾き（mm 単位の高さ＝面からの高さ − 傾き）
# 0.5 mm の格子（範囲の座標、mm）
st = 2; hs = h[::st, ::st]; ws = walls[::st, ::st]; os_ = outer[::st, ::st]; ms = mouth[::st, ::st]; GH, GW = hs.shape
gy, gx = np.mgrid[0:GH, 0:GW] * st
Xmm = (gx + bx0 + 0.5) * mm; Ymm = (gy + by0 + 0.5) * mm; Rr = np.abs(gx - AX) * mm; Yc = Ymm
def inside(th):  # お椀の中（楕円の中で、外側の平らな面より内）
    xo, yc, a, b = th[:4]
    return (1 - ((xo - Rr) / a) ** 2 - ((Yc - yc) / b) ** 2 > 0) & (Rr <= xo)
def model(th):
    xo, yc, a, b, z0, c = th
    q = 1 - ((xo - Rr) / a) ** 2 - ((Yc - yc) / b) ** 2
    return np.where(Rr <= xo, z0 + c * np.sqrt(np.clip(q, 0, None)), 0)
comb = lambda th: np.where(ws & inside(th), model(th), hs)  # お椀の外（台形・口）は照合の高さのまま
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
ims, COL = [], {}
for tilt, az, f, R, t in pick:
    im = cv2.imread(f'{S}/{f}', cv2.IMREAD_GRAYSCALE); s = im.shape[1] / W0
    K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
    u = cv2.undistort(im, K, np.array([k1, k2, 0, 0])).astype(np.float32)
    COL[f] = cv2.undistort(cv2.imread(f'{S}/{f}'), K, np.array([k1, k2, 0, 0]))
    ims.append((u - cv2.GaussianBlur(u, (0, 0), 2.5), K, R, t, f, tilt, u))
print('views', len(ims), 'tilt', ' '.join('%.0f' % q[5] for q in ims))
WIN = int(3 / (mm * st)) | 1
def normals(X):
    nrm = np.cross(np.gradient(X, axis=1), np.gradient(X, axis=0)); nrm /= np.linalg.norm(nrm, axis=-1, keepdims=True) + 1e-12
    return -nrm if (nrm @ n).mean() < 0 else nrm
def project(z):  # 各写真への投影と見えるか（裏向き・はみ出し・遮りを除く）
    X = to3d(z); nrm = normals(X)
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
        yield hp, f, mx, my, vis
def score(z, mask, retmap=False):
    smp = [(cv2.remap(hp, mx, my, cv2.INTER_LINEAR), vis & mask) for hp, f, mx, my, vis in project(z)]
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
# 輪郭の物差し：斜めの写真（35° 超）で、模型の奥行きの段（2 mm 超）が写真の Canny のエッジからどれだけ離れているか [mm]
views = [q for q in ims if q[5] > 35]
def depth_render(z, K, R, t, shape, ofs):
    X = to3d(z); Xc = (X - t) @ R; mx = K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2] - ofs[0]; my = K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2] - ofs[1]
    D = np.full(shape, np.inf, np.float32); H, W = z.shape; dz = Xc[..., 2]
    idx = np.argsort(-dz[:-1, :-1].ravel())
    for k in idx:
        i, j = divmod(k, W - 1)
        p = np.array([[mx[i, j], my[i, j]], [mx[i, j+1], my[i, j+1]], [mx[i+1, j+1], my[i+1, j+1]], [mx[i+1, j], my[i+1, j]]], np.int32)
        cv2.fillConvexPoly(D, p, float(dz[i, j]))
    return D
def depth_label(m, z, K, R, t, shape, ofs):
    X = to3d(z); Xc = (X - t) @ R; mx = K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2] - ofs[0]; my = K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2] - ofs[1]
    out = np.zeros(shape, np.uint8); H, W = z.shape
    for i, j in zip(*np.nonzero(m[:-1, :-1])):
        p = np.array([[mx[i, j], my[i, j]], [mx[i, j+1], my[i, j+1]], [mx[i+1, j+1], my[i+1, j+1]], [mx[i+1, j], my[i+1, j]]], np.int32); cv2.fillConvexPoly(out, p, 1)
    return out.astype(bool)
def chamfer(z, show=False):
    ds, rows = [], []
    for hp, K, R, t, f, tilt, u in views:
        X = to3d(hs); Xc = (X - t) @ R; mx = K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]; my = K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]
        x0, y0, x1, y1 = max(0, int(mx.min())), max(0, int(my.min())), int(mx.max()), int(my.max())
        ph = np.clip(u[y0:y1, x0:x1], 0, 255).astype(np.uint8)
        ce = cv2.Canny(cv2.GaussianBlur(cv2.createCLAHE(3, (4, 4)).apply(ph), (0, 0), 1.5), 20, 50)
        dt = cv2.distanceTransform((ce == 0).astype(np.uint8), cv2.DIST_L2, 3)
        D = depth_render(z, K, R, t, ph.shape, (x0, y0))
        Dm = np.where(np.isfinite(D), D, 0).astype(np.float32)
        jump = np.maximum(cv2.dilate(Dm, np.ones((3, 3))) - cv2.erode(Dm, np.ones((3, 3))), 0) > 0.002  # 2 mm を超える奥行きの段＝輪郭
        om = depth_label(os_, z, K, R, t, ph.shape, (x0, y0))
        jump &= cv2.dilate(om.astype(np.uint8), np.ones((5, 5), np.uint8)) > 0  # ホーンの外形の内と縁だけ
        if jump.sum() < 20: continue
        ds.append(np.median(dt[jump]) * 1000 * np.median(Dm[jump]) / K[0, 0])  # 画素 → mm（奥行きで換算）
        if show: v = cv2.cvtColor(ph, cv2.COLOR_GRAY2BGR); v[ce > 0] = (0, 255, 0); v[jump] = (0, 0, 255); rows.append(cv2.resize(v, (220, 220)))
    return np.mean(ds), rows
# 1) 照合の高さへの当てはめ（初期値、soft L1）。外側の面 xo は外形の縁（左右の 98 パーセンタイル）の近く、c>0（板より手前）
core = cv2.erode(ws.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool)
xo0 = float(np.percentile(Rr[ws], 98)); rm0 = float(np.median(Rr[ms & (Rr > 0)])) if (ms & (Rr > 0)).any() else 4
th0 = [xo0, float(np.median(Yc[core])), xo0 - rm0, 28, 1, 10]
LB, UB = np.array([xo0 - 4, Yc.min(), 3, 5, -10, 0.5]), np.array([xo0 + 4, Yc.max(), 60, 80, 10, 40])
r = least_squares(lambda th: (model(th) - hs)[core], th0, loss='soft_l1', f_scale=1.0, bounds=(LB, UB))
th_fit = r.x; print('fit to matched heights:', np.round(th_fit, 1), 'median|e| %.2f mm' % np.median(np.abs(r.fun)))
# 2) 輪郭（÷0.7 mm）と模様の一致（÷0.08）を合わせた点で詰める（Nelder–Mead）。--theta=xc,yc,a,b,zc,c で省略
def obj(th):
    if not (LB <= th).all() or not (th <= UB).all(): return 9  # 外側の面は外形の縁 ±4 mm、c>0 など（初期値の当てはめと同じ範囲）
    z = comb(th); c_ = chamfer(z)[0] / 0.7
    return c_ - score(z, ws) / 0.08 if '--zncc' in sys.argv else c_
TH = next((a.split('=')[1] for a in sys.argv if a.startswith('--theta=')), None)
if TH: th = np.array([float(x) for x in TH.split(',')])
else:
    st0 = np.array(th_fit)
    r = minimize(obj, st0, method='Nelder-Mead', options=dict(maxfev=120, xatol=0.2, fatol=2e-3, initial_simplex=np.vstack([st0] + [st0 + np.eye(6)[i] * d for i, d in enumerate((3, 3, 3, 5, 2, 3))])))
    th = r.x
for nm, z in (('matched (mrf raw)', hs), ('half ellipsoid', comb(th))):
    print('%-18s outline %.2f mm  photo consistency %.4f' % (nm, chamfer(z)[0], score(z, ws)))
print('theta xo %.1f yc %.1f a %.1f b %.1f z0 %.1f c %.1f' % tuple(th))
# ここから書き出し・テクスチャ・描画は 0.25 mm の格子で（0.5 mm ではお椀のほぼ垂直な縁が段々になる）
st = 1; hs, ws, os_, ms = h, walls, outer, mouth; GH, GW = hs.shape
gy, gx = np.mgrid[0:GH, 0:GW]; Xmm = (gx + bx0 + 0.5) * mm; Ymm = (gy + by0 + 0.5) * mm; Rr = np.abs(gx - AX) * mm; Yc = Ymm
zb = model(th); wm = ws; insd = inside(th)
# 口の中も滑面（無地・暗く照合が効かない）：照合の高さに平面を Huber の IRLS で当てる（横縞の除去）
mc = cv2.erode(ms.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool)
Am = np.stack([Xmm[mc], Ymm[mc], np.ones(mc.sum())], 1); zm_ = hs[mc]; w_ = np.ones(len(zm_))
for _ in range(15):
    cf = np.linalg.lstsq(Am * w_[:, None] ** .5, zm_ * w_ ** .5, rcond=None)[0]; e_ = zm_ - Am @ cf; s_ = 1.4826 * np.median(np.abs(e_)) + 1e-6
    w_ = np.minimum(1, 1.345 * s_ / np.maximum(np.abs(e_), 1e-9))
zmouth = cf[0] * Xmm + cf[1] * Ymm + cf[2]
print('mouth plane: slope x %.3f y %.3f, centre %.2f mm, residual median %.2f mm' % (cf[0], cf[1], np.median(zmouth[ms]), np.median(np.abs(e_))))
np.save(f'{O}/bowls{pi}_theta.npy', th)
# 置き換え：壁だけ、0.25 mm に戻して
up = lambda a: cv2.resize(a.astype(np.float32), (walls.shape[1], walls.shape[0]), interpolation=cv2.INTER_LINEAR)
full, mfz = up(zb), up(zmouth)
raw = np.load(f'{O}/mrf{pi}.npy'); new = raw.copy(); sub = new[by0:by1, bx0:bx1]
wgm = cv2.GaussianBlur(mouth.astype(np.float32), (0, 0), 0.5 / mm); sub[:] = wgm * mfz + (1 - wgm) * sub
# お椀：楕円体の半分の中だけ置き換え（外側の平らな面＝外形の縁の段は 0.5 mm でなじませる）
wsm = (cv2.GaussianBlur(walls.astype(np.float32), (0, 0), 1 / mm) > 0.5).astype(np.float32)
wgt = cv2.GaussianBlur(wsm * insd, (0, 0), 0.5 / mm); sub[:] = wgt * full + (1 - wgt) * sub
# 口の上下の台形（ホーンとお椀に挟まれた部分）：平らな斜面。上下それぞれ照合の高さに平面（Huber の IRLS）
mdil = cv2.dilate(mouth.astype(np.uint8), np.ones((3, 3), np.uint8)) > 0
trap = (wsm > 0) & ~insd & ~mdil & (Rr < th[0]); ymid = float(np.median(Yc[ms])) if ms.any() else th[1]
def plane(m):
    A = np.stack([Xmm[m], Ymm[m], np.ones(m.sum())], 1); zz = hs[m]; w = np.ones(len(zz))
    for _ in range(15):
        cf = np.linalg.lstsq(A * w[:, None] ** .5, zz * w ** .5, rcond=None)[0]; e = zz - A @ cf; s_ = 1.4826 * np.median(np.abs(e)) + 1e-6
        w = np.minimum(1, 1.345 * s_ / np.maximum(np.abs(e), 1e-9))
    return cf, np.median(np.abs(e))
# 正面の写真で上下対称なので、上下は口の中央の高さ ymid から鏡写しの共通の斜面 z = z1 + s·|y − ymid|（左右にも傾けない）
tc = cv2.erode(trap.astype(np.uint8), np.ones((5, 5), np.uint8)).astype(bool); uu_ = np.abs(Yc - ymid)
A = np.stack([np.ones(tc.sum()), uu_[tc]], 1); zz = hs[tc]; w = np.ones(len(zz))
for _ in range(15):
    cf = np.linalg.lstsq(A * w[:, None] ** .5, zz * w ** .5, rcond=None)[0]; e = zz - A @ cf; s_ = 1.4826 * np.median(np.abs(e)) + 1e-6
    w = np.minimum(1, 1.345 * s_ / np.maximum(np.abs(e), 1e-9))
ztrap = np.where(trap, cf[0] + cf[1] * uu_, 0)
for nm, half in (('top', Yc < ymid), ('bottom', Yc >= ymid)):
    m = trap & half
    if m.any(): print('trapezoid %s: %.1f cm2, height %.1f (mouth side) .. %.1f (frame side) mm, residual median %.2f mm' % (nm, m.sum() * mm * mm / 100, ztrap[m].min() if cf[1] > 0 else ztrap[m].max(), ztrap[m].max() if cf[1] > 0 else ztrap[m].min(), np.median(np.abs((hs - ztrap)[m & tc]))))
print('trapezoid slope %.2f (%.0f deg)' % (cf[1], np.degrees(np.arctan(cf[1]))))
wtr = cv2.GaussianBlur(trap.astype(np.float32), (0, 0), 0.5 / mm) * (ztrap != 0); sub[:] = np.where(trap | (wtr > 0.02), wtr * ztrap + (1 - wtr) * sub, sub)
# 外形の外 1.5 mm の帯と、外側の面より外の壁の残り：外（板）を境の値にしたラプラス方程式（お椀との境は値を固定しない＝段のまま）
from scipy.sparse import coo_matrix
from scipy.sparse.linalg import spsolve
k_ = np.ones((int(1.5 / mm) * 2 + 1,) * 2, np.uint8)
U = (((cv2.dilate((wsm > 0).astype(np.uint8), k_) > 0) & (wsm == 0)) | ((wsm > 0) & (Rr > th[0]))) & ~insd & ~mdil & ~trap
U[[0, -1], :] = False; U[:, [0, -1]] = False
idx = -np.ones(U.shape, int); idx[U] = np.arange(U.sum()); rr, cc = np.nonzero(U)
rows, cols, vals, rhs, diag = [], [], [], np.zeros(len(rr)), np.zeros(len(rr))
for dr, dc in ((1, 0), (-1, 0), (0, 1), (0, -1)):
    nb = idx[rr + dr, cc + dc]; inn = nb >= 0; bw = insd[rr + dr, cc + dc]
    rows += [np.arange(len(rr))[inn]]; cols += [nb[inn]]; vals += [-np.ones(inn.sum())]
    ext = ~inn & ~bw; rhs[ext] += sub[rr[ext] + dr, cc[ext] + dc]; diag += inn | ext
rows.append(np.arange(len(rr))); cols.append(np.arange(len(rr))); vals.append(np.maximum(diag, 1))
A_ = coo_matrix((np.concatenate(vals), (np.concatenate(rows), np.concatenate(cols))), shape=(len(rr),) * 2).tocsr()
sub[U] = spsolve(A_, rhs); print('ring outside the outline filled smoothly: %.1f cm2' % (U.sum() * mm * mm / 100))
if '--keep' not in sys.argv: np.save(f'{O}/mrf{pi}.npy', new)
# 3) 滑面のテクスチャ（壁と口、どちらも滑面）：見える写真の色の下位 25%（艶の映り込みは明るい側に外れる）→ 領域ごとに 4 mm のならし（正規化畳み込み）
zr = new[by0:by1, bx0:bx1][::st, ::st][:GH, :GW]  # 書き出した高さそのもので
stack = []
for hp, f, mx, my, vis in project(zr):
    c = cv2.remap(COL[f], mx, my, cv2.INTER_LINEAR).astype(np.float32); c[~(vis & os_)] = np.nan; stack.append(c)
stack = np.array(stack); nv = np.isfinite(stack[..., 0]).sum(0)
d25 = np.nanpercentile(stack, 25, axis=0); sg = 4 / (mm * st); dif = np.zeros_like(d25); okw = np.zeros(ws.shape, bool)
for reg in (ws, ms):
    ok = reg & (nv >= 3); wsum = cv2.GaussianBlur(ok.astype(np.float32), (0, 0), sg)
    d = cv2.GaussianBlur(np.where(ok[..., None], d25, 0).astype(np.float32), (0, 0), sg) / np.maximum(wsum, 1e-3)[..., None]
    r_ = reg & (wsum > 0.05); dif[r_] = d[r_]; okw |= r_
print('smooth texture: views per texel median %d, covered %.0f%%, colour sd walls %.1f mouth %.1f' % (np.median(nv[os_]), 100 * okw[os_].mean(), dif[okw & ws].std(0).mean(), dif[okw & ms].std(0).mean()))
ortho = cv2.imread(f'{O}/ortho{pi}.png'); sub = ortho[by0:by1, bx0:bx1].astype(np.float32)
dfull = up(dif); mfull = np.clip(up(okw), 0, 1) * cv2.GaussianBlur(np.maximum(wsm, up(ms) > .5).astype(np.float32), (0, 0), 0.5 / mm)
ortho[by0:by1, bx0:bx1] = np.clip(mfull[..., None] * dfull + (1 - mfull[..., None]) * sub, 0, 255).astype(np.uint8)
cv2.imwrite(f'{O}/tex{pi}.png', ortho)
# 4) 斜めの写真と模型の見え方：tex を模型（四角形の面）に貼り、同じ写真の視点で、向きによる明暗（拡散）を付けて描いて並べる
if '--render' in sys.argv:
    tex = ortho[by0:by1, bx0:bx1][::st, ::st].astype(np.float32)
    X = to3d(zr); nrm = normals(X); tiles = []
    for hp, K, R, t, f, tilt, u in sorted(ims, key=lambda q: -q[5])[:4]:
        Xc = (X - t) @ R; mx = K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]; my = K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]
        x0, y0 = max(0, int(mx.min())), max(0, int(my.min())); x1, y1 = int(mx.max()) + 1, int(my.max()) + 1
        ph = cv2.cvtColor(np.clip(u[y0:y1, x0:x1], 0, 255).astype(np.uint8), cv2.COLOR_GRAY2BGR)
        vd = t - X; vd /= np.linalg.norm(vd, axis=-1, keepdims=True); lam = 0.35 + 0.65 * np.clip((nrm * vd).sum(-1), 0, 1)
        col = np.clip(tex[:GH, :GW] * lam[..., None], 0, 255); rd = np.zeros_like(ph)
        H_, W_ = zr.shape; dz = Xc[..., 2]
        dq = (dz[:-1, :-1] + dz[1:, :-1] + dz[:-1, 1:] + dz[1:, 1:]) / 4
        for k in np.argsort(-dq.ravel()):  # 四角形の中心が遠い順に塗る（点で塗ると斜面に筋の隙間、角 1 つの奥行きで並べると急な縁で前後が入れ違う）
            i, j = divmod(k, W_ - 1)
            p = np.array([[mx[i, j], my[i, j]], [mx[i, j+1], my[i, j+1]], [mx[i+1, j+1], my[i+1, j+1]], [mx[i+1, j], my[i+1, j]]]) - (x0, y0)
            ii, jj = max(((i, j), (i, j+1), (i+1, j+1), (i+1, j)), key=lambda q: zr[q])  # 段の面は高い側（お椀の唇）の色
            cv2.fillConvexPoly(rd, np.round(p).astype(np.int32), col[ii, jj].tolist())
        nz = rd.max(-1) > 0
        if nz.any(): rd = np.clip(rd * (np.median(ph[nz]) / max(1., np.median(rd[nz]))), 0, 255).astype(np.uint8)  # 見やすさのため明るさを写真に合わせる
        sz = (240, int(240 * ph.shape[0] / max(1, ph.shape[1])))
        t_ = np.hstack([cv2.resize(ph, sz), cv2.resize(rd, sz)]); cv2.putText(t_, '%s tilt %.0f: photo | model' % (f[-8:-4], tilt), (3, 14), 0, 0.45, (0, 0, 255), 1)
        tiles.append(cv2.resize(t_, (480, 240)))
    cv2.imwrite(f'{O}/bowls{pi}.png', np.vstack(tiles))
