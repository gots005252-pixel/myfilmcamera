#!/usr/bin/env python3
"""ScanLive.detect と同じ手順の 2D 検出を写真（撮影フォルダの photos）にかけ、LiveReplay.kt が読む dets.bin を作る。
  python3 live_dets.py <Scan_dir> <out.bin> [--seg=1] [--floor=床の高さ m（diag の floor y）]
深度は points.ply の点と床から作り、コマごとの偏り（25 mm）と揺らぎを足す（撮影中の深度は記録に残らないため）。"""
import sys, json, struct, math, numpy as np, cv2
d, out = sys.argv[1], sys.argv[2]
seg = [int(a[6:]) for a in sys.argv if a.startswith('--seg=')]
S = json.load(open(d + '/scan.json')); K = S['colorIntrinsics']; bc = np.array(S['box']['center']); bs = S['box']['size']
raw = open(d + '/points.ply', 'rb').read(); h = raw.index(b'end_header\n') + 11; hd = raw[:h].decode(); n = int(hd.split('element vertex ')[1].split()[0])
props = [l.split()[1:] for l in hd.splitlines() if l.startswith('property')]
dt = np.dtype([(p[1], {'float': '<f4', 'uchar': 'u1'}[p[0]]) for p in props]); v = np.frombuffer(raw, dt, n, h)
floor = next((float(a[8:]) for a in sys.argv if a.startswith("--floor=")), 0.027); pts = np.stack([v['x'], v['y'], v['z']], 1) + [bc[0], floor, bc[2]]
rnd = np.random.default_rng(1); SEG = 32
from detect2d import detect, put_edges
f = open(out, 'wb'); fe = open(out + '.edge', 'wb'); ph = [p for p in S['photos'] if not seg or p['segment'] in seg]
f.write(struct.pack('>i', len(ph))); f.write(struct.pack('>4f', bc[0], bc[1] - bs / 2, bc[2], bs)); f.write(struct.pack('>6f', K['fx'], K['fy'], K['cx'], K['cy'], 1920, 1080)); nl = ne = 0
for p in ph:
    R = np.array(p['R']).reshape(3, 3); t = np.array(p['t']); g = cv2.imread(f"{d}/{p['file']}", 0)
    cn = np.array([[bc[0] + sx * bs / 2, bc[1] + sy * bs / 2, bc[2] + sz * bs / 2] for sx in (-1, 1) for sy in (-1, 1) for sz in (-1, 1)]); c = (cn - t) @ R
    if (c[:, 2] < .02).any(): roi = [0, 0, 1920, 1080]
    else:
        x = c[:, 0] / c[:, 2] * K['fx'] + K['cx']; y = c[:, 1] / c[:, 2] * K['fy'] + K['cy']; m = .1 * max(np.ptp(x), np.ptp(y)); roi = [int(x.min() - m), int(y.min() - m), int(x.max() + m), int(y.max() + m)]
    put_edges(fe, g); L, E = detect(g, roi); nl += len(L); ne += len(E)
    vv, uu = np.mgrid[0:90, 0:160]; ry = np.stack([(uu * 12 + 6 - K['cx']) / K['fx'], (vv * 12 + 6 - K['cy']) / K['fy'], np.ones((90, 160))], -1) @ R.T
    with np.errstate(all='ignore'): z = (floor - t[1]) / ry[..., 1]
    z = np.where((z > .05) & (z < 2), z, 0); c = (pts - t) @ R; c = c[c[:, 2] > .05]; a = (c[:, 0] / c[:, 2] * K['fx'] + K['cx']) / 12; b = (c[:, 1] / c[:, 2] * K['fy'] + K['cy']) / 12
    ok = (a >= 0) & (a < 160) & (b >= 0) & (b < 90); o = np.full((90, 160), 9.); np.minimum.at(o, (b[ok].astype(int), a[ok].astype(int)), c[ok, 2]); z = np.where(o < 9, o, z)
    z = np.where(z > 0, z + rnd.normal() * .025 + cv2.resize(rnd.normal(0, .006, (5, 8)), (160, 90)), 0)
    f.write(struct.pack('>q', p['timeNs'])); f.write(np.concatenate([p['R'], p['t']]).astype('>f4').tobytes()); f.write(struct.pack('>ii', len(L), len(E)))
    f.write(np.array(L).astype('>f4').tobytes())
    for e in E: f.write(np.array(e[0]).astype('>f4').tobytes()); f.write(struct.pack('>I', e[1]))
    f.write(z.astype('>f4').tobytes())
print(len(ph), 'photos  lines', nl / len(ph), 'arcs', ne / len(ph))
