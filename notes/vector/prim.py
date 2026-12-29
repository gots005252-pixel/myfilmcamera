# 部品（式で表した面）。どれも eval(p)→格子の点 (nu,nv,3)。係数は、写真の輪郭（画素の明暗の縁）と、面に沿った模様の合い方から直接決める
import numpy as np,cv2;from scipy.interpolate import BSpline;import scipy.sparse as sp_
nz=lambda a:a/(np.linalg.norm(a,axis=-1,keepdims=True)+1e-12)
def bs(n,x,k=3): # 0〜1 の一様な B スプライン基底 (len(x),n)
    k=min(k,n-1);t=np.r_[np.zeros(k),np.linspace(0,1,n-k+1),np.ones(k)];return BSpline.design_matrix(np.clip(x,0,1-1e-9),t,k).toarray()
def pbs(n,th): # 周期 2π の 3 次 B スプライン基底
    x=(np.asarray(th)%(2*np.pi))/(2*np.pi)*n;i=np.floor(x).astype(int);u=x-i;w=np.stack([(1-u)**3/6,(3*u**3-6*u*u+4)/6,(-3*u**3+3*u*u+3*u+1)/6,u**3/6],1);B=np.zeros((len(x),n))
    for a in range(4): np.add.at(B,(np.arange(len(x)),(i+a-1)%n),w[:,a])
    return B
class Grid:
    closed=False
    def mesh(o,p): return o.eval(p)
    def tri(o):
        nu,nv=o.nu,o.nv;m=nv if o.closed else nv-1;a=np.arange(nu-1)[:,None]*nv+np.arange(m);b=np.arange(nu-1)[:,None]*nv+(np.arange(m)+1)%nv;a,b=a.ravel(),b.ravel();return np.r_[np.c_[a,b,b+nv],np.c_[a,b+nv,a+nv]]*1
    def normals(o,X):
        du=np.gradient(X,axis=0);dv=(np.roll(X,-1,1)-np.roll(X,1,1)) if o.closed else np.gradient(X,axis=1);n=nz(np.cross(dv,du));return n*o.sgn
class Sweep(Grid): # 軸（K 点の B スプライン）＋太さ（KR 点）＋断面のゆがみ（フーリエ M 次 × 長さ方向 KS 点）
    closed=True;sgn=1.;ws=.15
    def __init__(o,C,R,K=8,KR=8,M=3,KS=4,nu=80,nv=48):
        s=np.r_[0,np.cumsum(np.linalg.norm(np.diff(C,axis=0),axis=1))];s/=s[-1];o.K,o.KR,o.M,o.KS,o.nu,o.nv=K,KR,M,KS,nu,nv;f=lambda n,Y:np.linalg.lstsq(np.r_[bs(n,s),1e-3*np.diff(np.eye(n),2,axis=0)],np.r_[Y,np.zeros((n-2,)+Y.shape[1:])],rcond=None)[0];o.p0=np.r_[f(K,C).ravel(),f(KR,np.log(R)),np.zeros(2*M*KS)];o.u=np.linspace(0,1,nu);o.v=np.arange(nv)/nv*2*np.pi;o.setu(o.u,o.v);o.ref=None;o.frame(o.p0)
        o.reg=np.r_[np.zeros(3*K),np.zeros(KR),np.full(2*M*KS,1.)]
    def setu(o,u,v): o.u,o.v,o.nu,o.nv=u,v,len(u),len(v);o.B=bs(o.K,u);o.BR=bs(o.KR,u);o.BS=bs(o.KS,u);e=1e-3;o.dB=(bs(o.K,np.clip(u+e,0,1))-bs(o.K,np.clip(u-e,0,1)));m=np.arange(1,o.M+1)[:,None];o.F=np.r_[np.cos(m*v),np.sin(m*v)]
    def frame(o,p): # ねじれの少ない向き。初めの軸で決めて固定する
        C=p[:3*o.K].reshape(-1,3);us=np.linspace(0,1,200);T=nz((bs(o.K,np.clip(us+1e-3,0,1))-bs(o.K,np.clip(us-1e-3,0,1)))@C);a=np.array([0,0,1.]) if abs(T[0][2])<.8 else np.array([1.,0,0]);A=[nz(a-(a@T[0])*T[0])]
        for t in T[1:]: b=A[-1]-(A[-1]@t)*t;A.append(nz(b))
        o.ref=(us,np.array(A))
    def prior(o,p,w=1.): # 軸に沿ったすべりを止め、太さと軸の曲がりをなめらかに（弱く）
        n=len(p);H=np.zeros((n,n));g=np.zeros(n);C0=o.p0[:3*o.K].reshape(-1,3);T=nz(np.gradient(C0,axis=0))
        for i in range(o.K): a=np.zeros(n);a[3*i:3*i+3]=T[i];H+=np.outer(a,a)*w;g-=a*(a@(p-o.p0))*w
        for i in range(o.K-2):
            for c in range(3): a=np.zeros(n);a[[3*i+c,3*i+3+c,3*i+6+c]]=1,-2,1;H+=np.outer(a,a)*w*.05;g-=a*(a@p)*w*.05
        r=np.exp(np.median(p[3*o.K:3*o.K+o.KR]))
        for i in range(o.KR-2): a=np.zeros(n);a[3*o.K+i:3*o.K+i+3]=1,-2,1;a*=r;H+=np.outer(a,a)*w*.1;g-=a*(a@p)*w*.1
        q=np.zeros(n);q[3*o.K+o.KR:]=r*r*w*o.ws;return H+np.diag(q),g-q*p
    def axis(o,p): return o.B@p[:3*o.K].reshape(-1,3)
    def parts(o,p):
        C=p[:3*o.K].reshape(-1,3);c=o.B@C;T=nz(o.dB@C);a=np.stack([np.interp(o.u,o.ref[0],o.ref[1][:,k]) for k in range(3)],1);a=nz(a-(a*T).sum(1)[:,None]*T);b=np.cross(T,a);r=np.exp(o.BR@p[3*o.K:3*o.K+o.KR]);S=o.BS@p[3*o.K+o.KR:3*o.K+o.KR+2*o.M*o.KS].reshape(o.KS,-1)@o.F if o.M else 0;return c,T,a,b,r[:,None]*(1+S)
    def eval(o,p): c,T,a,b,r=o.parts(p);return c[:,None]+r[...,None]*(np.cos(o.v)[None,:,None]*a[:,None]+np.sin(o.v)[None,:,None]*b[:,None])
class Loft(Grid): # 上下の軸の物：断面の曲線 g(θ) × 側面の曲線 (ρ(t),y(t))
    closed=True;sgn=-1.;rings=((0,1),)
    def __init__(o,c,g,prof,nu=70,nv=120): # prof：側面の折れ線の制御点 (ρ,y)、g：断面のフーリエ係数（1 を基準）
        o.KP=len(prof);o.M=len(g)//2;o.p0=np.r_[c,g,np.array(prof).ravel()];o.u=np.linspace(0,1,nu);o.nu,o.nv=nu,nv;o.v=np.arange(nv)/nv*2*np.pi;o.reg=np.r_[0,0,np.full(len(g),.3),np.zeros(2*o.KP)];o.deg=1
    def eval(o,p): m=np.arange(1,o.M+1)[:,None];g=1+p[2:2+2*o.M]@np.r_[np.cos(m*o.v),np.sin(m*o.v)];P=bs(o.KP,o.u,o.deg)@p[2+2*o.M:].reshape(-1,2);r=P[:,:1]*g[None];return np.stack([p[0]+r*np.cos(o.v),np.broadcast_to(P[:,1:],r.shape),p[1]+r*np.sin(o.v)],2)
class Height(Grid): # 高さの面 y=h(x,z)：B スプライン KX×KZ
    sgn=1.
    def __init__(o,lo,hi,H,nu=50,nv=50): o.lo,o.hi,(o.KX,o.KZ)=np.array(lo),np.array(hi),H.shape;o.p0=H.ravel();o.nu,o.nv=nu,nv;o.reg=np.zeros(H.size);o.A,o.B=bs(o.KX,np.linspace(0,1,nu)),bs(o.KZ,np.linspace(0,1,nv))
    def eval(o,p): h=o.A@p.reshape(o.KX,o.KZ)@o.B.T;x=np.linspace(o.lo[0],o.hi[0],o.nu);z=np.linspace(o.lo[1],o.hi[1],o.nv);return np.stack([np.broadcast_to(x[:,None],h.shape),h,np.broadcast_to(z,h.shape)],2)
def jac(o,p,eps=None): # 点の動き ∂X/∂p（数値）。(nu*nv,3,np)
    X=o.eval(p);J=np.zeros((X.size//3,3,len(p)),np.float32)
    for k in range(len(p)): e=1e-5;q=p.copy();q[k]+=e;J[:,:,k]=((o.eval(q)-X)/e).reshape(-1,3)
    return X,J
def material(vw,P,own): # P：塗り分けの確率（写真ごと）、own：この部品の素材の番号
    vw.M=[]
    for q in P: q=q.astype(np.float32);t=q.sum(2)+1e-6;a=q[...,own].sum(2)/t;vw.M.append(np.clip(np.log((a+.02)/(1.02-a)),-3,3))
def material_s(vw,S,own,unknown=()): vw.M=[cv2.GaussianBlur(np.where(np.isin(s,own),3,np.where(np.isin(s,unknown),0,-3)).astype(np.float32),(0,0),.7) for s in S]   # unknown：手前をふさぐ素材。縁とみなさない
def edges(vw,k): # 写真 k の輪郭の強さ（色の変わり目も使う）と向き
    if not hasattr(vw,'E'): vw.E={}
    if k not in vw.E:
        L=cv2.GaussianBlur(vw.lab[k],(0,0),1.2);gx,gy=cv2.Sobel(L,cv2.CV_32F,1,0),cv2.Sobel(L,cv2.CV_32F,0,1);w=np.array([.5,1.6,1.6]);gx,gy=gx*w,gy*w;vw.E[k]=(gx,gy)
    return vw.E[k]
def outline(vw,k,X,N,zb,rng=9,tol=.02,mina=6.,skip=None,rings=()): # 写真 k での物の縁（面の向きが視線と直角になる所）を、写真の縁まで動かす量（法線方向、画素）。戻り：点の番号の組、混ぜ具合、画像の法線、ずれ、重み
    nu,nv=X.shape[:2];V=vw.t[k]-X;g=(V*N).sum(2);G2=np.roll(g,-1,1);m=(g*G2<0);i,j=np.nonzero(m)
    a=g[i,j]/(g[i,j]-G2[i,j]);j2=(j+1)%nv;P=X[i,j]*(1-a)[:,None]+X[i,j2]*a[:,None];n=nz(N[i,j]*(1-a)[:,None]+N[i,j2]*a[:,None])
    for r,q in rings: # r：輪の行、q：内側の隣の行
        jj=np.nonzero(g[r]>0)[0];i=np.r_[i,np.full(len(jj),r)];j=np.r_[j,jj];j2=np.r_[j2,jj];a=np.r_[a,np.zeros(len(jj))];P=np.r_[P,X[r,jj]];e=nz(X[r,jj]-X[q,jj]);e=e-(e*nz(vw.t[k]-X[r,jj])).sum(1)[:,None]*nz(vw.t[k]-X[r,jj]);tv=X[r,(jj+1)%nv]-X[r,jj-1];w3=np.cross(tv,vw.t[k]-X[r,jj]);n=np.r_[n,nz(w3*np.sign((w3*e).sum(1))[:,None])]
    if len(i)==0: return None
    u,v,z=vw.proj(P,k);u2,v2,_=vw.proj(P+n*.001,k);d=np.c_[u2-u,v2-v];l=np.linalg.norm(d,axis=1);ok=(z>.05)&(u>rng+3)&(v>rng+3)&(u<vw.W-rng-4)&(v<vw.H-rng-4)&(l>1e-3);d=d/(l[:,None]+1e-9)
    ui,vi=np.where(ok,u,0).round().astype(int),np.where(ok,v,0).round().astype(int);ok&=z<zb[vi,ui]+tol
    if skip is not None: ok&=~skip[k][vi,ui]
    i,j,j2,a,u,v,d,z=(q[ok] for q in(i,j,j2,a,u,v,d,z))
    if len(i)<3: return None
    t=np.arange(-rng,rng+.1,.5);x=(u[:,None]+t*d[:,:1]).astype(np.float32);y=(v[:,None]+t*d[:,1:]).astype(np.float32);M=cv2.remap(vw.M[k],(x-.5)/2,(y-.5)/2,1,borderMode=cv2.BORDER_REPLICATE)   # M：その部品の素材らしさ（対数の比、±3）
    c=np.cumsum(M,1);S=2*c-c[:,-1:]-M;b=S.argmax(1);n_=np.arange(len(b));q=max(3,int(rng/2));K_=len(t);ix=np.arange(K_)[None]-b[:,None];ins=(np.where((ix<0)&(ix>=-2*q),M,0)).sum(1)/np.maximum(np.minimum(b,2*q),1);out=(np.where((ix>0)&(ix<=2*q),M,0)).sum(1)/np.maximum(np.minimum(K_-1-b,2*q),1);w=np.clip(ins/1.5,0,1)*np.clip(-out/1.5,0,1)*((b>1)&(b<K_-2))
    mean=M.mean(1);al_o=mean<-2.;al_i=mean>2.;b=np.where(al_o,0,np.where(al_i,K_-1,b));w=np.where(al_o|al_i,.5,w)   # 全部が外・全部が中：探した幅いっぱいまで戻す
    return i*nv+j,i*nv+j2,a,d,t[b],w,z
def fit(vw,o,p,use,scene=None,it=8,rng=(40,30,24,20),step=.002,tex=True,skip=None,reg=1.,smooth=0.,hs=.003,sp_px=.0009,volume=None,log=None,wt=1.,extra=None):
    """係数 p を写真から決める（ガウス・ニュートン）。縁のずれ（mm）と、面の模様から測ったずれ（mm）を同時に合わせる"""
    hist=[]
    for t in range(it):
        X,J=jac(o,p);N=o.normals(X);Xf,Nf=X.reshape(-1,3),N.reshape(-1,3);rows,rhs,ws=[],[],[];sc=np.concatenate([Xf]+([scene] if scene is not None else []));rr=rng[min(t*len(rng)//it,len(rng)-1)]
        for k in use:
            zb=vw.zbuf(sc,k,step);e=outline(vw,k,X,N,zb,rr,skip=skip,rings=getattr(o,'rings',()))
            if e is None: continue
            a,b,al,d,off,w,z=e;Jm=J[a]*(1-al)[:,None,None]+J[b]*al[:,None,None];R=vw.R[k];# 画像の法線に当たる空間の向き：カメラの横・縦の軸
            n3=d[:,:1]*R[:,0]+d[:,1:]*R[:,1];rows.append(np.einsum('ni,nip->np',n3,Jm));rhs.append(off*z/vw.f);ws.append(w)
        E=np.concatenate(rhs) if rhs else np.zeros(0);we=np.concatenate(ws) if ws else np.zeros(0);A=np.concatenate(rows) if rows else np.zeros((0,len(p)));s=max(1.5*np.median(np.abs(E[we>.2])) if (we>.2).sum()>5 else .001,.0004);we=we/np.maximum(1,np.abs(E)/(1.5*s));H=(A*we[:,None]).T@A;g=(A*we[:,None]).T@E;nT=0
        if tex and volume is not None:
            q=np.random.default_rng(t).permutation(len(Xf))[:4000];h=np.linspace(-hs,hs,21)*(1 if t<it/2 else .5);C,tx,cv,_=volume(vw,Xf[q],Nf[q],sc,step,h,use,lab=np.zeros(len(q),int),sp_=sp_px);b=C.argmax(1);mx=C.max(1);far=np.where(np.abs(np.arange(21)[None]-b[:,None])>3,C,-1).max(1);ok=(b>0)&(b<20)&(mx>.35)&(mx-far>.03);y=h[b];B=np.einsum('ni,nip->np',Nf[q],J[q]);wy=ok*(mx-.3)*wt*max(len(E),1)/len(q)*1.5;s2=max(1.5*np.median(np.abs(y[ok])),.0004) if ok.any() else 1;wy=wy/(1+(y/s2)**2);H=H+(B*wy[:,None]).T@B;g=g+(B*wy[:,None]).T@y;nT=ok.mean()
        W=max(we.sum(),1)
        if extra is not None: He,ge=extra(p);H=H+He*W;g=g+ge*W
        D=np.diag(reg*1e-7*W*o.reg);dp=np.linalg.solve(H+D+np.diag(np.diag(H)*1e-2+1e-12*W),g-D@p);p=p+dp;hist.append((np.median(np.abs(E[we>.05])) if (we>.05).any() else 9,nT,np.abs(np.einsum('nip,p->ni',J[::7],dp)).max()))
        if log: print('   %d 回目：縁 %d 点 ずれ 中央 %.2f mm 模様で測れた %.0f%% 動き 最大 %.2f mm'%(t+1,len(E),hist[-1][0]*1e3,100*nT,hist[-1][2]*1e3),flush=True)
        if hist[-1][2]<5e-5: break
    return p,hist
def depth_term(o,XS,NS,wt=1.,rmax=.006): # 深度から作った面の標本との差（法線方向）を、係数の条件に足す
    from scipy.spatial import cKDTree as KT
    def f(p):
        X,J=jac(o,p);N=o.normals(X).reshape(-1,3);F=X.reshape(-1,3);d,j=KT(F).query(XS);e=((XS-F[j])*N[j]).sum(1);k=(d<rmax)&((NS*N[j]).sum(1)>.4)
        if k.sum()<10: return np.zeros((len(p),)*2),np.zeros(len(p))
        A=np.einsum('ni,nip->np',N[j[k]],J[j[k]]);e=e[k];s=max(2*np.median(np.abs(e)),.0006);w=wt/np.maximum(1,np.abs(e)/s)/k.sum();return (A*w[:,None]).T@A,(A*w[:,None]).T@e
    return f
