#!/usr/bin/env python3
"""ScanLive.detect と同じ手順の 2D 検出を写真（撮影フォルダの photos）にかけ、LiveReplay.kt が読む dets.bin を作る。
  python3 live_dets.py <Scan_dir> <out.bin> [--old] [--seg=1] [--floor=床の高さ m（diag の floor y）]
深度は points.ply の点と床から作り、コマごとの偏り（25 mm）と揺らぎを足す（撮影中の深度は記録に残らないため）。"""
import sys, json, struct, math, numpy as np, cv2
d, out = sys.argv[1], sys.argv[2]; old = '--old' in sys.argv
seg = [int(a[6:]) for a in sys.argv if a.startswith('--seg=')]
P = dict(line=40., ax=8., cov=.3, arc=30, ml=150, me=30) if old else dict(line=16., ax=5., cov=.2, arc=18, ml=250, me=40)
S = json.load(open(d + '/scan.json')); K = S['colorIntrinsics']; bc = np.array(S['box']['center']); bs = S['box']['size']
raw = open(d + '/points.ply', 'rb').read(); h = raw.index(b'end_header\n') + 11; hd = raw[:h].decode(); n = int(hd.split('element vertex ')[1].split()[0])
props = [l.split()[1:] for l in hd.splitlines() if l.startswith('property')]
dt = np.dtype([(p[1], {'float': '<f4', 'uchar': 'u1'}[p[0]]) for p in props]); v = np.frombuffer(raw, dt, n, h)
floor = next((float(a[8:]) for a in sys.argv if a.startswith("--floor=")), 0.027); pts = np.stack([v['x'], v['y'], v['z']], 1) + [bc[0], floor, bc[2]]
rnd = np.random.default_rng(1); SEG = 32
def split(c):
    n = len(c); k = 7; a = np.roll(c, k, 0); e = np.roll(c, -k, 0); u = c - a; w = e - c
    dot = (u * w).sum(1); cut = (dot < .64 * np.hypot(*u.T) * np.hypot(*w.T)) | ((u == 0).all(1))
    if not cut.any(): return [c]
    i0 = int(np.argmax(cut)); r = []; run = []
    for j in range(1, n + 1):
        i = (i0 + j) % n
        if cut[i]:
            if len(run) >= P['arc']: r.append(np.array(run))
            run = []
        else: run.append(c[i])
    return r
def detect(g, roi):
    H, W = g.shape; x0 = min(max(roi[0], 0), W - 2); y0 = min(max(roi[1], 0), H - 2); x1 = min(max(roi[2], x0 + 2), W); y1 = min(max(roi[3], y0 + 2), H)
    c = g[y0:y1, x0:x1]; s = min(1., 960 / max(c.shape)); im = cv2.resize(c, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    lm = cv2.createLineSegmentDetector().detect(im)[0]; L = [] if lm is None else [l for l in lm.reshape(-1, 4) if math.hypot(l[2] - l[0], l[3] - l[1]) >= P['line']]
    L.sort(key=lambda l: -math.hypot(l[2] - l[0], l[3] - l[1])); L = [[l[0] / s + x0, l[1] / s + y0, l[2] / s + x0, l[3] / s + y0] for l in L[:P['ml']]]
    ed = cv2.Canny(cv2.GaussianBlur(im, (5, 5), 0), 30, 90); cs, _ = cv2.findContours(ed, cv2.RETR_LIST, cv2.CHAIN_APPROX_NONE); E = []
    for q in cs:
        if len(q) < P['arc']: continue
        for p in split(q.reshape(-1, 2).astype(np.float64)):
            (cx, cy), (w, h2), an = cv2.fitEllipse(p.astype(np.float32)); a, b = w / 2, h2 / 2; big, small = max(a, b), min(a, b)
            if not (small >= P['ax'] and small / big > .15 and big < 480): continue
            th = math.radians(an if a >= b else an + 90); ct, st = math.cos(th), math.sin(th); D = p - [cx, cy]
            u = (D[:, 0] * ct + D[:, 1] * st) / big; w2 = (-D[:, 0] * st + D[:, 1] * ct) / small
            err = np.mean(np.abs(np.hypot(u, w2) - 1)) * small; mask = 0
            for m in set((np.floor(np.arctan2(w2, u) / (2 * math.pi) * SEG).astype(int) % SEG).tolist()): mask |= 1 << m
            cov = bin(mask).count('1') / SEG
            if cov < P['cov'] or err > 1.2 * min(1., .4 + cov): continue
            E.append([[cx / s + x0, cy / s + y0, big / s, small / s, math.degrees(th)], mask])
    E.sort(key=lambda e: -(bin(e[1]).count('1') * 1000 + int(e[0][2]))); kp = []
    for e in E:
        k = next((g for g in kp if math.hypot(g[0][0] - e[0][0], g[0][1] - e[0][1]) < max(6, .05 * g[0][2]) and abs(g[0][2] - e[0][2]) < .08 * g[0][2]), None)
        if k is None: kp.append(e)
        elif abs(k[0][4] - e[0][4]) < 15: k[1] |= e[1]
    return L, kp[:P['me']]
f = open(out, 'wb'); ph = [p for p in S['photos'] if not seg or p['segment'] in seg]
f.write(struct.pack('>i', len(ph))); f.write(struct.pack('>4f', bc[0], bc[1] - bs / 2, bc[2], bs)); nl = ne = 0
for p in ph:
    R = np.array(p['R']).reshape(3, 3); t = np.array(p['t']); g = cv2.imread(f"{d}/{p['file']}", 0)
    cn = np.array([[bc[0] + sx * bs / 2, bc[1] + sy * bs / 2, bc[2] + sz * bs / 2] for sx in (-1, 1) for sy in (-1, 1) for sz in (-1, 1)]); c = (cn - t) @ R
    if (c[:, 2] < .02).any(): roi = [0, 0, 1920, 1080]
    else:
        x = c[:, 0] / c[:, 2] * K['fx'] + K['cx']; y = c[:, 1] / c[:, 2] * K['fy'] + K['cy']; m = .1 * max(np.ptp(x), np.ptp(y)); roi = [int(x.min() - m), int(y.min() - m), int(x.max() + m), int(y.max() + m)]
    L, E = detect(g, roi); nl += len(L); ne += len(E)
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
