# 要素（楕円の集まり）→ 三角形の面。薄い物も太い物も同じ：濃さの場の殻を作り、写真から見えない内側を捨て、殻を要素の面へ縮める
import sys;from fit import *
from skimage.measure import marching_cubes
@nb.njit(parallel=True,fastmath=True)
def field(X,Q,sz,o,lo,n,vx,tau):
    D=np.zeros((n[0],n[1],n[2]),np.float32);c=((X[:,0]-lo[0])/vx)
    for th in nb.prange(8):
        for i in range(len(X)):
            a=np.zeros(3)
            for k in range(3): a[k]=3*np.sqrt((Q[i,k,0]*sz[i,0])**2+(Q[i,k,1]*sz[i,1])**2+(Q[i,k,2]*tau)**2)
            x0=max(0,int((X[i,0]-a[0]-lo[0])/vx));x1=min(n[0]-1,int((X[i,0]+a[0]-lo[0])/vx)+1);y0=max(0,int((X[i,1]-a[1]-lo[1])/vx));y1=min(n[1]-1,int((X[i,1]+a[1]-lo[1])/vx)+1);z0=max(0,int((X[i,2]-a[2]-lo[2])/vx));z1=min(n[2]-1,int((X[i,2]+a[2]-lo[2])/vx)+1)
            for x in range(x0,x1+1):
                if x%8!=th: continue
                for y in range(y0,y1+1):
                    for z in range(z0,z1+1):
                        p0=lo[0]+x*vx-X[i,0];p1=lo[1]+y*vx-X[i,1];p2=lo[2]+z*vx-X[i,2];e=0.
                        for k in range(3): s=tau if k==2 else sz[i,k];e+=((p0*Q[i,0,k]+p1*Q[i,1,k]+p2*Q[i,2,k])/s)**2
                        if e<9: D[x,y,z]+=o[i]*np.exp(-.5*e)
    return D
def vnor(V,F): n=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]);v=np.zeros_like(V);[np.add.at(v,F[:,k],n) for k in range(3)];return v/(np.linalg.norm(v,axis=1)[:,None]+1e-15)
def comp(F,n,mn): # 小さなかけらを捨てる
    import scipy.sparse as S;from scipy.sparse.csgraph import connected_components as cc;g=S.coo_matrix((np.ones(len(F)*2),(np.r_[F[:,0],F[:,1]],np.r_[F[:,1],F[:,2]])),(n,n));_,l=cc(g,False);k=np.bincount(l[F[:,0]],minlength=l.max()+1);return F[k[l[F[:,0]]]>=mn]
def mesh(d,z,th=.45,tau=.00035,vmin=.0005,amin=.3,na=0):
    U=float(z['u']) if 'u' in z else 1.;tau*=U;vmin*=U**.5;
    a=1/(1+np.exp(-z['o']));k=z['obj']&(a>(np.r_[np.full(len(a)-na,.3),np.full(na,amin)] if na else .3));X=z['X'][k].astype(float);q=quat(torch.tensor(z['q'][k])).numpy().astype(float);sz=np.maximum(np.exp(z['s'][k].astype(float)),.00025*U);a=a[k].astype(float);lo=X.min(0)-.002;hi=X.max(0)+.002;lo[1]=max(lo[1],d.fl-.003);vx=max(vmin,(np.prod(hi-lo)/1.6e8)**(1/3));tau=max(tau,vx*.7);n=((hi-lo)/vx).astype(np.int64)+2;D=field(X,q,sz,a,lo,n,vx,tau);V,F,_,_=marching_cubes(D,th);del D;V=lo+V*vx;F=F.astype(np.int64);F=comp(F,len(V),int(200*(.0005/vx)**2))
    nv=np.zeros(len(F),int)
    for i in range(d.N): id_=rast((V-d.t[i])@d.R[i],F,*d.K[:4],W,H)[1];u=np.unique(id_[id_>=0]);nv[u]+=1
    s=nv>=1;g=np.zeros(len(V),bool);g[F[s].ravel()]=True
    for _ in range(2): s=g[F].any(1);g[F[s].ravel()]=True   # 見えた所と、その隣
    F=F[g[F].all(1)];u,F=np.unique(F,return_inverse=True);F=F.reshape(-1,3);V=V[u];F=comp(F,len(V),150)
    t=KT(X)
    for it in range(2): e,j=t.query(V,8);nr=q[j][:,:,:,2];w=np.exp(-.5*(e/(.0008*U))**2)*a[j]+1e-12;vn=vnor(V,F);dp=(nr*vn[:,None]).sum(2);w=w*dp**2+1e-20;h=(w*((V[:,None]-X[j])*nr).sum(2)*np.sign(dp)).sum(1)/w.sum(1);V=V-vn*np.clip(h,-.001*U,.001*U)[:,None]*.9
    import scipy.sparse as S;A=S.coo_matrix((np.ones(len(F)*6),(np.r_[F[:,0],F[:,1],F[:,2],F[:,1],F[:,2],F[:,0]],np.r_[F[:,1],F[:,2],F[:,0],F[:,0],F[:,1],F[:,2]])),(len(V),)*2).tocsr();A.data[:]=1;dg=np.maximum(np.asarray(A.sum(1)).ravel(),1)[:,None]
    for _ in range(3):
        for l in(.5,-.52): V=V+l*(A@V/dg-V)
    u,F=np.unique(F,return_inverse=True);return V[u],F.reshape(-1,3),vx
if __name__=='__main__':
    D,O,f,NP=sys.argv[1:5];d=load(D,O,int(NP));z=np.load(f);t0=time.time();V,F,vx=mesh(d,z);print('面 %d 三角形、升 %.2f mm、%.0f s'%(len(F),vx*1e3,time.time()-t0));np.savez(f.replace('.npz','_m.npz'),V=V,F=F)
    if d.true: Z={i:np.isfinite(rast((V-d.t[i])@d.R[i],F,*d.K[:4],W,H)[0]) for i in d.te};q=samp(V,F,200000,np.random.default_rng(0));print('面にした形',shape(d,q[0],lambda i:Z[i],q))
