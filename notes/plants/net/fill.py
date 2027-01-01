# 見えない房の推測：見えている房の「間隔・枝ぶりに沿った並び・軸の向き」を学び、葉があるのに房が無く、しかも既知の房に隠されて見えないはずの所だけに足す
import numpy as np,numba as nb
from scipy.spatial import cKDTree as KT
def needles(T,A,L,op=.9,n=60,seed=0): # 房 → 松葉の中ほどの点（隠す量の見積り用）
    r=np.random.default_rng(seed);e=r.normal(size=(len(T),n,3));e-=(e*A[:,None]).sum(-1,keepdims=True)*A[:,None];e/=np.linalg.norm(e,axis=-1,keepdims=True);th=op*np.sqrt(r.uniform(.05,1.3,(len(T),n,1)));d=np.cos(th)*A[:,None]+np.sin(th)*e;return T[:,None]+d*L[:,None,None]*r.uniform(.15,1,(len(T),n,1))
@nb.njit(parallel=True,fastmath=True)
def through(X,N,w,R,t,K,cell,nx,ny): # 各写真で、点 X の手前にある松葉の点の重さ（そのまわりの面積あたり）
    o=np.zeros((len(X),len(t)),np.float32)
    for i in nb.prange(len(t)):
        cnt=np.zeros((ny,nx),np.int64);p=np.zeros((len(N),3))
        for j in range(len(N)):
            for q in range(3): p[j,q]=(N[j]-t[i])@R[i][:,q]
        u=np.zeros(len(N),np.int64)-1
        for j in range(len(N)):
            x=int((K[i,0]*p[j,0]/p[j,2]+K[i,2])/cell);y=int((K[i,1]*p[j,1]/p[j,2]+K[i,3])/cell)
            if x>=0 and y>=0 and x<nx and y<ny: u[j]=y*nx+x;cnt[y,x]+=1
        st=np.zeros(nx*ny+1,np.int64);st[1:]=np.cumsum(cnt.ravel());po=st[:-1].copy();od=np.zeros(len(N),np.int64)
        for j in range(len(N)):
            if u[j]>=0: od[po[u[j]]]=j;po[u[j]]+=1
        for j in range(len(X)):
            q=R[i].T@(X[j]-t[i]);x=int((K[i,0]*q[0]/q[2]+K[i,2])/cell);y=int((K[i,1]*q[1]/q[2]+K[i,3])/cell);s=0.
            if not(x>=1 and y>=1 and x<nx-1 and y<ny-1): o[j,i]=99;continue
            for yy in range(y-1,y+2):
                for xx in range(x-1,x+2):
                    for k in range(st[yy*nx+xx],st[yy*nx+xx+1]):
                        m=od[k]
                        if p[m,2]<q[2]-.002: s+=w[m]
            o[j,i]=s/9
    return o
def fill(G,T,A,L,sc,z,KK,nmax=400,near=None,seed=0):
    """G：葉のありそうな升、T,A,L：見えた房、near：枝の点（小枝ほどの太さの所）"""
    kt=KT(T);nn=kt.query(T,2)[0][:,1];sep=np.percentile(nn,40);R,t=np.ascontiguousarray(z['R']).astype(float),np.ascontiguousarray(z['t']).astype(float)
    N=needles(T,A,L).reshape(-1,3);w=np.repeat(np.ones(len(T)),60);cell=4.;ny,nx=300,500
    oX=through(np.r_[G,T],N,w,R,t,KK,cell,nx,ny);thr=np.median(oX[len(G):][np.arange(len(T))][:, :],0).mean()
    v=np.exp(-oX/max(thr,1e-3));see=v.sum(1);sg,st_=see[:len(G)],see[len(G):];lim=np.percentile(st_,25)   # 見えた房の下位 1/4 より見えにくい所だけ
    d=kt.query(G)[0];c=(sg<lim)&(d>sep*.9);P=[];X=G[c];s=np.minimum(d[c],.006)/.006
    if near is not None and len(near): dn=KT(near).query(X)[0];dt=KT(near).query(T)[0];m,q=np.median(dt),np.percentile(dt,80);s=s*np.exp(-np.clip(dn-m,0,None)/max(q-m,.001))
    r=np.random.default_rng(seed);s=s*r.uniform(.9,1.1,len(s));o=np.argsort(-s);dead=np.zeros(len(X),bool);kx=KT(X) if len(X) else None
    for j in o:
        if dead[j] or len(P)>=nmax: continue
        P.append(X[j]);dead[kx.query_ball_point(X[j],sep*1.15)]=True
    P=np.array(P).reshape(-1,3)
    if not len(P): return P,P,np.zeros(0),c
    D,J=kt.query(P,8);wJ=np.exp(-D/.008)[...,None];a=(A[J]*wJ).sum(1);a/=np.linalg.norm(a,axis=1)[:,None];return P,a,(L[J]*wJ[...,0]).sum(1)/wJ[...,0].sum(1),c
