# 松葉のかたまり：中心から見た半径を低い次数の球面調和で表す、閉じた面
import numpy as np;from prim import Grid,nz
from scipy.spatial import cKDTree as KT
def sh(d,L): # 実数の球面調和（多項式で）L=0..2＋上下非対称の3次
    x,y,z=d.T;c=[np.ones_like(x)]
    if L>=1: c+=[x,y,z]
    if L>=2: c+=[x*y,y*z,z*x,x*x-z*z,3*y*y-1]
    if L>=3: c+=[x*(x*x-3*z*z),z*(3*x*x-z*z),y*(x*x-z*z),x*y*z,x*(5*y*y-1),z*(5*y*y-1),y*(5*y*y-3)]
    if L>=4: c+=[x**4-6*x*x*z*z+z**4,x*z*(x*x-z*z),y*x*(x*x-3*z*z),y*z*(3*x*x-z*z),(7*y*y-1)*(x*x-z*z),(7*y*y-1)*x*z,x*y*(7*y*y-3),z*y*(7*y*y-3),35*y**4-30*y*y+3]
    return np.stack(c,1)
class Blob(Grid):
    closed=True;sgn=-1.
    def __init__(o,P,L=3,q=.6,nu=25,nv=48,lam=.02,inside=None): # 中心と3軸の長さ（楕円体）＋半径の補正（対数）。P の外側寄り（q 分位）を通す
        lo,hi=np.percentile(P,[2,98],axis=0);o.c=(lo+hi)/2;C=np.cov((P-o.c)[:,[0,2]].T);w,v=np.linalg.eigh(C);o.Q=np.array([[v[0,1],0,v[1,1]],[0,1,0],[-v[1,1],0,v[0,1]]]);Y=(P-o.c)@o.Q.T;o.a=np.maximum(np.ptp(np.percentile(Y,[3,97],axis=0),axis=0)/2,.004);o.L=L
        Z=Y/o.a;r=np.linalg.norm(Z,axis=1);A=sh(Z/r[:,None],L);y=np.log(r);W=np.ones(len(y));g=np.ones(A.shape[1]);g[:4]=0
        for _ in range(30):
            o.k=np.linalg.solve((A*W[:,None]).T@A+lam*len(y)*np.diag(g)+1e-6*np.eye(len(g)),(A*W[:,None]).T@y);e=y-A@o.k;W=np.where(e>0,q,1-q)/np.maximum(np.abs(e),.03)*.05
        if inside is not None: # 写真の背景へはみ出す向きは、はみ出さない所まで縮める。標本の無い向きは楕円体を仮の値に
            i=np.arange(400)+.5;ph=np.arccos(1-2*i/400);th=np.pi*(1+5**.5)*i;U=np.stack([np.sin(ph)*np.cos(th),np.cos(ph),np.sin(ph)*np.sin(th)],1);f=np.linspace(1.3,.2,23);Rh=np.zeros(400);dn=np.zeros(400,bool)
            for t in f: ok=inside((U*t*o.a)@o.Q+o.c)&~dn;Rh[ok]=t;dn|=ok
            Rh=np.maximum(Rh,.2);far=KT(Z/r[:,None]).query(U)[0]>.35;Au=sh(U,L)
            for _ in range(15):
                fu=Au@o.k;w=np.where(fu>np.log(Rh),1.,0.)*3+far*.6;yu=np.where(fu>np.log(Rh),np.log(Rh),np.minimum(0,np.log(Rh)));s=len(y)/400*.05;o.k=np.linalg.solve((A*W[:,None]).T@A+(Au*(w*s)[:,None]).T@Au+lam*len(y)*np.diag(g)+1e-6*np.eye(len(g)),(A*W[:,None]).T@y+(Au*(w*s)[:,None]).T@yu)
        o.nu,o.nv=nu,nv;t=np.linspace(0,np.pi,nu);f=np.arange(nv)/nv*2*np.pi;o.d=np.stack([np.sin(t)[:,None]*np.cos(f),np.broadcast_to(-np.cos(t)[:,None],(nu,nv)),np.sin(t)[:,None]*np.sin(f)],2);o.n=6+1+len(o.k);o.p0=np.r_[o.c,o.k]
    def at(o,d): return (d*o.a*np.exp(sh(d,o.L)@o.k)[:,None])@o.Q+o.c
    def eval(o,p=None): return o.at(o.d.reshape(-1,3)).reshape(o.nu,o.nv,3)
