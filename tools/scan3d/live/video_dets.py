#!/usr/bin/env python3
"""動画（COLMAP の poses.npz ← video_poses.py）を LiveReplay.kt の入力にする：<poses.npz> <im> <out.bin> <箱の底の中心 x z> <箱の一辺> [--depth=table]
輪郭は <out.bin>.edge に入れる（ScanForms 用）。--jit=mm 姿勢にゆっくりした揺れを足す（標準偏差 mm、向きは 1 mm あたり 0.11°）。深度は机の平面と復元した点から作る。--depth=table なら机だけ（透明な物＝深度が素通しで後ろの面を返す場合の模擬）"""
import sys, struct, numpy as np, cv2, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); from detect2d import detect, put_edges
Z = np.load(sys.argv[1]); im = sys.argv[2]; bx, bz, bs = map(float, sys.argv[4:7]); fx, fy, cx, cy = Z['K']; k = float(Z['k']); table = '--depth=table' in sys.argv
jit = next((float(a[6:]) for a in sys.argv if a.startswith('--jit=')), 0.)
J = cv2.GaussianBlur(np.random.default_rng(7).normal(0, 1, (300, 6)), (1, 0), sigmaX=.01, sigmaY=10); J = (J - J.mean(0)) / J.std(0)   # 約 1.2 秒でゆっくり動く揺れ（ARCore のずれに似せる）
KM = np.array([[fx, 0, cx], [0, fy, cy], [0, 0, 1]]); f = open(sys.argv[3], 'wb'); fe = open(sys.argv[3] + '.edge', 'wb'); n = len(Z['names'])
f.write(struct.pack('>i', n) + struct.pack('>4f', bx, -.006, bz, bs) + struct.pack('>6f', fx, fy, cx, cy, 1920, 1080)); nl = ne = 0
cn = np.array([[bx + a * bs / 2, y, bz + c * bs / 2] for a in (-1, 1) for y in (0, bs * .6) for c in (-1, 1)]); rnd = np.random.default_rng(1)
for i in range(n):
    R, t = Z['R'][i], Z['t'][i]; g = cv2.imread(f"{im}/{Z['names'][i]}", 0); g = cv2.undistort(g, KM, np.array([k, 0, 0, 0.])) if abs(k) > 1e-3 else g
    c = (cn - t) @ R; roi = [0, 0, 1920, 1080]
    if (c[:, 2] > .02).all(): x = c[:, 0] / c[:, 2] * fx + cx; y = c[:, 1] / c[:, 2] * fy + cy; roi = [int(x.min()), int(y.min()), int(x.max()), int(y.max())]
    put_edges(fe, g); L, E = detect(g, roi); nl += len(L); ne += len(E)
    vv, uu = np.mgrid[0:90, 0:160]; ry = np.stack([(uu * 12 + 6 - cx) / fx, (vv * 12 + 6 - cy) / fy, np.ones((90, 160))], -1) @ R.T
    with np.errstate(all='ignore'): z = -t[1] / ry[..., 1]
    z = np.where((z > .05) & (z < 2), z, 0)
    if not table:
        c = (Z['P'] - t) @ R; c = c[c[:, 2] > .05]; a = ((c[:, 0] / c[:, 2] * fx + cx) / 12).astype(int); b = ((c[:, 1] / c[:, 2] * fy + cy) / 12).astype(int); ok = (a >= 0) & (a < 160) & (b >= 0) & (b < 90)
        o = np.full((90, 160), 9.); np.minimum.at(o, (b[ok], a[ok]), c[ok, 2]); o = cv2.erode(o, np.ones((3, 3))); z = np.where(o < 9, o, z)
    z = np.where(z > 0, z + rnd.normal() * .01, 0)
    if jit: t = t + J[i, :3] * jit / 1000; R = R @ cv2.Rodrigues(J[i, 3:] * jit * .002)[0]
    f.write(struct.pack('>q', int(i * 125e6) + 1)); f.write(np.concatenate([R.ravel(), t]).astype('>f4').tobytes()); f.write(struct.pack('>ii', len(L), len(E))); f.write(np.array(L).astype('>f4').tobytes())
    for e in E: f.write(np.array(e[0]).astype('>f4').tobytes()); f.write(struct.pack('>I', e[1]))
    f.write(z.astype('>f4').tobytes())
print(n, 'コマ 線', nl / n, '楕円', ne / n)
