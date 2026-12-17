"""Normal-direction multi-view stereo refinement of a hull mesh.
usage: mvs_refine.py <scan_dir> <harness_out> <hull.glb> <floorY> <out.glb> [--poses=file] [--grid=3] [--din=8] [--dout=1.5]
For samples on the hull, search inward along the normal for the most photo-consistent depth (patch NCC over views),
then move the hull inward by a smoothed displacement field (hull = upper bound, so outward moves are limited)."""
import sys, os, time, numpy as np, cv2, trimesh
from scipy.spatial import cKDTree
A = dict(a[2:].split('=') for a in sys.argv[6:] if a.startswith('--') and '=' in a)
scan, hout, hullf, floorY, outf = sys.argv[1], sys.argv[2], sys.argv[3], float(sys.argv[4]), sys.argv[5]
GRID = float(A.get('grid', 3)) / 1000; DIN = float(A.get('din', 8)) / 1000; DOUT = float(A.get('dout', 1.5)) / 1000
STEP = 0.00025; PS = int(A.get('ps', 9)); PSP = float(A.get('psp', 0.6)) / 1000; NV = int(A.get('nv', 8))
IMW = int(A.get('imw', 1920))
fx, fy, cx, cy, k1, k2, WW = [float(x) for x in open(os.path.join(hout, 'intr.txt')).read().split()]
s = IMW / WW; K = (fx * s, fy * s, (cx + .5) * s - .5, (cy + .5) * s - .5, k1, k2)
pf = A.get('poses', os.path.join(hout, 'poses.txt'))
views = [(l.split()[0], np.array(l.split()[1:10], float).reshape(3, 3), np.array(l.split()[10:13], float)) for l in open(pf) if not l.startswith('K')]
imgs = []; KS = []
for f, _, _ in views:
    g = cv2.imread(os.path.join(scan, f), 0)
    if 'imw' in A and g.shape[1] != IMW: g = cv2.resize(g, (IMW, IMW * g.shape[0] // g.shape[1]), interpolation=cv2.INTER_AREA)
    ss = g.shape[1] / WW; KS.append((fx * ss, fy * ss, (cx + .5) * ss - .5, (cy + .5) * ss - .5, k1, k2, g.shape[1], g.shape[0]))
    imgs.append(cv2.GaussianBlur(g, (0, 0), 0.7 * g.shape[1] / 1920))
def project(X, Rm, t, K):
    pc = (X - t) @ Rm; z = pc[..., 2]; x = pc[..., 0] / z; y = pc[..., 1] / z; r2 = x * x + y * y; d = 1 + K[4] * r2 + K[5] * r2 * r2
    return K[0] * x * d + K[2], K[1] * y * d + K[3], z

mesh = trimesh.load(hullf, force='mesh')
V = np.asarray(mesh.vertices); N = np.asarray(mesh.vertex_normals)
# outward normals check
if ((V - V.mean(0)) * N).sum() < 0: N = -N
# samples: one vertex per GRID cell, above the floor
keyv = np.floor(V / GRID).astype(np.int64); _, first = np.unique(keyv, axis=0, return_index=True)
S = first[(V[first, 1] > floorY + 0.006)]
print('samples', len(S))
import pickle
VISF = outf + '.vis.npz'
C = np.array([t for _, _, t in views])
vis = np.zeros((len(S), len(views)), bool); cosv = np.zeros((len(S), len(views)), np.float32)
Fm = np.asarray(mesh.faces)
def zbuffer(Rm, t, K, W, H, sc=0.5):
    u, v, z = project(V, Rm, t, K)
    if (z <= 0.05).any(): return None
    Wd, Hd = int(W * sc), int(H * sc)
    zb = np.full((Hd, Wd), 1e9, np.float32)
    zt = z[Fm].mean(1); order = np.argsort(-zt)
    P = np.stack([(u + .5) * sc - .5, (v + .5) * sc - .5], 1)
    P16 = np.round(P * 16).astype(np.int32)
    for f_ in order: cv2.fillConvexPoly(zb, P16[Fm[f_]], float(zt[f_]), cv2.LINE_8, 4)
    return zb
for j, (f, Rm, t) in enumerate(views):
    d = t - V[S]; L = np.linalg.norm(d, axis=1); d /= L[:, None]
    cs = (d * N[S]).sum(1); u, v, z = project(V[S], Rm, t, KS[j]); W, H = KS[j][6], KS[j][7]
    ok = (cs > 0.35) & (u > 20) & (v > 20) & (u < W - 21) & (v < H - 21) & (z > 0.05)
    zb = zbuffer(Rm, t, KS[j], W, H)
    if zb is None: continue
    uu = np.clip(((u + .5) * 0.5 - .5).astype(int), 0, zb.shape[1] - 1); vv = np.clip(((v + .5) * 0.5 - .5).astype(int), 0, zb.shape[0] - 1)
    ok &= z <= zb[vv, uu] + 0.003
    vis[:, j] = ok; cosv[:, j] = cs
print('vis per sample med', np.median(vis.sum(1)))

# patch grid on tangent plane
a = (np.arange(PS) - (PS - 1) / 2) * PSP
offs = np.arange(-DOUT, DIN + 1e-9, STEP)    # positive = inward
best_d = np.full(len(S), np.nan); best_s = np.zeros(len(S)); tex = np.zeros(len(S)); agree = np.zeros(len(S), int); second = np.zeros(len(S))
t0 = time.time()
for si, vi in enumerate(S):
    js = np.nonzero(vis[si])[0]
    if len(js) < 3: continue
    js = js[np.argsort(-(cosv[si, js] + (0.3 if 'still' in A else 0) * np.array([views[j][0].startswith('stills') for j in js])))][:NV]
    n = N[vi]; t1 = np.cross(n, [0, 1, 0] if abs(n[1]) < 0.9 else [1, 0, 0]); t1 /= np.linalg.norm(t1); t2 = np.cross(n, t1)
    G = a[:, None, None] * t1 + a[None, :, None] * t2              # PS x PS x 3
    X = V[vi][None, None, None] - offs[:, None, None, None] * n + G[None]   # O x PS x PS x 3
    X = X.reshape(-1, 3)
    pats = []
    for j in js:
        f, Rm, t = views[j]; u, v, z = project(X, Rm, t, KS[j])
        p = cv2.remap(imgs[j], u.astype(np.float32).reshape(-1, 1), v.astype(np.float32).reshape(-1, 1), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        pats.append(p.reshape(len(offs), PS * PS).astype(np.float32))
    P = np.stack(pats, 0)                                            # nv x O x PS^2
    P = P - P.mean(2, keepdims=True); sd = np.sqrt((P * P).mean(2, keepdims=True)) + 1e-3
    Pn = P / sd
    ref = Pn[0]
    ncc = (Pn[1:] * ref[None]).mean(2)                               # (nv-1) x O
    # robust: average of best half of the views
    k = max(2, ncc.shape[0] // 2 + 1)
    sc = np.sort(ncc, 0)[-k:].mean(0)
    o = int(np.argmax(sc)); best_s[si] = sc[o]
    am = ncc.argmax(1); agree[si] = int((np.abs(am - o) <= 2).sum())
    # second peak (outside +-1 mm)
    far = np.abs(np.arange(len(offs)) - o) > 4
    second[si] = sc[far].max() if far.any() else -1
    tex[si] = float(np.median(sd[0, :, 0]))
    if 0 < o < len(offs) - 1:
        y0, y1, y2 = sc[o - 1], sc[o], sc[o + 1]; den = y0 - 2 * y1 + y2
        sub = 0.5 * (y0 - y2) / den if abs(den) > 1e-9 else 0
        best_d[si] = offs[o] + np.clip(sub, -0.5, 0.5) * STEP
    else:
        best_d[si] = offs[o]
print('stereo', round(time.time() - t0), 's')
np.savez(outf + '.npz', S=S, d=best_d, s=best_s, tex=tex, V=V[S], N=N[S], agree=agree, second=second)
TH = float(A.get('th', 0.55)); TX = float(A.get('tx', 3.0))
AG = int(A.get('agree', 3)); MG = float(A.get('margin', 0.1))
good = (best_s > TH) & (tex > TX) & (best_d > -DOUT + STEP) & (best_d < DIN - STEP) & (agree >= AG) & (best_s - second > MG)
print('confident %d of %d (score>%.2f tex>%.1f); d mm med %.2f p10 %.2f p90 %.2f' % (good.sum(), len(S), TH, TX, *(np.percentile(best_d[good] * 1000, [50, 10, 90]) if good.any() else [0, 0, 0])))
# robust smoothing: for each confident sample, median of neighbours within R
R = float(A.get('rad', 10)) / 1000
Pg = V[S][good]; Dg = best_d[good]; Ng = N[S][good]
tree = cKDTree(Pg)
Dm = np.array([np.median(Dg[[k for k in tree.query_ball_point(p, R) if Ng[k] @ n > 0.7]]) for p, n in zip(Pg, Ng)])
keep = np.abs(Dg - Dm) < 0.0015
Pg, Dg, Ng = Pg[keep], Dm[keep], Ng[keep]
print('after consistency %d' % len(Pg))
# displace all vertices: gaussian-weighted average of nearby confident displacements with similar normal; none -> 0
tree = cKDTree(Pg); out = V.copy(); moved = 0
SIG = float(A.get('sig', 6)) / 1000
for i, (p, n) in enumerate(zip(V, N)):
    ks = tree.query_ball_point(p, 2.5 * SIG)
    if not ks: continue
    ks = np.array(ks); w = np.exp(-((Pg[ks] - p) ** 2).sum(1) / (2 * SIG * SIG)) * np.clip(Ng[ks] @ n, 0, 1) ** 4
    if w.sum() < 0.3: continue
    if (w > 0.1).sum() < int(A.get('minc', 1)): continue
    dd = (w * Dg[ks]).sum() / w.sum()
    if np.sqrt((w * (Dg[ks] - dd) ** 2).sum() / w.sum()) > float(A.get('maxsd', 99)) / 1000: continue
    dd = max(dd, -0.0005)          # hull is an upper bound
    out[i] = p - dd * n; moved += 1
m2 = trimesh.Trimesh(out, mesh.faces, process=False)
m2.export(outf)
print('moved verts', moved, 'of', len(V))
