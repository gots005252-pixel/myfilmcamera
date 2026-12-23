#!/usr/bin/env python3
"""LiveReplay の結果を、コマの輪郭と比べて採点する：<poses.npz> <im> <parts.txt>
当たり＝写した部品の 6 割以上が向きの合う輪郭から 8 px 以内（写っているコマの上位 1/4。裏側に隠れるコマがあるため）。拾えた＝100 px 以上の検出線のうち部品から 8 px 以内の割合"""
import sys, numpy as np, cv2
Z = np.load(sys.argv[1]); K = Z['K']; k = float(Z['k']); KM = np.array([[K[0], 0, K[2]], [0, K[1], K[3]], [0, 0, 1]]); parts = [(l.split()[0], np.array(list(map(float, l.split()[1:7]))).reshape(-1, 3)) for l in open(sys.argv[3]) if l[0] in 'LA']
sc = [[] for _ in parts]; got = tot = 0; T = np.linspace(0, 1, 15)[:, None]
for i in range(0, len(Z['names']), 3):
    g = cv2.imread(f"{sys.argv[2]}/{Z['names'][i]}", 0); g = cv2.undistort(g, KM, np.array([k, 0, 0, 0.])) if abs(k) > 1e-3 else g
    h = cv2.GaussianBlur(cv2.resize(g, (960, 540), interpolation=cv2.INTER_AREA), (5, 5), 0); e = cv2.Canny(h, 20, 60); a = np.arctan2(cv2.Sobel(h, 3, 0, 1), cv2.Sobel(h, 3, 1, 0)); D = [cv2.distanceTransform(np.where((e > 0) & (np.cos(a - q * np.pi / 8) ** 2 > .8), 0, 255).astype(np.uint8), 2, 3) for q in range(8)]
    cv = np.full((540, 960), 255, np.uint8)
    for j, (c, p) in enumerate(parts):
        q = (p - Z['t'][i]) @ Z['R'][i]
        if (q[:, 2] < .05).any(): continue
        q = (q[:, :2] / q[:, 2:] * K[:2] + K[2:]) / 2; cv2.line(cv, tuple(map(int, q[0])), tuple(map(int, q[1])), 0, 1)
        s = (q[0] * (1 - T) + q[1] * T).astype(int); ins = (s[:, 0] >= 0) & (s[:, 0] < 960) & (s[:, 1] >= 0) & (s[:, 1] < 540)
        if ins.mean() < .7: continue
        d = q[1] - q[0]; o = int(round((np.arctan2(d[1], d[0]) + np.pi / 2) / (np.pi / 8))) % 8; sc[j].append((D[o][s[ins, 1], s[ins, 0]] < 4).mean())
    cd = cv2.distanceTransform(cv, 2, 3); L = cv2.createLineSegmentDetector().detect(h)[0].reshape(-1, 4)
    for l in L:
        if np.hypot(l[2] - l[0], l[3] - l[1]) < 50: continue
        s = (l[:2] * (1 - T) + l[2:] * T).astype(int).clip(0, [959, 539]); tot += 1; got += (cd[s[:, 1], s[:, 0]] < 4).mean() > .6
for c, n in (('L', '線'), ('A', '弧')):
    m = [np.percentile(s, 75) if s else 0 for s, p in zip(sc, parts) if p[0] == c]; print(n, len(m), '当たり', sum(x > .6 for x in m), end=' ')
print('拾えた長い線 %.0f%%' % (100 * got / max(tot, 1)))
if len(sys.argv) > 4: np.save(sys.argv[4], np.array([np.percentile(s, 75) if s else -1 for s in sc]))
