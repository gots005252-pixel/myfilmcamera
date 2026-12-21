# 八角形の 2D 形を最も正面の 1 枚（ortho1）の勾配で当て、その形のまま高さを多視点で掃引
import sys,numpy as np,json,cv2;sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
from scipy.optimize import minimize
exec(open('run3.py').read().split('out={}')[0].split('from pfit import *')[1])
a=np.load('ortho1.npy');MM=0.125;ok=a>0
L=cv2.GaussianBlur(np.where(ok,a,np.median(a[ok])).astype(np.float32),(0,0),2.0)
gx=cv2.Sobel(L,cv2.CV_32F,1,0);gy=cv2.Sobel(L,cv2.CV_32F,0,1);s0=np.percentile(np.hypot(gx,gy)[ok],97);gx/=s0;gy/=s0
def c2d(xy):
    uv=xy/MM;t=np.roll(uv,-1,0)-uv;t/=np.linalg.norm(t,axis=1)[:,None]+1e-9
    a_=cv2.remap(gx,uv[:,0:1].astype(np.float32),uv[:,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0];b_=cv2.remap(gy,uv[:,0:1].astype(np.float32),uv[:,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
    return 1-np.mean(np.minimum(np.abs(-a_*t[:,1]+b_*t[:,0]),1))
best=None
for c in (10,13,16):
    for w,h in ((102.6,94.4),(100,100),(104,98)):
        p0=np.array([68.5,55.5,w,h,c,0.5]);S0=np.vstack([p0]+[p0+np.eye(6)[i]*[2,2,3,3,2,1][i] for i in range(6)])
        r=minimize(lambda p:c2d(octa(p,400)),p0,method='Nelder-Mead',options=dict(initial_simplex=S0,maxiter=3000))
        if best is None or r.fun<best.fun:best=r
p=best.x;print('2D', p.round(2),'cost %.3f'%best.fun)
# 対照：でたらめに 3 mm ずらした八角形
rng=np.random.default_rng(0);print('2D ずらし 3mm',np.round(np.mean([c2d(octa(p+np.r_[rng.normal(0,3,2),0,0,0,0],400)) for _ in range(20)]),3))
hs=np.arange(-10,10.5,1.0);prof=[cost(octa(p),h) for h in hs];i=int(np.argmin(prof))
print('高さ掃引（多視点）:',[(float(h),round(c,3)) for h,c in zip(hs,prof)])
out=json.load(open('fit3.json'));out['octagon']=dict(p=p.round(2).tolist(),cost2d=round(best.fun,3),h=float(hs[i]),cost=round(prof[i],3),h_profile=[(float(h),round(c,3)) for h,c in zip(hs,prof)])
json.dump(out,open('fit3.json','w'),ensure_ascii=False,indent=0)
