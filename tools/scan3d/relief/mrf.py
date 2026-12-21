"""v0.91 試作：小領域ごとの掃引の曲線（segsweep.py --sp-only の sp<pi>.npz）から、隣どうしのつながりを考えて高さを決める。
データ項 = −ZNCC（帯域は「細かい帯域の山が粗い帯域の山より手前で十分強ければ細かい帯域」）、
平滑項 = 境界の長さ × 明るさの差で弱める重み × min(|高さの差|, T)。min-sum の確率伝搬（BP）で解く。
使い方: python3 -I mrf.py <Harness 出力> <平面番号> [λ=1.0] [T=6] [hp|mix]（ortho<pi>.png を案内に使う）
出力: <out>/mrf<pi>.png、mrf<pi>.npy（格子ごとの高さ [mm]）、標準出力に高さの分布"""
import sys, numpy as np, cv2
O, pi = sys.argv[1], int(sys.argv[2])
LAM = float(sys.argv[3]) if len(sys.argv) > 3 else 1.0; T = float(sys.argv[4]) if len(sys.argv) > 4 else 6
SPF = next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--sp=')), f'sp{pi}.npz')  # layers.py の奥の層は --sp=sp<pi>_in.npz --tag=_in
d = np.load(f'{O}/{SPF}'); sp, sc, HS, sm, mm = d['sp'], d['sc'], d['hs'], d['sm'], float(d['mm'])
H, W = sp.shape; NL = sp.max() + 1; NH = len(HS)
ids = np.unique(sp)
# データ項
hp, lp = np.nan_to_num(sc[0], nan=0.0), np.nan_to_num(sc[1], nan=0.0)
BAND = sys.argv[5] if len(sys.argv) > 5 and not sys.argv[5].startswith('--') else 'hp'
TAG = next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--tag=')), '' if BAND == 'hp' else '_' + BAND)  # lp：粗い帯域だけ＝網の奥のユニット（layers.py 用）。基準の板は hp の結果を使う
use_hp = np.ones(NL, bool) if BAND == 'hp' else np.zeros(NL, bool) if BAND == 'lp' else (HS[hp.argmax(1)] > HS[lp.argmax(1)] + 3) & (hp.max(1) >= 0.08)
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
B = D + inc; lab = B.argmin(1); hgt = HS[lab].astype(np.float32)  # 測れない小区画は隣から伝わった高さ
# 1 mm 刻みの段（ざらつきの元）をなくす：選んだ高さの前後 3 点に放物線を当てて 1 mm より細かく
j = np.clip(lab, 1, NH - 2); c0, c1, c2 = B[np.arange(NL), j - 1], B[np.arange(NL), j], B[np.arange(NL), j + 1]
den = c0 - 2 * c1 + c2; sub = np.where((den > 1e-9) & (lab == j), 0.5 * (c0 - c2) / np.maximum(den, 1e-9), 0)
hgt = hgt + np.clip(sub, -0.5, 0.5).astype(np.float32) * dHS
hgt[~np.isin(np.arange(NL), ids)] = np.nan
out = hgt[sp]
# 基準の面の傾きを直す：高さの地図で広く散らばった一番大きい平面（RANSAC、±1 mm）を前面の板とみなし 0 にする。
# 平面 5 は箱の凸包から当てたもので、実物の板に対して約 1° 傾いていた（左右非対称の原因）。
yy, xx = np.mgrid[0:H, 0:W]; Xm, Ym = xx * mm, yy * mm; m = ~np.isnan(out)
P = np.c_[Xm[m], Ym[m], out[m]]
cell = np.minimum((P[:, 0] / (W * mm) * 6).astype(int), 5) * 6 + np.minimum((P[:, 1] / (H * mm) * 6).astype(int), 5); cellN = np.bincount(cell, minlength=36)
rng = np.random.default_rng(0); bestn, bp = 0, None
for _ in range(3000 if TAG == '' else 0):
    q = P[rng.choice(len(P), 3, replace=False)]
    try: pl = np.linalg.solve(np.c_[q[:, :2], np.ones(3)], q[:, 2])
    except np.linalg.LinAlgError: continue
    if abs(pl[0]) > 0.05 or abs(pl[1]) > 0.05: continue  # 3° を超える傾きは採らない
    il = np.abs(P[:, 0] * pl[0] + P[:, 1] * pl[1] + pl[2] - P[:, 2]) < 1.0
    # 6×6 の升のうち内側の点が 2% 以上ある升の数を先に比べ、同数なら点の数
    cc = np.bincount(cell[il], minlength=36); k = ((cc >= 0.02 * cellN) & (cellN > 0)).sum() * 10**7 + il.sum()
    if k > bestn: bestn, bp = k, pl
if TAG:
    bp = np.load(f'{O}/mrfbase{pi}.npy'); out = out - (Xm * bp[0] + Ym * bp[1] + bp[2]).astype(np.float32)
elif bp is not None:
    inl = np.abs(P[:, 0] * bp[0] + P[:, 1] * bp[1] + bp[2] - P[:, 2]) < 1.0
    bp = np.linalg.lstsq(np.c_[P[inl, :2], np.ones(inl.sum())], P[inl, 2], rcond=None)[0]
    out = out - (Xm * bp[0] + Ym * bp[1] + bp[2]).astype(np.float32)
    print('base plane tilt x %.2f deg y %.2f deg offset %+.1f mm support %.0f%% cells %d' % (np.degrees(np.arctan(bp[0])), np.degrees(np.arctan(bp[1])), bp[2], 100 * inl.mean(), bestn // 10**7))
    np.save(f'{O}/mrfbase{pi}.npy', bp)
print('BP iters', it + 1, 'nodes', len(ids), 'edges', len(E), 'HP nodes', int((use_hp & valid).sum()))
# 仕上げ 1：正射画像を案内にした guided filter（半径 4 mm）で区画（2.5 mm）の境を写真の輪郭（枠の角の欠け・円の縁・ホーン）に合わせる。
# 案内は網の目などの細かい模様を消した「形の輪郭だけ」の画像にする（模様が高さに写るのを防ぐ）
def gfilt(I, p, r, eps):
    bf = lambda a: cv2.boxFilter(a, -1, (2 * r + 1, 2 * r + 1)); mI, mp = bf(I), bf(p)
    ga = (bf(I * p) - mI * mp) / (bf(I * I) - mI * mI + eps); return bf(ga) * I + bf(mp - ga * mI)
gimg = cv2.imread(f'{O}/ortho{pi}.png')
nanm = np.isnan(out)
if gimg is not None and '--nogf' not in sys.argv:
    g8 = cv2.createCLAHE(2, (8, 8)).apply(cv2.cvtColor(gimg, cv2.COLOR_BGR2GRAY))
    g8 = cv2.medianBlur(g8, 2 * int(1.4 / mm) + 1)            # 網の目（約 2 mm 周期）より大きい窓
    g8 = cv2.bilateralFilter(g8, 2 * int(1.5 / mm) + 1, 25, 1.5 / mm)
    out = gfilt(g8.astype(np.float32) / 255, np.nan_to_num(out, nan=0), int(4 / mm), 3e-4)
# 仕上げ 2：小さな飛び（周りの 21 mm の中央値から 3 mm 超、面積 400 mm² 未満の島）は誤りとみて周りの面で埋める
# （網越しのドームのクレーター、床の映り込み）。大きな凹み（ダクトなど）は残る
if '--keepislands' not in sys.argv:
    p0 = np.nan_to_num(out, nan=0).astype(np.float32); sml = cv2.resize(p0, (int(W * mm), int(H * mm)), interpolation=cv2.INTER_AREA)
    q = np.clip((sml + 40) * 3, 0, 255).astype(np.uint8); medf = cv2.resize(cv2.medianBlur(q, 21).astype(np.float32) / 3 - 40, (W, H), interpolation=cv2.INTER_LINEAR)
    dev = p0 - medf; bw = int(12 / mm); yy2, xx2 = np.mgrid[0:H, 0:W]; nearb = (xx2 < bw) | (yy2 < bw) | (xx2 >= W - bw) | (yy2 >= H - bw)
    isl = np.zeros((H, W), bool); nfill = 0
    for sign in (-1, 1):  # 凹み：どこでも。出っ張り：面の縁 12 mm に触れるものだけ（ホーンなど本物の出っ張りは残す）
        nl, cl, st, _ = cv2.connectedComponentsWithStats((sign * dev > 3).astype(np.uint8), connectivity=8)
        for k in range(1, nl):
            if st[k, cv2.CC_STAT_AREA] * mm * mm >= 400: continue
            m = cl == k
            if sign > 0 and not (m & nearb).any(): continue
            isl |= m; nfill += 1
    wf = cv2.GaussianBlur(cv2.dilate(isl.astype(np.uint8), np.ones((2 * int(2 / mm) + 1,) * 2, np.uint8)).astype(np.float32), (0, 0), 1.5 / mm)
    out = wf * medf + (1 - wf) * p0; print('islands filled %d (%.1f cm2)' % (nfill, isl.sum() * mm * mm / 100))
# 仕上げ 2b：面の縁 12 mm の帯に大半（70% 以上）が収まる、板から ±3 mm 超の塊は板（0）に戻す。
# 角の丸みや縁の外に写る背景（カーテン・床）が格子の四角い角に入り込んだもの。ホーンなど内側へ伸びる本物の形は帯の外が多いので残る
if '--keepedge' not in sys.argv and TAG == '':
    p0 = np.nan_to_num(out, nan=0).astype(np.float32); bw = int(12 / mm); yy2, xx2 = np.mgrid[0:H, 0:W]
    nearb = (xx2 < bw) | (yy2 < bw) | (xx2 >= W - bw) | (yy2 >= H - bw); eg = np.zeros((H, W), bool); ne = 0
    nl, cl, st, _ = cv2.connectedComponentsWithStats((np.abs(p0) > 3).astype(np.uint8), connectivity=8)
    for k in range(1, nl):
        m = cl == k
        if (m & nearb).sum() >= 0.7 * st[k, cv2.CC_STAT_AREA]: eg |= m; ne += 1
    wf = cv2.GaussianBlur(cv2.dilate(eg.astype(np.uint8), np.ones((2 * int(2 / mm) + 1,) * 2, np.uint8)).astype(np.float32), (0, 0), 1.5 / mm)
    out = (1 - wf) * p0; print('edge blobs to board %d (%.1f cm2)' % (ne, eg.sum() * mm * mm / 100))
# 仕上げ 3：高さ自身を案内にした guided filter（半径 3 mm、ε=(0.8 mm)²）で面の中のざらつきをならす。2 mm 以上の段は残る
if '--nosmooth' not in sys.argv:
    p0 = np.nan_to_num(out, nan=0).astype(np.float32); out = gfilt(p0, p0, int(3 / mm), 0.8 ** 2)
out = out.astype(np.float32); out[nanm] = np.nan
vals, cnts = np.unique(np.round(out[~np.isnan(out)]), return_counts=True)
top = sorted(zip(cnts * mm * mm / 100, vals), reverse=True)[:8]
print('area by height:', '  '.join('%+.0f mm %.1f cm2' % (v, c) for c, v in top))
np.save(f'{O}/mrf{pi}{TAG}.npy', out)
v = np.clip((np.nan_to_num(out, nan=-40) + 20) / 35, 0, 1); c = cv2.applyColorMap((v * 255).astype(np.uint8), cv2.COLORMAP_JET); c[np.isnan(out)] = 40
bd = np.zeros((H, W), bool); bd[:, 1:] |= out[:, 1:] != out[:, :-1]; bd[1:, :] |= out[1:, :] != out[:-1, :]
vis = cv2.cvtColor(sm, cv2.COLOR_GRAY2BGR); vis[bd] = (0, 255, 255)
cv2.imwrite(f'{O}/mrf{pi}{TAG}.png', np.hstack([vis, c]))
