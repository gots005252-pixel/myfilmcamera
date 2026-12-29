# 土台の面（掃引体・ロフト・高さの面）の上の起伏 h(u,v)＝B スプラインの制御点の格子。面の法線の向きに動かす。領域の境目は閉じた曲線（周期スプライン）
import numpy as np,cv2;from prim import *;import scipy.sparse as sp;import scipy.sparse.linalg as sl
class Relief:
    def __init__(o,X,N,nu,nv,closed=True): # X,N：土台の細かい格子（U,V,3）
        o.X,o.N,o.nu,o.nv,o.closed=X,N,nu,nv,closed;U,V=X.shape[:2];o.Bu=bs(nu,np.linspace(0,1,U));o.Bv=pbs(nv,np.arange(V)/V*2*np.pi) if closed else bs(nv,np.linspace(0,1,V));o.A=sp.kron(sp.csr_matrix(o.Bu),sp.csr_matrix(o.Bv)).tocsr();o.c=np.zeros(nu*nv)
        D=lambda n,p:(sp.csr_matrix(np.roll(np.eye(n),1,1)-2*np.eye(n)+np.roll(np.eye(n),-1,1)) if p else sp.csr_matrix(np.diff(np.eye(n),2,axis=0)));a=sp.kron(D(nu,False),sp.eye(nv));b=sp.kron(sp.eye(nu),D(nv,closed));o.S=(a.T@a+b.T@b).tocsr()
    def h(o): return (o.A@o.c).reshape(o.X.shape[:2])
    def pos(o): return o.X+o.h()[...,None]*o.N
    def nrm(o,P): du=np.gradient(P,axis=0);dv=(np.roll(P,-1,1)-np.roll(P,1,1)) if o.closed else np.gradient(P,axis=1);n=nz(np.cross(dv,du));return n*np.sign((n*o.N).sum(2)).mean().round() if 0 else n*(1 if (n*o.N).sum()>0 else -1)
    def solve(o,y,w,lam): W=sp.diags(w.ravel());H=o.A.T@W@o.A+lam*w[w>0].mean()*o.A.shape[0]/len(o.c)*o.S+.004*w[w>0].mean()*o.A.shape[0]/len(o.c)*sp.eye(len(o.c));o.c=sl.spsolve(H.tocsc(),o.A.T@(w*y).ravel())
def from_surface(R,XS,NS,rng=.045): # 深度から作った面との差を初めの値に（向きの合う点だけ、外れは捨てる）
    from scipy.spatial import cKDTree as KT;U,V=R.X.shape[:2];h=np.zeros((U,V));w=np.zeros((U,V));d,j=KT(R.X.reshape(-1,3)).query(XS,8);f=R.X.reshape(-1,3);n=R.N.reshape(-1,3)
    # 標本 → 土台の格子：法線からの横ずれが最小の格子点
    e=XS[:,None]-f[j];a=(e*n[j]).sum(2);t=np.linalg.norm(e-a[...,None]*n[j],axis=2);b=t.argmin(1);i=np.arange(len(XS));j,a,t=j[i,b],a[i,b],t[i,b];k=(t<.004)&(np.abs(a)<rng);np.add.at(h.ravel(),j[k],a[k]);np.add.at(w.ravel(),j[k],1.);H=h.copy();return np.where(w>0,h/np.maximum(w,1),0),(w>0).astype(float)
def refine(vw,R,use,scene_extra,step,volume,rounds=((.006,.0012,3.),(.003,.0009,1.),(.0015,.0009,.4)),nw=9,sub=1,log=False,tol=.006): # 模様の合い方の曲線を B スプラインの制御点へ直接足し込む（点ごとに高さを決めない）
    U,V=R.X.shape[:2]
    for rg,sp_,lam in rounds:
        P=R.pos();N=R.nrm(P);hs=np.linspace(-rg,rg,25);sc=np.concatenate([P.reshape(-1,3)]+([scene_extra] if scene_extra is not None else []));C,tx,cv,_=volume(vw,P.reshape(-1,3),N.reshape(-1,3),sc,step,hs,use,lab=np.zeros(U*V,int),sp_=sp_,nw=nw,tol=tol);G=np.maximum(C,0)**2;cs=(N*R.N).sum(2);h0=R.h();d=np.zeros(U*V)
        for s in(rg*.5,rg*.3,rg*.18,rg*.12):
            for _ in range(2):
                K=np.exp(-.5*((hs[None]-d[:,None])/s)**2);q=G*K;w=q.sum(1);y=(q*hs).sum(1)/(w+1e-9);wt=w/K.sum(1)*np.clip(cv-2,0,3);y=d+1.5*(y-d);R.solve(h0+y.reshape(U,V)/np.clip(cs,.35,1),wt.reshape(U,V)+1e-4,lam);d=((R.h()-h0)*np.clip(cs,.35,1)).ravel().clip(-rg,rg)
        if log: print('   起伏 ±%.1f mm：測れた %.0f%% 動き 中央 %.2f mm'%(rg*1e3,100*(C.max(1)>.4).mean(),1e3*np.median(np.abs(d))),flush=True)
def label(vw,R,S,K,step,scene_extra=None): # 塗り分けた写真を面へ集めて、面の上の素材の割合（U,V,K）
    P=R.pos();N=R.nrm(P);X=P.reshape(-1,3);n=N.reshape(-1,3);A=np.zeros((len(X),K));sc=np.concatenate([X]+([scene_extra] if scene_extra is not None else []))
    for k in range(len(S)):
        z=vw.zbuf(sc,k,step);u,v,d=vw.proj(X,k);V=vw.t[k]-X;c=(V*n).sum(1)/np.linalg.norm(V,axis=1);m=(d>.05)&(u>4)&(v>4)&(u<vw.W-5)&(v<vw.H-5)&(c>.25);ui,vi=np.where(m,u,0).round().astype(int),np.where(m,v,0).round().astype(int);m&=d<z[vi,ui]+.005;i=np.nonzero(m)[0];np.add.at(A,(i,S[k][vi[i]//2,ui[i]//2]),c[i]**2)
    t=A.sum(1);return (A/np.maximum(t,1e-6)[:,None]).reshape(P.shape[:2]+(K,)),t.reshape(P.shape[:2])
def regions(M,closed=True,minarea=60,smooth=1.2,pts=None,tol=.6): # M(U,V) の 0.5 の等高線 → 閉じた曲線の列（格子の座標、周期スプラインの制御点）。v がつながる場合は横に並べて探す
    from skimage.measure import find_contours,label as cc;from scipy.interpolate import splprep,splev
    U,V=M.shape;Q=np.concatenate([M,M,M],1) if closed else M;Q=cv2.GaussianBlur(Q.astype(np.float32),(0,0),smooth);Q=np.pad(Q,2);out=[]
    for c in find_contours(Q,.5):
        c=c-2
        if np.linalg.norm(c[0]-c[-1])>1: continue
        a=.5*np.sum(c[:-1,0]*c[1:,1]-c[1:,0]*c[:-1,1]);m=c[:,1].mean()
        if abs(a)<minarea or (closed and not(V<=m<2*V)): continue
        k=np.r_[True,np.linalg.norm(np.diff(c,axis=0),axis=1)>1e-6];c=c[k];tck,_=splprep([c[:-1,0].tolist()+[c[0,0]],c[:-1,1].tolist()+[c[0,1]]],s=len(c)*tol**2,per=1);t=np.linspace(0,1,200);u,v=splev(t,tck);out.append(dict(uv=np.c_[u,v-(V if closed else 0)],tck=tck,n=len(tck[0])-4,area=abs(a),hole=a>0))
    return out
