"""v0.91 試作：正射画像を輪郭で領域に分け、領域ごとに平面掃引（領域全体を 1 つの窓にした ZNCC）で高さを 1 つ決める。
使い方: python3 -I regions.py <Scan_dir> <Harness 出力> <平面番号>
出力: <out>/regions<pi>.png（領域・高さ）、標準出力に領域ごとの高さ [mm]・一致の値"""
import sys, numpy as np, cv2
S, O, pi = sys.argv[1], sys.argv[2], int(sys.argv[3])
d = np.load(f'{O}/ortho{pi}.npz'); img = d['img']; up = int(d['up']); res = float(d['res'])
g = [float(x) for x in open(f'{O}/geo{pi}.txt').read().split()]
o, e1, e2, n = np.array(g[0:3]), np.array(g[3:6]), np.array(g[6:9]), np.array(g[9:12])
fx, fy, cx, cy, k1, k2, W0 = [float(x) for x in open(f'{O}/intr.txt').read().split()]
H, W = img.shape[:2]
# 1) 領域：輪郭（Canny）を太らせて区切り、残りの連結成分。小さい成分は隣へ
gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
gray = cv2.createCLAHE(3, (8, 8)).apply(gray)
sm = cv2.bilateralFilter(gray, 9, 40, 9)
ed = cv2.Canny(sm, 30, 90)
ed = cv2.morphologyEx(ed, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
ed = cv2.dilate(ed, np.ones((3, 3), np.uint8))
nl, lab = cv2.connectedComponents((ed == 0).astype(np.uint8), connectivity=4)
area = np.bincount(lab.ravel(), minlength=nl)
MIN_PX = int((8 / (res * 1000 / up)) ** 2 * 3)  # 約 8 mm 角×3 より小さい塊は縁扱い
big = [l for l in range(1, nl) if area[l] >= MIN_PX]
# 縁・小さい塊は近い大きい領域へ（距離変換で一番近い領域の番号）
keep = np.isin(lab, big)
_, near = cv2.distanceTransformWithLabels((~keep).astype(np.uint8), cv2.DIST_L2, 5, labelType=cv2.DIST_LABEL_PIXEL)
ys, xs = np.nonzero(keep); lut = np.zeros(near.max() + 1, int); lut[near[ys, xs]] = lab[ys, xs]
lab2 = np.where(keep, lab, lut[near])
print('regions', len(big), 'min px', MIN_PX)
# 2) 写真：正面寄り（cos >= 0.75）
poses = []
for line in open(f'{O}/poses.txt'):
    p = line.split()
    if len(p) != 13: continue
    poses.append((p[0], np.array(p[1:10], float).reshape(3, 3), np.array(p[10:13], float)))
cen = o + e1 * W / up * res / 2 + e2 * H / up * res / 2
def cosv(t): v = t - cen; return (v @ n) / np.linalg.norm(v)
views = sorted([q for q in poses if cosv(q[2]) >= 0.75], key=lambda q: -cosv(q[2]))[:10]
ims = []
for f, R, t in views:
    im = cv2.imread(f'{S}/{f}', cv2.IMREAD_GRAYSCALE); s = im.shape[1] / W0
    K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
    ims.append((cv2.undistort(im, K, np.array([k1, k2, 0, 0])).astype(np.float32), K, R, t))
uu, vv = np.meshgrid((np.arange(W) + 0.5) / up, (np.arange(H) + 0.5) / up)
X0 = o + uu[..., None] * res * e1 + vv[..., None] * res * e2
hs = np.arange(-40, 31, 1.0)
labs = [l for l in np.unique(lab2)]
score = {l: np.zeros(len(hs)) for l in labs}
for hi, hmm in enumerate(hs):
    X = X0 + n * hmm / 1000
    warped = []
    for im, K, R, t in ims:
        Xc = (X - t) @ R
        mx = (K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]).astype(np.float32); my = (K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]).astype(np.float32)
        ok = (mx >= 2) & (my >= 2) & (mx < im.shape[1] - 3) & (my < im.shape[0] - 3)
        warped.append((cv2.remap(im, mx, my, cv2.INTER_LINEAR), ok))
    for l in labs:
        msk = lab2 == l
        zs = []
        for a in range(len(warped)):
            for b in range(a + 1, len(warped)):
                m = msk & warped[a][1] & warped[b][1]
                if m.sum() < 200: continue
                x = warped[a][0][m]; y = warped[b][0][m]
                x = x - x.mean(); y = y - y.mean(); den = np.sqrt((x * x).sum() * (y * y).sum())
                if den > 1e-6: zs.append((x * y).sum() / den)
        score[l][hi] = np.mean(zs) if zs else np.nan
out = np.full((H, W), np.nan, np.float32)
for l in labs:
    sc = score[l]
    if np.all(np.isnan(sc)): continue
    k = int(np.nanargmax(sc)); out[lab2 == l] = hs[k]
    srt = np.sort(sc[~np.isnan(sc)])
    print('region %4d px %6d h %+5.0f mm  zncc %.3f  (2nd-best gap %.3f)' % (l, (lab2 == l).sum(), hs[k], sc[k], sc[k] - np.nanmax(np.where(np.abs(hs - hs[k]) > 3, sc, np.nan))))
np.save(f'{O}/regions{pi}.npy', out); np.save(f'{O}/labels{pi}.npy', lab2)
v = np.clip((np.nan_to_num(out) + 20) / 30, 0, 1); c = cv2.applyColorMap((v * 255).astype(np.uint8), cv2.COLORMAP_JET); c[np.isnan(out)] = 40
bd = cv2.dilate(cv2.Canny(lab2.astype(np.uint8) * 7, 1, 1), np.ones((2, 2), np.uint8)) > 0
vis = cv2.cvtColor(gray, cv2.COLOR_GRAY2BGR); vis[bd] = (0, 255, 255); c[bd] = (255, 255, 255)
cv2.imwrite(f'{O}/regions{pi}.png', np.hstack([vis, c]))
