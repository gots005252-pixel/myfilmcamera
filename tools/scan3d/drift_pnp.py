"""v0.89 試験：信頼できる過去の写真との照合（三角測量した 3D 点 → solvePnPRansac）で写真の姿勢を出し直す。
使い方: python3 -I drift_pnp.py <Scan フォルダ>
出力: 写真ごとに ARCore との差（mm・°）、補正前後の隣の写真とのエピポーラ誤差の中央値（px, 幅 960）"""
import json, sys, cv2, numpy as np
D = sys.argv[1]
d = json.load(open(D + '/scan.json'))
K = d['colorIntrinsics']; S = 0.5
Km = np.array([[K['fx']*S, 0, K['cx']*S], [0, K['fy']*S, K['cy']*S], [0, 0, 1]])
ph = d['photos']; N = len(ph)
R = [np.array(p['R']).reshape(3, 3) for p in ph]; T = [np.array(p['t']) for p in ph]  # カメラ→アンカー（CV）
orb = cv2.ORB_create(3000)
F = []
for p in ph:
    g = cv2.imread(D + '/' + p['file'], cv2.IMREAD_GRAYSCALE)
    g = cv2.resize(g, None, fx=S, fy=S, interpolation=cv2.INTER_AREA)
    k, des = orb.detectAndCompute(g, None)
    F.append((np.float32([x.pt for x in k]), des))
bf = cv2.BFMatcher(cv2.NORM_HAMMING, crossCheck=True)
Ki = np.linalg.inv(Km)
def skew(v): return np.array([[0, -v[2], v[1]], [v[2], 0, -v[0]], [-v[1], v[0], 0]])
def match(i, j):
    if F[i][1] is None or F[j][1] is None: return np.zeros((0, 2), int)
    m = bf.match(F[i][1], F[j][1])
    return np.array([[x.queryIdx, x.trainIdx] for x in m], int).reshape(-1, 2)
def epi(i, j, Ri, ti, Rj, tj):
    m = match(i, j)
    if len(m) < 30: return len(m), None
    a = F[i][0][m[:, 0]]; b = F[j][0][m[:, 1]]
    F0, inl = cv2.findFundamentalMat(a, b, cv2.FM_RANSAC, 1.0, 0.999)
    if F0 is None: return 0, None
    inl = inl.ravel() == 1; a = a[inl]; b = b[inl]
    Rab = Rj.T @ Ri; tab = Rj.T @ (ti - tj)
    if np.linalg.norm(tab) < 0.01: return len(a), None
    Fm = Ki.T @ skew(tab) @ Rab @ Ki
    A = np.c_[a, np.ones(len(a))]; B = np.c_[b, np.ones(len(b))]
    Fa = A @ Fm.T; Fb = B @ Fm
    e = np.sqrt(np.sum(B * Fa, 1)**2 / (Fa[:, 0]**2 + Fa[:, 1]**2 + Fb[:, 0]**2 + Fb[:, 1]**2))
    return len(a), float(np.median(e))
# 1) 隣との照合で信頼できる写真を決める（撮影中の見張りと同じ規則：組 >=40 かつ <=3.5 px。照合できない写真は前の判定を引き継ぐ）
adj = [None] * N; trusted = [True] * N; state = True
for i in range(1, N):
    n, e = epi(i - 1, i, R[i-1], T[i-1], R[i], T[i]); adj[i] = (n, e)
    if e is not None and n >= 40: state = e <= 3.5
    trusted[i] = state
def P(Rc, tc): return Km @ np.c_[Rc.T, -Rc.T @ tc]
def fwd(i): return R[i][:, 2]
def ang(a, b): return np.degrees(np.arccos(np.clip(a @ b, -1, 1)))
def tri(r, r2):
    """r の特徴点のうち r2 と照合できたものを 3D に（再投影 <2 px、交わる角 >2°、奥行き 0.1〜1.5 m）"""
    m = match(r, r2)
    if len(m) < 30: return {}
    a = F[r][0][m[:, 0]]; b = F[r2][0][m[:, 1]]
    _, inl = cv2.findFundamentalMat(a, b, cv2.FM_RANSAC, 1.0, 0.999)
    if inl is None: return {}
    inl = inl.ravel() == 1; m = m[inl]; a = a[inl]; b = b[inl]
    X = cv2.triangulatePoints(P(R[r], T[r]), P(R[r2], T[r2]), a.T.astype(float), b.T.astype(float))
    X = (X[:3] / X[3]).T
    out = {}
    for q in range(len(X)):
        ok = True
        for (c, uv) in ((r, a[q]), (r2, b[q])):
            xc = R[c].T @ (X[q] - T[c])
            if not (0.1 < xc[2] < 1.5): ok = False; break
            u = Km @ xc; u = u[:2] / u[2]
            if np.linalg.norm(u - uv) > 2: ok = False; break
        v1 = X[q] - T[r]; v2 = X[q] - T[r2]
        if ok and ang(v1 / np.linalg.norm(v1), v2 / np.linalg.norm(v2)) > 2: out[m[q, 0]] = X[q]
    return out
cache = {}
def pts3d(r):
    if r not in cache:
        cand = [j for j in range(N) if j != r and trusted[j] and 0.03 < np.linalg.norm(T[j] - T[r]) < 0.25 and ang(fwd(j), fwd(r)) < 30]
        cand.sort(key=lambda j: ang(fwd(j), fwd(r)))
        best = {}
        for j in cand[:3]:
            for k, v in tri(r, j).items(): best.setdefault(k, v)
        cache[r] = best
    return cache[r]
def rel(Ra, ta, Rb, tb):
    dR = Ra.T @ Rb
    return np.linalg.norm(ta - tb) * 1000, np.degrees(np.arccos(np.clip((np.trace(dR) - 1) / 2, -1, 1)))
print('trusted %d / %d' % (sum(trusted), N))
res = []
for q in range(2, N):
    refs = [r for r in range(q) if trusted[r] and r != q and ang(fwd(r), fwd(q)) < 35 and np.linalg.norm(T[r] - T[q]) < 0.3]
    refs.sort(key=lambda r: ang(fwd(r), fwd(q)))
    obj = []; img = []
    for r in refs[:4]:
        X = pts3d(r)
        if not X: continue
        for a, b in match(r, q):
            if a in X: obj.append(X[a]); img.append(F[q][0][b])
    if len(obj) < 30: res.append((q, len(obj), None)); continue
    obj = np.array(obj); img = np.array(img, float)
    rv0, _ = cv2.Rodrigues(R[q].T); tv0 = -R[q].T @ T[q]
    ok, rv, tv, inl = cv2.solvePnPRansac(obj, img, Km, None, iterationsCount=1000, reprojectionError=2.0, confidence=0.999, flags=cv2.SOLVEPNP_SQPNP)
    if not ok or inl is None or len(inl) < 25: res.append((q, len(obj), None)); continue
    i = inl.ravel()
    rv, tv = cv2.solvePnPRefineLM(obj[i], img[i], Km, None, rv, tv)
    Rw = cv2.Rodrigues(rv)[0].T; tw = (-Rw @ tv).ravel()
    pr = cv2.projectPoints(obj[i], rv, tv, Km, None)[0].reshape(-1, 2)
    rep = float(np.median(np.linalg.norm(pr - img[i], axis=1)))
    dmm, ddeg = rel(R[q], T[q], Rw, tw)
    # 補正後の姿勢で、信頼できる参照との照合の食い違い
    r0 = refs[0]
    _, eb = epi(r0, q, R[r0], T[r0], R[q], T[q]); _, ea = epi(r0, q, R[r0], T[r0], Rw, tw)
    res.append((q, len(i), (dmm, ddeg, rep, eb, ea)))
for q, n, v in res:
    tag = '' if trusted[q] else ' UNTRUSTED'
    if v is None: print('%3d inl %4d  -- no pose%s' % (q, n, tag)); continue
    dmm, ddeg, rep, eb, ea = v
    f = lambda x: '  -  ' if x is None else '%5.2f' % x
    print('%3d inl %4d  dARCore %5.1f mm %4.2f deg  reproj %.2f px  epi before %s after %s%s' % (q, n, dmm, ddeg, rep, f(eb), f(ea), tag))
ok = [v for q, n, v in res if v and trusted[q]]
if ok:
    dm = np.array([v[0] for v in ok]); dg = np.array([v[1] for v in ok])
    print('trusted: n %d  dARCore median %.1f mm p90 %.1f mm  rot median %.2f p90 %.2f deg' % (len(ok), np.median(dm), np.percentile(dm, 90), np.median(dg), np.percentile(dg, 90)))
print('pose found %d / %d' % (sum(1 for r in res if r[2]), len(res)))
