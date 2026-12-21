"""部品の形を正面の画像で決め、高さは領域ごとに滑らかな面を当てる（試作、ホーン用）。
高さの照合（mrf）は艶・遮りで壁がまだらになるが、正面から見た輪郭は画像（明暗・色・エッジ）で正確に取れる。
1) 対称軸：画像を左右に折り返して一致が最大の位置  2) 明るさの 3 群（k-means）  3) 外形：明るい群と軸の近くの暗い所を種に GrabCut（明るさ・エッジ・彩度）→ 折り返しで平均
   口＝外形の内側で明るい群でない、軸につながる所。左右の縁はエッジ（明るさが最も上がる位置）を縦の滑らかな曲線に当てて決める  4) 壁＝外形−口：輪郭を座標に t（口の縁 0 → 外形の縁 1）、z = 多項式(t, y) を Huber の IRLS で当てる
   画像の外形（折り返しの IoU≥0.85、GrabCut の境の揺れ ±1 mm 分）と口の縁（左右別々のエッジの差 ≤1 mm）が左右対称なら左右共通の面、そうでなければ左右別々。左だけ・右だけの面の差も表示。口の中は mrf の値をならして使う
使い方: python3 -I part.py <Harness 出力> <平面番号> x0 x1 y0 y1（正射画像の mm）[--symiou=0.85] [--symtol=1.5]
出力: mrf<pi>.npy を置き換え（元は mrf<pi>_raw.npy に保存）、part<pi>.png"""
import sys, numpy as np, cv2
O, pi = sys.argv[1], int(sys.argv[2]); bx = [float(a) for a in sys.argv[3:7]]
opt = lambda k, dv: float(next((a.split('=')[1] for a in sys.argv if a.startswith(f'--{k}=')), dv))
SYMTOL, SYMIOU = opt('symtol', 1.5), opt('symiou', 0.85)
img = cv2.imread(f'{O}/ortho{pi}.png'); raw = np.load(f'{O}/mrf{pi}.npy'); H, W = raw.shape
mm = float(np.load(f'{O}/sp{pi}.npz')['mm'])
np.save(f'{O}/mrf{pi}_raw.npy', raw)
x0, x1, y0, y1 = int(bx[0] / mm), int(bx[1] / mm), int(bx[2] / mm), min(H, int(bx[3] / mm))
c = img[y0:y1, x0:x1]; h = np.nan_to_num(raw[y0:y1, x0:x1]); ch, cw = h.shape
g = cv2.createCLAHE(3, (4, 4)).apply(cv2.cvtColor(c, cv2.COLOR_BGR2GRAY))
# 1) 対称軸（範囲の中心 ±6 mm、エッジの強さの画像で比べる＝照明の左右差に強い）
gm = cv2.GaussianBlur(cv2.magnitude(cv2.Sobel(g.astype(np.float32), cv2.CV_32F, 1, 0), cv2.Sobel(g.astype(np.float32), cv2.CV_32F, 0, 1)), (0, 0), 2)
best = (-2, cw / 2)
for ax in np.arange(cw / 2 - 6 / mm, cw / 2 + 6 / mm, 0.5):
    half = int(min(ax, cw - 1 - ax)); a = gm[:, int(ax - half):int(ax)]; b = gm[:, int(ax) + 1:int(ax) + 1 + half][:, ::-1]
    n = min(a.shape[1], b.shape[1]); r = np.corrcoef(a[:, -n:].ravel(), b[:, -n:].ravel())[0, 1] if n > 20 else -2
    if r > best[0]: best = (r, ax)
AX = best[1]
mirror = lambda m: cv2.remap(m.astype(np.float32), (2 * np.float32(AX) - np.arange(cw, dtype=np.float32))[None, :].repeat(ch, 0).astype(np.float32), np.arange(ch, dtype=np.float32)[:, None].repeat(cw, 1), cv2.INTER_NEAREST)
print('axis %.1f mm (corr %.2f)' % ((x0 + AX) * mm, best[0]))
# 2) 明るさ（強調前、対数）を 3 群に：暗い＝口の芯、中＝板、明るい＝艶のある壁（強調すると板と口が同じ灰色になる）
gr = cv2.GaussianBlur(cv2.cvtColor(c, cv2.COLOR_BGR2GRAY).astype(np.float32), (0, 0), 0.7 / mm); lg = np.log1p(gr)
_, km, ctr = cv2.kmeans(lg.reshape(-1, 1), 3, None, (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 50, 0.01), 5, cv2.KMEANS_PP_CENTERS)
order = np.argsort(ctr.ravel()); cls = np.argsort(order)[km.ravel()].reshape(ch, cw)  # 0 暗 1 中 2 明
print('brightness classes', np.round(np.expm1(np.sort(ctr.ravel())), 1))
# 3) 外形：GrabCut（明るさの対数・エッジ・彩度）。種：前景＝明るい群（外周 3 mm より内）と口、背景＝外周 2 mm
gc = np.full((ch, cw), cv2.GC_PR_BGD, np.uint8); e = int(3 / mm)
inside = np.zeros((ch, cw), bool); inside[e:-e, e:-e] = True
gc[(cls == 2) & inside] = cv2.GC_PR_FGD
gc[cv2.erode(((cls == 2) & inside).astype(np.uint8), np.ones((int(1.5 / mm) | 1,) * 2, np.uint8)) > 0] = cv2.GC_FGD
ax_i = int(round(AX)); gc[(cls == 0) & inside & (np.abs(np.arange(cw) - AX) < 3 / mm)[None, :]] = cv2.GC_FGD  # 軸の近くの暗い所（口）
e = int(2 / mm); gc[:e] = cv2.GC_BGD; gc[-e:] = cv2.GC_BGD; gc[:, :e] = cv2.GC_BGD; gc[:, -e:] = cv2.GC_BGD
bg_, fg_ = np.zeros((1, 65)), np.zeros((1, 65))
l8 = cv2.normalize(lg, None, 0, 255, cv2.NORM_MINMAX).astype(np.uint8)
cin = cv2.merge([l8, cv2.convertScaleAbs(cv2.Sobel(l8, cv2.CV_16S, 1, 0), alpha=0.5), cv2.cvtColor(c, cv2.COLOR_BGR2HSV)[..., 1]])
cv2.grabCut(cin, gc, None, bg_, fg_, 5, cv2.GC_INIT_WITH_MASK)
outer = (gc == cv2.GC_FGD) | (gc == cv2.GC_PR_FGD)
nl, cl, st, _ = cv2.connectedComponentsWithStats(outer.astype(np.uint8)); outer = cl == 1 + np.argmax(st[1:, 4])
outer_raw = outer.copy(); mo = mirror(outer) > .5; iou_raw = (outer & mo).sum() / max(1, (outer | mo).sum())  # 折り返して平均する前の左右の重なり
outer = cv2.GaussianBlur((outer.astype(np.float32) + mirror(outer)) / 2, (0, 0), 0.5 / mm) > 0.5
ff = (~outer).astype(np.uint8); cv2.floodFill(ff, np.zeros((ch + 2, cw + 2), np.uint8), (0, 0), 2); outer = outer | (ff == 1)
# 口：外形の内側（縁 1.5 mm を除く）で明るい群でない所のうち、軸につながるもの（壁の内側の縁＝暗→明の境で区切られる）
oi = cv2.erode(outer.astype(np.uint8), np.ones((int(1.5 / mm) * 2 + 1,) * 2, np.uint8)) > 0
dk = cv2.morphologyEx(((cls <= 1) & oi).astype(np.uint8), cv2.MORPH_OPEN, np.ones((int(1 / mm) | 1,) * 2, np.uint8))
nl, cl, st, _ = cv2.connectedComponentsWithStats(dk, connectivity=4)
cand = [k for k in range(1, nl) if (cl[:, ax_i] == k).sum() > 0.2 * ch]
mouth0 = np.isin(cl, cand); mouth0 = cv2.GaussianBlur((mouth0.astype(np.float32) + mirror(mouth0)) / 2, (0, 0), 0.5 / mm) > 0.5
# 口の左右の縁はエッジで決める：行ごとに軸から外へ、明るさ（対数）が最も強く上がる位置（左右を折り返して平均した断面）。
# 探す範囲は暗い芯（明るさの暗い群）の幅の −1.5〜+3 mm（広いと壁の途中の陰の境に掛かる）。位置の並びを縦の滑らかな曲線（4 次、Huber の IRLS）に当てる。上下の端は暗い領域のまま
ys_ = np.nonzero(mouth0.any(1))[0]; ytop, ybot = ys_.min(), ys_.max()
k0 = cv2.morphologyEx(((cls == 0) & mouth0).astype(np.uint8), cv2.MORPH_OPEN, np.ones((int(1 / mm) | 1,) * 2, np.uint8))  # 口の暗い芯
nl, cl, st, _ = cv2.connectedComponentsWithStats(k0, connectivity=4); core0 = np.isin(cl, [k for k in range(1, nl) if (cl[:, ax_i] == k).any()])
lgs = cv2.GaussianBlur(lg, (0, 0), 0.5 / mm)
sides = []
def edges(AX):
    rr = np.arange(0, int(min(AX, cw - 1 - AX))); er, ey, erl, mid = [], [], [], []; sides.clear()
    for y in range(ytop, ybot + 1):
        w0 = np.nonzero(core0[y])[0]
        if len(w0) == 0: continue
        r0 = (abs(w0.min() - AX) + abs(w0.max() - AX)) / 2
        lo, hi = int(max(2 / mm, r0 - 1.5 / mm)), int(min(len(rr) - 2, r0 + 3 / mm))
        if hi <= lo: continue
        pl = np.gradient(np.interp(AX - rr, np.arange(cw), lgs[y])); pr = np.gradient(np.interp(AX + rr, np.arange(cw), lgs[y]))
        rl, rr_ = lo + np.argmax(pl[lo:hi]), lo + np.argmax(pr[lo:hi]); sides.append((y, AX - rl, AX + rr_))
        er.append(lo + np.argmax((pl + pr)[lo:hi])); ey.append(y); erl.append(abs(rl - rr_)); mid.append(AX + (rr_ - rl) / 2)
    return er, ey, erl, mid
er, ey, erl, mid = edges(AX)
for _ in range(3):  # 軸を左右の縁の中点（行ごとの中央値）に直してやり直す
    AX2 = float(np.median(mid))
    if abs(AX2 - AX) < 0.25: break
    AX = AX2; er, ey, erl, mid = edges(AX)
print('axis refined %.1f mm' % ((x0 + AX) * mm))
mo = mirror(outer_raw) > .5; iou_raw = (outer_raw & mo).sum() / max(1, (outer_raw | mo).sum())  # 直した軸で外形の左右をもう一度
outer = cv2.GaussianBlur((outer_raw.astype(np.float32) + mirror(outer_raw)) / 2, (0, 0), 0.5 / mm) > 0.5
ff = (~outer).astype(np.uint8); cv2.floodFill(ff, np.zeros((ch + 2, cw + 2), np.uint8), (0, 0), 2); outer = outer | (ff == 1)
er, ey = np.array(er, float), np.array(ey, float); A_ = np.stack([((ey - ch / 2) / ch) ** i for i in range(5)], 1); w_ = np.ones(len(er))
for _ in range(15):
    cf_ = np.linalg.lstsq(A_ * w_[:, None] ** .5, er * w_ ** .5, rcond=None)[0]; e_ = er - A_ @ cf_; s_ = 1.4826 * np.median(np.abs(e_)) + 1e-6
    w_ = np.minimum(1, 1.345 * s_ / np.maximum(np.abs(e_), 1e-9))
yv = np.arange(ch); redge = np.stack([((yv - ch / 2) / ch) ** i for i in range(5)], 1) @ cf_
print('mouth edge: rows %d, fit residual median %.2f mm, half width top/mid/bottom %.1f/%.1f/%.1f mm' % (len(er), np.median(np.abs(e_)) * mm, redge[ytop] * mm, redge[(ytop + ybot) // 2] * mm, redge[ybot] * mm))
mouth = (np.abs(np.arange(cw)[None, :] - AX) < redge[:, None]) & (yv[:, None] >= ytop) & (yv[:, None] <= ybot)
mouth = mouth & (cv2.dilate(mouth0.astype(np.uint8), np.ones((int(3 / mm) | 1,) * 2, np.uint8)) > 0)
walls = outer & ~cv2.dilate(mouth.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool)
sym_iou = (outer & (mirror(outer) > .5)).sum() / max(1, (outer | (mirror(outer) > .5)).sum())
edge_lr = np.median(erl) * mm
print('mouth %.1f cm2, outer %.1f cm2, image left-right: outer IoU %.2f, mouth edges |L-R| median %.2f mm' % (mouth.sum() * mm * mm / 100, outer.sum() * mm * mm / 100, iou_raw, edge_lr))
# 4) 壁の面：画像で決めた輪郭を座標にする。行ごとに t＝(軸からの距離 − 口の縁) / (外形の縁 − 口の縁)（口の縁 0 → 外形の縁 1）、
#    口の上下より外の行は口の縁＝0。z = 多項式(t, y)（t は 4 次、y は 2 次）を Huber の IRLS で当てる
yy, xx = np.mgrid[0:ch, 0:cw]; Rr = np.abs(xx - AX)
# 口の上下の外では口の縁を 3 mm かけてなめらかに 0 へ（行が変わるところで t が跳ばないように）
dy = np.maximum(ytop - yv, yv - ybot).clip(0); ry = np.clip(redge[np.clip(yv, ytop, ybot)], 0, None)
rin = ry * np.clip(1 - dy / (3 / mm), 0, 1) ** 2 * (3 - 2 * np.clip(1 - dy / (3 / mm), 0, 1))
rout = np.array([np.abs(np.nonzero(outer[y])[0] - AX).max() if outer[y].any() else 1 for y in range(ch)], float)
from scipy.ndimage import median_filter  # 外形の縁の行ごとの揺れ（GrabCut の境）が t の横縞になるのを防ぐ
rout = cv2.GaussianBlur(median_filter(rout, int(2 / mm) | 1, mode='nearest').astype(np.float32)[:, None], (1, 0), 2 / mm).ravel()
T = np.clip((Rr - rin[:, None]) / np.maximum(rout - rin, 1)[:, None], 0, 1); Yn = (yy - ch / 2) / ch
def design(t, y): return np.stack([t ** i * y ** j for i in range(5) for j in range(3)], -1)
def fit(m):
    A = design(T[m], Yn[m]); z = h[m]; w = np.ones(len(z))
    for _ in range(15):
        cf = np.linalg.lstsq(A * w[:, None] ** .5, z * w ** .5, rcond=None)[0]; e_ = z - A @ cf; s = 1.4826 * np.median(np.abs(e_)) + 1e-6
        w = np.minimum(1, 1.345 * s / np.maximum(np.abs(e_), 1e-9))
    return cf, np.median(np.abs(e_))
core = cv2.erode(walls.astype(np.uint8), np.ones((int(1 / mm) * 2 + 1,) * 2, np.uint8)).astype(bool)
L, Rm = core & (xx < AX), core & (xx > AX)
cfL, eL = fit(L); cfR, eR = fit(Rm); cfB, eB = fit(core)
A = design(T, Yn); zL, zR, zB = A @ cfL, A @ cfR, A @ cfB
both = walls & (mirror(walls) > .5); dLR = np.abs(zL - zR)[both]
print('wall fit residual (median|e|) L %.2f R %.2f both %.2f mm; L-only vs R-only surfaces |diff| median %.2f p90 %.2f mm' % (eL, eR, eB, np.median(dLR), np.percentile(dLR, 90)))
# 正面の形（外形と口の縁）が画像で左右対称なら、左右共通の面を当てる（照合の左右差は艶・遮りの誤差とみる。Huber で外れた側は軽くなる）
if (iou_raw >= SYMIOU and edge_lr <= 1.0) or np.percentile(dLR, 90) <= SYMTOL: zw = zB; print('symmetric wall model used')
else: zw = np.where(xx < AX, zL, zR); print('sides fitted separately (image not symmetric)')
eb = np.abs(h - zB); print('joint fit residual median L %.2f R %.2f mm' % (np.median(eb[core & (xx < AX)]), np.median(eb[core & (xx > AX)])))
# 口の中：照合の値を口の領域だけでならす（中央値 2 mm → 平均 2 mm）
mz = h.copy(); mz[~mouth] = np.nan; med = np.nanmedian(mz)
mzf = cv2.blur(np.where(mouth, h, med).astype(np.float32), (int(2 / mm),) * 2)
newc = np.where(walls, zw, np.where(mouth, mzf, h)).astype(np.float32)
# 輪郭は画像のまま鋭く、境の 0.5 mm だけなじませる
wgt = cv2.GaussianBlur(outer.astype(np.float32), (0, 0), 0.5 / mm)
newc = wgt * newc + (1 - wgt) * h
out = raw.copy(); out[y0:y1, x0:x1] = np.where(np.isnan(raw[y0:y1, x0:x1]), np.nan, newc); np.save(f'{O}/mrf{pi}.npy', out)
vis = c.copy(); cnt, _ = cv2.findContours(outer.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE); cv2.drawContours(vis, cnt, -1, (0, 255, 0), 1)
cnt, _ = cv2.findContours(mouth.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE); cv2.drawContours(vis, cnt, -1, (0, 0, 255), 1)
cv2.line(vis, (ax_i, 0), (ax_i, ch - 1), (255, 255, 0), 1)
col = lambda z: cv2.applyColorMap(np.clip((z + 2) * 20, 0, 255).astype(np.uint8), cv2.COLORMAP_TURBO)
np.savez(f'{O}/part{pi}.npz', box=np.array([x0, y0, x1, y1]), ax=AX, sides=np.array(sides), outer=outer, mouth=mouth, walls=walls, h=h, mm=mm)  # 球の当てはめ（bowls.py）用
cv2.imwrite(f'{O}/part{pi}.png', np.hstack([vis, col(h), col(newc)]))
