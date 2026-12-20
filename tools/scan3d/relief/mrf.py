"""v0.91 試作：小領域ごとの掃引の曲線（segsweep.py --sp-only の sp<pi>.npz）から、隣どうしのつながりを考えて高さを決める。
データ項 = −ZNCC（帯域は「細かい帯域の山が粗い帯域の山より手前で十分強ければ細かい帯域」）、
平滑項 = 境界の長さ × 明るさの差で弱める重み × min(|高さの差|, T)。min-sum の確率伝搬（BP）で解く。
使い方: python3 -I mrf.py <Harness 出力> <平面番号> [λ=1.0] [T=6] [hp|mix]（ortho<pi>.png を案内に使う）
出力: <out>/mrf<pi>.png、mrf<pi>.npy（格子ごとの高さ [mm]）、標準出力に高さの分布"""
import sys, numpy as np, cv2
O, pi = sys.argv[1], int(sys.argv[2])
LAM = float(sys.argv[3]) if len(sys.argv) > 3 else 1.0; T = float(sys.argv[4]) if len(sys.argv) > 4 else 6
d = np.load(f'{O}/sp{pi}.npz'); sp, sc, HS, sm, mm = d['sp'], d['sc'], d['hs'], d['sm'], float(d['mm'])
H, W = sp.shape; NL = sp.max() + 1; NH = len(HS)
ids = np.unique(sp)
# データ項
hp, lp = np.nan_to_num(sc[0], nan=0.0), np.nan_to_num(sc[1], nan=0.0)
BAND = sys.argv[5] if len(sys.argv) > 5 and not sys.argv[5].startswith('--') else 'hp'
use_hp = np.ones(NL, bool) if BAND == 'hp' else (HS[hp.argmax(1)] > HS[lp.argmax(1)] + 3) & (hp.max(1) >= 0.08)
D = -np.where(use_hp[:, None], hp, lp)
valid = np.zeros(NL, bool); valid[ids] = True; valid &= ~np.all(np.isnan(sc[1]), 1)
D[~valid] = 0
# 辺：境界の長さと、境界上の明るさの勾配（輪郭の上では切れやすく）
STEP = float(d['step']) if 'step' in d else 6.0
gm = cv2.magnitude(cv2.Sobel(sm.astype(np.float32), cv2.CV_32F, 1, 0, ksize=3), cv2.Sobel(sm.astype(np.float32), cv2.CV_32F, 0, 1, ksize=3))
ea, eb, eg = [], [], []
for (a, b), (ga, gb) in (((sp[:, 1:], sp[:, :-1]), (gm[:, 1:], gm[:, :-1])), ((sp[1:, :], sp[:-1, :]), (gm[1:, :], gm[:-1, :]))):
    m = a != b; ea.append(np.minimum(a[m], b[m])); eb.append(np.maximum(a[m], b[m])); eg.append(np.maximum(ga[m], gb[m]))
ea, eb, eg = np.concatenate(ea), np.concatenate(eb), np.concatenate(eg)
key = ea.astype(np.int64) * NL + eb; uk, inv = np.unique(key, return_inverse=True)
E = np.c_[uk // NL, uk % NL]; L = np.bincount(inv) * mm; G = np.bincount(inv, eg) / np.bincount(inv)
GS = np.median(gm[gm > 0]) * 3
wgt = LAM * (L / STEP) * np.exp(-(G / GS) ** 2)
# BP（min-sum、有向の辺ごと）。切り捨て線形の罰は前後 2 回の走査で O(高さの数)
src = np.concatenate([E[:, 0], E[:, 1]]); dst = np.concatenate([E[:, 1], E[:, 0]]); w2 = np.concatenate([wgt, wgt])
rev = np.concatenate([np.arange(len(E)) + len(E), np.arange(len(E))])
msg = np.zeros((len(src), NH)); dHS = HS[1] - HS[0]
def mincv(h, w):
    f = h.copy()
    for i in range(1, NH): f[:, i] = np.minimum(f[:, i], f[:, i - 1] + w * dHS)
    for i in range(NH - 2, -1, -1): f[:, i] = np.minimum(f[:, i], f[:, i + 1] + w * dHS)
    return np.minimum(f, h.min(1, keepdims=True) + w[:, None] * T)
for it in range(60):
    inc = np.zeros((NL, NH)); np.add.at(inc, dst, msg)
    new = mincv(D[src] + inc[src] - msg[rev], w2)
    new -= new.min(1, keepdims=True)
    dm = np.abs(new - msg).max(); msg = 0.5 * msg + 0.5 * new
    if dm < 1e-4: break
inc = np.zeros((NL, NH)); np.add.at(inc, dst, msg)
lab = (D + inc).argmin(1); hgt = HS[lab].astype(np.float32)  # 測れない小区画は隣から伝わった高さ
hgt[~np.isin(np.arange(NL), ids)] = np.nan
out = hgt[sp]
# 基準の面の傾きを直す：高さの地図で広く散らばった一番大きい平面（RANSAC、±1 mm）を前面の板とみなし 0 にする。
# 平面 5 は箱の凸包から当てたもので、実物の板に対して約 1° 傾いていた（左右非対称の原因）。
yy, xx = np.mgrid[0:H, 0:W]; Xm, Ym = xx * mm, yy * mm; m = ~np.isnan(out)
P = np.c_[Xm[m], Ym[m], out[m]]
cell = np.minimum((P[:, 0] / (W * mm) * 6).astype(int), 5) * 6 + np.minimum((P[:, 1] / (H * mm) * 6).astype(int), 5); cellN = np.bincount(cell, minlength=36)
rng = np.random.default_rng(0); bestn, bp = 0, None
for _ in range(3000):
    q = P[rng.choice(len(P), 3, replace=False)]
    try: pl = np.linalg.solve(np.c_[q[:, :2], np.ones(3)], q[:, 2])
    except np.linalg.LinAlgError: continue
    if abs(pl[0]) > 0.05 or abs(pl[1]) > 0.05: continue  # 3° を超える傾きは採らない
    il = np.abs(P[:, 0] * pl[0] + P[:, 1] * pl[1] + pl[2] - P[:, 2]) < 1.0
    # 6×6 の升のうち内側の点が 2% 以上ある升の数を先に比べ、同数なら点の数
    cc = np.bincount(cell[il], minlength=36); k = ((cc >= 0.02 * cellN) & (cellN > 0)).sum() * 10**7 + il.sum()
    if k > bestn: bestn, bp = k, pl
if bp is not None:
    inl = np.abs(P[:, 0] * bp[0] + P[:, 1] * bp[1] + bp[2] - P[:, 2]) < 1.0
    bp = np.linalg.lstsq(np.c_[P[inl, :2], np.ones(inl.sum())], P[inl, 2], rcond=None)[0]
    out = out - (Xm * bp[0] + Ym * bp[1] + bp[2]).astype(np.float32)
    print('base plane tilt x %.2f deg y %.2f deg offset %+.1f mm support %.0f%% cells %d' % (np.degrees(np.arctan(bp[0])), np.degrees(np.arctan(bp[1])), bp[2], 100 * inl.mean(), bestn // 10**7))
    np.save(f'{O}/mrfbase{pi}.npy', bp)
print('BP iters', it + 1, 'nodes', len(ids), 'edges', len(E), 'HP nodes', int((use_hp & valid).sum()))
# 仕上げ：正射画像を案内にした guided filter（半径 4 mm）。区画（2.5 mm）の境を写真の輪郭（枠の角の欠け・円の縁・ホーンの形）に合わせる
gimg = cv2.imread(f'{O}/ortho{pi}.png')
if gimg is not None and '--nogf' not in sys.argv:
    I = cv2.medianBlur(cv2.createCLAHE(2, (8, 8)).apply(cv2.cvtColor(gimg, cv2.COLOR_BGR2GRAY)), 5).astype(np.float32) / 255
    r = int(4 / mm); bf = lambda a: cv2.boxFilter(a, -1, (2 * r + 1, 2 * r + 1)); nanm = np.isnan(out); p0 = np.nan_to_num(out, nan=0)
    mI, mp = bf(I), bf(p0); ga = (bf(I * p0) - mI * mp) / (bf(I * I) - mI * mI + 3e-4); gb = mp - ga * mI
    out = bf(ga) * I + bf(gb); out[nanm] = np.nan
vals, cnts = np.unique(np.round(out[~np.isnan(out)]), return_counts=True)
top = sorted(zip(cnts * mm * mm / 100, vals), reverse=True)[:8]
print('area by height:', '  '.join('%+.0f mm %.1f cm2' % (v, c) for c, v in top))
np.save(f'{O}/mrf{pi}.npy', out)
v = np.clip((np.nan_to_num(out, nan=-40) + 20) / 35, 0, 1); c = cv2.applyColorMap((v * 255).astype(np.uint8), cv2.COLORMAP_JET); c[np.isnan(out)] = 40
bd = np.zeros((H, W), bool); bd[:, 1:] |= out[:, 1:] != out[:, :-1]; bd[1:, :] |= out[1:, :] != out[:-1, :]
vis = cv2.cvtColor(sm, cv2.COLOR_GRAY2BGR); vis[bd] = (0, 255, 255)
cv2.imwrite(f'{O}/mrf{pi}.png', np.hstack([vis, c]))
