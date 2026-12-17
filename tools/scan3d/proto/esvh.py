"""Edge-snapped visual hull prototype.
usage: esvh.py <scan_dir> <harness_out> <floorY> <out_dir> [--iters=3] [--k=1] [--voxel=0.0015] [--R=18]
Reads poses.txt / intr.txt / model.glb from harness_out (BA poses, work-width intrinsics), photos from scan_dir.
"""
import sys, os, time, json
import numpy as np, cv2, trimesh
from skimage.measure import marching_cubes

A = dict(a[2:].split('=') for a in sys.argv[5:] if a.startswith('--') and '=' in a)
FLAGS = set(a[2:] for a in sys.argv[5:] if a.startswith('--') and '=' not in a)
scan, hout, floorY, outd = sys.argv[1], sys.argv[2], float(sys.argv[3]), sys.argv[4]
os.makedirs(outd, exist_ok=True)
ITERS = int(A.get('iters', 3)); KTH = int(A.get('k', 1)); VOX = float(A.get('voxel', 0.0015)); R = float(A.get('R', 18))
IMW = int(A.get('imw', 1920))

fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
s = IMW / WW
K = (fx * s, fy * s, (cx + 0.5) * s - 0.5, (cy + 0.5) * s - 0.5, k1, k2)
views = []
for ln in open(A.get('poses', os.path.join(hout, 'poses.txt'))):
    a = ln.split()
    if a[0] == 'K': continue
    Rm = np.array([float(x) for x in a[1:10]]).reshape(3, 3); t = np.array([float(x) for x in a[10:13]])
    views.append((a[0], Rm, t))
sel = A.get('views')
if sel: views = [v for i, v in enumerate(views) if i % int(sel) == 0]
print('views', len(views), 'K', np.round(K, 2))

imgs = []; KS = []
STILLW = int(A.get('stillw', 3840))
for f, Rm, t in views:
    im = cv2.imread(os.path.join(scan, f))
    tw = STILLW if f.startswith('stills') else IMW
    if im.shape[1] != tw: im = cv2.resize(im, (tw, round(tw * im.shape[0] / im.shape[1])), interpolation=cv2.INTER_AREA)
    imgs.append(im); ss = tw / WW; KS.append((fx * ss, fy * ss, (cx + .5) * ss - .5, (cy + .5) * ss - .5, k1, k2))
H, W = imgs[0].shape[:2]
CURK = [0]
def setview(i):
    global K, H, W
    K = KS[i]; H, W = imgs[i].shape[:2]

def project(X, Rm, t):
    pc = (X - t) @ Rm; z = pc[:, 2]
    x = pc[:, 0] / z; y = pc[:, 1] / z; r2 = x * x + y * y; d = 1 + K[4] * r2 + K[5] * r2 * r2
    return np.stack([K[0] * x * d + K[2], K[1] * y * d + K[3]], 1), z

def mesh_mask(V, F, Rm, t):
    uv, z = project(V, Rm, t)
    m = np.zeros((H, W), np.uint8)
    if (z < 0.05).any(): return None
    P = np.round(uv * 16).astype(np.int32)
    for f in F: cv2.fillConvexPoly(m, P[f], 1, cv2.LINE_8, 4)
    return m

def color_llr(im, m, sc=1.0):
    """per-pixel log p(fg)/p(bg) from 3D color histograms learnt from the prior mask"""
    q = (im >> 3).astype(np.int32); code = (q[..., 0] << 10) | (q[..., 1] << 5) | q[..., 2]
    a, b = int(15 * sc) | 1, int(61 * sc) | 1
    fgm = cv2.erode(m, np.ones((a, a), np.uint8)) > 0
    ring = (cv2.dilate(m, np.ones((b, b), np.uint8)) > 0) & ~(cv2.dilate(m, np.ones((a, a), np.uint8)) > 0)
    hf = np.bincount(code[fgm], minlength=32768).astype(np.float32).reshape(32, 32, 32)
    hb = np.bincount(code[ring], minlength=32768).astype(np.float32).reshape(32, 32, 32)
    hf = cv2.GaussianBlur(hf.reshape(32, -1), (0, 0), 1).reshape(32, 32, 32)  # light smoothing (2 of 3 axes)
    hb = cv2.GaussianBlur(hb.reshape(32, -1), (0, 0), 1).reshape(32, 32, 32)
    lf = np.log((hf + 0.5) / (hf.sum() + 1)); lb = np.log((hb + 0.5) / (hb.sum() + 1))
    L = np.clip((lf - lb).ravel()[code], -4, 4).astype(np.float32)
    return L

def bil(img, x, y):
    return cv2.remap(img, x.astype(np.float32), y.astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)

RR = R
def snap(im, m, gray_grad):
    """returns signed distance (px, + inside) of refined silhouette, and stats"""
    cs, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    if not cs: return None, {}
    c = max(cs, key=len)[:, 0, :].astype(np.float32)
    n = len(c); sc = W / 1920.0; R = RR * sc
    k = int(round(7 * sc)); ker = np.exp(-0.5 * (np.arange(-3 * k, 3 * k + 1) / k) ** 2); ker /= ker.sum()
    cpad = np.concatenate([c[-3 * k:], c, c[:3 * k]]); sm = np.stack([np.convolve(cpad[:, i], ker, 'same') for i in range(2)], 1)[3 * k:-3 * k]
    tg = np.roll(sm, -1, 0) - np.roll(sm, 1, 0); nrm = np.stack([tg[:, 1], -tg[:, 0]], 1); nrm /= np.linalg.norm(nrm, axis=1, keepdims=True) + 1e-9
    # outward: test point
    tp = np.round(c + 2 * nrm).astype(int); tp[:, 0] = tp[:, 0].clip(0, W - 1); tp[:, 1] = tp[:, 1].clip(0, H - 1)
    if m[tp[:, 1], tp[:, 0]].mean() > 0.5: nrm = -nrm
    L = color_llr(im, m, sc)
    offs = np.arange(-R, R + 0.01, 0.5).astype(np.float32)
    X = c[:, None, 0] + nrm[:, None, 0] * offs[None]; Y = c[:, None, 1] + nrm[:, None, 1] * offs[None]
    Lp = bil(L, X, Y)                      # n x S
    G = bil(gray_grad, X, Y)
    border = (X < 2) | (Y < 2) | (X > W - 3) | (Y > H - 3)
    # boundary position maximizing inside-fg + outside-bg evidence
    cin = np.cumsum(Lp, 1); tot = cin[:, -1:]
    J = cin - (tot - cin)                  # boundary after sample j
    J = J + 0.0 * G
    j = J.argmax(1)
    # refine to strongest gradient within +-2 px of j
    win = int(round(4 * sc))
    jj = np.clip(j[:, None] + np.arange(-win, win + 1)[None], 0, len(offs) - 1)
    g = np.take_along_axis(G, jj, 1); gi = g.argmax(1); jb = np.take_along_axis(jj, gi[:, None], 1)[:, 0]
    # parabolic subpixel
    g0 = G[np.arange(n), np.clip(jb - 1, 0, len(offs) - 1)]; g1 = G[np.arange(n), jb]; g2 = G[np.arange(n), np.clip(jb + 1, 0, len(offs) - 1)]
    den = g0 - 2 * g1 + g2; sub = np.where(np.abs(den) > 1e-6, 0.5 * (g0 - g2) / den, 0).clip(-0.5, 0.5)
    o = offs[jb] + 0.25 + sub * 0.5      # boundary between samples jb and jb+1 ~ at gradient peak
    o = offs[jb] + sub * 0.5
    # confidence
    S_ = len(offs); idx = np.arange(S_)[None]
    wn = int(round(13 * sc))
    inm = (idx <= j[:, None]) & (idx > j[:, None] - wn); outm = (idx > j[:, None]) & (idx <= j[:, None] + wn)
    mi = (Lp * inm).sum(1) / np.maximum(inm.sum(1), 1); mo = (Lp * outm).sum(1) / np.maximum(outm.sum(1), 1)
    conf = (mi > 0.7) & (mo < -0.7) & (g1 > 6) & ~border.any(1)
    conf &= (np.abs(o) < R - 2)
    # along-contour consistency
    from scipy.ndimage import median_filter
    med = median_filter(o, size=int(15 * sc) | 1, mode='wrap')
    conf &= np.abs(o - med) < 2.5 * sc
    off = np.where(conf, o, np.maximum(med, 0) + 3.0 * sc) if 'oldunc' in FLAGS else np.where(conf, o, R + 12.0 * sc)   # uncertain: do not carve
    off = np.where(border.any(1), R, off)
    pts = c + nrm * off[:, None]
    m2 = np.zeros((H, W), np.uint8)
    cv2.fillPoly(m2, [np.round(pts * 16).astype(np.int32)], 1, cv2.LINE_8, 4)
    # keep pixels of prior that are far inside (holes of the contour approx)
    sdin = cv2.distanceTransform(m2, cv2.DIST_L2, 5) - 0.5
    sdout = cv2.distanceTransform(1 - m2, cv2.DIST_L2, 5) - 0.5
    sd = np.where(m2 > 0, sdin, -sdout)
    # image border: unknown -> treat outside the frame later
    return sd.astype(np.float32), dict(n=n, conf=float(conf.mean()), off_med=float(np.median(o[conf])) if conf.any() else 0.0, cpts=pts[conf], cnrm=nrm[conf], allpts=pts)

LOO = []
def touch_count(sds, P, use, tol=0.75):
    cnt = np.zeros(len(P), int)
    for vi_, ((f, Rm, t), sd) in enumerate(zip(views, sds)):
        if sd is None or not use[vi_]: continue
        setview(vi_); uv, z = project(P, Rm, t)
        ok = (z > 0.05) & (uv[:, 0] >= 0) & (uv[:, 1] >= 0) & (uv[:, 0] <= W - 1) & (uv[:, 1] <= H - 1)
        v = cv2.remap(sd, uv[:, 0].astype(np.float32).reshape(-1, 1), uv[:, 1].astype(np.float32).reshape(-1, 1), cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=1e4).ravel()
        mm = v * z / K[0] * 1000
        cnt += (ok & (np.abs(mm) < tol)).astype(int)
    return cnt
USE = None
def hull_field(sds, lo, shape):
    nx, ny, nz = shape
    xs = lo[0] + np.arange(nx) * VOX; ys = lo[1] + np.arange(ny) * VOX; zs = lo[2] + np.arange(nz) * VOX
    out = np.full(shape, 1e3, np.float32); out2 = np.full(shape, 1e3, np.float32)
    best = np.full((KTH,) + shape, 1e3, np.float32)
    for iz in range(nz):
        Xg, Yg = np.meshgrid(xs, ys, indexing='ij')
        P = np.stack([Xg.ravel(), Yg.ravel(), np.full(Xg.size, zs[iz])], 1)
        vals = []
        for vi_, ((f, Rm, t), sd) in enumerate(zip(views, sds)):
            if sd is None or (USE is not None and not USE[vi_]): continue
            setview(vi_)
            uv, z = project(P, Rm, t)
            ok = (z > 0.05) & (uv[:, 0] >= 0) & (uv[:, 1] >= 0) & (uv[:, 0] <= W - 1) & (uv[:, 1] <= H - 1)
            v = cv2.remap(sd, uv[:, 0].astype(np.float32).reshape(-1, 1), uv[:, 1].astype(np.float32).reshape(-1, 1), cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=1e4).ravel()
            mm = v * z / K[0] * 1000
            mm[~ok] = 1e3
            vals.append(mm)
        V = np.stack(vals, 0)
        if 'loo' in FLAGS:
            o2 = np.argsort(V, 0)[:2]
            a1 = o2[0]; v1 = np.take_along_axis(V, o2[:1], 0)[0]; v2 = np.take_along_axis(V, o2[1:2], 0)[0]
            fl = ((Yg.ravel() - floorY) * 1000)
            LOO.append((a1.reshape(nx, ny), v1.reshape(nx, ny), np.minimum(v2, fl).reshape(nx, ny)))
        Vs = np.partition(V, KTH - 1, axis=0)[:KTH] if KTH > 1 else V.min(0)[None]
        if KTH > 1: Vs = np.sort(Vs, 0)
        if 'delta' in A:
            v12 = np.partition(V, 1, axis=0)[:2]; v12.sort(0)
            r = np.maximum(v12[0], v12[1] - float(A['delta'])).reshape(nx, ny)
        else:
            r = Vs[KTH - 1].reshape(nx, ny)
        r = np.minimum(r, (Yg - floorY) * 1000)
        out[:, :, iz] = r
    return out

def mesh_from(field, lo, step=1):
    v, f, _, _ = marching_cubes(field, 0.0, spacing=(VOX, VOX, VOX), step_size=step)
    v = v + lo
    mm = trimesh.Trimesh(v, f[:, ::-1], process=False)
    parts = mm.split(only_watertight=False)
    mm = max(parts, key=lambda p: len(p.faces))
    return mm

from scipy.optimize import least_squares
from scipy.spatial import cKDTree
def rodrigues(w):
    th = np.linalg.norm(w)
    if th < 1e-12: return np.eye(3)
    k = w / th; Kx = np.array([[0, -k[2], k[1]], [k[2], 0, -k[0]], [-k[1], k[0], 0]])
    return np.eye(3) + np.sin(th) * Kx + (1 - np.cos(th)) * Kx @ Kx
OBS = None
def load_obs():
    o = np.loadtxt(os.path.join(hout, 'obs.txt'))
    allv = [ln.split()[0] for ln in open(os.path.join(hout, 'poses.txt')) if not ln.startswith('K')]
    idx = {f: i for i, f in enumerate(allv)}
    by = {}
    for f, Rm, t in views:
        r = o[o[:, 0] == idx[f]]
        by[f] = (np.stack([(r[:, 1] + .5) * s - .5, (r[:, 2] + .5) * s - .5], 1), r[:, 3:6])
    return by
def generators(V, Rm, t, m):
    uv, z = project(V, Rm, t)
    dt_in = cv2.distanceTransform(m, cv2.DIST_L2, 5)
    dt_out = cv2.distanceTransform(1 - m, cv2.DIST_L2, 5)
    u = np.clip(np.round(uv[:, 0]).astype(int), 0, W - 1); v = np.clip(np.round(uv[:, 1]).astype(int), 0, H - 1)
    d = np.where(m[v, u] > 0, dt_in[v, u], dt_out[v, u])
    return V[d <= 1.0]
def refine_pose(Rm, t, G, epts, enrm, f2, f3, sig_e=1.0, sig_f=2.3, sig_t=0.005, sig_r=np.radians(0.5)):
    tree = cKDTree(epts)
    w = np.zeros(6)
    for outer in range(4):
        R1 = rodrigues(w[:3]) @ Rm; t1 = t + w[3:]
        uv, _ = project(G, R1, t1)
        dd, j = tree.query(uv)
        ok = dd < 10
        Gk, ek, nk = G[ok], epts[j[ok]], enrm[j[ok]]
        def res(x):
            R2 = rodrigues(x[:3]) @ Rm; t2 = t + x[3:]
            u2, _ = project(Gk, R2, t2); re = ((u2 - ek) * nk).sum(1) / sig_e
            rf = np.zeros(0)
            if len(f3):
                u3, _ = project(f3, R2, t2); rf = ((u3 - f2) / sig_f).ravel()
            rp = np.concatenate([x[:3] / sig_r, x[3:] / sig_t])
            return np.concatenate([re, rf, rp])
        r = least_squares(res, w, loss='soft_l1', f_scale=2.0, x_scale=[1e-3] * 3 + [1e-3] * 3)
        w = r.x
    R1 = rodrigues(w[:3]) @ Rm; t1 = t + w[3:]
    u2, _ = project(Gk, R1, t1); re = ((u2 - ek) * nk).sum(1)
    return R1, t1, w, float(np.median(np.abs(re))) if len(re) else 0.0, int(ok.sum())

# ---------------- main
init = trimesh.load(os.path.join(hout, A.get('init', 'model.glb')), force='mesh')
V, F = np.asarray(init.vertices), np.asarray(init.faces)
def gradof(im):
    g = cv2.GaussianBlur(cv2.cvtColor(im, cv2.COLOR_BGR2GRAY).astype(np.float32), (0, 0), 1.0 * im.shape[1] / 1920)
    gx = cv2.Sobel(g, cv2.CV_32F, 1, 0, ksize=3); gy = cv2.Sobel(g, cv2.CV_32F, 0, 1, ksize=3)
    return np.sqrt(gx * gx + gy * gy) / 8
for it in range(ITERS):
    t0 = time.time()
    sds = []; stats = []
    for i, ((f, Rm, t), im) in enumerate(zip(views, imgs)):
        setview(i)
        m = mesh_mask(V, F, Rm, t)
        if m is None or m.sum() < 1000: sds.append(None); continue
        sd, st = snap(im, m, gradof(im)); sds.append(sd); stats.append(st)
        st['view'] = i
        if 'dump' in FLAGS and i % 10 == 0:
            vis = im.copy()
            cv2.drawContours(vis, cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)[0], -1, (0, 0, 255), 1)
            for p in st['cpts'][::2]: cv2.circle(vis, (int(p[0]), int(p[1])), 1, (0, 255, 0), -1)
            cv2.imwrite(os.path.join(outd, 'snap_it%d_%03d.jpg' % (it, i)), vis)
    if 'pose' in FLAGS:
        if OBS is None: OBS = load_obs()
        moves = []; meds = []
        for i, st in enumerate(stats):
            vi = st['view']; f, Rm, t = views[vi]
            m = mesh_mask(V, F, Rm, t)
            G = generators(V, Rm, t, m)
            if len(st['cpts']) < 80 or len(G) < 50: continue
            f2, f3 = OBS[f]
            R1, t1, w, med, nk = refine_pose(Rm, t, G, st['cpts'], st['cnrm'], f2, f3)
            views[vi] = (f, R1, t1); moves.append((np.degrees(np.linalg.norm(w[:3])), np.linalg.norm(w[3:]) * 1000)); meds.append(med)
        mv = np.array(moves)
        print('it', it, 'pose refine: rot med %.3f deg  move med %.2f mm (p90 %.2f)  edge |r| med %.2f px' % (np.median(mv[:, 0]), np.median(mv[:, 1]), np.percentile(mv[:, 1], 90), np.median(meds)))
    import pickle
    pickle.dump([(st['view'], st['cpts']) for st in stats], open(os.path.join(outd, 'cpts_it%d.pkl' % it), 'wb'))
    if 'snaponly' in FLAGS: sys.exit(0)
    print('it', it, 'snap', round(time.time() - t0), 's conf', np.round(np.mean([s['conf'] for s in stats]), 3), 'off med px', np.round(np.median([s['off_med'] for s in stats]), 2))
    lo = V.min(0) - 0.012; hi = V.max(0) + 0.012; lo[1] = max(lo[1], floorY - 0.003)
    shape = tuple(np.ceil((hi - lo) / VOX).astype(int) + 1)
    fld = hull_field(sds, lo, shape)
    mm = mesh_from(fld, lo)
    ms = mesh_from(fld, lo, 2)
    V, F = np.asarray(ms.vertices), np.asarray(ms.faces)
    mm.export(os.path.join(outd, 'esvh_it%d.glb' % it))
    if 'loo' in FLAGS:
        a1 = np.stack([l[0] for l in LOO], 2); v1 = np.stack([l[1] for l in LOO], 2); v2 = np.stack([l[2] for l in LOO], 2)
        ex = (v1 < 0) & (v2 > 0)
        rep = []
        for vi in range(len(views)):
            k = ex & (a1 == vi)
            if k.sum(): rep.append((vi, int(k.sum()), float(np.percentile(v2[k], 95)), float(v2[k].max())))
        rep.sort(key=lambda r: -r[2])
        print('exclusive carving (view, voxels, p95 mm, max mm) top:', [tuple(np.round(r, 1)) for r in rep[:15]])
        print('views carving >1.5 mm (p95):', sum(r[2] > 1.5 for r in rep), 'of', len(views))
        LOO.clear()
    if 'savesd' in FLAGS:
        np.savez(os.path.join(outd, 'sds_it%d.npz' % it), posesf=np.array(os.path.join(outd, 'poses_it%d.txt' % it)), **{'sd%d' % i: (sd.astype(np.float16) if sd is not None else np.array(0)) for i, sd in enumerate(sds)})
    np.save(os.path.join(outd, 'field_it%d.npy' % it), fld); np.save(os.path.join(outd, 'lo_it%d.npy' % it), lo)
    with open(os.path.join(outd, 'poses_it%d.txt' % it), 'w') as fo:
        for f_, R_, t_ in views: fo.write(f_ + ' ' + ' '.join('%.9g' % x for x in R_.ravel()) + ' ' + ' '.join('%.9g' % x for x in t_) + '\n')
    print('it', it, 'grid', shape, 'tris', len(F), 'time', round(time.time() - t0), 's')
