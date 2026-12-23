#!/usr/bin/env python3
"""LiveReplay の結果を動画のコマに重ねる：<poses.npz> <im> <parts.txt> <out.jpg> コマ番号..."""
import sys, numpy as np, cv2
Z = np.load(sys.argv[1]); R = [l.split() for l in open(sys.argv[3])]; SKIP = 'FL' if any(x[0] in 'SC' for x in R) else 'F'; ims = []; K = Z['K']
for i in map(int, sys.argv[5:]):
    im = cv2.imread(f"{sys.argv[2]}/{Z['names'][i]}"); Q = Z['R'][i]; ov = im.copy()
    def pr(v): c = (np.array(v).reshape(-1, 3) - Z['t'][i]) @ Q; return None if (c[:, 2] < .05).any() else (c[:, :2] / c[:, 2:] * K[:2] + K[2:]).astype(int)
    for r in R:
        q = pr(list(map(float, r[1:])))
        if q is not None and r[0] == 'F': cv2.fillPoly(ov, [q], (255, 90, 0))
    im = cv2.addWeighted(ov, .3, im, .7, 0)
    for r in R:
        q = pr(list(map(float, r[1:])))
        if q is not None and r[0] not in SKIP: cv2.line(im, tuple(map(int, q[0])), tuple(map(int, q[1])), {'L': (0, 255, 255), 'A': (0, 0, 255), 'X': (255, 0, 255), 'S': (0, 255, 0), 'C': (60, 60, 255), 'Y': (0, 230, 255)}[r[0]], {'X': 5, 'Y': 1}.get(r[0], 3))
    ims.append(cv2.resize(im, (960, 540)))
cv2.imwrite(sys.argv[4], np.vstack([np.hstack(ims[i:i + 2]) for i in range(0, len(ims), 2)]))
