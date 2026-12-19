"""板の取り置きの検査：偶数の写真の検出と姿勢で板の位置を決め（三角測量＋剛体の当てはめ）、奇数の写真に角を投影してずれを測る。
PnP の誤差を含まない（板の位置を 1 枚ごとに求めないので）。Harness -Ds3d.boardsplit=1 の結果と、板なしの結果を同じ物差しで比べる。
python3 -I board_holdout.py <board.txt> <poses.txt（K 行つき）> [--sq=0.0242]
"""
import numpy as np, sys
a = dict(x.split('=', 1) for x in sys.argv[3:] if x.startswith('--')); SQ = float(a.get('--sq', 0.0242))
P = {}; K = None
for l in open(sys.argv[2]):
    p = l.split()
    if p[0] == 'K': K = [float(x) for x in p[1:]]
    elif p[0].startswith('photos'): P[p[0]] = (np.array(p[1:10], float).reshape(3, 3), np.array(p[10:13], float))
fx, fy, cx, cy, k1, k2 = K; s = 1280 / 1920
B = {}
for l in open(sys.argv[1]):
    p = l.split(); m = (len(p) - 2) // 3
    B[p[0]] = (np.array([int(p[2 + 3 * i]) for i in range(m)]), np.array([[float(p[3 + 3 * i]), float(p[4 + 3 * i])] for i in range(m)]) * s + (s - 1) / 2)
def ray(R, u, v):
    x = (u - cx) / fx; y = (v - cy) / fy; xu, yu = x, y
    for _ in range(8): r2 = xu * xu + yu * yu; d = 1 + k1 * r2 + k2 * r2 * r2; xu, yu = x / d, y / d
    w = R @ np.array([xu, yu, 1.0]); return w / np.linalg.norm(w)
A = np.zeros((60, 3, 3)); b = np.zeros((60, 3)); n = np.zeros(60, int)
for f, (ids, uv) in B.items():
    if int(f[-8:-4]) % 2 or f not in P: continue
    R, C = P[f]
    for i, (u, v) in zip(ids, uv):
        d = ray(R, u, v); M = np.eye(3) - np.outer(d, d); A[i] += M; b[i] += M @ C; n[i] += 1
ok = n >= 2; X = np.array([np.linalg.solve(A[i], b[i]) for i in range(60) if ok[i]])
Y = np.array([[(i % 10 + 1) * SQ, (i // 10 + 1) * SQ, 0] for i in range(60) if ok[i]])
my, mx = Y.mean(0), X.mean(0); U, S, Vt = np.linalg.svd((Y - my).T @ (X - mx)); D = np.diag([1, 1, np.sign(np.linalg.det(Vt.T @ U.T))])
Rb = Vt.T @ D @ U.T; tb = mx - Rb @ my
fit = np.linalg.norm((Rb @ Y.T).T + tb - X, axis=1) * 1000
err = []; errmm = []
for f, (ids, uv) in B.items():
    if int(f[-8:-4]) % 2 == 0 or f not in P: continue
    R, C = P[f]
    for i, (u, v) in zip(ids, uv):
        Xw = Rb @ np.array([(i % 10 + 1) * SQ, (i // 10 + 1) * SQ, 0]) + tb; pc = R.T @ (Xw - C)
        xn, yn = pc[0] / pc[2], pc[1] / pc[2]; r2 = xn * xn + yn * yn; d = 1 + k1 * r2 + k2 * r2 * r2
        e = np.hypot(fx * xn * d + cx - u, fy * yn * d + cy - v); err.append(e); errmm.append(e * pc[2] / fx * 1000)
err = np.array(err); errmm = np.array(errmm)
print('板の当てはめ（偶数）角 %d 点 平面からのずれ mm 中央値 %.2f p90 %.2f ｜ 取り置き（奇数）角 %d 点：px 中央値 %.2f p90 %.2f ／ 板の面で mm 中央値 %.2f p90 %.2f 最大 %.1f' % (
    ok.sum(), np.median(fit), np.percentile(fit, 90), len(err), np.median(err), np.percentile(err, 90), np.median(errmm), np.percentile(errmm, 90), errmm.max()))
