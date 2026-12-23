#!/usr/bin/env python3
"""acrylic.c の正解（箱の稜 12 本・円柱の円 2 つ、アンカー＝机の原点）と LiveReplay の結果を比べる：<parts.txt>"""
import sys, numpy as np
c, s = np.cos(.35), np.sin(.35); w = lambda x, y, z: np.array([c * x + s * z - .045, y, -s * x + c * z])
q = [w(a * .03, y, b * .025) for y in (0, .04) for a, b in ((-1, -1), (1, -1), (1, 1), (-1, 1))]; E = [(q[i], q[(i + 1) % 4]) for i in range(4)] + [(q[4 + i], q[4 + (i + 1) % 4]) for i in range(4)] + [(q[i], q[i + 4]) for i in range(4)]
T = np.linspace(0, 1, 21)[:, None]; e = [a * (1 - T) + b * T for a, b in E]; g = np.linspace(0, 2 * np.pi, 65)[:, None]; e += [np.hstack([.05 + .02 * np.cos(g), 0 * g + y, .01 + .02 * np.sin(g)]) for y in (.06, 0)]
R = [(l.split()[0], np.array(list(map(float, l.split()[1:]))).reshape(-1, 3)) for l in open(sys.argv[1])]; P = [(k, p[0] * (1 - T) + p[1] * T) for k, p in R if k in 'LA']
A = np.concatenate([p for _, p in P]) if P else np.full((1, 3), 9.); d = lambda a, b: np.linalg.norm(a[:, None] - b[None], axis=2).min(1)
print('稜の拾えた割合 上の4 %.0f%% 縦の4 %.0f%% 底の4 %.0f%% 円 上 %.0f%% 底 %.0f%%' % tuple(100 * np.mean([(d(x, A) < .003).mean() for x in g]) for g in (e[4:8], e[8:12], e[:4], e[12:13], e[13:])))
G = np.concatenate(e); up = [p for _, p in P if p[:, 1].max() > .006]; print('机より上の部品', len(up), '正しい', sum((d(p, G) < .004).mean() > .8 for p in up), '面', [' '.join('%.0f' % (v * 1000) for v in p.ravel()) for k, p in R if k == 'F'], '軸', [' '.join('%.0f' % (v * 1000) for v in p.ravel()) for k, p in R if k == 'X'])
