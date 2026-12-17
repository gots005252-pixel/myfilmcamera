import sys, numpy as np, trimesh
m = trimesh.load(sys.argv[1], force='mesh'); f = float(sys.argv[2]); p = np.load(sys.argv[3])
x, z, th = p[:3]; c, s = np.cos(th), np.sin(th)
V = np.asarray(trimesh.sample.sample_surface(m, 300000, seed=0)[0])
q = V - [x, 0, z]; u = q[:, 0] * c + q[:, 2] * s; w = -q[:, 0] * s + q[:, 2] * c; y = (V[:, 1] - f) * 1000
print('top height above floor (mm), rows=w (depth) cols=u (width), grid 15 mm; true 189')
us = np.arange(-60, 61, 15) / 1000; ws = np.arange(-50, 51, 12.5) / 1000
print('      ' + ' '.join('%6.0f' % (a * 1000) for a in us))
for b in ws:
    row = []
    for a in us:
        k = (np.abs(u - a) < 0.004) & (np.abs(w - b) < 0.004) & (y > 150)
        row.append(y[k].max() if k.sum() else np.nan)
    print('%6.0f ' % (b * 1000) + ' '.join('%6.1f' % r for r in row))
