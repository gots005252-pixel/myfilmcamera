#!/usr/bin/env python3
"""試作：連続値の輪郭の交わり（符号つき距離の頑健な組み合わせ）。v0.77.1 の実験用。

使い方: python3 sdfhull.py <Scan_dir> <harness_out_dir> <out.npz> [--voxel=1.5] [--stat=min|k2|trim] [--cutw=1280] [--init=textured.glb]
 1. 使った写真（poses.txt）ごとに、初めの模型の投影を手がかりに GrabCut で物を切り抜く（cutw 幅）
 2. 輪郭からの符号つき距離（内が +、画素）を、ボクセルの奥行きで mm にする：d = s·Z/f
 3. 写真の間で組み合わせる：min（交わりそのもの）、k2（2 番目に小さい＝1 枚の誤りに強い）、
    trim（下から 5% の順位の値＝枚数に比例した頑健さ）
 4. 0 の面をマーチングキューブ（線形補間でボクセル以下の位置）、床より下は切る
"""
import sys, os
import numpy as np, cv2
from skimage.measure import marching_cubes
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, rot_of

def arg(n, d): return next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--' + n + '=')), d)

def main():
    scan, hout, outp = sys.argv[1:4]
    vox = float(arg('voxel', '1.5')) / 1000; stat = arg('stat', 'k2'); cutw = int(arg('cutw', '1280'))
    fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
    sc = cutw / WW; K = [fx * sc, fy * sc, (cx + 0.5) * sc - 0.5, (cy + 0.5) * sc - 0.5, k1, k2]
    W = cutw; H = round(cutw * 9 / 16)
    views = []
    for ln in open(os.path.join(hout, 'poses.txt')):
        a = ln.split()
        if a[0] == 'K': continue
        views.append((a[0], rot_of([float(x) for x in a[1:10]]), np.array([float(x) for x in a[10:13]])))
    pos, idx, _, _, _ = load_glb(os.path.join(hout, arg('init', 'textured.glb')))
    floor = pos[:, 1].min()
    import re
    m_ = re.search(r'floor y (-?[0-9.]+)', open(os.path.join(hout, 'log.txt')).read())
    if m_ and arg('floor', 'fit') == 'fit': floor = float(m_.group(1))
    alpha = arg('alpha', '0') == '1'
    def proj(X, R, t):
        pc = (X - t) @ R; z = pc[:, 2]; x = pc[:, 0] / z; y = pc[:, 1] / z; r2 = x * x + y * y; d = 1 + K[4] * r2 + K[5] * r2 * r2
        return K[0] * x * d + K[2], K[1] * y * d + K[3], z
    cache = os.path.join(hout, 'sd_%d_%s_a%s.npz' % (cutw, arg('init', 'textured.glb'), arg('alpha', '0')))
    sds = []
    if os.path.exists(cache):
        z_ = np.load(cache); R_, t_, sd_ = z_['R'], z_['t'], z_['sd']; sds = [(R_[i], t_[i], sd_[i]) for i in range(len(R_))]; views = []
    for f, R, t in views:
        u, v, z = proj(pos, R, t)
        m = np.zeros((H, W), np.uint8)
        for f3 in idx: cv2.fillConvexPoly(m, np.round(np.stack([u[f3], v[f3]], 1) * 8).astype(np.int32), 1, cv2.LINE_8, 3)
        if m[:2].any() or m[-2:].any() or m[:, :2].any() or m[:, -2:].any() or m.sum() < 500: continue
        col = cv2.resize(cv2.imread(os.path.join(scan, f)), (W, H), interpolation=cv2.INTER_AREA)
        d = max(6, int(np.sqrt(m.sum()) * 0.08))
        gc = np.full((H, W), cv2.GC_PR_BGD, np.uint8)
        gc[cv2.dilate(m, np.ones((4 * d + 1, 4 * d + 1), np.uint8)) == 0] = cv2.GC_BGD
        gc[m > 0] = cv2.GC_PR_FGD; gc[cv2.erode(m, np.ones((2 * d + 1, 2 * d + 1), np.uint8)) > 0] = cv2.GC_FGD
        cv2.grabCut(col, gc, None, np.zeros((1, 65)), np.zeros((1, 65)), 4, cv2.GC_INIT_WITH_MASK)
        seg = ((gc == cv2.GC_FGD) | (gc == cv2.GC_PR_FGD)).astype(np.uint8)
        n, lab, st, _ = cv2.connectedComponentsWithStats(seg)
        if n > 1: seg = (lab == 1 + np.argmax(st[1:, 4])).astype(np.uint8)
        if alpha:
            # 境目のボケを線形の混ざり（I = α·F + (1-α)·B）とみなし、近くの確かな物・背景の平均色から α を出して 0.5 で切り直す
            I = cv2.GaussianBlur(col, (3, 3), 0).astype(np.float32)
            sd0 = cv2.distanceTransform(seg, cv2.DIST_L2, 5) - cv2.distanceTransform(1 - seg, cv2.DIST_L2, 5)
            fin = ((sd0 >= 3) & (sd0 <= 8)).astype(np.float32); bin_ = ((sd0 <= -3) & (sd0 >= -8)).astype(np.float32)
            bx = lambda a: cv2.boxFilter(a, -1, (21, 21), normalize=False)
            nf = bx(fin) + 1e-3; nb = bx(bin_) + 1e-3
            F = np.stack([bx(I[..., c] * fin) / nf for c in range(3)], -1); Bc = np.stack([bx(I[..., c] * bin_) / nb for c in range(3)], -1)
            dFB = F - Bc; a_ = ((I - Bc) * dFB).sum(-1) / np.maximum((dFB * dFB).sum(-1), 1.0)
            ok = (np.abs(sd0) < 4) & (bx(fin) > 5) & (bx(bin_) > 5) & ((dFB * dFB).sum(-1) > 100)
            seg = np.where(ok, (a_ > 0.5).astype(np.uint8), seg).astype(np.uint8)
        # 穴を埋める（縁からつながらない背景）
        ff = (1 - seg).copy(); cv2.floodFill(ff, None, (0, 0), 2); seg[ff == 1] = 1
        # 符号つき距離（画素の中心で ±0.5 を引き、境目を 0 に）
        sd = cv2.distanceTransform(seg, cv2.DIST_L2, 5) - cv2.distanceTransform(1 - seg, cv2.DIST_L2, 5)
        sd = np.where(sd > 0, sd - 0.5, sd + 0.5).astype(np.float32)
        sds.append((R, t, sd))
    if views: np.savez(cache, R=np.array([a[0] for a in sds]), t=np.array([a[1] for a in sds]), sd=np.array([a[2] for a in sds]))
    print('views', len(sds), file=sys.stderr)
    lo = pos.min(0) - 0.012; hi = pos.max(0) + 0.012; lo[1] = floor
    n = np.ceil((hi - lo) / vox).astype(int) + 1
    gx, gy, gz = [lo[i] + np.arange(n[i]) * vox for i in range(3)]
    X = np.stack(np.meshgrid(gx, gy, gz, indexing='ij'), -1).reshape(-1, 3)
    out = np.empty(len(X), np.float32)
    CH = 400000
    for a in range(0, len(X), CH):
        P = X[a:a + CH]; vals = np.full((len(sds), len(P)), np.nan, np.float32)
        for k, (R, t, sd) in enumerate(sds):
            u, v, z = proj(P, R, t)
            ok = (u >= 0) & (v >= 0) & (u <= W - 1) & (v <= H - 1) & (z > 0.05)
            m_ = len(u); pad = (-m_) % 1000
            uu = np.pad(u.astype(np.float32), (0, pad)).reshape(-1, 1000); vv = np.pad(v.astype(np.float32), (0, pad)).reshape(-1, 1000)
            s = cv2.remap(sd, uu, vv, cv2.INTER_LINEAR).ravel()[:m_]
            vals[k] = np.where(ok, s * z / K[0] * 1000, np.nan)
        cnt = (~np.isnan(vals)).sum(0)
        srt = np.sort(np.where(np.isnan(vals), np.inf, vals), 0)
        if stat == 'min': r = srt[0]
        elif stat == 'k2': r = srt[1]
        elif stat.startswith('m'):  # 一番小さい 1 枚（外れ値かもしれない）を除き、次の K 枚の平均（接する写真の平均で、最小値の偏りと雑音を減らす）
            Kk = int(stat[1:]); r = np.mean(srt[1:1 + Kk], 0)
        else:
            kk = np.maximum(1, np.floor(cnt * 0.05)).astype(int); r = srt[kk, np.arange(len(P))]
        r = np.where(cnt >= 6, r, -10.0); out[a:a + CH] = np.clip(r, -15, 15)
    vol = out.reshape(n)
    vol[:, 0, :] = np.minimum(vol[:, 0, :], -0.0)  # 床の面で閉じる
    vol = np.pad(vol, 1, constant_values=-15)
    v, f, _, _ = marching_cubes(vol, 0.0, spacing=(vox, vox, vox))
    v = v - vox + lo
    # 一番大きな塊
    from scipy.sparse import coo_matrix
    from scipy.sparse.csgraph import connected_components
    e = np.concatenate([f[:, [0, 1]], f[:, [1, 2]], f[:, [2, 0]]])
    nc, lab = connected_components(coo_matrix((np.ones(len(e)), (e[:, 0], e[:, 1])), shape=(len(v), len(v))))
    big = np.argmax(np.bincount(lab)); keep = lab[f[:, 0]] == big
    np.savez(outp, pos=v.astype(np.float32), idx=f[keep][:, ::-1].astype(np.int32), vol=out.reshape(n), lo=lo, vox=vox)
    print('tris', keep.sum(), 'grid', n, file=sys.stderr)

if __name__ == '__main__':
    main()
