# 1 枚ずつの正射画像で 2D の形を当て、写真の間のばらつきで確かめる
import sys,numpy as np,cv2,json,itertools;sys.path.insert(0,__import__('os').path.dirname(__file__))
from scipy.optimize import minimize
from shapes2 import oct2,trap4,AX
MM=0.125
def grad(a):
    ok=a>0;L=cv2.GaussianBlur(np.where(ok,a,np.median(a[ok])).astype(np.float32),(0,0),2.0)
    gx=cv2.Sobel(L,cv2.CV_32F,1,0);gy=cv2.Sobel(L,cv2.CV_32F,0,1);s0=np.percentile(np.hypot(gx,gy)[ok],97);return gx/s0,gy/s0,ok
def c2d(G,xy):
    gx,gy,ok=G;uv=xy/MM;t=np.roll(uv,-1,0)-uv;t/=np.linalg.norm(t,axis=1)[:,None]+1e-9
    m=(uv[:,0]>2)&(uv[:,0]<gx.shape[1]-3)&(uv[:,1]>2)&(uv[:,1]<gx.shape[0]-3)
    A=cv2.remap(gx,uv[:,0:1].astype(np.float32),uv[:,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0];B=cv2.remap(gy,uv[:,0:1].astype(np.float32),uv[:,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
    okp=m&(cv2.remap(ok.astype(np.float32),uv[:,0:1].astype(np.float32),uv[:,1:2].astype(np.float32),cv2.INTER_NEAREST)[:,0]>0)
    if okp.mean()<0.8:return 1.0
    return 1-np.mean(np.minimum(np.abs(-A*t[:,1]+B*t[:,0]),1)[okp])
def nm(f,p0,step):
    p0=np.array(p0,float);S0=np.vstack([p0]+[p0+np.eye(len(p0))[i]*step[i] for i in range(len(p0))])
    return minimize(f,p0,method='Nelder-Mead',options=dict(initial_simplex=S0,maxiter=4000,xatol=0.01,fatol=1e-5))
res={'oct':[],'trap':[]}
for j in range(int(sys.argv[1])):
    G=grad(np.load(f'ok_{j}.npy'))
    best=None
    for ct,cb in ((8,19),(5,19),(10,16),(8,24)):
        r=nm(lambda p:c2d(G,oct2(p,400)),[67.5,5.5,113.8,53.6,ct,cb],[1,1,1,1,2,2])
        if best is None or r.fun<best.fun:best=r
    res['oct'].append(best.x.tolist()+[best.fun])
    gs=[]
    for d1,d2,w1,w2 in itertools.product((44,47,50),(57,60,63,66),(10,15,20,26,32),(10,15,20,26,32)):
        gs.append((c2d(G,trap4([d1,d2,w1,w2,0],60)),d1,d2,w1,w2))
    gs.sort();bt=None
    for g in gs[:4]:
        r=nm(lambda p:c2d(G,trap4([p[0],max(p[1],p[0]+6),max(p[2],6),max(p[3],6),p[4]],60)),list(g[1:])+[0.0],[1.5,1.5,2,2,2])
        if bt is None or r.fun<bt.fun:bt=r
    res['trap'].append(bt.x.tolist()+[bt.fun])
    # 対照：3 mm ずらした形
    rng=np.random.default_rng(j)
    sh=np.mean([c2d(G,trap4(np.r_[bt.x[:4]+rng.normal(0,3,4),bt.x[4]],60)) for _ in range(10)])
    print(j,'OCT',np.round(best.x,2).tolist(),round(best.fun,3),'| TRAP',np.round(bt.x,2).tolist(),round(bt.fun,3),'shifted',round(sh,3),flush=True)
json.dump(res,open('fit2d.json','w'))
for k in res:
    A=np.array(res[k]);print(k,'mean',A.mean(0).round(2).tolist(),'std',A.std(0).round(2).tolist())
