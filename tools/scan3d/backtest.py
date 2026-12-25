#!/usr/bin/env python3
"""3D スキャンのバックテスト：仕上げに使わなかった写真（取り置き）に、できた模型を描いて重ね、ずれを数える。

使い方: python3 backtest.py <Scan_dir> <harness_out_dir> [views=30] [--save] [--also=<他の出力>...]
  harness_out_dir は Harness の出力（textured.glb・poses.txt）。
指標（取り置きの写真ごと、960x540 で測り中央値を出す）
  edge_px   模型の輪郭から写真の一番近いエッジまでの距離 [px]（形・エッジのずれ。小さいほど良い）
  edge_in   輪郭のうち 3 px 以内に写真のエッジがある割合（大きいほど良い）
  dE_raw    模型の色と写真の色の差（Lab の平均、輪郭の 4 px 内側）。陰影・色の不自然さ
  dE_gain   写真ごとに明るさ 1 つを合わせた後の差（局所の陰影・色むらだけが残る）
  ncc       明暗の模様の相関（テクスチャのずれ・ぼけ。1 に近いほど良い）
  crush/clip 模型の範囲で写真が黒つぶれ（Y<=12）・白とび（Y>=250）している割合（HDR の効き目の目安）
"""
import json, struct, sys, os
import numpy as np, cv2

def load_glb(path):
    b = open(path, 'rb').read()
    jl = struct.unpack_from('<I', b, 12)[0]
    js = json.loads(b[20:20 + jl])
    off = 20 + jl
    bl = struct.unpack_from('<I', b, off)[0]; bin_ = b[off + 8: off + 8 + bl]
    def acc(i):
        a = js['accessors'][i]; v = js['bufferViews'][a['bufferView']]
        n = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4}[a['type']]
        dt = {5126: np.float32, 5125: np.uint32, 5123: np.uint16, 5121: np.uint8}[a['componentType']]
        o = v.get('byteOffset', 0) + a.get('byteOffset', 0)
        return np.frombuffer(bin_, dt, a['count'] * n, o).reshape(-1, n) if n > 1 else np.frombuffer(bin_, dt, a['count'], o)
    p = js['meshes'][0]['primitives'][0]
    pos = acc(p['attributes']['POSITION']).astype(np.float64)
    idx = acc(p['indices']).reshape(-1, 3).astype(np.int64)
    uv = acc(p['attributes']['TEXCOORD_0']) if 'TEXCOORD_0' in p['attributes'] else None
    col = acc(p['attributes']['COLOR_0']) if 'COLOR_0' in p['attributes'] else None
    tex = None
    if js.get('images'):
        v = js['bufferViews'][js['images'][0]['bufferView']]
        o = v.get('byteOffset', 0)
        tex = cv2.imdecode(np.frombuffer(bin_[o:o + v['byteLength']], np.uint8), cv2.IMREAD_UNCHANGED)
    return pos, idx, uv, col, tex

def rot_of(R): return np.array(R, np.float64).reshape(3, 3)

def render(pos, idx, uv, col, tex, R, t, K, W, H):
    """R: カメラ→世界、t: カメラの位置。返り値：色 (H,W,3) BGR と被覆 (H,W) と深さ"""
    fx, fy, cx, cy, k1, k2 = K
    pc = (pos - t) @ R  # 世界→カメラ
    z = pc[:, 2]
    x = pc[:, 0] / np.maximum(z, 1e-6); y = pc[:, 1] / np.maximum(z, 1e-6)
    r2 = x * x + y * y; d = 1 + k1 * r2 + k2 * r2 * r2
    u = fx * x * d + cx; v = fy * y * d + cy
    zb = np.full((H, W), np.inf); img = np.zeros((H, W, 3), np.float32); cov = np.zeros((H, W), bool)
    th, tw = (tex.shape[:2] if tex is not None else (1, 1))
    for f in idx:
        if (z[f] <= 0.02).any(): continue
        U = u[f]; V = v[f]
        x0 = max(int(np.floor(U.min())), 0); x1 = min(int(np.ceil(U.max())), W - 1)
        y0 = max(int(np.floor(V.min())), 0); y1 = min(int(np.ceil(V.max())), H - 1)
        if x0 > x1 or y0 > y1: continue
        den = (V[1] - V[2]) * (U[0] - U[2]) + (U[2] - U[1]) * (V[0] - V[2])
        if abs(den) < 1e-9: continue
        gx, gy = np.meshgrid(np.arange(x0, x1 + 1) + 0.0, np.arange(y0, y1 + 1) + 0.0)
        w0 = ((V[1] - V[2]) * (gx - U[2]) + (U[2] - U[1]) * (gy - V[2])) / den
        w1 = ((V[2] - V[0]) * (gx - U[2]) + (U[0] - U[2]) * (gy - V[2])) / den
        w2 = 1 - w0 - w1
        m = (w0 >= 0) & (w1 >= 0) & (w2 >= 0)
        if not m.any(): continue
        iz = w0 / z[f[0]] + w1 / z[f[1]] + w2 / z[f[2]]
        zz = 1 / np.maximum(iz, 1e-9)
        sub = zb[y0:y1 + 1, x0:x1 + 1]
        m &= zz < sub
        if not m.any(): continue
        # 透ける層：絵の抜けた画素は描かない
        if uv is not None and tex is not None and tex.shape[2] == 4:
            q = [(w / z[k]) / iz for w, k in zip((w0, w1, w2), f)]
            pu = sum(q[k] * uv[f[k], 0] for k in range(3)); pv = sum(q[k] * uv[f[k], 1] for k in range(3))
            m &= tex[np.clip((pv * th).astype(int), 0, th - 1), np.clip((pu * tw).astype(int), 0, tw - 1), 3] >= 128
            if not m.any(): continue
        sub[m] = zz[m]
        cov[y0:y1 + 1, x0:x1 + 1] |= m
        if uv is not None and tex is not None:
            a0, a1, a2 = (w0 / z[f[0]]) / iz, (w1 / z[f[1]]) / iz, (w2 / z[f[2]]) / iz
            tu = a0 * uv[f[0], 0] + a1 * uv[f[1], 0] + a2 * uv[f[2], 0]
            tv = a0 * uv[f[0], 1] + a1 * uv[f[1], 1] + a2 * uv[f[2], 1]
            px = np.clip((tu * tw).astype(int), 0, tw - 1); py = np.clip((tv * th).astype(int), 0, th - 1)
            c = tex[py, px, :3].astype(np.float32)
        elif col is not None:
            cc = col[f][:, :3].astype(np.float32); cc = cc * (255 if cc.max() <= 1.0 else 1)
            c = (w0[..., None] * cc[0] + w1[..., None] * cc[1] + w2[..., None] * cc[2])[..., ::-1]
        else:
            c = np.full(w0.shape + (3,), 128, np.float32)
        img[y0:y1 + 1, x0:x1 + 1][m] = c[m]
    return img, cov, zb

def pose_mat(R, t):
    M = np.eye(4); M[:3, :3] = R; M[:3, 3] = t; return M

def main():
    scan, hout = sys.argv[1], sys.argv[2]
    nviews = int(sys.argv[3]) if len(sys.argv) > 3 and sys.argv[3].isdigit() else 30
    save = '--save' in sys.argv
    js = json.load(open(os.path.join(scan, 'scan.json')))
    photos = js['photos']
    seg = max(set(p['segment'] for p in photos), key=lambda s: sum(p['segment'] == s for p in photos))
    ba = {}; K = None
    for ln in open(os.path.join(hout, 'poses.txt')):
        a = ln.split()
        if a[0] == 'K': K = [float(x) for x in a[1:]]
        else: ba[a[0]] = (rot_of([float(x) for x in a[1:10]]), np.array([float(x) for x in a[10:13]]))
    glb = os.path.join(hout, 'textured.glb')
    if not os.path.exists(glb): glb = os.path.join(hout, 'model.glb')
    pos, idx, uv, col, tex = load_glb(glb)
    W, H = 960, 540; s = W / 1280.0
    Kr = [K[0] * s, K[1] * s, (K[2] + 0.5) * s - 0.5, (K[3] + 0.5) * s - 0.5, K[4], K[5]]
    names = [p['file'] for p in photos]
    used = [i for i, p in enumerate(photos) if p['file'] in ba]
    # --also=<dir>：他の出力で使った写真も取り置きから外す（比べる出力の間で同じ写真で測るため）
    other = set()
    for a in sys.argv:
        if a.startswith('--also='):
            for ln in open(os.path.join(a[7:], 'poses.txt')): other.add(ln.split()[0])
    hold = [i for i, p in enumerate(photos) if p['segment'] == seg and p['file'] not in ba and p['file'] not in other]
    if len(hold) > nviews: hold = [hold[round(k * (len(hold) - 1) / (nviews - 1))] for k in range(nviews)]
    rows = []
    outd = os.path.join(hout, 'backtest'); os.makedirs(outd, exist_ok=True)
    for i in hold:
        p = photos[i]
        # 調整の補正を一番近い（時刻で）使った写真から移す：T = Tba_j · Tar_j^-1 · Tar_i
        j = min(used, key=lambda u: abs(photos[u]['timeNs'] - p['timeNs']))
        Rb, tb = ba[names[j]]
        M = pose_mat(Rb, tb) @ np.linalg.inv(pose_mat(rot_of(photos[j]['R']), photos[j]['t'])) @ pose_mat(rot_of(p['R']), p['t'])
        img, cov, _ = render(pos, idx, uv, col, tex, M[:3, :3], M[:3, 3], Kr, W, H)
        if cov.sum() < 500: continue
        ph = cv2.resize(cv2.imread(os.path.join(scan, p['file'])), (W, H), interpolation=cv2.INTER_AREA)
        g = cv2.cvtColor(ph, cv2.COLOR_BGR2GRAY)
        edges = cv2.Canny(cv2.GaussianBlur(g, (3, 3), 0), 40, 100)
        dist = cv2.distanceTransform(255 - edges, cv2.DIST_L2, 3)
        cm = cov.astype(np.uint8)
        contour = (cm - cv2.erode(cm, np.ones((3, 3), np.uint8))) > 0
        contour[:2] = contour[-2:] = False; contour[:, :2] = contour[:, -2:] = False
        inner = cv2.erode(cm, np.ones((9, 9), np.uint8)) > 0
        if contour.sum() < 50 or inner.sum() < 200: continue
        dd = dist[contour]
        L1 = cv2.cvtColor(np.clip(img, 0, 255).astype(np.uint8), cv2.COLOR_BGR2LAB).astype(np.float32)
        L2 = cv2.cvtColor(ph, cv2.COLOR_BGR2LAB).astype(np.float32)
        dE = np.linalg.norm(L1[inner] - L2[inner], axis=1).mean()
        gain = np.median(L2[inner][:, 0] + 1) / np.median(L1[inner][:, 0] + 1)
        img2 = np.clip(img * gain, 0, 255).astype(np.uint8)
        L1g = cv2.cvtColor(img2, cv2.COLOR_BGR2LAB).astype(np.float32)
        dEg = np.linalg.norm(L1g[inner] - L2[inner], axis=1).mean()
        a = cv2.cvtColor(img2, cv2.COLOR_BGR2GRAY).astype(np.float32)[inner]; b = g.astype(np.float32)[inner]
        a -= a.mean(); b -= b.mean(); ncc = float((a * b).sum() / (np.sqrt((a * a).sum() * (b * b).sum()) + 1e-6))
        Y = g[cov]
        rows.append(dict(file=p['file'], edge_px=float(np.median(dd)), edge_in=float((dd <= 3).mean()), dE_raw=float(dE), dE_gain=float(dEg),
                         gain=float(gain), ncc=ncc, crush=float((Y <= 12).mean()), clip=float((Y >= 250).mean())))
        if save:
            ov = ph.copy(); ov[cov] = (0.5 * ov[cov] + 0.5 * np.clip(img, 0, 255)[cov]).astype(np.uint8); ov[contour] = (0, 0, 255)
            cv2.imwrite(os.path.join(outd, os.path.basename(p['file'])), np.hstack([ph, np.clip(img, 0, 255).astype(np.uint8), ov]))
    keys = ['edge_px', 'edge_in', 'dE_raw', 'dE_gain', 'ncc', 'crush', 'clip', 'gain']
    with open(os.path.join(outd, 'views.tsv'), 'w') as f:
        f.write('file\t' + '\t'.join(keys) + '\n')
        for r in rows: f.write(r['file'] + '\t' + '\t'.join('%.4f' % r[k] for k in keys) + '\n')
    med = {k: float(np.median([r[k] for r in rows])) for k in keys}
    print('views %d ' % len(rows) + ' '.join('%s %.3f' % (k, med[k]) for k in keys))
    json.dump(dict(views=len(rows), **med), open(os.path.join(outd, 'summary.json'), 'w'))

if __name__ == '__main__':
    main()
