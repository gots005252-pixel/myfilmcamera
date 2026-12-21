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
