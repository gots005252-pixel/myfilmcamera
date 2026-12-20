"""v0.91 試作：正射画像を小領域（格子から育てた分水嶺）に分け、領域全体を窓にした平面掃引を 2 つの帯域で行い、
掃引の曲線が似た隣どうしを合わせて面にする。網（細かい帯域）と奥のコーン（粗い帯域）を別々に測り、手前の面を採る。
使い方: python3 -I segsweep.py <Scan_dir> <Harness 出力> <平面番号> [枚数=16] [cos の下限=0.6] [--step=2.5] --sp-only
前提: ortho.py を先に実行（ortho<pi>.npz）。出力: <out>/seg<pi>.png、seg<pi>.npz（labels、高さ [mm]、曲線）"""
import sys, numpy as np, cv2
S, O, pi = sys.argv[1], sys.argv[2], int(sys.argv[3])
NV = int(sys.argv[4]) if len(sys.argv) > 4 and not sys.argv[4].startswith('--') else 16; CM = float(sys.argv[5]) if len(sys.argv) > 5 and not sys.argv[5].startswith('--') else 0.6
d = np.load(f'{O}/ortho{pi}.npz'); img = d['img']; up = int(d['up']); res = float(d['res']); mm = res * 1000 / up
g = [float(x) for x in open(f'{O}/geo{pi}.txt').read().split()]
o, e1, e2, n = np.array(g[0:3]), np.array(g[3:6]), np.array(g[6:9]), np.array(g[9:12])
fx, fy, cx, cy, k1, k2, W0 = [float(x) for x in open(f'{O}/intr.txt').read().split()]
H, W = img.shape[:2]
HS = np.arange(-40, 31, 1.0)

# 1) 写真：正面寄り、2 つの帯域（HP=網の目の細かさ、LP=それより粗い形）
poses = []
for line in open(f'{O}/poses.txt'):
    p = line.split()
    if len(p) == 13: poses.append((p[0], np.array(p[1:10], float).reshape(3, 3), np.array(p[10:13], float)))
cen = o + e1 * W / up * res / 2 + e2 * H / up * res / 2
cosv = lambda t: ((t - cen) @ n) / np.linalg.norm(t - cen)
views = sorted([q for q in poses if cosv(q[2]) >= CM], key=lambda q: -cosv(q[2]))[:NV]
ims = []
for f, R, t in views:
    im = cv2.imread(f'{S}/{f}', cv2.IMREAD_GRAYSCALE)
    if im is None: sys.exit(f'写真が読めない: {S}/{f}')
    s = im.shape[1] / W0
    K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
    u = cv2.undistort(im, K, np.array([k1, k2, 0, 0])).astype(np.float32)
    lp = cv2.GaussianBlur(u, (0, 0), 3)
    ims.append((u - cv2.GaussianBlur(u, (0, 0), 2.5), lp, K, R, t))
print('views', len(views))

# 2) 小領域：正射画像の明るさを 1 mm 程度でならし、約 6 mm 間隔の格子を種にした分水嶺
gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
sm = cv2.medianBlur(cv2.createCLAHE(2, (8, 8)).apply(gray), 2 * int(1.0 / mm) + 1)
STEP = float(next((a.split('=')[1] for a in sys.argv if a.startswith('--step=')), 2.5))
step = max(4, int(STEP / mm))
mk = np.zeros((H, W), np.int32); k = 1
for y in range(step // 2, H, step):
    for x in range(step // 2, W, step): mk[y, x] = k; k += 1
mk = cv2.dilate(mk.astype(np.float32), np.ones((3, 3))).astype(np.int32)
sp = cv2.watershed(cv2.cvtColor(sm, cv2.COLOR_GRAY2BGR), mk)
# 境界(-1)は隣へ
bd = sp < 1
if bd.any():
    _, near = cv2.distanceTransformWithLabels(bd.astype(np.uint8), cv2.DIST_L2, 3, labelType=cv2.DIST_LABEL_PIXEL)
    ys, xs = np.nonzero(~bd); lut = np.zeros(near.max() + 1, np.int32); lut[near[ys, xs]] = sp[ys, xs]; sp = np.where(bd, lut[near], sp)
NL = sp.max() + 1
print('superpixels', len(np.unique(sp)))

# 3) 掃引：組ごとに x, y, x2, y2, xy を領域で足し、領域全体の ZNCC を組の平均にする（帯域ごと）
def sweep(lab, nl):
    sc = np.zeros((2, nl, len(HS))); cnt = np.zeros((2, nl, len(HS)))
    uu, vv = np.meshgrid((np.arange(W) + 0.5) / up, (np.arange(H) + 0.5) / up)
    X0 = o + uu[..., None] * res * e1 + vv[..., None] * res * e2
    L = lab.ravel()
    for hi, h in enumerate(HS):
        X = X0 + n * h / 1000; wp = []
        for hp, lp, K, R, t in ims:
            Xc = (X - t) @ R
            mx = (K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]).astype(np.float32); my = (K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]).astype(np.float32)
            ok = ((mx >= 2) & (my >= 2) & (mx < hp.shape[1] - 3) & (my < hp.shape[0] - 3) & (Xc[..., 2] > 0.02)).ravel()
            wp.append((cv2.remap(hp, mx, my, cv2.INTER_LINEAR).ravel(), cv2.remap(lp, mx, my, cv2.INTER_LINEAR).ravel(), ok))
        for a in range(len(wp)):
            for b in range(a + 1, len(wp)):
                m = wp[a][2] & wp[b][2]; l = L[m]
                c = np.bincount(l, minlength=nl).astype(float)
                for bi in range(2):
                    x = wp[a][bi][m].astype(np.float64); y = wp[b][bi][m].astype(np.float64)
                    sx = np.bincount(l, x, nl); sy = np.bincount(l, y, nl)
                    sxx = np.bincount(l, x * x, nl); syy = np.bincount(l, y * y, nl); sxy = np.bincount(l, x * y, nl)
                    with np.errstate(invalid='ignore', divide='ignore'):
                        vx = sxx - sx * sx / c; vy = syy - sy * sy / c; z = (sxy - sx * sy / c) / np.sqrt(vx * vy)
                    good = (c >= 50) & np.isfinite(z)
                    sc[bi, good, hi] += z[good]; cnt[bi, good, hi] += 1
    with np.errstate(invalid='ignore'): return sc / cnt

sc = sweep(sp, NL)
np.savez(f'{O}/sp{pi}.npz', sp=sp, sc=sc, hs=HS, sm=sm, mm=mm, step=STEP)
if '--sp-only' in sys.argv: sys.exit(0)
# 4) 隣どうしを合わせる：両帯域の曲線の相関が高く、最良の高さが近いもの（Union-Find）
par = np.arange(NL)
def fnd(a):
    while par[a] != a: par[a] = par[par[a]]; a = par[a]
    return a
def curve(l): return np.nan_to_num(np.concatenate([sc[0, l], sc[1, l]]))
def best(l, bi): s = sc[bi, l]; return np.nan if np.all(np.isnan(s)) else HS[np.nanargmax(s)]
pairs = set()
for a, b in ((sp[:, 1:], sp[:, :-1]), (sp[1:, :], sp[:-1, :])):
    m = a != b; pairs |= set(zip(a[m].tolist(), b[m].tolist()))
edges = []
for a, b in pairs:
    if a >= b: continue
    ca, cb = curve(a), curve(b)
    if ca.std() < 1e-6 or cb.std() < 1e-6: continue
    r = np.corrcoef(ca, cb)[0, 1]
    dh = max(abs(best(a, 0) - best(b, 0)), abs(best(a, 1) - best(b, 1)))
    edges.append((r, dh, a, b))
TH_R, TH_H = 0.80, 3
for r, dh, a, b in sorted(edges, reverse=True):
    if r >= TH_R and dh <= TH_H: par[fnd(a)] = fnd(b)
root = np.array([fnd(i) for i in range(NL)])
_, lab = np.unique(root[sp], return_inverse=True); lab = lab.reshape(H, W).astype(np.int32)
nr = lab.max() + 1
print('regions', nr)
# 5) 合わせた面で掃引し直し、高さを決める：細かい帯域の山が粗い帯域の山より手前で十分強ければ手前（網）を採る
sr = sweep(lab, nr)
out = np.full((H, W), np.nan, np.float32); rows = []
for l in range(nr):
    px = int((lab == l).sum())
    if px * mm * mm < 20: continue
    hh = [best(l, 0) if False else (HS[np.nanargmax(sr[bi, l])] if not np.all(np.isnan(sr[bi, l])) else np.nan) for bi in range(2)]
    zz = [np.nanmax(sr[bi, l]) if not np.all(np.isnan(sr[bi, l])) else np.nan for bi in range(2)]
    if np.isnan(hh[1]) and np.isnan(hh[0]): continue
    pick = 1
    if not np.isnan(hh[0]) and (np.isnan(hh[1]) or (hh[0] > hh[1] + 3 and zz[0] >= 0.08)): pick = 0
    out[lab == l] = hh[pick]
    ys, xs = np.nonzero(lab == l)
    rows.append((l, px * mm * mm / 100, xs.mean() * mm, ys.mean() * mm, hh[0], zz[0], hh[1], zz[1], 'HP' if pick == 0 else 'LP'))
for r in sorted(rows, key=lambda r: -r[1])[:25]:
    print('region %3d %6.1f cm2 at (%3.0f,%3.0f) mm  HP %+4.0f (%.3f)  LP %+4.0f (%.3f)  -> %s' % r)
np.savez(f'{O}/seg{pi}.npz', labels=lab, sp=sp, height=out, sc=sr, hs=HS)
v = np.clip((np.nan_to_num(out, nan=-40) + 25) / 35, 0, 1); c = cv2.applyColorMap((v * 255).astype(np.uint8), cv2.COLORMAP_JET); c[np.isnan(out)] = 40
bdl = np.zeros((H, W), bool); bdl[:, 1:] |= lab[:, 1:] != lab[:, :-1]; bdl[1:, :] |= lab[1:, :] != lab[:-1, :]
vis = cv2.cvtColor(sm, cv2.COLOR_GRAY2BGR); vis[bdl] = (0, 255, 255); c[bdl] = (255, 255, 255)
cv2.imwrite(f'{O}/seg{pi}.png', np.hstack([vis, c]))
