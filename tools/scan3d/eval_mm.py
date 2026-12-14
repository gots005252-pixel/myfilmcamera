#!/usr/bin/env python3
"""3D スキャンの誤差を mm で測る（v0.77.1）。許容 3 mm を判定する。

使い方: python3 eval_mm.py <Scan_dir> <harness_out_dir> [views=30] [--save] [--glb=model.glb|textured.glb]

測り方（測量の考え方：基準点と検証点を独立に）
 A. 基準点（調整の 3D 点）から面までの距離。3 枚以上から見え、交会角から推定した精度が 1 mm 以内の物の上の点だけ。
    点の精度 σ ≈ σ_px·Z / (f·sin θ)（θ：視線の最大交会角）。
 B. 検証写真（仕上げに使わなかった写真）の輪郭。写真ごとに空間後方交会（基準点との照合 → PnP の RANSAC → LM）で
    姿勢を独立に求め（ARCore の姿勢は使わない）、模型の輪郭と写真の物の輪郭（GrabCut）の距離を、その奥行きで mm にする。
出力：A_med/A_p90/A_in3（3 mm 以内の割合）, A_bias（符号つき：+ は面が点より外）, B_med/B_p90/B_in3, B_reproj（後方交会の残差 px）
"""
import sys, os, json
import numpy as np, cv2
from scipy.spatial import cKDTree
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, rot_of

def sample_mesh(pos, idx, n=400000, seed=0):
    tri = pos[idx]; a = np.linalg.norm(np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0]), axis=1) / 2
    rng = np.random.default_rng(seed); f = rng.choice(len(idx), n, p=a / a.sum())
    r1 = np.sqrt(rng.random(n)); r2 = rng.random(n)
    p = (1 - r1)[:, None] * tri[f, 0] + (r1 * (1 - r2))[:, None] * tri[f, 1] + (r1 * r2)[:, None] * tri[f, 2]
    nrm = np.cross(tri[f, 1] - tri[f, 0], tri[f, 2] - tri[f, 0]); nrm /= np.linalg.norm(nrm, axis=1, keepdims=True) + 1e-12
    return p, nrm

def project(X, R, t, K):
    fx, fy, cx, cy, k1, k2 = K
    pc = (X - t) @ R; z = pc[:, 2]
    x = pc[:, 0] / z; y = pc[:, 1] / z; r2 = x * x + y * y; d = 1 + k1 * r2 + k2 * r2 * r2
    return np.stack([fx * x * d + cx, fy * y * d + cy], 1), z

def main():
    scan, hout = sys.argv[1], sys.argv[2]
    nviews = int(sys.argv[3]) if len(sys.argv) > 3 and sys.argv[3].isdigit() else 30
    save = '--save' in sys.argv
    glbn = next((a[6:] for a in sys.argv if a.startswith('--glb=')), 'textured.glb')
    fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
    K = [fx, fy, cx, cy, k1, k2]
    poses = {}; order = []
    for ln in open(os.path.join(hout, 'poses.txt')):
        a = ln.split()
        if a[0] == 'K': continue
        poses[a[0]] = (rot_of([float(x) for x in a[1:10]]), np.array([float(x) for x in a[10:13]])); order.append(a[0])
    obs = np.loadtxt(os.path.join(hout, 'obs.txt'))
    mesh = next((a[7:] for a in sys.argv if a.startswith('--mesh=')), None)
    if mesh: z_ = np.load(mesh); pos, idx = z_['pos'].astype(np.float64), z_['idx'].astype(np.int64)
    else: pos, idx, _, _, _ = load_glb(os.path.join(hout, glbn))
    lo, hi = pos.min(0), pos.max(0)
    # ---- A. 基準点
    key = np.round(obs[:, 3:6], 7); uk, inv = np.unique(key, axis=0, return_inverse=True); inv = inv.ravel()
    cams = np.array([poses[order[int(i)]][1] for i in obs[:, 0]])
    rows = []
    for k in range(len(uk)):
        m = inv == k
        if m.sum() < 3: continue
        X = uk[k]
        if not ((X > lo - 0.002).all() and (X < hi + 0.002).all()) or X[1] < lo[1] + 0.008: continue  # 物の箱の中・床より 8 mm 上
        v = cams[m] - X; Z = np.linalg.norm(v, axis=1); v /= Z[:, None]
        c = np.clip(v @ v.T, -1, 1); th = np.arccos(c.min())
        sig = 0.7 * Z.mean() / fx / max(np.sin(th), 1e-3)
        if sig < 0.001: rows.append((X, sig))
    S, N = sample_mesh(pos, idx)
    tree = cKDTree(S)
    res = {}
    if rows:
        P = np.array([r[0] for r in rows]); d, j = tree.query(P)
        sgn = np.sign(((S[j] - P) * N[j]).sum(1))  # + : 面が点より外（法線の向き）
        dm = d * 1000
        if os.environ.get('ADUMP'):
            for X_, d_, s_, n_ in zip(P, dm, sgn, N[j]): print('A', np.round(X_*1000).astype(int), round(float(d_*s_),1), np.round(n_,1))
        res.update(A_n=len(P), A_med=float(np.median(dm)), A_p90=float(np.percentile(dm, 90)), A_in3=float((dm <= 3).mean()),
                   A_bias=float(np.median(sgn * dm)), A_sig=float(np.median([r[1] for r in rows]) * 1000))
    # ---- B. 検証写真：空間後方交会 → 輪郭（GrabCut）
    js = json.load(open(os.path.join(scan, 'scan.json'))); photos = js['photos']
    used = set(order)
    hold = [p for p in photos if p['file'] not in used]
    sp = next((a[8:] for a in sys.argv if a.startswith('--split=')), None)
    if len(hold) > nviews: hold = [hold[round(k * (len(hold) - 1) / (nviews - 1))] for k in range(nviews)]
    sift = cv2.SIFT_create(4000)
    W = int(WW); Hh = round(W * 9 / 16)
    def gray(f): return cv2.resize(cv2.imread(os.path.join(scan, f), 0), (W, Hh), interpolation=cv2.INTER_AREA)
    # 使った写真の SIFT に 3D をつける（obs の u,v から 1.5 px 以内）
    ref = {}
    tnum = {p['file']: p['timeNs'] for p in photos}
    for ii, f in enumerate(order):
        o = obs[obs[:, 0] == ii]
        if len(o) < 20: continue
        kp, de = sift.detectAndCompute(gray(f), None)
        if de is None: continue
        pts = np.float32([k.pt for k in kp]); t2 = cKDTree(o[:, 1:3]); dd, jj = t2.query(pts)
        m = dd < 1.5
        if m.sum() >= 20: ref[f] = (de[m], o[jj[m], 3:6])
    bf = cv2.BFMatcher()
    Km = np.array([[fx, 0, cx], [0, fy, cy], [0, 0, 1]]); dist = np.array([k1, k2, 0, 0])
    B = []; rep = []; Bs = []; Hb = []; Hm = []; Eb = []; Ea = []
    outd = os.path.join(hout, 'eval' + ('_' + os.path.basename(mesh)[:-4] if mesh else '')); os.makedirs(outd, exist_ok=True)
    for hi_, p in enumerate(hold):
        if sp == 'even' and hi_ % 2: continue
        if sp == 'odd' and not hi_ % 2: continue
        g = gray(p['file']); kp, de = sift.detectAndCompute(g, None)
        if de is None: continue
        near = sorted(ref, key=lambda f: abs(tnum[f] - p['timeNs']))[:4]
        P2, P3 = [], []
        for f in near:
            for a, b in bf.knnMatch(de, ref[f][0], 2):
                if a.distance < 0.75 * b.distance: P2.append(kp[a.queryIdx].pt); P3.append(ref[f][1][a.trainIdx])
        if len(P2) < 30: continue
        P2 = np.float64(P2); P3 = np.float64(P3)
        ok, rv, tv, inl = cv2.solvePnPRansac(P3, P2, Km, dist, reprojectionError=2.0, iterationsCount=500, flags=cv2.SOLVEPNP_EPNP)
        if not ok or inl is None or len(inl) < 25: continue
        inl = inl.ravel(); rv, tv = cv2.solvePnPRefineLM(P3[inl], P2[inl], Km, dist, rv, tv)
        pr, _ = cv2.projectPoints(P3[inl], rv, tv, Km, dist); r = np.linalg.norm(pr.reshape(-1, 2) - P2[inl], axis=1)
        Rcw = cv2.Rodrigues(rv)[0]; R = Rcw.T; t = (-R @ tv).ravel()
        uv, z = project(pos, R, t, K)
        if (z <= 0.05).any(): continue
        mask = np.zeros((Hh, W), np.uint8)
        for f3 in idx: cv2.fillConvexPoly(mask, np.round(uv[f3] * 8).astype(np.int32), 1, cv2.LINE_8, 3)
        if mask.sum() < 800 or mask[:3].any() or mask[-3:].any() or mask[:, :3].any() or mask[:, -3:].any(): continue  # 物が写真からはみ出す
        col = cv2.resize(cv2.imread(os.path.join(scan, p['file'])), (W, Hh), interpolation=cv2.INTER_AREA)
        gc = np.full((Hh, W), cv2.GC_PR_BGD, np.uint8)
        gc[cv2.dilate(mask, np.ones((61, 61), np.uint8)) == 0] = cv2.GC_BGD
        gc[mask > 0] = cv2.GC_PR_FGD; gc[cv2.erode(mask, np.ones((31, 31), np.uint8)) > 0] = cv2.GC_FGD
        bg = np.zeros((1, 65)); fg = np.zeros((1, 65))
        cv2.grabCut(col, gc, None, bg, fg, 4, cv2.GC_INIT_WITH_MASK)
        seg = ((gc == cv2.GC_FGD) | (gc == cv2.GC_PR_FGD)).astype(np.uint8)
        n, lab, st, _ = cv2.connectedComponentsWithStats(seg)
        if n > 1: seg = (lab == 1 + np.argmax(st[1:, 4])).astype(np.uint8)
        cm = mask - cv2.erode(mask, np.ones((3, 3), np.uint8)); cs = seg - cv2.erode(seg, np.ones((3, 3), np.uint8))
        dts = cv2.distanceTransform(1 - cs, cv2.DIST_L2, 5); dtm = cv2.distanceTransform(1 - cm, cv2.DIST_L2, 5)
        # 床から 15 mm までの帯（影・ケーブルが切り抜きに混ざる）を除いた輪郭
        low = np.zeros((Hh, W), np.uint8); fl = pos[:, 1].min()
        for f3 in idx:
            if pos[f3, 1].max() < fl + 0.015: cv2.fillConvexPoly(low, np.round(uv[f3] * 8).astype(np.int32), 1, cv2.LINE_8, 3)
        low = cv2.dilate(low, np.ones((7, 7), np.uint8))
        hcm = (cm > 0) & (low == 0); hcs = (cs > 0) & (low == 0)
        if hcm.sum() > 50:
            Hb.append(np.median(np.where(seg[hcm] > 0, -1.0, 1.0) * dts[hcm]) * np.median(z) / fx * 1000)
            Hm.append(np.median(np.concatenate([dts[hcm], dtm[hcs]])) * np.median(z) / fx * 1000)
        # E：GrabCut を使わず、模型の輪郭の法線に沿って写真の明暗の段差を探す（+ = 写真の縁が外＝模型が細い）
        ys, xs = np.nonzero(hcm); sm = cv2.GaussianBlur(mask.astype(np.float32), (9, 9), 2)
        gx = cv2.Sobel(sm, cv2.CV_32F, 1, 0); gy = cv2.Sobel(sm, cv2.CV_32F, 0, 1)
        lum = cv2.GaussianBlur(cv2.cvtColor(col, cv2.COLOR_BGR2GRAY).astype(np.float32), (3, 3), 0.8)
        offs = np.arange(-15, 15.5, 0.5); eo = []
        for y0, x0 in zip(ys[::3], xs[::3]):
            nx, ny = -gx[y0, x0], -gy[y0, x0]; nn = np.hypot(nx, ny)
            if nn < 1e-3: continue
            nx /= nn; ny /= nn
            px = x0 + offs * nx; py = y0 + offs * ny
            if px.min() < 1 or py.min() < 1 or px.max() > W - 2 or py.max() > Hh - 2: continue
            prof = cv2.remap(lum, px.astype(np.float32)[None], py.astype(np.float32)[None], cv2.INTER_LINEAR)[0]
            d = np.diff(prof)  # 外へ向かって明るくなる（黒い物→明るい床）
            k = np.argmax(np.abs(d))
            if abs(d[k]) < 6: continue
            eo.append((offs[k] + offs[k + 1]) / 2)
        if len(eo) > 30: Eb.append(np.median(eo) * np.median(z) / fx * 1000); Ea.append(np.median(np.abs(eo)) * np.median(z) / fx * 1000)
        sb = np.where(seg[cm > 0] > 0, -1.0, 1.0) * dts[cm > 0]  # + : 模型の輪郭が物の外（太い）
        dpx = np.concatenate([dts[cm > 0], dtm[cs > 0]])  # 両方向（ハウスドルフ型の対称距離）
        Zc = np.median(z); mm = dpx * Zc / fx * 1000
        B.append(mm); rep.append(np.median(r)); Bs.append(np.median(sb) * Zc / fx * 1000)
        if save:
            ov = col.copy(); ov[cm > 0] = (0, 0, 255); ov[cs > 0] = (0, 255, 0)
            cv2.imwrite(os.path.join(outd, os.path.basename(p['file'])), ov)
    if B:
        per = np.array([np.median(b) for b in B]); allb = np.concatenate(B)
        res.update(B_views=len(B), B_med=float(np.median(per)), B_p90=float(np.percentile(allb, 90)), B_in3=float((allb <= 3).mean()),
                   B_bias=float(np.median(Bs)), B_reproj=float(np.median(rep)), H_med=float(np.median(Hm)), H_bias=float(np.median(Hb)))
        if Eb: res.update(E_views=len(Eb), E_med=float(np.median(Ea)), E_bias=float(np.median(Eb)), E_bias_each=[round(x, 1) for x in Eb])
    print(' '.join('%s %s' % (k, ('%.3f' % v) if isinstance(v, float) else v) for k, v in res.items()))
    json.dump(res, open(os.path.join(outd, 'summary.json'), 'w'))

if __name__ == '__main__':
    main()
