import sys;sys.path[:0]=['/home/claude/w','/home/claude/refl'];import os;os.chdir('/home/claude')
from core import *;import cv2,pickle
GH,GW=180,360;NB=TR.query(DIR,7)[1]
_v,_u=np.mgrid[0:GH,0:GW];_t=(_v+.5)/GH*np.pi;_p=(_u+.5)/GW*2*np.pi-np.pi;GD=np.stack([np.sin(_t)*np.cos(_p),np.cos(_t),np.sin(_t)*np.sin(_p)],-1);_gn,_gw=basis(GD)
def raster(E): return look(E,_gn,_gw).astype(np.float32)
def cover(r,W): # 光の地図のうち実際に測った向き
    n,_=basis(r);c=np.bincount(n[...,0].ravel(),W.ravel(),K);c=.5*c+.5*c[NB].mean(1);return raster(np.repeat((c>.8).astype(np.float32)[:,None],3,1))[...,:1]
def samp(M,r): # 向き r の光（緯度経度の表から）
    s=r.shape[:-1];r=r.reshape(-1,3);u=(np.arctan2(r[:,2],r[:,0])+np.pi)/(2*np.pi)*GW-.5;v=np.arccos(np.clip(r[:,1],-1,1))/np.pi*GH-.5;p=-len(u)%4096;f=lambda a:np.pad(a.astype(np.float32),(0,p),mode='edge').reshape(-1,4096);return cv2.remap(np.pad(M,((0,0),(1,1),(0,0)),mode='wrap'),f(u+1),f(v),1,borderMode=cv2.BORDER_REPLICATE).reshape(-1,M.shape[2] if M.ndim==3 else 1)[:len(u)].reshape(*s,-1)
def cost_metal(I,W,Vd,N,ME,MC,T,free=.25): # 候補の向き N[C,P,3] または N[C,3] ごとの食い違い
    out=np.zeros((len(N),I.shape[1]),np.float32);tw=(W[...,None]*I*I).sum((0,2))+1e-6
    for k,n in enumerate(N):
        n=np.broadcast_to(n,(I.shape[1],3));c=(Vd*n[None]).sum(2);r=2*c[...,None]*n[None]-Vd;L=samp(ME,r)*T;cv=samp(MC,r)[...,0];w=W*(c>.15);g=np.clip((w[...,None]*L*I).sum((0,2))/((w[...,None]*L*L).sum((0,2))+1e-6),1-free,1+free);e=np.abs(I-g[None,:,None]*L).mean(2)/(I.mean(2)+.05);e=np.minimum(e,1.)
        w2=w*(.3+.7*cv);out[k]=((w2*e).sum(0)+1.*(W*(c<=.15)).sum(0)+.35*(w*(1-cv)*.7).sum(0))/np.maximum(W.sum(0),1e-6)
    return out
