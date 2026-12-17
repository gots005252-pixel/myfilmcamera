"""Fit a cuboid with free W,D,H (bottom on floor) to mesh: report dims and ratio to true."""
import sys, numpy as np, trimesh, cv2
from scipy.optimize import least_squares
m = trimesh.load(sys.argv[1], force='mesh'); f = float(sys.argv[2])
P = np.asarray(trimesh.sample.sample_surface(m, 80000, seed=1)[0]); P = P[P[:, 1] > f + 0.006]
mid = P[np.abs(P[:, 1] - (f + 0.09)) < 0.01]
(cx, cz), (a, b), ang = cv2.minAreaRect(mid[:, [0, 2]].astype(np.float32))
def sd(p, P):
    x, z, th, W, D, H = p
    c, s = np.cos(th), np.sin(th); q = P - [x, 0, z]
    u = q[:, 0] * c + q[:, 2] * s; w = -q[:, 0] * s + q[:, 2] * c; y = q[:, 1] - f - H / 2
    d = np.abs(np.stack([u, y, w], 1)) - [W / 2, H / 2, D / 2]
    return np.linalg.norm(np.maximum(d, 0), axis=1) + np.minimum(d.max(1), 0), d.argmax(1), np.sign(np.stack([u, y, w], 1))
best = None
for th0, (W0, D0) in [(np.radians(ang), (a, b)), (np.radians(ang) + np.pi / 2, (b, a))]:
    r = least_squares(lambda p: sd(p, P)[0], [cx, cz, th0, W0, D0, 0.19], loss='soft_l1', f_scale=0.002)
    if best is None or r.cost < best.cost: best = r
p = best.x; W, D, H = p[3:] * 1000
if W < D: W, D = D, W
# exclude front: refit with per-face medians
d, ax, sg = sd(p, P)
print('free fit W %.1f D %.1f H %.1f  ratio W/136 %.4f D/114.5 %.4f H/189 %.4f' % (W, D, H, W / 136, D / 114.5, H / 189))
