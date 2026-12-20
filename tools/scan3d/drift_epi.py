import json, sys, cv2, numpy as np
D = sys.argv[1]
d = json.load(open(D + '/scan.json'))
K = d['colorIntrinsics']; s = 0.5
Km = np.array([[K['fx']*s, 0, K['cx']*s], [0, K['fy']*s, K['cy']*s], [0, 0, 1]])
ph = d['photos']
orb = cv2.ORB_create(3000)
feat = []
for p in ph:
    g = cv2.imread(D + '/' + p['file'], cv2.IMREAD_GRAYSCALE)
    g = cv2.resize(g, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    feat.append(orb.detectAndCompute(g, None))
bf = cv2.BFMatcher(cv2.NORM_HAMMING, crossCheck=True)
Ki = np.linalg.inv(Km)
def pose(p, tr):
    R = np.array(p['R']).reshape(3, 3)
    return (R.T if tr else R), np.array(p['t'])
def skew(v): return np.array([[0, -v[2], v[1]], [v[2], 0, -v[0]], [-v[1], v[0], 0]])
for tr in (False, True):
    out = []
    for i in range(1, len(ph)):
        for j in (i - 1,):
            ka, da = feat[j]; kb, db = feat[i]
            if da is None or db is None: continue
            m = bf.match(da, db)
            if len(m) < 30: continue
            a = np.float32([ka[x.queryIdx].pt for x in m]); b = np.float32([kb[x.trainIdx].pt for x in m])
            F0, inl = cv2.findFundamentalMat(a, b, cv2.FM_RANSAC, 1.0, 0.999)
            if F0 is None: continue
            inl = inl.ravel() == 1; a = a[inl]; b = b[inl]
            Ra, ta = pose(ph[j], tr); Rb, tb = pose(ph[i], tr)
            # cam->world: X_w = R X_c + t  => relative b<-a
            Rab = Rb.T @ Ra; tab = Rb.T @ (ta - tb)
            if np.linalg.norm(tab) < 0.01: continue
            F = Ki.T @ skew(tab) @ Rab @ Ki
            A = np.c_[a, np.ones(len(a))]; B = np.c_[b, np.ones(len(b))]
            Fa = A @ F.T; Fb = B @ F
            num = np.sum(B * Fa, 1) ** 2
            den = Fa[:, 0]**2 + Fa[:, 1]**2 + Fb[:, 0]**2 + Fb[:, 1]**2
            err = np.sqrt(num / den)
            t0 = (ph[i]['timeNs'] - d['frames'][0]['timeNs']) / 1e9
            out.append((i, t0, len(a), float(np.median(err)), ph[i]['segment']))
    med = np.median([o[3] for o in out])
    print('transpose', tr, 'overall median px', round(med, 2))
    if med < 5:
        for o in out: print('%3d %6.1fs n%4d med %.2fpx seg%d %s' % (*o, '<<<' if o[3] > 3 else ''))
