"""v0.91 試作：平面の正射画像（いちばん正面の写真を平面へ射影変換）と、凹凸の計測（rel*.bin）を同じ格子で並べる。
使い方: python3 -I ortho.py <Scan_dir> <Harness 出力（reldump も同じ所）> <平面番号> [倍率=4]
出力: <out>/ortho<pi>.png（灰色ではなく色）、<out>/ortho<pi>.npz（img、hm、各基準の地図と確からしさ、foot）"""
import sys, struct, numpy as np, cv2
S, O, pi = sys.argv[1], sys.argv[2], int(sys.argv[3]); up = int(sys.argv[4]) if len(sys.argv) > 4 else 4
g = [float(x) for x in open(f'{O}/geo{pi}.txt').read().split()]
o, e1, e2, n = np.array(g[0:3]), np.array(g[3:6]), np.array(g[6:9]), np.array(g[9:12]); res = g[13]
b = open(f'{O}/rel{pi}.bin', 'rb').read(); w, h, m = struct.unpack('>3i', b[:12])
a = np.frombuffer(b[12:], '>f4').astype(np.float32)
hm = a[:w*h].reshape(h, w); refs = [(a[w*h*(1+2*i):w*h*(2+2*i)].reshape(h, w), a[w*h*(2+2*i):w*h*(3+2*i)].reshape(h, w)) for i in range(m)]
fx, fy, cx, cy, k1, k2, W0 = [float(x) for x in open(f'{O}/intr.txt').read().split()]
poses = []
for line in open(f'{O}/poses.txt'):
    p = line.split()
    if len(p) != 13: continue
    R = np.array(p[1:10], float).reshape(3, 3); t = np.array(p[10:13], float); poses.append((p[0], R, t))
cen = o + e1 * w * res / 2 + e2 * h * res / 2
def cosv(R, t): v = t - cen; return (v @ n) / np.linalg.norm(v)
order = sorted(poses, key=lambda q: -cosv(q[1], q[2]))[:6]
W, H = w * up, h * up
uu, vv = np.meshgrid((np.arange(W) + 0.5) / up, (np.arange(H) + 0.5) / up)
X = o + uu[..., None] * res * e1 + vv[..., None] * res * e2
# --relief：mrf.py の高さの地図（板＝0、mrfbase で平面 5 に戻す）の上に投影する（網などの出っ張りで写真がずれない）
if '--relief' in sys.argv:
    import os
    hm2 = np.load(f'{O}/mrf{pi}.npy'); bp = np.load(f'{O}/mrfbase{pi}.npy'); mmp = res * 1000 / up
    yy, xx = np.mgrid[0:H, 0:W]; hp5 = np.nan_to_num(hm2 + xx * mmp * bp[0] + yy * mmp * bp[1] + bp[2], nan=0)
    X = X + n * (hp5[..., None] / 1000)
ortho = np.zeros((H, W, 3), np.uint8); have = np.zeros((H, W), bool); used = []
if '--blend' in sys.argv:
    # 影・明るさの補正：正面寄り 6 枚を全面に投影 → 写真ごとの明るさの差（なだらかな比）をそろえ → 画素ごとの中央値（映り込みを除く）
    # → 照明のむら（σ 20 mm のぼかし）を 0.6 の強さで割って平らにする
    stk = []
    for f, R, t in order:
        im = cv2.imread(f'{S}/{f}'); s = im.shape[1] / W0
        K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
        im = cv2.undistort(im, K, np.array([k1, k2, 0, 0])); Xc = (X - t) @ R
        mx = (K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]).astype(np.float32); my = (K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]).astype(np.float32)
        ok = (mx >= 2) & (my >= 2) & (mx < im.shape[1] - 3) & (my < im.shape[0] - 3)
        wv = cv2.remap(im, mx, my, cv2.INTER_LINEAR).astype(np.float32); wv[~ok] = np.nan; stk.append(wv); used.append(f)
    stk = np.array(stk); med = np.nanmedian(stk, 0)
    sg = 20 / (res * 1000 / up)
    def lowp(a):
        m = ~np.isnan(a); v = cv2.GaussianBlur(np.where(m, a, 0), (0, 0), sg); c = cv2.GaussianBlur(m.astype(np.float32), (0, 0), sg)
        return v / np.maximum(c, 1e-3)
    for i in range(len(stk)):
        for ch in range(3):
            g = lowp(med[..., ch]) / np.maximum(lowp(stk[i, ..., ch]), 1); stk[i, ..., ch] *= g
    med = np.nanmedian(stk, 0); have = ~np.isnan(med[..., 0]); med = np.nan_to_num(med)
    Y = med.mean(2); ill = lowp(np.where(have, Y, np.nan)); k = (np.median(Y[have]) / np.maximum(ill, 1)) ** 0.6
    ortho = np.clip(med * k[..., None], 0, 255).astype(np.uint8)

for f, R, t in ([] if '--blend' in sys.argv else order):  # いちばん正面の写真から順に、まだ無い升を埋める
    im = cv2.imread(f'{S}/{f}'); s = im.shape[1] / W0
    K = np.array([[fx*s, 0, (cx+0.5)*s-0.5], [0, fy*s, (cy+0.5)*s-0.5], [0, 0, 1]])
    im = cv2.undistort(im, K, np.array([k1, k2, 0, 0]))
    Xc = (X - t) @ R
    mx = (K[0, 0] * Xc[..., 0] / Xc[..., 2] + K[0, 2]).astype(np.float32); my = (K[1, 1] * Xc[..., 1] / Xc[..., 2] + K[1, 2]).astype(np.float32)
    ok = (mx >= 2) & (my >= 2) & (mx < im.shape[1] - 3) & (my < im.shape[0] - 3) & ~have
    if not ok.any(): continue
    o2 = cv2.remap(im, mx, my, cv2.INTER_LINEAR); ortho[ok] = o2[ok]; have |= ok; used.append('%s %.3f %d' % (f, cosv(R, t), ok.sum()))
    if have.all(): break
f, R, t = order[0]
foot = ~np.isnan(hm) | np.any([~np.isnan(r) for r, c in refs], 0)
cv2.imwrite(f'{O}/ortho{pi}.png', ortho)
np.savez(f'{O}/ortho{pi}.npz', img=ortho, hm=hm, refs=np.array([r for r, c in refs]), conf=np.array([c for r, c in refs]), up=up, res=res)
print('photos', used, 'grid', w, h, '->', W, H)
