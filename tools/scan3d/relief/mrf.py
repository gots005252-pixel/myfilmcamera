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
use_hp = (HS[hp.argmax(1)] > HS[lp.argmax(1)] + 3) & (hp.max(1) >= 0.08)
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
print('BP iters', it + 1, 'nodes', len(ids), 'edges', len(E), 'HP nodes', int((use_hp & valid).sum()))
vals, cnts = np.unique(out[~np.isnan(out)], return_counts=True)
top = sorted(zip(cnts * mm * mm / 100, vals), reverse=True)[:8]
print('area by height:', '  '.join('%+.0f mm %.1f cm2' % (v, c) for c, v in top))
np.save(f'{O}/mrf{pi}.npy', out)
v = np.clip((np.nan_to_num(out, nan=-40) + 25) / 35, 0, 1); c = cv2.applyColorMap((v * 255).astype(np.uint8), cv2.COLORMAP_JET); c[np.isnan(out)] = 40
bd = np.zeros((H, W), bool); bd[:, 1:] |= out[:, 1:] != out[:, :-1]; bd[1:, :] |= out[1:, :] != out[:-1, :]
vis = cv2.cvtColor(sm, cv2.COLOR_GRAY2BGR); vis[bd] = (0, 255, 255)
cv2.imwrite(f'{O}/mrf{pi}.png', np.hstack([vis, c]))
