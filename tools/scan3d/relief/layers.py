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
CMIN = float(next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--cos=')), 0.6)); NVM = int(next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--views=')), 16))
views = sorted([q for q in poses if cosv(q[2]) >= CMIN], key=lambda q: -cosv(q[2]))[:NVM]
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
elif MODE == 'quant':
    # 網の向こうの層：高さ h で全写真を重ね、画素ごとに暗い方の半分（＝穴越しに奥が見えている標本。針金は明るい）だけを取る。
    # 奥の高さが正しいと暗い半分がそろう → ばらつき（分散）を区画で足し、手がかり（暗い半分の平均の勾配）で割ったものを費用にする
    sp = np.load(f'{O}/{SPF}')['sp']; NL = sp.max() + 1; L = sp.ravel()
    HS = np.arange(-40, 31, 1.0); sc = np.full((len(HS), NL), np.nan)
    for hi, h in enumerate(HS):
        X = X0 + n * h / 1000; st = []
        for im, K, R, t in ims:
            w, ok = proj(X, K, R, t, im); st.append(np.where(ok, w, np.nan))
        st = np.sort(np.array(st), 0); nv = (~np.isnan(st)).sum(0); k = np.maximum(nv // 2, 1)
        idx = np.arange(st.shape[0])[:, None, None]; lo = np.where(idx < k[None], st, np.nan)
        mu = np.nanmean(lo, 0); var = np.nanvar(lo, 0)
        gx = cv2.Sobel(np.nan_to_num(mu), cv2.CV_32F, 1, 0); gy = cv2.Sobel(np.nan_to_num(mu), cv2.CV_32F, 0, 1); tex = np.sqrt(gx * gx + gy * gy) + 1
        ok = (nv >= 6) & (np.asarray(h) < hG - 3)
        sv = np.bincount(L, np.where(ok, var, 0).ravel(), NL); stx = np.bincount(L, np.where(ok, tex, 0).ravel(), NL); c = np.bincount(L, ok.ravel().astype(float), NL)
        with np.errstate(invalid='ignore', divide='ignore'): sc[hi] = np.where(c > 50, -np.sqrt(sv / c) / (stx / c), np.nan)
        if hi % 10 == 0: print('h', h, flush=True)
    sc = sc.T; sc = sc - np.nanmean(sc, 1, keepdims=True); sc = sc / np.maximum(np.nanstd(sc, 1, keepdims=True), 1e-6) * 0.1   # 区画ごとに ZNCC と同じくらいの幅へ
    sc = np.where(np.isnan(sc), np.nanmin(sc, 1, keepdims=True) - 0.05, sc)   # 探さない高さ（網より手前）は一番悪い値に（BP が空欄を選ばないように）
    base = dict(np.load(f'{O}/{SPF}')); base['sc'] = np.array([sc, sc]); np.savez(f'{O}/sp{pi}_in.npz', **base); print('saved sp%d_in.npz (quant)' % pi)
elif MODE == 'fit':
    # 網のある所（穴の地図に網目の模様がある所）を決め、その中で奥の層の区画ごとの一番の高さに、なめらかな面（2 次の多項式）を
    # 外れ値に強い重み（IRLS）で当てる。区画ごとの値は数 mm ばらつくが、面としてならすと形（コーン）が出る
    dd = np.load(f'{O}/sp{pi}_in.npz'); sp, sc, HSs = dd['sp'], dd['sc'][0], dd['hs']
    # 網らしさ＝網目の周期（約 2.75 mm）の帯域の強さ ÷ 4 mm より細かい細部全体の強さ（ホーンの映り込みなどは帯域が違う）
    b1 = cv2.GaussianBlur(mesh, (0, 0), 0.5 / mm) - cv2.GaussianBlur(mesh, (0, 0), 1.0 / mm); b2 = mesh - cv2.GaussianBlur(mesh, (0, 0), 4 / mm)
    rat = cv2.GaussianBlur(b1 * b1, (0, 0), 4 / mm) / (cv2.GaussianBlur(b2 * b2, (0, 0), 4 / mm) + 1)
    thr = 0.5 * (np.median(rat) + np.percentile(rat, 99)); gm = (rat > thr).astype(np.uint8)
    nl, cl, st, _ = cv2.connectedComponentsWithStats(gm); k = 1 + np.argmax(st[1:, cv2.CC_STAT_AREA]); gm = (cl == k).astype(np.uint8)
    cs, _ = cv2.findContours(gm, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE); gm = np.zeros((H, W), np.uint8); cv2.drawContours(gm, cs, -1, 1, -1)   # 中の穴（ドーム）も埋める
    gm = cv2.morphologyEx(gm, cv2.MORPH_OPEN, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (int(8 / mm),) * 2)) > 0
    # 輪郭が楕円に近ければ（重なり 85% 以上）楕円に置き換える（丸いユニットの縁をきれいに）
    cs, _ = cv2.findContours(gm.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE); c0 = max(cs, key=cv2.contourArea)
    if len(c0) >= 5:
        el = np.zeros((H, W), np.uint8); cv2.ellipse(el, cv2.fitEllipse(c0), 1, -1); iou = (el.astype(bool) & gm).sum() / max((el.astype(bool) | gm).sum(), 1)
        print('guard outline ellipse IoU %.2f' % iou)
        if iou >= 0.85: gm = el.astype(bool)
    NL = sp.max() + 1; ys, xs = np.mgrid[0:H, 0:W]
    cnt = np.bincount(sp.ravel(), minlength=NL); inn = np.bincount(sp.ravel(), gm.ravel().astype(float), NL) / np.maximum(cnt, 1)
    cxn = np.bincount(sp.ravel(), xs.ravel(), NL) / np.maximum(cnt, 1) * mm; cyn = np.bincount(sp.ravel(), ys.ravel(), NL) / np.maximum(cnt, 1) * mm
    s0 = np.nan_to_num(sc, nan=-9); hb = HSs[s0.argmax(1)]; conf = np.clip(s0.max(1) - np.median(s0, 1), 0.01, None)
    use = (inn > 0.8) & (cnt > 0); hG5 = np.bincount(sp.ravel(), hG.ravel(), NL) / np.maximum(cnt, 1)
    use &= hb < hG5 - 3
    DEG = int(next((a.split("=", 1)[1] for a in sys.argv if a.startswith("--deg=")), 2))   # 2 次＝おわん形（3 次は縁で暴れた）
    gx0, gy0 = cxn[use].mean(), cyn[use].mean(); sx = max(cxn[use].std(), 1)
    AX = '--free' not in sys.argv   # 既定は軸対称：網の奥のユニットは丸い（中心＝網の領域の重心、高さは半径の 2 次式）。左右の撮り方の偏りで傾くのを防ぐ
    ys0, xs0 = np.nonzero(gm); gcx, gcy = xs0.mean() * mm, ys0.mean() * mm
    def basis(x, y):
        if AX: rr = np.hypot(x - gcx, y - gcy) / sx; return np.stack([rr ** i for i in range(DEG + 1)], -1)
        u, v = (x - gx0) / sx, (y - gy0) / sx; return np.stack([u ** i * v ** j for i in range(DEG + 1) for j in range(DEG + 1 - i)], -1)
    A = basis(cxn[use], cyn[use]); y = hb[use]; w = conf[use]
    for _ in range(15):
        coef = np.linalg.lstsq(A * w[:, None], y * w, rcond=None)[0]; r = y - A @ coef; sres = 1.4826 * np.median(np.abs(r)) + 0.5
        w = conf[use] / np.maximum(1, np.abs(r) / (2 * sres))
    inner = (basis(xs * mm, ys * mm) @ coef).astype(np.float32); inner = np.minimum(inner, hG - 1)
    bpl = xs * mm * bp[0] + ys * mm * bp[1] + bp[2]
    out = np.where(gm, inner - bpl, np.nan).astype(np.float32); np.save(f'{O}/inner{pi}.npy', out); np.save(f'{O}/guardmask{pi}.npy', gm)
    print('center (%.1f, %.1f) mm, ' % (gcx, gcy) + 'guard region %.1f cm2, regions used %d, robust residual %.1f mm, inliers %.0f%%' % (gm.sum() * mm * mm / 100, use.sum(), sres, 100 * np.mean(np.abs(r) < 2 * sres)))
elif MODE == 'texture':
    hI = toP5(np.load(f'{O}/inner{pi}.npy')).astype(np.float32); X = X0 + n[None, None] * (hI[..., None] / 1000)
    # 穴をはっきり通る標本（透け具合 0.35 未満は捨てる）だけで画素ごとの中央値（針金の残りと映り込みを除く）
    stk = []
    for (f, R, t), (_, K, _, _) in zip(views, ims):
        im = cv2.undistort(cv2.imread(f'{S}/{f}'), K, np.array([k1, k2, 0, 0])).astype(np.float32)
        w, ok = proj(X, K, R, t, im); tv = through(X, t) * ok; w[tv < 0.35] = np.nan; stk.append(w)
    stk = np.array(stk); wsum = (~np.isnan(stk[..., 0])).sum(0).astype(np.float32); col = np.nan_to_num(np.nanmedian(stk, 0)); wsum = np.maximum(wsum, 1e-3); col *= wsum[..., None]
    unit = np.clip(col / np.maximum(wsum, 1e-3)[..., None], 0, 255).astype(np.uint8)
    # 穴越しの標本が無い画素は周りから埋め（inpaint）、針金の名残りは 2 mm の中央値でならす（奥のコーンは模様が少ない）
    miss = (np.isnan(stk[..., 0]).all(0)).astype(np.uint8)
    unit = cv2.inpaint(unit, miss, 3, cv2.INPAINT_TELEA); unit = cv2.medianBlur(unit, 2 * int(1.0 / mm) + 1)
    cv2.imwrite(f'{O}/unit{pi}.png', unit); np.save(f'{O}/unitw{pi}.npy', wsum); print('unit texture, samples per pixel in guard region: median %.0f' % np.median(wsum[np.load(f'{O}/guardmask{pi}.npy')]))
