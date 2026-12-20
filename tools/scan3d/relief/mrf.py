"""v0.91 試作：小領域ごとの掃引の曲線（segsweep.py --sp-only の sp<pi>.npz）から、隣どうしのつながりを考えて高さを決める。
データ項 = −ZNCC（帯域は「細かい帯域の山が粗い帯域の山より手前で十分強ければ細かい帯域」）、
平滑項 = 境界の長さ × 明るさの差で弱める重み × min(|高さの差|, T)。min-sum の確率伝搬（BP）で解く。
使い方: python3 -I mrf.py <Harness 出力> <平面番号> [λ=0.6] [T=6]
出力: <out>/mrf<pi>.png、mrf<pi>.npy（格子ごとの高さ [mm]）、標準出力に高さの分布"""
import sys, numpy as np, cv2
O, pi = sys.argv[1], int(sys.argv[2])
LAM = float(sys.argv[3]) if len(sys.argv) > 3 else 0.6; T = float(sys.argv[4]) if len(sys.argv) > 4 else 6
d = np.load(f'{O}/sp{pi}.npz'); sp, sc, HS, sm, mm = d['sp'], d['sc'], d['hs'], d['sm'], float(d['mm'])
H, W = sp.shape; NL = sp.max() + 1; NH = len(HS)
ids = np.unique(sp)
# データ項
hp, lp = np.nan_to_num(sc[0], nan=0.0), np.nan_to_num(sc[1], nan=0.0)
BAND = sys.argv[5] if len(sys.argv) > 5 else 'hp'
use_hp = np.ones(NL, bool) if BAND == 'hp' else (HS[hp.argmax(1)] > HS[lp.argmax(1)] + 3) & (hp.max(1) >= 0.08)
D = -np.where(use_hp[:, None], hp, lp)
valid = np.zeros(NL, bool); valid[ids] = True; valid &= ~np.all(np.isnan(sc[1]), 1)
D[~valid] = 0
# 辺：境界の長さと明るさの差
mean = np.bincount(sp.ravel(), sm.ravel().astype(float), NL) / np.maximum(np.bincount(sp.ravel(), minlength=NL), 1)
blen = {}
for a, b in ((sp[:, 1:], sp[:, :-1]), (sp[1:, :], sp[:-1, :])):
    m = a != b
    for x, y in zip(np.minimum(a[m], b[m]).tolist(), np.maximum(a[m], b[m]).tolist()): blen[(x, y)] = blen.get((x, y), 0) + 1
E = np.array(list(blen.keys())); L = np.array(list(blen.values()), float) * mm  # 境界の長さ [mm]
wgt = LAM * (L / 6.0) * np.exp(-((mean[E[:, 0]] - mean[E[:, 1]]) / 12.0) ** 2)
V = np.minimum(np.abs(HS[:, None] - HS[None, :]), T)  # 高さの差の罰（mm、頭打ち）
# BP（min-sum、有向の辺ごとにメッセージ）
src = np.concatenate([E[:, 0], E[:, 1]]); dst = np.concatenate([E[:, 1], E[:, 0]]); w2 = np.concatenate([wgt, wgt])
rev = np.concatenate([np.arange(len(E)) + len(E), np.arange(len(E))])
msg = np.zeros((len(src), NH))
for it in range(40):
    inc = np.zeros((NL, NH)); np.add.at(inc, dst, msg)
    h = D[src] + inc[src] - msg[rev]                       # 送り手の信念（受け手からの分を除く）
    new = (h[:, :, None] + w2[:, None, None] * V[None]).min(1)
    new -= new.min(1, keepdims=True)
    dm = np.abs(new - msg).max(); msg = 0.5 * msg + 0.5 * new
    if dm < 1e-4: break
inc = np.zeros((NL, NH)); np.add.at(inc, dst, msg)
lab = (D + inc).argmin(1); hgt = HS[lab].astype(np.float32); hgt[~valid] = np.nan
out = hgt[sp]
# 基準の面の傾きを直す：高さの地図でいちばん広い平面（RANSAC、±1 mm）を前面の板とみなし、そこを 0 にする。
# 平面 5 は箱の凸包から当てたもので、実物の板に対して約 1° 傾いていた（左右非対称の原因）。
yy, xx = np.mgrid[0:H, 0:W]; Xm, Ym = xx * mm, yy * mm; m = ~np.isnan(out)
P = np.c_[Xm[m], Ym[m], out[m]]; rng = np.random.default_rng(0); bestn, bp = 0, None
for _ in range(3000):
    q = P[rng.choice(len(P), 3, replace=False)]
    try: pl = np.linalg.solve(np.c_[q[:, :2], np.ones(3)], q[:, 2])
    except np.linalg.LinAlgError: continue
    if abs(pl[0]) > 0.05 or abs(pl[1]) > 0.05: continue  # 3° を超える傾きは採らない
    k = (np.abs(P[:, 0] * pl[0] + P[:, 1] * pl[1] + pl[2] - P[:, 2]) < 1.0).sum()
    if k > bestn: bestn, bp = k, pl
if bp is not None:
    inl = np.abs(P[:, 0] * bp[0] + P[:, 1] * bp[1] + bp[2] - P[:, 2]) < 1.0
    bp = np.linalg.lstsq(np.c_[P[inl, :2], np.ones(inl.sum())], P[inl, 2], rcond=None)[0]
    out = out - (Xm * bp[0] + Ym * bp[1] + bp[2]).astype(np.float32)
    print('base plane tilt x %.2f deg y %.2f deg offset %+.1f mm support %.0f%%' % (np.degrees(np.arctan(bp[0])), np.degrees(np.arctan(bp[1])), bp[2], 100 * bestn / len(P)))
    np.save(f'{O}/mrfbase{pi}.npy', bp)
print('BP iters', it + 1, 'nodes', len(ids), 'edges', len(E), 'HP nodes', int((use_hp & valid).sum()))
vals, cnts = np.unique(np.round(out[~np.isnan(out)]), return_counts=True)
top = sorted(zip(cnts * mm * mm / 100, vals), reverse=True)[:8]
print('area by height:', '  '.join('%+.0f mm %.1f cm2' % (v, c) for c, v in top))
np.save(f'{O}/mrf{pi}.npy', out)
v = np.clip((np.nan_to_num(out, nan=-40) + 20) / 35, 0, 1); c = cv2.applyColorMap((v * 255).astype(np.uint8), cv2.COLORMAP_JET); c[np.isnan(out)] = 40
bd = np.zeros((H, W), bool); bd[:, 1:] |= out[:, 1:] != out[:, :-1]; bd[1:, :] |= out[1:, :] != out[:-1, :]
vis = cv2.cvtColor(sm, cv2.COLOR_GRAY2BGR); vis[bd] = (0, 255, 255)
cv2.imwrite(f'{O}/mrf{pi}.png', np.hstack([vis, c]))
