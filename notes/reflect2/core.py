# 点 p を写真 v で見た色 I[v,p] を、面の色 D[p] と、まわりの光の地図 E(反射の向き) に分ける
import numpy as np
from scipy.spatial import cKDTree
from scipy.optimize import minimize
K=1200;_i=np.arange(K)+.5;_ph=np.arccos(1-2*_i/K);_th=np.pi*(1+5**.5)*_i;DIR=np.stack([np.cos(_th)*np.sin(_ph),np.cos(_ph),np.sin(_th)*np.sin(_ph)],1);TR=cKDTree(DIR);_d,_n=TR.query(DIR,7);LAP=np.zeros((K,K))
for a in range(K): LAP[a,a]=1;LAP[a,_n[a,1:]]-=1/6
LTL=LAP.T@LAP
def geo(X,N,C): # 視線と、面で跳ね返した先の向き
    V=C[:,None]-X[None];V/=np.linalg.norm(V,axis=2,keepdims=True);c=(V*N[None]).sum(2);return c,2*c[...,None]*N[None]-V
def basis(r): d,n=TR.query(r.reshape(-1,3),4);w=np.exp(-(d/.075)**2)+1e-9;w/=w.sum(1,keepdims=True);return n.reshape(*r.shape[:2],4),w.reshape(*r.shape[:2],4)
fres=lambda c:.04+.96*(1-np.clip(c,0,1))**5
def quad(n,w,a,W,y,center): # 正規方程式。center=True なら点ごとの色 D を消去
    V,P=W.shape;H=np.zeros((K,K));g=np.zeros((K,3));sw=np.maximum(W.sum(0),1e-9);A=(w*a[...,None]);Wn=W[...,None]
    for i in range(4):
        for j in range(4): np.add.at(H,(n[...,i].ravel(),n[...,j].ravel()),(W*A[...,i]*A[...,j]).ravel())
        for c in range(3): g[:,c]+=np.bincount(n[...,i].ravel(),(W*A[...,i]*y[...,c]).ravel(),K)
    if center:
        M=np.zeros((P,K));p=np.broadcast_to(np.arange(P),(V,P))
        for i in range(4): np.add.at(M,(p.ravel(),n[...,i].ravel()),(W*A[...,i]).ravel())
        H-=(M/sw[:,None]).T@M;my=(Wn*y).sum(0)/sw[:,None];g-=M.T@my
    return H,g
def nn(H,g,x0): # 光は負にならない
    out=np.zeros_like(g)
    for c in range(3): r=minimize(lambda x:(.5*x@(H@x)-g[:,c]@x,H@x-g[:,c]),x0[:,c],jac=True,method='L-BFGS-B',bounds=[(0,None)]*K,options=dict(maxiter=150));out[:,c]=r.x
    return out
def look(E,n,w): return (E[n]*w[...,None]).sum(2)
def fit_gloss(I,W0,cs,n,w,lam=.02,it=6,sig=None): # I = D + F(θ) E(r)
    a=fres(cs)/.04;D=np.stack([wmed(I[...,c],W0) for c in range(3)],-1);E=np.zeros((K,3));W=W0.copy();sig=sig or .02*np.median(I[W0>0])+.002
    for k in range(it):
        H,g=quad(n,w,a,W,I,True);s=np.trace(H)/K;E=nn(H+lam*s*LTL+1e-5*s*np.eye(K),g,E);R=I-a[...,None]*look(E,n,w);D=np.stack([wmed(R[...,c],W) for c in range(3)],-1).clip(0);e=np.abs(R-D).mean(2);sg=max(sig,1.48*np.median(e[W0>0]));W=W0/(1+(e/(2*sg))**2)
    return D,E,W,a
def fit_metal(I,W0,n,w,lam=.02,it=8): # I = T E(r)
    T=np.ones((I.shape[1],3))*.5;E=np.zeros((K,3));W=W0.copy()
    for k in range(it):
        for c in range(3): H,g=quad(n,w,np.broadcast_to(T[:,c],W.shape),W,I,False);s=np.trace(H)/K;E[:,c]=nn(H+lam*s*LTL+1e-5*s*np.eye(K),g,E)[:,c]
        Q=look(E,n,w);T=((W[...,None]*Q*I).sum(0)+1e-4)/((W[...,None]*Q*Q).sum(0)+2e-4);T*=.5/np.median(T.mean(1));e=np.abs(I-T*Q).mean(2);sg=1.48*np.median(e[W0>0])+1e-3;W=W0/(1+(e/(2*sg))**2)
    return T,E,W
def wmed(a,W,q=.5): # 重みつきの中央値（写真の方向）
    o=np.argsort(a,0);w=np.take_along_axis(W,o,0);c=np.cumsum(w,0);k=(c<q*c[-1:]).sum(0).clip(0,a.shape[0]-1);return np.take_along_axis(np.take_along_axis(a,o,0),k[None],0)[0]
def table(X,r,cs,y0,L): # 下向きに跳ねた視線は机 y=y0 に当たる。机の色 L（3色）×フレネル＝机の映り込み
    d=r[...,1];t=(y0-X[None,:,1])/np.where(d<-1e-3,d,-1e-3);hit=(d<-.02)&(t<1.2);s=np.clip(-d/.12,0,1)*hit;return (fres(cs)*s)[...,None]*np.asarray(L,np.float32)
