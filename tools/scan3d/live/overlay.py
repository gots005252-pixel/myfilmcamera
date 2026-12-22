#!/usr/bin/env python3
"""LiveReplay の結果を写真に重ねる（隠れは考えない）：<Scan_dir> <parts.txt> <out.jpg> 写真番号..."""
import sys, json, numpy as np, cv2
d, t, o = sys.argv[1:4]; S = json.load(open(d + '/scan.json')); K = S['colorIntrinsics']; R = [l.split() for l in open(t)]; ims = []
for i in map(int, sys.argv[4:]):
    p = S['photos'][i]; im = cv2.imread(f"{d}/{p['file']}"); Q = np.array(p['R']).reshape(3, 3); ov = im.copy()
    def pr(v): c = (np.array(v).reshape(-1, 3) - p['t']) @ Q; return None if (c[:, 2] < .05).any() else (c[:, :2] / c[:, 2:] * [K['fx'], K['fy']] + [K['cx'], K['cy']]).astype(int)
    for r in R:
        q = pr(list(map(float, r[1:])))
        if q is not None and r[0] == 'F': cv2.fillPoly(ov, [q], (255, 90, 0))
    im = cv2.addWeighted(ov, .3, im, .7, 0)
    for r in R:
        q = pr(list(map(float, r[1:])))
        if q is not None and r[0] != 'F': cv2.line(im, tuple(map(int, q[0])), tuple(map(int, q[1])), {'L': (0, 255, 0), 'A': (0, 0, 255), 'X': (255, 0, 255)}[r[0]], 5 if r[0] == 'X' else 2)
    ims.append(cv2.resize(im, (800, 450)))
cv2.imwrite(o, np.vstack([np.hstack(ims[i:i + 2]) for i in range(0, len(ims), 2)]))
