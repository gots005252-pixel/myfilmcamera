# 連続面（2次・3次の式の面）の組み合わせで形を決める試作。点ごとに高さを決めず、面 1 枚の全部の画素で式の係数を決める
import numpy as np,cv2,time,sys;from scipy.spatial import cKDTree as KT;import scipy.sparse as sp,scipy.sparse.linalg as sl
cv2.setNumThreads(1)
def sample(V,T,step,rng): # 面の上に一様に点を置く（間隔 約 step）
    P=V[T];n=np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]);a=np.linalg.norm(n,axis=1)/2;k=a>1e-12;P,n,a=P[k],n[k]/(2*a[k,None]),a[k];m=int(6*a.sum()/step**2);t=rng.choice(len(a),m,p=a/a.sum());r=np.sqrt(rng.random(m));s=rng.random(m);X=(1-r)[:,None]*P[t,0]+(r*(1-s))[:,None]*P[t,1]+(r*s)[:,None]*P[t,2];N=n[t];keep=np.zeros(m,bool);dead=np.zeros(m,bool);tr=KT(X)
    for i in range(m):
        if dead[i]: continue
        keep[i]=True;dead[tr.query_ball_point(X[i],step*.78)]=True
    return X[keep],N[keep]
def normals(X,N,k=14,r=None): # まわりの点から法線を付け直す（向きは N に合わせる）
    d,j=KT(X).query(X,k);ok=(N[j]*N[:,None]).sum(2)>.5;w=ok.astype(float);c=(X[j]*w[...,None]).sum(1)/w.sum(1)[:,None];Q=(X[j]-c[:,None])*w[...,None];e,v=np.linalg.eigh(np.einsum('nki,nkj->nij',Q,Q));n=v[:,:,0];return n*np.sign((n*N).sum(1))[:,None]
def frame(n): a=np.where(np.abs(n[...,1:2])<.9,np.array([0,1.,0]),np.array([1.,0,0]));u=np.cross(a,n);u/=np.linalg.norm(u,axis=-1,keepdims=True);return u,np.cross(n,u)
MON=lambda u,v,o:np.stack([u**i*v**j for i in range(o+1) for j in range(o+1-i)],-1)
# ---- 面への分割：小さなかけらから始め、1 枚の 2 次曲面で足りる隣どうしをまとめる
def partition(X,N,tol,maxr=.05,seed=.010,order=2,color=None,cth=1e9,bend=50):
    tr=KT(X);n=len(X);lab=np.full(n,-1);c=[];D=np.full(n,9.);i=0
    while True: # 最も遠い点を種に
        c.append(i);d=np.linalg.norm(X-X[i],axis=1)+.02*(1-(N@N[i]));D=np.minimum(D,d);i=D.argmax()
        if D[i]<seed: break
    C=np.array(c);S=X[C].copy();M=N[C].copy()
    for _ in range(6):
        d,j=KT(S).query(X,min(12,len(S)));e=d+.02*(1-(M[j]*N[:,None]).sum(2));lab=j[np.arange(n),e.argmin(1)]
        for q in range(len(S)):
            m=lab==q
            if m.any(): S[q]=X[m].mean(0);M[q]=N[m].mean(0);M[q]/=np.linalg.norm(M[q])+1e-9
    _,nn=tr.query(X,7);E=np.stack([np.repeat(np.arange(n),6),nn[:,1:].ravel()],1);E=E[(N[E[:,0]]*N[E[:,1]]).sum(1)>.6]
    mem={q:np.nonzero(lab==q)[0] for q in np.unique(lab)};adj={q:{} for q in mem};la,lb=lab[E[:,0]],lab[E[:,1]];k=la!=lb
    for a,b in zip(la[k],lb[k]): adj[a][b]=adj[a].get(b,0)+1;adj[b][a]=adj[b].get(a,0)+1
    rng=np.random.default_rng(0)
    def cost(m): # 2 次曲面 1 枚で表したときのずれ
        if len(m)>400: m=rng.choice(m,400,False)
        P=X[m];nn_=N[m].mean(0);l=np.linalg.norm(nn_)
        if l<.6 or (N[m]@(nn_/l)).min()<np.cos(np.radians(bend+12)): return 9.
        nn_/=l;u,v=frame(nn_);q=P-P.mean(0);r=np.linalg.norm(q,axis=1).max()
        if r>maxr: return 9.
        A=MON(q@u/r,q@v/r,order);y=q@nn_
        if len(m)<A.shape[1]+3: return 0.
        x=np.linalg.lstsq(A,y,rcond=None)[0];e=np.sqrt(np.mean((A@x-y)**2))
        if color is not None: e+=tol*max(0,0)
        return e
    import heapq;H=[];ver={q:0 for q in mem}
    def push(a,b):
        if color is not None and np.linalg.norm(np.median(color[mem[a]],0)-np.median(color[mem[b]],0))>cth: return
        e=cost(np.r_[mem[a],mem[b]])
        if e<tol: heapq.heappush(H,(e+tol*.0005*(len(mem[a])+len(mem[b]))/50,a,b,ver[a],ver[b]))
    for a in adj:
        for b in adj[a]:
            if a<b: push(a,b)
    while H:
        _,a,b,va,vb=heapq.heappop(H)
        if a not in mem or b not in mem or ver[a]!=va or ver[b]!=vb: continue
        mem[a]=np.r_[mem[a],mem.pop(b)];ver[a]+=1
        for c_ in adj.pop(b):
            if c_!=a: adj[c_].pop(b,None);adj[c_][a]=1;adj[a][c_]=1
        adj[a].pop(b,None)
        for c_ in list(adj[a]): push(a,c_)
    lab=np.full(n,-1)
    for q,m in enumerate(mem.values()): lab[m]=q
    return lab
# ---- 写真との合い方：点 s を法線の向きに h だけ動かしたときの、写真どうしの似方
class Views:
    def __init__(o,ims,R,t,f,cx,cy): o.I=ims;o.R,o.t,o.f,o.cx,o.cy=R,t,f,cx,cy;o.H,o.W=ims[0].shape[:2]
    def proj(o,X,k): q=(X-o.t[k])@o.R[k];z=q[...,2];return o.f*q[...,0]/z+o.cx,getattr(o,'fy',o.f)*q[...,1]/z+o.cy,z
    def zbuf(o,X,k,step): u,v,z=o.proj(X,k);m=(z>.05)&(u>0)&(v>0)&(u<o.W-1)&(v<o.H-1);d=np.full((o.H,o.W),9.,np.float32);np.minimum.at(d,(v[m].round().astype(int),u[m].round().astype(int)),z[m].astype(np.float32));r=int(np.ceil(step*o.f/np.median(z[m])/1.6)) if m.any() else 1;return cv2.erode(d,np.ones((2*r+1,)*2))
def volume(vw,X,N,scene,step,hs,use,nw=9,sp_=.001,nv=8,lab=None,mask=False,cmin=.4,tol=.006): # C[s,h]
    n=len(X);S=np.zeros((n,len(vw.I)),np.float32)
    for k in use:
        z=vw.zbuf(scene,k,step);u,v,d=vw.proj(X,k);V=vw.t[k]-X;l=np.linalg.norm(V,axis=1);c=(V*N).sum(1)/l;m=(c>cmin)&(u>12)&(v>12)&(u<vw.W-13)&(v<vw.H-13);ui,vi=np.where(m,u,0).round().astype(int),np.where(m,v,0).round().astype(int);S[:,k]=np.where(m&(d<z[vi,ui]+tol),c/l,0)
    top=np.argsort(-S,1)[:,:nv];val=np.take_along_axis(S,top,1)>0;U,Vv=frame(N);g=(np.arange(nw)-(nw-1)/2)*sp_;ga,gb=[q.ravel() for q in np.meshgrid(g,g)];Q=len(ga);G=ga[:,None]*U[:,None]+gb[:,None]*Vv[:,None] if 0 else U[:,None]*ga[None,:,None]+Vv[:,None]*gb[None,:,None]
    M=np.ones((n,Q),np.float32)
    if mask: # 窓の点が、同じ面の点の近くにあるか（別の面・別の物・外は外す）
        d,j=KT(X).query((X[:,None]+G).reshape(-1,3),4);same=(lab[j].reshape(n,Q,4)==lab[:,None,None])&(d.reshape(n,Q,4)<step*1.25);M=same.any(2).astype(np.float32)
    ms=M.sum(1)[:,None];out=np.zeros((n,len(hs)),np.float32);tex=np.zeros(n,np.float32)
    for hi,h in enumerate(hs):
        P=(X+h*N)[:,None]+G;sm=np.zeros((n,Q),np.float32);ct=np.zeros(n,np.float32)
        for a in range(nv):
            for k in np.unique(top[val[:,a],a]):
                w=np.nonzero(val[:,a]&(top[:,a]==k))[0];u,v,z=vw.proj(P[w],k);I=np.concatenate([cv2.remap(vw.I[k],u[i:i+3000].astype(np.float32),v[i:i+3000].astype(np.float32),1,borderMode=cv2.BORDER_REPLICATE) for i in range(0,len(w),3000)]);m=M[w];I=(I-(I*m).sum(1)[:,None]/ms[w])*m;sd=np.sqrt((I*I).sum(1)/ms[w][:,0]);
                if hi==len(hs)//2: tex[w]+=sd/nv
                sm[w]+=I/(np.sqrt(ms[w])*(sd[:,None]+.6));ct[w]+=1
        out[:,hi]=np.where(ct>2,((sm*sm).sum(1)-ct)/np.maximum(ct*(ct-1),1),0)
    return out,tex,val.sum(1),M.mean(1)
def pointwise(C,hs,X,N,lam=.8,it=200,thr=.35,gap=.03): # 今のアプリの考え方：点ごとに山を選び、はっきりしたものだけ使って隣とならす
    n=len(C);b=C.argmax(1);mx=C.max(1);far=np.abs(np.arange(len(hs))[None]-b[:,None])>3;sec=np.where(far,C,-1).max(1);ok=(b>0)&(b<len(hs)-1)&(mx>thr)&(mx-sec>gap);i=np.arange(n);bb=b.clip(1,len(hs)-2);l,q,r=C[i,bb-1],C[i,bb],C[i,bb+1];y=hs[bb]+np.clip(.5*(l-r)/(l-2*q+r-1e-9),-.5,.5)*(hs[1]-hs[0]);_,nn=KT(X).query(X,7);nn=nn[:,1:];w=ok*(mx-thr+.15)*2;sm=(N[nn]*N[:,None]).sum(2)>.6;d=np.zeros(n);sw=sm.sum(1).clip(1)
    med=np.array([np.median(y[a[w[a]>0]]) if (w[a]>0).sum()>=3 else np.nan for a in nn]);w=np.where(np.isfinite(med)&(np.abs(y-med)<.35*hs[-1]),w,0)
    for _ in range(it): d=(w*y+lam*(d[nn]*sm).sum(1)/sw)/(w+lam+.002)
    return d,ok,w>0
class Patches: # 面ごとの式：法線の向きの動き δ(u,v)＝多項式。なめらかにつながる隣とは境目で値をそろえる
    def __init__(o,X,N,lab,order,link=30.):
        o.X,o.N,o.lab=X,N,lab;o.K=lab.max()+1;o.nc=(order+1)*(order+2)//2;o.B=np.zeros((len(X),o.nc));o.fr=[]
        for q in range(o.K):
            m=lab==q;c=X[m].mean(0);n=N[m].mean(0);n/=np.linalg.norm(n)+1e-9;u,v=frame(n);r=max(np.linalg.norm(X[m]-c,axis=1).max(),1e-3);o.fr.append((c,u,v,r));o.B[m]=MON((X[m]-c)@u/r,(X[m]-c)@v/r,order)
        o.order=order;_,nn=KT(X).query(X,7);a=np.repeat(np.arange(len(X)),6);b=nn[:,1:].ravel();k=(lab[a]!=lab[b])&((N[a]*N[b]).sum(1)>np.cos(np.radians(link)));o.a,o.b=a[k],b[k]
        rows=np.arange(len(X))[:,None];o.A=sp.csr_matrix((o.B.ravel(),(np.broadcast_to(rows,o.B.shape).ravel(),(lab[:,None]*o.nc+np.arange(o.nc)).ravel())),(len(X),o.K*o.nc));mid=(X[o.a]+X[o.b])/2;o.E=(o.at(mid,lab[o.a])-o.at(mid,lab[o.b])) if len(o.a) else None
    def at(o,P,q):
        B=np.zeros((len(P),o.nc))
        for k in np.unique(q): m=q==k;c,u,v,r=o.fr[k];B[m]=MON((P[m]-c)@u/r,(P[m]-c)@v/r,o.order)
        return sp.csr_matrix((B.ravel(),(np.broadcast_to(np.arange(len(P))[:,None],B.shape).ravel(),(q[:,None]*o.nc+np.arange(o.nc)).ravel())),(len(P),o.K*o.nc))
    def solve(o,y,w,wc,reg=1e-3): # 重みつき最小二乗（全部の面を同時に）
        W=sp.diags(w);lk=getattr(o,'lock',None);H=o.A.T@W@o.A+reg*sp.eye(o.A.shape[1])+(sp.diags(lk*1e9) if lk is not None else 0);g=o.A.T@(w*y)
        if o.E is not None: H=H+wc*(o.E.T@o.E)
        x=sl.spsolve(H.tocsc(),g);return o.A@x,x
def surfacewise(C,hs,pt,tex,wc=.3,sig=(.003,.0015,.0008,.0005,.0005)):
    n=len(C);G=np.maximum(C,0)**1.;dh=hs[1]-hs[0];d=np.zeros(n)
    # 1) 面まるごとの高さ：面の中の全部の点の似方を足して山を探す
    for q in range(pt.K): m=pt.lab==q;s=G[m].sum(0);s=np.convolve(s,[.25,.5,.25],'same');d[m]=hs[s.argmax()]
    # 2) 今の面の近くの似方だけを見て係数を直す。見る幅をしだいに狭く
    for s in sig:
        for _ in range(4): P=G*np.exp(-.5*((hs[None]-d[:,None])/s)**2);w=P.sum(1);y=(P*hs).sum(1)/(w+1e-9);p2=(P*hs**2).sum(1)/(w+1e-9)-y**2;w=w/(np.exp(-.5*((hs[None]-d[:,None])/s)**2).sum(1)+1e-9);d,x=pt.solve(d+(y-d)*np.clip(s*s/np.maximum(s*s-p2,.15*s*s),1,4),w+1e-4,wc*np.median(w)+1e-6)
    return d,x
