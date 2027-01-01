import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
from backtest import load_glb
import numpy as np,cv2
p,f,uv,c,tex=load_glb(sys.argv[1]+'/textured.glb');H,W=tex.shape[:2]
g=tex[:,:,:3].max(2);b=[]
S=np.random.default_rng(0).dirichlet([1,1,1],60)
for i,t in enumerate(f):
    q=uv[t]*[W,H];n=0
    for s in S:
        x,y=(s@q).astype(int);n+=g[min(y,H-1),min(x,W-1)]>170
    if n>4:
        nn=np.cross(p[t[1]]-p[t[0]],p[t[2]]-p[t[0]]);ar=np.linalg.norm(nn)/2;nn/=ar*2+1e-12
        b.append((round(n/60*ar*1e6,1),i,round(n/60,2),round(ar*1e6,1),nn.round(2),p[t].mean(0).round(3),q.round(0).tolist()))
b.sort(key=lambda r:-r[0]);print('bright mm2',sum(r[0] for r in b),len(b))
for r in b[:int(sys.argv[2])]: print(*r)
