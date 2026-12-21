# bake.py の標本から テクスチャ（拡散色・映り込み・照明を除いた色・平均）を作る。
# python3 finish.py <bake出力フォルダ>
import sys, json, numpy as np, cv2
O = sys.argv[1] + '/'
d = np.load(O + 'samples.npz'); Sc, Sw, ys, xs, T, Nm, Xm = (d[k] for k in ('Sc', 'Sw', 'ys', 'xs', 'T', 'Nm', 'Xm'))
M = np.load(O + 'mesh.npz'); TW, TH = int(M['TW']), int(M['TH']); pid = M['pid']
parts = json.load(open('parts.json'))
N, KS = Sw.shape
# 線形の明るさで扱う（sRGB → 線形）
lin = (Sc.astype(np.float32) / 255) ** 2.2
Y = lin @ np.array([0.0722, 0.7152, 0.2126], np.float32)  # BGR
o = np.argsort(Y, 1); w = np.take_along_axis(Sw, o, 1); c = np.take_along_axis(lin, o[..., None], 1)
cw = np.cumsum(w, 1); tot = cw[:, -1:] + 1e-12; lo = (cw - w) / tot; hi = cw / tot
def band(a, b):  # 重みの累積が [a,b] に入る分の加重平均
    ov = np.clip(np.minimum(hi, b) - np.maximum(lo, a), 0, None) * tot
    return (c * ov[..., None]).sum(1) / (ov.sum(1, keepdims=True) + 1e-12)
diff = band(0.25, 0.55); spec = np.clip(band(0.75, 0.95) - diff, 0, None)
mean = (c * w[..., None]).sum(1) / (w.sum(1, keepdims=True) + 1e-12)
nobs = (Sw > 0).sum(1); seen = nobs >= 2
print('seen', seen.mean(), 'median views', np.median(nobs))

# 照明の推定：黒い樹脂の面（箱・金具・ホーン）は同じ色と仮定し、明るさを法線の 2 次の球面調和で表す（Nm は模型座標、y＝上）
names = np.array([p['name'] for p in parts])[pid[T]]
body = seen & np.isin(names, ['箱', '固定金具', 'お椀 ×2（左右）', 'お椀の外側の D 面 ×2', 'ホーンの上下の犬走', 'のどの上下の凸の面（ラッパ形）'])
def sh(n):
    x, y, z = n[:, 0], n[:, 1], n[:, 2]
    return np.c_[np.ones_like(x), x, y, z]
# 法線の向きを外向きに（箱の中心から外へ）
cen = np.array([67.95, 91.75, -57.45], np.float32)
Ns = Nm * np.sign(np.sum((Xm - cen) * Nm, 1, keepdims=True) + 1e-6)
Yd = diff @ np.array([0.0722, 0.7152, 0.2126], np.float32)
sel = body & (Yd > 1e-4)
coef, *_ = np.linalg.lstsq(sh(Ns[sel]), np.log(Yd[sel]), rcond=None)
L = np.exp(sh(Ns) @ coef); L /= np.exp(np.median(np.log(L[sel]))); L = np.clip(L, 0.5, 2.0)
r = np.log(Yd[sel]) - sh(Ns[sel]) @ coef
print('SH coef', coef.round(3), 'residual sd(log)', r.std().round(3), 'light range p5-p95', np.percentile(L[seen], [5, 95]).round(2))
alb = diff / L[:, None]

def tex(v, gain=1.0, name=''):
    im = np.zeros((TH, TW, 3), np.float32); im[ys, xs] = np.clip(v * gain, 0, 1) ** (1 / 2.2)
    m = np.zeros((TH, TW), np.uint8); m[ys[seen], xs[seen]] = 255
    im8 = (im * 255).astype(np.uint8)
    # 見えない画素：同じ部品の見えた画素の中央値 → 周りから inpaint
    hole = np.zeros((TH, TW), np.uint8); hole[ys[~seen], xs[~seen]] = 255
    for k in np.unique(pid[T[~seen]]):
        s_ = seen & (pid[T] == k); u_ = (~seen) & (pid[T] == k)
        if s_.any(): im8[ys[u_], xs[u_]] = np.median(im8[ys[s_], xs[s_]], 0)
    small = cv2.resize(im8, None, fx=.5, fy=.5, interpolation=cv2.INTER_AREA); hs = cv2.resize(hole, small.shape[1::-1], interpolation=cv2.INTER_NEAREST)
    inp = cv2.resize(cv2.inpaint(small, hs, 3, cv2.INPAINT_TELEA), (TW, TH))
    im8[hole > 0] = (im8[hole > 0].astype(np.int32) + inp[hole > 0]) // 2
    # 継ぎ目のにじみ止め：チャートの外へ広げる
    cov = np.zeros((TH, TW), np.uint8); cov[ys, xs] = 255
    for _ in range(6):
        dl = cv2.dilate(im8, np.ones((3, 3), np.uint8)); nc = cv2.dilate(cov, np.ones((3, 3), np.uint8))
        nw = (nc > 0) & (cov == 0); im8[nw] = dl[nw]; cov = nc
    cv2.imwrite(O + name, im8, [cv2.IMWRITE_JPEG_QUALITY, 88]); return im8
tex(diff, 1.0, 'diffuse.jpg'); tex(mean, 1.0, 'mean.jpg'); tex(spec, 4.0, 'spec.jpg'); tex(alb, 1.0, 'albedo.jpg')
# 照明の地図（確認用）
tex(np.repeat(L[:, None] * 0.35, 3, 1), 1.0, 'light.jpg')
np.save(O + 'shcoef.npy', coef)
# 部品ごとの映り込みの強さ（確認）
Ys = spec @ np.array([0.0722, 0.7152, 0.2126], np.float32)
for k in np.unique(pid[T]):
    s_ = seen & (pid[T] == k)
    if s_.sum() > 2000: print(f'{parts[k]["name"]:<28} 拡散 {np.median(Yd[s_]):.4f} 映り込み {np.median(Ys[s_]):.4f} 比 {np.median(Ys[s_]) / (np.median(Yd[s_]) + 1e-6):.2f} 視点 {np.median(nobs[s_]):.0f}')
