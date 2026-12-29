# 掃引体（曲がった軸＋太さ）を面の標本から見つけて伸ばす。軸は 3 次の B スプライン、断面は低い次数のフーリエ級数
import numpy as np;from scipy.spatial import cKDTree as KT;from scipy.interpolate import splprep,splev,make_lsq_spline,BSpline
nz=lambda a:a/(np.linalg.norm(a,axis=-1,keepdims=True)+1e-12)
def circ(P,N,d,c0,r0=None,it=6): # d に垂直な断面の円：p−c＝r n を最小二乗（向きつき、外れ値に強く）
    u=nz(np.cross(d,[0,0,1.] if abs(d[2])<.9 else [1.,0,0]));v=np.cross(d,u);p=np.c_[(P-c0)@u,(P-c0)@v];n=np.c_[N@u,N@v];l=np.linalg.norm(n,axis=1);w0=np.clip((l-.5)/.4,0,1);n=n/(l[:,None]+1e-9);w=w0.copy()
    if w.sum()<8: return None
    for _ in range(it):
        W=w.sum();mp=(w[:,None]*p).sum(0)/W;mn=(w[:,None]*n).sum(0)/W;a=(w[:,None]*(n-mn)*(p-mp)).sum();b=(w[:,None]*(n-mn)**2).sum();r=a/(b+1e-9);c=mp-r*mn
        q=p-c;e=np.abs(np.linalg.norm(q,axis=1)-r);cosn=(q*n).sum(1)/(np.linalg.norm(q,axis=1)+1e-9);s=max(1.5*np.median(e[w0>0]),.0004);w=w0/(1+(e/s)**2)*(cosn>.3)
        if w.sum()<6 or r<=0: return None
    ok=(e<max(.18*r,.0008))&(cosn>.5)&(w0>0);th=np.arctan2(q[:,1],q[:,0]);cov=len(np.unique(((th[ok]+np.pi)/(2*np.pi)*16).astype(int)%16))/16;return c0+c[0]*u+c[1]*v,r,ok.sum()/max((w0>0).sum(),1),cov,np.median(e[ok]) if ok.any() else 9,ok
def march(X,N,tr,free,c,d,r,sg,rmax,smax=.4): # 軸に沿って伸ばす
    out=[];d=d*sg;miss=0;r0=r
    for _ in range(400):
        st=max(.35*r,.0012);p=c+d*st;i=np.array(tr.query_ball_point(p,1.9*r+.002));
        if len(i)<8: miss+=1
        else:
            i=i[free[i]];h=max(.55*r,.0022);i=i[np.abs((X[i]-p)@d)<h];f=circ(X[i],N[i],d,p) if len(i)>=8 else None
            if f is None or f[2]<.45 or f[3]<.3 or not(.6*r<f[1]<1.6*r) or np.linalg.norm(f[0]-p)>.7*r or f[1]>rmax: miss+=1
            else:
                miss=0;cn,rn,q,cv,e,ok=f;nn=N[i][ok];ev=np.linalg.eigh(nn.T@nn)[1][:,0];ev=ev*np.sign(ev@d);d2=nz(.55*nz(cn-c)+.45*d+(.35*ev if ev@d>.8 else 0));
                if d2@d<.5: miss+=1
                else: d=d2;c=.75*cn+.25*p;r=.6*rn+.4*r;out.append((c,r,d,q,cv));continue
        if miss>2: break
        c=p
    return out
def find(X,N,free,scales=(.003,.006,.012,.020),n=1500,rmax=.09,minlen=1.6,seed=0,maxn=60,log=None):
    rng=np.random.default_rng(seed);tr=KT(X);res=[];free=free.copy()
    while len(res)<maxn:
        cand=[];S=np.nonzero(free)[0]
        if len(S)<40: break
        for i in rng.choice(S,min(n,len(S)),False):
            for sc in scales:
                j=np.array(tr.query_ball_point(X[i],sc));j=j[free[j]]
                if len(j)<14: continue
                w,v=np.linalg.eigh(N[j].T@N[j]/len(j));d=v[:,0]
                if w[0]>.18 or w[1]<.05: continue
                f=circ(X[j],N[j],d,X[i]-N[i]*sc*.6)
                if f is None or not(.0010<f[1]<min(rmax,1.7*sc)) or f[2]<.6 or f[3]<.25: continue
                cand.append((f[5].sum()*f[2]*f[3]*(1-w[0]*3),f[0],d,f[1]))
        if not cand: break
        best=None
        for s,c,d,r in sorted(cand,key=lambda t:-t[0])[:12]:
            a=march(X,N,tr,free,c,d,r,1,rmax);b=march(X,N,tr,free,c,d,r,-1,rmax);T=b[::-1]+[(c,r,d,1,1)]+a;L=sum(np.linalg.norm(T[k+1][0]-T[k][0]) for k in range(len(T)-1));rm=np.median([t[1] for t in T]);v=L*rm*np.mean([t[3]*t[4] for t in T])
            if L>minlen*2*rm*.6 and len(T)>5 and (best is None or v>best[0]): best=(v,T,L,rm)
        if best is None: break
        _,T,L,rm=best;C=np.array([t[0] for t in T]);R=np.array([t[1] for t in T]);d,k=KT(C).query(X);on=(np.abs(d-np.interp(k,range(len(R)),R))<np.maximum(.35*R[k],.0015));m=free&(d<1.25*R[k]+.001);free&=~m;res.append(dict(C=C,R=R,L=L,n=int(m.sum())))
        if log: print('  掃引体 %d：長さ %.0f mm 太さ %.1f→%.1f mm 点 %d'%(len(res),L*1e3,2e3*R[0],2e3*R[-1],m.sum()),flush=True)
    return res,free

def caps(X,N,C,R): # 軸の両端の切り口：軸に平行な法線の点が作る平面。軸をそこで切る
    s=np.r_[0,np.cumsum(np.linalg.norm(np.diff(C,axis=0),axis=1))];out=[]
    for e in(0,1):
        d=nz(C[0]-C[min(6,len(C)-1)]) if e==0 else nz(C[-1]-C[-min(7,len(C))]);k,j=KT(C).query(X);R_=R[j];m=(N@d>.8)&(k<1.2*R_);q=X[m]@d
        if m.sum()<30: out.append(None);continue
        h=np.histogram(q,np.arange(q.min()-.002,q.max()+.004,.002));b=h[1][h[0].argmax()]+.001;g=np.abs(q-b)<.005;P,n=X[m][g],N[m][g]
        if g.sum()<30 or g.sum()*.0+np.ptp(P@nz(np.cross(d,[0,1.,.01])))<.6*np.median(R): out.append(None);continue
        c=P.mean(0);n=np.linalg.svd(P-c,full_matrices=False)[2][2];n=n*np.sign(n@d);out.append((c,n))
    k=np.ones(len(C),bool)
    for p in out:
        if p is not None: k&=(C-p[0])@p[1]<0
    return out,k
