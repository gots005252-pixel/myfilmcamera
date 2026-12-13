#!/usr/bin/env python3
"""試作：輪郭の交わり（上限）を基準点（調整の 3D 点）で補正する。単純クリギング（ガウス型の共分散＋点の精度のナゲット）。

使い方: python3 krig.py <harness_out_dir> <in.npz> <out.npz> [--range=25] [--clamp=0.5]
 - 基準点 p の残差 r_p = (p − 面の最も近い点)·外向き法線（− は点が面より内＝模型が太い）
 - 補正の場 δ(x) = c(x)ᵀ (C + diag(σ_p² + σ0²))⁻¹ r を頂点で求め、頂点を法線方向に動かす
 - 輪郭の交わりは物の外側の上限なので、外向きの補正は clamp mm までに抑える
 - 1 点抜きの交差検証（LOO）で、補正前後の基準点の誤差を出す
"""
import sys, os
import numpy as np
from scipy.spatial import cKDTree

def arg(n, d): return next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--' + n + '=')), d)

def vnormals(v, f):
    fn = np.cross(v[f[:, 1]] - v[f[:, 0]], v[f[:, 2]] - v[f[:, 0]])
    n = np.zeros_like(v)
    for k in range(3): np.add.at(n, f[:, k], fn)
    n /= np.linalg.norm(n, axis=1, keepdims=True) + 1e-12
    if ((v - v.mean(0)) * n).sum() < 0: n = -n  # 外向きに
    return n

def main():
    hout, inp, outp = sys.argv[1:4]
    rho = float(arg('range', '25')) / 1000; clamp = float(arg('clamp', '0.5')) / 1000
    z = np.load(inp); v = z['pos'].astype(np.float64); f = z['idx'].astype(np.int64)
    n = vnormals(v, f)
    fx = float(open(os.path.join(hout, 'intr.txt')).read().split()[0])
    poses = [l.split() for l in open(os.path.join(hout, 'poses.txt')) if not l.startswith('K')]
    cams = np.array([[float(x) for x in a[10:13]] for a in poses])
    obs = np.loadtxt(os.path.join(hout, 'obs.txt'))
    key = np.round(obs[:, 3:6], 7); uk, inv = np.unique(key, axis=0, return_inverse=True); inv = inv.ravel()
    lo, hi = v.min(0), v.max(0)
    P, S = [], []
    for k in range(len(uk)):
        m = inv == k
        if m.sum() < 3: continue
        X = uk[k]
        if not ((X > lo - 0.002).all() and (X < hi + 0.002).all()) or X[1] < lo[1] + 0.008: continue
        d = cams[obs[m, 0].astype(int)] - X; Z = np.linalg.norm(d, axis=1); d /= Z[:, None]
        th = np.arccos(np.clip(d @ d.T, -1, 1)).max()
        sig = 0.7 * Z.mean() / fx / max(np.sin(th), 1e-3)
        if sig < 0.002: P.append(X); S.append(sig)
    P = np.array(P); S = np.array(S)
    tree = cKDTree(v); _, j = tree.query(P)
    r = ((P - v[j]) * n[j]).sum(1)
    ok = np.abs(r) < 0.010
    P, S, r = P[ok], S[ok], r[ok]
    # 外れ値に強く：中央値と MAD で 3σ を超えるものを外す
    med = np.median(r); mad = 1.4826 * np.median(np.abs(r - med)) + 1e-4
    ok = np.abs(r - med) < 3 * mad; P, S, r = P[ok], S[ok], r[ok]
    s2 = max(np.var(r), 1e-8); nug = S ** 2 + (0.0005) ** 2
    def cov(a, b): return s2 * np.exp(-((a[:, None] - b[None]) ** 2).sum(-1) / (2 * rho * rho))
    C = cov(P, P) + np.diag(nug)
    w = np.linalg.solve(C, r)
    # LOO（Dubrule の式：e_i = w_i / (C⁻¹)_ii）
    Ci = np.linalg.inv(C); loo = w / np.diag(Ci)
    print('points %d r med %.2f mm |r| med %.2f -> LOO |e| med %.2f mm (in3 %.2f -> %.2f)' % (
        len(r), np.median(r) * 1000, np.median(np.abs(r)) * 1000, np.median(np.abs(loo)) * 1000,
        (np.abs(r) <= 0.003).mean(), (np.abs(loo) <= 0.003).mean()), file=sys.stderr)
    dlt = np.zeros(len(v))
    for a in range(0, len(v), 20000): dlt[a:a + 20000] = cov(v[a:a + 20000], P) @ w
    dlt = np.minimum(dlt, clamp)
    v2 = v + dlt[:, None] * n
    np.savez(outp, pos=v2.astype(np.float32), idx=f.astype(np.int32))

if __name__ == '__main__':
    main()
