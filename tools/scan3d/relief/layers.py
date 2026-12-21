"""v0.91 試作：ガード（網）と奥のユニットを 2 層に分ける。
1) 網の層：mrf.py の高さ（板＝0、mrfbase で平面 5 に戻す）。網の正射画像（その高さで各写真の中央値）から、穴（暗い所）＝透ける・針金（明るい所）＝透けない
2) 奥の層：高さ h ごとに、各写真から点 X を見る視線が網の面を通る所を求め、そこが穴のときだけ使う重み付き ZNCC（遮られた画素を除く）
   → 区画（segsweep の sp）ごとの曲線 → <out>/sp<pi>_in.npz（mrf.py --sp=sp<pi>_in.npz --tag=_in で BP）
3) 奥の層の写真：各写真を奥の高さに投影し、穴を通して見える画素だけで重み付き平均（網の消えたユニットの画像）
使い方: python3 -I layers.py <Scan_dir> <out> <平面番号> sweep|texture"""
import sys, numpy as np, cv2
S, O, pi, MODE = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
SPF = next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--sp=')), f'sp{pi}.npz')   # 奥の層は粗い区画（--step=6）が安定
SIG = float(next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--sigma=')), 3.0))   # 奥は無地に近いので粗い帯域
d = np.load(f'{O}/ortho{pi}.npz'); up = int(d['up']); res = float(d['res']); H, W = d['img'].shape[:2]; mm = res * 1000 / up
g = [float(x) for x in open(f'{O}/geo{pi}.txt').read().split()]
o, e1, e2, n = np.array(g[0:3]), np.array(g[3:6]), np.array(g[6:9]), np.array(g[9:12])
fx, fy, cx, cy, k1, k2, W0 = [float(x) for x in open(f'{O}/intr.txt').read().split()]
bp = np.load(f'{O}/mrfbase{pi}.npy'); yy, xx = np.mgrid[0:H, 0:W]
toP5 = lambda hm: np.nan_to_num(hm, nan=0) + xx * mm * bp[0] + yy * mm * bp[1] + bp[2]   # 板＝0 → 平面 5 の高さ [mm]
hG = toP5(np.load(f'{O}/mrf{pi}.npy')).astype(np.float32)
poses = []
for line in open(f'{O}/poses.txt'):
    p = line.split()
    if len(p) == 13: poses.append((p[0], np.array(p[1:10], float).reshape(3, 3), np.array(p[10:13], float)))
cen = o + e1 * W / up * res / 2 + e2 * H / up * res / 2
cosv = lambda t: ((t - cen) @ n) / np.linalg.norm(t - cen)
views = sorted([q for q in poses if cosv(q[2]) >= 0.6], key=lambda q: -cosv(q[2]))[:16]
ims = []
for f, R, t in views:
    im = cv2.imread(f'{S}/{f}', cv2.IMREAD_GRAYSCALE)
    if im is None: sys.exit(f'写真が読めない: {S}/{f}')
    s = im.shape[1] / W0; K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
    ims.append((cv2.GaussianBlur(cv2.undistort(im, K, np.array([k1, k2, 0, 0])).astype(np.float32), (0, 0), SIG), K, R, t))
uu, vv = np.meshgrid((np.arange(W) + 0.5) / up, (np.arange(H) + 0.5) / up)
X0 = o + uu[..., None] * res * e1 + vv[..., None] * res * e2
def proj(X, K, R, t, im):
    Xc = (X - t) @ R
    mx = (K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]).astype(np.float32); my = (K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]).astype(np.float32)
    ok = (mx >= 2) & (my >= 2) & (mx < im.shape[1] - 3) & (my < im.shape[0] - 3) & (Xc[..., 2] > 0.02)
    return cv2.remap(im, mx, my, cv2.INTER_LINEAR), ok

# 1) 網の正射画像（網の高さで中央値）→ 穴の地図 T（1＝透ける）
stk = np.array([np.where(ok, w, np.nan) for w, ok in (proj(X0 + n[None, None] * (hG[..., None] / 1000), K, R, t, im) for im, K, R, t in ims)])
mesh = np.nan_to_num(np.nanmedian(stk, 0)); del stk
loc = cv2.GaussianBlur(mesh, (0, 0), 1.5 / mm)
T = (np.clip((loc - mesh) / np.maximum(0.15 * loc, 2), 0, 1) ** 2).astype(np.float32)   # 周りよりはっきり暗い＝穴（針金の縁は使わない）
np.save(f'{O}/holes{pi}.npy', T)

def through(X, t):
    # 写真の中心 t から点 X への視線が網の面（高さ hG）を通る所の、穴の値（遮られていれば 0）。2 回の固定点反復
    lam = np.ones(X.shape[:2], np.float32); hx = ((X - o) @ n) * 1000
    hc = (t - o) @ n * 1000; tv = np.zeros(X.shape[:2], np.float32)
    for _ in range(2):
        P = t + (X - t) * lam[..., None]
        pu = ((P - o) @ e1 / res * up - 0.5).astype(np.float32); pv = ((P - o) @ e2 / res * up - 0.5).astype(np.float32)
        hg = cv2.remap(hG, pu, pv, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        lam = ((hc - hg) / np.maximum(hc - hx, 1e-3)).astype(np.float32)
    P = t + (X - t) * lam[..., None]
    pu = ((P - o) @ e1 / res * up - 0.5).astype(np.float32); pv = ((P - o) @ e2 / res * up - 0.5).astype(np.float32)
    tv = cv2.remap(T, pu, pv, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=1)
    return np.where(hx < hg - 3, tv, 0.0).astype(np.float32)   # 奥の層は網より 3 mm 以上奥だけを探す（網そのものに合わないように）

if MODE == 'sweep':
    sp = np.load(f'{O}/{SPF}')['sp']; NL = sp.max() + 1; L = sp.ravel()
    HS = np.arange(-40, 31, 1.0); sc = np.full((len(HS), NL), np.nan)
    for hi, h in enumerate(HS):
        X = X0 + n * h / 1000; wp = []
        for im, K, R, t in ims:
            w, ok = proj(X, K, R, t, im); tv = through(X, t) * ok
            wp.append((w.ravel().astype(np.float64), tv.ravel().astype(np.float64)))
        acc = np.zeros(NL); cnt = np.zeros(NL)
        for a in range(len(wp)):
            for b in range(a + 1, len(wp)):
                wt = wp[a][1] * wp[b][1]; x, y = wp[a][0], wp[b][0]
                c = np.bincount(L, wt, NL); sx = np.bincount(L, wt * x, NL); sy = np.bincount(L, wt * y, NL)
                sxx = np.bincount(L, wt * x * x, NL); syy = np.bincount(L, wt * y * y, NL); sxy = np.bincount(L, wt * x * y, NL)
                with np.errstate(invalid='ignore', divide='ignore'):
                    z = (sxy - sx * sy / c) / np.sqrt((sxx - sx * sx / c) * (syy - sy * sy / c))
                good = (c >= 30) & np.isfinite(z); acc[good] += z[good] * c[good]; cnt[good] += c[good]
        with np.errstate(invalid='ignore'): sc[hi] = acc / cnt
        if hi % 10 == 0: print('h', h, flush=True)
    sc = sc.T; base = dict(np.load(f'{O}/{SPF}'))
    base['sc'] = np.array([sc, sc]); np.savez(f'{O}/sp{pi}_in.npz', **base); print('saved sp%d_in.npz' % pi)
elif MODE == 'texture':
    hI = toP5(np.load(f'{O}/mrf{pi}_in.npy')).astype(np.float32); X = X0 + n[None, None] * (hI[..., None] / 1000)
    col = np.zeros((H, W, 3), np.float32); wsum = np.zeros((H, W), np.float32)
    for (f, R, t), (_, K, _, _) in zip(views, ims):
        im = cv2.undistort(cv2.imread(f'{S}/{f}'), K, np.array([k1, k2, 0, 0])).astype(np.float32)
        w, ok = proj(X, K, R, t, im); tv = (through(X, t) * ok) ** 2
        col += w * tv[..., None]; wsum += tv
    unit = np.clip(col / np.maximum(wsum, 1e-3)[..., None], 0, 255).astype(np.uint8)
    cv2.imwrite(f'{O}/unit{pi}.png', unit); np.save(f'{O}/unitw{pi}.npy', wsum); print('unit texture, weight median %.2f' % np.median(wsum))
