"""ChArUco 板（tools/scan3d/charuco.html）で写真の姿勢を検査する。
板は動かないので、写真ごとに 板の姿勢（PnP）× 写真の姿勢 で求めた「世界での板の位置」がばらつく分が姿勢の誤差（＋PnP の誤差）。

python3 -I charuco_check.py <Scan_dir> [--sq=0.0242] [--export=board.txt] [--odd=1] [--K=fx,fy,cx,cy,k1,k2（1280 幅、diag の joint 行）] [--poses=<Harness の poses.txt>]
"""
import cv2, numpy as np, json, sys
a = dict(x.split('=', 1) for x in sys.argv[2:] if x.startswith('--'))
S = sys.argv[1]; SQ = float(a.get('--sq', 0.0242))
d = json.load(open(S + '/scan.json')); ci = d['colorIntrinsics']
K = np.array([[ci['fx'], 0, ci['cx']], [0, ci['fy'], ci['cy']], [0, 0, 1]]); DC = None
if '--K' in a:  # 同時の調整で求めた内部の値（歪みを入れないと板の位置が数 mm ずれる）
    k = [float(x) for x in a['--K'].split(',')]; s = ci['width'] / 1280
    K = np.array([[k[0] * s, 0, k[2] * s], [0, k[1] * s, k[3] * s], [0, 0, 1]]); DC = np.array([k[4], k[5], 0, 0])
B = cv2.aruco.CharucoBoard((11, 7), SQ, SQ * 0.7, cv2.aruco.getPredefinedDictionary(cv2.aruco.DICT_4X4_50))
cp = cv2.aruco.CharucoParameters(); cp.tryRefineMarkers = True  # 記号の取りこぼしを板の並びで拾い直す（角 22→54 点）
det = cv2.aruco.CharucoDetector(B, cp, cv2.aruco.DetectorParameters())
C = np.array([SQ * 5.5, SQ * 3.5, 0])
srcs = {'ARCore': {}}
if '--poses' in a:
    srcs['poses'] = {}
    for l in open(a['--poses']):
        p = l.split()
        if p[0].startswith('photos'): srcs['poses'][p[0]] = (np.array(p[1:10], float).reshape(3, 3), np.array(p[10:13], float))
obs = {}; n_all = 0; ex = []
for p in d['photos']:
    n_all += 1
    im = cv2.imread(S + '/' + p['file'], 0)
    cc, ids, _, _ = det.detectBoard(im)
    srcs['ARCore'][p['file']] = (np.array(p['R']).reshape(3, 3), np.array(p['t']))
    if ids is None or len(ids) < 6: continue
    o, i = B.matchImagePoints(cc, ids)
    _, rv, tv = cv2.solvePnP(o, i, K, DC, flags=cv2.SOLVEPNP_IPPE)
    rv, tv = cv2.solvePnPRefineLM(o, i, K, DC, rv, tv)
    obs[p['file']] = (cv2.Rodrigues(rv)[0], tv.ravel(), len(ids))
    ex.append(p['file'] + ' %d ' % im.shape[1] + ' '.join('%d %.3f %.3f' % (k, u, v) for k, (u, v) in zip(ids.ravel(), cc.reshape(-1, 2))))
if '--export' in a: open(a['--export'], 'w').write('\n'.join(ex) + '\n')  # Harness の -Ds3d.boardtxt
if '--odd' in a: obs = {f: v for f, v in obs.items() if int(f[-8:-4]) % 2 == 1}  # boardsplit=1 の検査側
print('写真 %d 枚のうち板を検出 %d 枚、角の点 中央値 %d' % (n_all, len(obs), np.median([v[2] for v in obs.values()])))
common = [f for f in obs if all(f in s for s in srcs.values())]
for name, s in srcs.items():
    P = []; N = []
    for f in common:
        R, t = s[f]; Rcb, tcb, _ = obs[f]
        P.append(R @ (Rcb @ C + tcb) + t); N.append(R @ Rcb[:, 2])
    P = np.array(P); dev = np.linalg.norm(P - np.median(P, 0), axis=1) * 1000
    N = np.array(N); nm = N.mean(0); nm /= np.linalg.norm(nm); ang = np.degrees(np.arccos(np.clip(N @ nm, -1, 1)))
    print('%-7s n=%d 板の位置のばらつき mm 中央値 %.1f p90 %.1f 最大 %.1f ｜ 傾き° 中央値 %.2f p90 %.2f' % (
        name, len(common), np.median(dev), np.percentile(dev, 90), dev.max(), np.median(ang), np.percentile(ang, 90)))
