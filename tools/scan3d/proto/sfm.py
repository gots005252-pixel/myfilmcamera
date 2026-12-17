"""Stronger registration prototype: SIFT on all photos, exhaustive matching of overlapping views (epipolar check
with the current poses), long tracks via union-find, joint Levenberg-Marquardt BA with Schur complement.
usage: sfm.py <scan_dir> <harness_out> <out_dir> [--imw=1920] [--nf=6000] [--maxang=60] [--fixk] [--prior=0.02]
Writes poses.txt / intr.txt / obs.txt / ba.bin in harness format (WW kept from harness intr)."""
import sys, os, time, json, numpy as np, cv2
A = dict(a[2:].split('=') for a in sys.argv[4:] if a.startswith('--') and '=' in a); FL = set(a[2:] for a in sys.argv[4:] if '=' not in a)
scan, hout, outd = sys.argv[1], sys.argv[2], sys.argv[3]; os.makedirs(outd, exist_ok=True)
IMW = int(A.get('imw', 1920)); NF = int(A.get('nf', 6000)); MAXANG = float(A.get('maxang', 60))
fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
pf = A.get('poses', os.path.join(hout, 'poses.txt'))
lines = [l.split() for l in open(pf) if not l.startswith('K')]
names = [l[0] for l in lines]; R0 = np.array([np.array(l[1:10], float).reshape(3, 3) for l in lines]); C0 = np.array([np.array(l[10:13], float) for l in lines])
n = len(names)
s = IMW / WW; Kf = np.array([fx * s, fy * s, (cx + .5) * s - .5, (cy + .5) * s - .5, k1, k2])
# ---------------- features
cache = os.path.join(outd, 'feat_%d_%d.npz' % (IMW, NF))
t0 = time.time()
if os.path.exists(cache):
    z = np.load(cache, allow_pickle=True); KP = list(z['kp']); DE = list(z['de'])
else:
    sift = cv2.SIFT_create(nfeatures=NF, contrastThreshold=0.02)
    KP, DE = [], []
    for f in names:
        g = cv2.imread(os.path.join(scan, f.replace('stills/', 'photos/')), 0)
        if g.shape[1] != IMW: g = cv2.resize(g, (IMW, IMW * g.shape[0] // g.shape[1]), interpolation=cv2.INTER_AREA)
        kp, de = sift.detectAndCompute(g, None)
        KP.append(np.float32([k.pt for k in kp])); DE.append(de)
    np.savez(cache, kp=np.array(KP, dtype=object), de=np.array(DE, dtype=object))
print('features %.0f s, per image med %d' % (time.time() - t0, np.median([len(k) for k in KP])))
# ---------------- undistort helper (normalized coords)
def undist(pts, K):
    x = (pts[:, 0] - K[2]) / K[0]; y = (pts[:, 1] - K[3]) / K[1]; xu, yu = x.copy(), y.copy()
    for _ in range(8):
        r2 = xu * xu + yu * yu; d = 1 + K[4] * r2 + K[5] * r2 * r2; xu = x / d; yu = y / d
    return np.stack([xu, yu], 1)
NU = [undist(k, Kf) if len(k) else k for k in KP]
# ---------------- pairs
zax = R0[:, :, 2]
cand = []
for i in range(n):
    for j in range(i + 1, n):
        ang = np.degrees(np.arccos(np.clip(zax[i] @ zax[j], -1, 1)))
        if ang < MAXANG: cand.append((i, j))
print('candidate pairs', len(cand))
flann = cv2.FlannBasedMatcher(dict(algorithm=1, trees=4), dict(checks=64))
def essential(i, j):
    # world->cam: Xc = R^T (X - C); relative: X_j = R_j^T R_i X_i + R_j^T (C_i - C_j)
    Rij = R0[j].T @ R0[i]; tij = R0[j].T @ (C0[i] - C0[j])
    tx = np.array([[0, -tij[2], tij[1]], [tij[2], 0, -tij[0]], [-tij[1], tij[0], 0]])
    return tx @ Rij
EPI = float(A.get('epi', 4.0)) / Kf[0]     # in normalized units
matches = {}
t0 = time.time()
mcache = os.path.join(outd, 'match_%d_%d_%s_%s.npz' % (IMW, NF, A.get('maxang', 60), A.get('epi', 4.0)))
if os.path.exists(mcache):
    zz = np.load(mcache); matches = {tuple(map(int, k.split('_'))): zz[k] for k in zz.files}; cand = []
for (i, j) in cand:
    if DE[i] is None or DE[j] is None or len(DE[i]) < 20 or len(DE[j]) < 20: continue
    m1 = flann.knnMatch(DE[i], DE[j], k=2); m2 = flann.knnMatch(DE[j], DE[i], k=1)
    back = {m[0].queryIdx: m[0].trainIdx for m in m2 if m}
    pr = [(a.queryIdx, a.trainIdx) for a, b in (mm for mm in m1 if len(mm) == 2) if a.distance < 0.8 * b.distance and back.get(a.trainIdx) == a.queryIdx]
    if len(pr) < 15: continue
    pr = np.array(pr)
    E = essential(i, j)
    x1 = np.c_[NU[i][pr[:, 0]], np.ones(len(pr))]; x2 = np.c_[NU[j][pr[:, 1]], np.ones(len(pr))]
    Ex1 = x1 @ E.T; Etx2 = x2 @ E; num = (x2 * Ex1).sum(1)
    samp = num ** 2 / (Ex1[:, 0] ** 2 + Ex1[:, 1] ** 2 + Etx2[:, 0] ** 2 + Etx2[:, 1] ** 2)
    ok = samp < EPI ** 2
    if ok.sum() >= 12: matches[(i, j)] = pr[ok]
if not os.path.exists(mcache): np.savez(mcache, **{'%d_%d' % k: v for k, v in matches.items()})
print('matched pairs %d, matches %d, %.0f s' % (len(matches), sum(len(v) for v in matches.values()), time.time() - t0))
# ---------------- tracks (union-find over (img, feat))
base = np.cumsum([0] + [len(k) for k in KP]); parent = np.arange(base[-1])
def find(a):
    r = a
    while parent[r] != r: r = parent[r]
    while parent[a] != r: parent[a], a = r, parent[a]
    return r
for (i, j), pr in matches.items():
    for a, b in pr:
        ra, rb = find(base[i] + a), find(base[j] + b)
        if ra != rb: parent[rb] = ra
roots = np.array([find(a) for a in range(base[-1])])
img_of = np.searchsorted(base, np.arange(base[-1]), side='right') - 1
uniq, tid = np.unique(roots, return_inverse=True)
cnt = np.bincount(tid)
# drop tracks with two features in one image, keep length >= 2
key = tid * n + img_of; dup = np.bincount(key, minlength=len(uniq) * n)
bad = np.zeros(len(uniq), bool); bad[np.unique(tid[dup[key] > 1])] = True
keep_t = (cnt >= 2) & ~bad
sel = keep_t[tid]
obs_t = tid[sel]; obs_i = img_of[sel]; obs_f = np.arange(base[-1])[sel] - base[obs_i]
_, obs_t = np.unique(obs_t, return_inverse=True)
nT = obs_t.max() + 1
obs_uv = np.array([KP[i][f] for i, f in zip(obs_i, obs_f)])
L = np.bincount(obs_t)
print('tracks %d, obs %d, length hist' % (nT, len(obs_t)), np.bincount(np.minimum(L, 10)))
# ---------------- triangulate (linear, normalized)
def triangulate(Rs, Cs, ti, ii, nu):
    # per track: sum of (I - d d^T) over rays -> least squares point
    d = np.einsum('nij,nj->ni', Rs[ii], np.c_[nu, np.ones(len(nu))]); d /= np.linalg.norm(d, axis=1, keepdims=True)
    P = np.eye(3)[None] - d[:, :, None] * d[:, None, :]
    Am = np.zeros((nT, 3, 3)); bm = np.zeros((nT, 3))
    np.add.at(Am, ti, P); np.add.at(bm, ti, np.einsum('nij,nj->ni', P, Cs[ii]))
    X = np.linalg.solve(Am + 1e-12 * np.eye(3)[None], bm[..., None])[..., 0]
    # max ray angle per track
    return X
nu_obs = undist(obs_uv, Kf)
X = triangulate(R0, C0, obs_t, obs_i, nu_obs)
# ---------------- projection & BA (LM, Schur)
def rod(w):
    th = np.linalg.norm(w, axis=-1, keepdims=True); k = w / np.maximum(th, 1e-15); th = th[..., 0]
    Kx = np.zeros(w.shape[:-1] + (3, 3)); Kx[..., 0, 1] = -k[..., 2]; Kx[..., 0, 2] = k[..., 1]; Kx[..., 1, 0] = k[..., 2]; Kx[..., 1, 2] = -k[..., 0]; Kx[..., 2, 0] = -k[..., 1]; Kx[..., 2, 1] = k[..., 0]
    return np.eye(3) + np.sin(th)[..., None, None] * Kx + (1 - np.cos(th))[..., None, None] * (Kx @ Kx)
def proj_all(R, C, X, K, ii, ti):
    pc = np.einsum('nij,ni->nj', R[ii], X[ti] - C[ii]); z = pc[:, 2]
    x = pc[:, 0] / z; y = pc[:, 1] / z; r2 = x * x + y * y; d = 1 + K[4] * r2 + K[5] * r2 * r2
    return np.stack([K[0] * x * d + K[2], K[1] * y * d + K[3]], 1), pc
def residual(R, C, X, K):
    uv, pc = proj_all(R, C, X, K, obs_i, obs_t); return uv - obs_uv, pc
def jacobians(R, C, X, K):
    """d(uv)/d(w_cam (right-multiplied rotation), C, X, K)"""
    ii, ti = obs_i, obs_t
    Xw = X[ti] - C[ii]; pc = np.einsum('nij,ni->nj', R[ii], Xw)
    x, y, z = pc[:, 0], pc[:, 1], pc[:, 2]; xn = x / z; yn = y / z; r2 = xn * xn + yn * yn; d = 1 + K[4] * r2 + K[5] * r2 * r2
    dd = 2 * K[4] + 4 * K[5] * r2      # d d / d r2 * ... (d d/ dxn = dd * xn)
    # d(u,v)/d(xn,yn)
    J_n = np.zeros((len(x), 2, 2))
    J_n[:, 0, 0] = K[0] * (d + xn * dd * xn); J_n[:, 0, 1] = K[0] * xn * dd * yn
    J_n[:, 1, 0] = K[1] * yn * dd * xn; J_n[:, 1, 1] = K[1] * (d + yn * dd * yn)
    # d(xn,yn)/d pc
    J_p = np.zeros((len(x), 2, 3)); J_p[:, 0, 0] = 1 / z; J_p[:, 0, 2] = -x / z ** 2; J_p[:, 1, 1] = 1 / z; J_p[:, 1, 2] = -y / z ** 2
    J_uvp = J_n @ J_p                                       # n x 2 x 3
    Rt = np.transpose(R[ii], (0, 2, 1))                     # pc = R^T Xw  (R cam-to-world columns)
    JX = J_uvp @ Rt                                         # d/dX
    JC = -JX
    # rotation update R' = R rod(w): pc = rod(w)^T R^T Xw ~ (I - [w]x) pc  -> d pc/d w = [pc]x
    pcx = np.zeros((len(x), 3, 3)); pcx[:, 0, 1] = -z; pcx[:, 0, 2] = y; pcx[:, 1, 0] = z; pcx[:, 1, 2] = -x; pcx[:, 2, 0] = -y; pcx[:, 2, 1] = x
    Jw = J_uvp @ pcx
    JK = np.zeros((len(x), 2, 6))
    JK[:, 0, 0] = xn * d; JK[:, 0, 2] = 1; JK[:, 1, 1] = yn * d; JK[:, 1, 3] = 1
    JK[:, 0, 4] = K[0] * xn * r2; JK[:, 0, 5] = K[0] * xn * r2 * r2; JK[:, 1, 4] = K[1] * yn * r2; JK[:, 1, 5] = K[1] * yn * r2 * r2
    return np.concatenate([Jw, JC], 2), JX, JK
PRIOR = float(A.get('prior', 0.02)); FIXK = 'fixk' in FL; HUB = float(A.get('huber', 1.5))
def ba(R, C, X, K, iters=30):
    lam = 1e-3; nK = 0 if FIXK else 6
    def cost(R, C, X, K):
        r, pc = residual(R, C, X, K); e = np.hypot(r[:, 0], r[:, 1])
        w = np.where(e < HUB, 1.0, HUB / np.maximum(e, 1e-9)); rho = np.where(e < HUB, e * e, 2 * HUB * e - HUB * HUB)
        cp = ((C - C0) ** 2).sum() / PRIOR ** 2
        return rho.sum() + cp, r, w, pc
    c0, r, w, pc = cost(R, C, X, K)
    for it in range(iters):
        Jc, JX, JK = jacobians(R, C, X, K)
        sw = np.sqrt(w)[:, None, None]
        Jc = Jc * sw; JX = JX * sw; JK = JK * sw; rr = r * np.sqrt(w)[:, None]
        # blocks
        ii, ti = obs_i, obs_t
        Ucc = np.zeros((n, 6, 6)); np.add.at(Ucc, ii, np.einsum('nki,nkj->nij', Jc, Jc))
        Vpp = np.zeros((nT, 3, 3)); np.add.at(Vpp, ti, np.einsum('nki,nkj->nij', JX, JX))
        Wcp = np.einsum('nki,nkj->nij', Jc, JX)             # per obs 6x3
        gc = np.zeros((n, 6)); np.add.at(gc, ii, np.einsum('nki,nk->ni', Jc, rr))
        gp = np.zeros((nT, 3)); np.add.at(gp, ti, np.einsum('nki,nk->ni', JX, rr))
        # priors on camera centres
        Ucc[:, 3:, 3:] += np.eye(3) / PRIOR ** 2; gc[:, 3:] += (C - C0) / PRIOR ** 2
        # build reduced system over [cams(6n) + K(nK)]
        NN = 6 * n + nK
        S = np.zeros((NN, NN)); g = np.zeros(NN)
        Vd = Vpp + lam * (Vpp * np.eye(3)[None]) + 1e-9 * np.eye(3)[None]
        Vinv = np.linalg.inv(Vd)
        for c_ in range(n): S[6 * c_:6 * c_ + 6, 6 * c_:6 * c_ + 6] = Ucc[c_] + lam * np.diag(np.diag(Ucc[c_]))
        g[:6 * n] = gc.ravel()
        if nK:
            Ukk = np.einsum('nki,nkj->ij', JK, JK); Uck = np.zeros((n, 6, 6)); np.add.at(Uck, ii, np.einsum('nki,nkj->nij', Jc, JK))
            Wkp = np.zeros((nT, 6, 3)); np.add.at(Wkp, ti, np.einsum('nki,nkj->nij', JK, JX))
            S[6 * n:, 6 * n:] = Ukk + lam * np.diag(np.diag(Ukk)) + 1e-6 * np.eye(6)
            for c_ in range(n): S[6 * c_:6 * c_ + 6, 6 * n:] = Uck[c_]; S[6 * n:, 6 * c_:6 * c_ + 6] = Uck[c_].T
            g[6 * n:] = np.einsum('nki,nk->i', JK, rr)
        # Schur: S -= W V^-1 W^T ; W blocks per (cam, track) = sum over obs (only one obs per cam-track pair)
        WV = np.einsum('nij,njk->nik', Wcp, Vinv[ti])         # 6x3 per obs
        # cam-cam terms: for each track, pairs of its observations
        order = np.argsort(ti, kind='stable'); tsorted = ti[order]
        starts = np.searchsorted(tsorted, np.arange(nT)); ends = np.searchsorted(tsorted, np.arange(nT), side='right')
        # vectorize pairs: build all pairs within tracks
        Lt = ends - starts; maxL = Lt.max()
        pa, pb = [], []
        for a_ in range(maxL):
            for b_ in range(maxL):
                k = Lt > max(a_, b_)
                pa.append(order[starts[k] + a_]); pb.append(order[starts[k] + b_])
        pa = np.concatenate(pa); pb = np.concatenate(pb)
        blk = np.einsum('nij,nkj->nik', WV[pa], Wcp[pb])     # 6x6
        Scc = np.zeros((n, n, 6, 6)); np.add.at(Scc, (ii[pa], ii[pb]), blk)
        S[:6 * n, :6 * n] -= Scc.transpose(0, 2, 1, 3).reshape(6 * n, 6 * n)
        if nK:
            # K-cam: sum over obs of Wkp[t] V^-1 W_cp^T  -> (6 x 6) per cam
            WkV = np.einsum('tij,tjk->tik', Wkp, Vinv)          # per track 6x3
            blkk = np.einsum('nij,nkj->nik', WkV[ti], Wcp)      # per obs: K x cam
            Skc = np.zeros((n, 6, 6)); np.add.at(Skc, ii, blkk)
            for c_ in range(n): S[6 * n:, 6 * c_:6 * c_ + 6] -= Skc[c_]; S[6 * c_:6 * c_ + 6, 6 * n:] -= Skc[c_].T
            S[6 * n:, 6 * n:] -= np.einsum('tij,tkj->ik', WkV, Wkp)
            g[6 * n:] -= np.einsum('tij,tj->i', WkV, gp)
        gpV = np.einsum('tij,tj->ti', Vinv, gp)
        gcr = np.zeros((n, 6)); np.add.at(gcr, ii, np.einsum('nij,nj->ni', Wcp, gpV[ti]))
        g[:6 * n] -= gcr.ravel()
        S[np.arange(NN), np.arange(NN)] += 1e-3
        try: dx = -np.linalg.solve(S, g)
        except np.linalg.LinAlgError: lam *= 10; continue
        dc = dx[:6 * n].reshape(n, 6); dk = dx[6 * n:] if nK else np.zeros(6)
        # back substitute points: dp = -V^-1 (gp + W^T dc)
        Wtdc = np.zeros((nT, 3)); np.add.at(Wtdc, ti, np.einsum('nij,ni->nj', Wcp, dc[ii]))
        if nK: Wtdc += np.einsum('tij,i->tj', Wkp, dk)
        dp = -np.einsum('tij,tj->ti', Vinv, gp + Wtdc)
        R2 = R @ rod(dc[:, :3]); C2 = C + dc[:, 3:]; X2 = X + dp; K2 = K + (np.concatenate([dk]) if nK else 0)
        c1, r1, w1, pc1 = cost(R2, C2, X2, K2)
        if 'dbg' in FL: print('   try lam %.1e c0 %.1f c1 %.1f  |dc| %.2e |dp| %.2e  frac z>.05 %.5f  gnorm %.2e' % (lam, c0, c1, np.abs(dc).max(), np.abs(dp).max(), np.mean(pc1[:, 2] > 0.05), np.abs(g).max()))
        if c1 < c0 and np.mean(pc1[:, 2] > 0.05) > 0.999:
            R, C, X, K, r, w, pc = R2, C2, X2, K2, r1, w1, pc1
            rel = (c0 - c1) / c0; c0 = c1; lam = max(lam / 3, 1e-7)
            e = np.hypot(r[:, 0], r[:, 1])
            print('  it %d cost %.1f reproj med %.3f px  lam %.1e' % (it, c0, np.median(e), lam))
            if rel < 1e-6: break
        else:
            lam *= 5
    return R, C, X, K
if 'jtest' in FL:
    Jc, JX, JK = jacobians(R0, C0, X, Kf); eps = 1e-6
    for q in range(6):
        dc = np.zeros((n, 6)); dc[:, q] = eps
        R2 = R0 @ rod(dc[:, :3]); C2 = C0 + dc[:, 3:]
        r1, _ = residual(R2, C2, X, Kf); r0_, _ = residual(R0, C0, X, Kf)
        num = (r1 - r0_) / eps; print('cam param', q, 'max abs diff', np.abs(num - Jc[:, :, q]).max(), 'scale', np.abs(num).max())
    for q in range(3):
        X2 = X.copy(); X2[:, q] += eps; r1, _ = residual(R0, C0, X2, Kf); r0_, _ = residual(R0, C0, X, Kf)
        num = (r1 - r0_) / eps; print('pt param', q, np.abs(num - JX[:, :, q]).max(), np.abs(num).max())
    for q in range(6):
        K2 = Kf.copy(); K2[q] += eps * (1 if q >= 4 else 1000); r1, _ = residual(R0, C0, X, K2); r0_, _ = residual(R0, C0, X, Kf)
        num = (r1 - r0_) / (eps * (1 if q >= 4 else 1000)); print('K param', q, np.abs(num - JK[:, :, q]).max(), np.abs(num).max())
    sys.exit(0)
t0 = time.time()
r, pc = residual(R0, C0, X, Kf)
good = (pc[:, 2] > 0.1) & (pc[:, 2] < 5) & (np.hypot(r[:, 0], r[:, 1]) < 8)
tg = np.bincount(obs_t[good], minlength=nT) >= 2
keep = tg[obs_t] & good
obs_t, obs_i, obs_uv = obs_t[keep], obs_i[keep], obs_uv[keep]
_, obs_t = np.unique(obs_t, return_inverse=True); nT = obs_t.max() + 1; X = triangulate(R0, C0, obs_t, obs_i, undist(obs_uv, Kf))
print('after outlier pre-filter: tracks %d obs %d' % (nT, len(obs_t)))
R, C, X, K = ba(R0.copy(), C0.copy(), X, Kf.copy(), iters=int(A.get('iters', 25)))
# outlier removal and second pass
r, pc = residual(R, C, X, K); e = np.hypot(r[:, 0], r[:, 1])
keep = e < float(A.get('thr2', 3.0))
tg = np.bincount(obs_t[keep], minlength=nT) >= 2; keep &= tg[obs_t]
obs_t, obs_i, obs_uv = obs_t[keep], obs_i[keep], obs_uv[keep]; _, inv = np.unique(obs_t, return_inverse=True)
X = X[np.unique(obs_t)]; obs_t = inv; nT = obs_t.max() + 1
print('pass 2: tracks %d obs %d' % (nT, len(obs_t)))
R, C, X, K = ba(R, C, X, K, iters=int(A.get('iters', 25)))
print('BA %.0f s; intr' % (time.time() - t0), np.round(K, 4))
r, _ = residual(R, C, X, K); e = np.hypot(r[:, 0], r[:, 1]); print('final reproj med %.3f p90 %.3f px@%d' % (np.median(e), np.percentile(e, 90), IMW))
L = np.bincount(obs_t); print('final track length hist', np.bincount(np.minimum(L, 10)))
print('camera move vs input: med %.2f mm p90 %.2f max %.2f' % tuple(np.percentile(np.linalg.norm(C - C0, axis=1) * 1000, [50, 90, 100])))
# write harness-format outputs (intrinsics back to WW scale)
Kw = np.array([K[0] / s, K[1] / s, (K[2] + .5) / s - .5, (K[3] + .5) / s - .5, K[4], K[5]])
with open(os.path.join(outd, 'poses.txt'), 'w') as f:
    for nm, Rm, cc in zip(names, R, C): f.write(nm + ' ' + ' '.join('%.9g' % v for v in Rm.ravel()) + ' ' + ' '.join('%.9g' % v for v in cc) + '\n')
    f.write('K %r %r %r %r %r %r\n' % tuple(float(v) for v in Kw))
open(os.path.join(outd, 'intr.txt'), 'w').write('%r %r %r %r %r %r %r\n' % tuple(float(v) for v in (*Kw, WW)))
uvw = (obs_uv + .5) / s - .5
np.savetxt(os.path.join(outd, 'obs.txt'), np.c_[obs_i, uvw, X[obs_t]], fmt='%d %.4f %.4f %.7f %.7f %.7f')
np.asarray(X, '<f4').tofile(os.path.join(outd, 'ba.bin'))
