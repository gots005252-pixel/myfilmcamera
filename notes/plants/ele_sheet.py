# 薄い板の要素（葉・花びら）：切り分け→立体→くり返しの発見→平均の形→置いて合わせる→過不足なく覆う組→並びと残りから探し直す
exec(open('ele.py').read())
from collections import Counter
t0=time.time();UV=list(range(N))
def centers(KN):
    s=np.concatenate([feat(LB[i])[ZS[i]>0][::20] for i in range(0,N,4)]);cv2.setRNGSeed(0);return cv2.kmeans(s,KN,None,(3,60,.05),3,cv2.KMEANS_PP_CENTERS)[2]
def seg(i,ce,gt,hh):
    d=LB[i];on=cv2.dilate((ZS[i]>0).astype(np.uint8),np.ones((9,9)))>0;f=feat(d);m=np.stack([((f-c)**2).sum(-1) for c in ce],-1).argmin(-1);out=np.zeros((H,W),np.int32);n0=0;gr=np.sqrt((GR[i]**2).sum(-1))/RS
    for c in range(len(ce)):
        k=cv2.morphologyEx(((m==c)&on).astype(np.uint8),cv2.MORPH_OPEN,np.ones((2,2))).astype(bool)
        if k.sum()<200: continue
        dt=cv2.distanceTransform((k&(gr<gt)).astype(np.uint8),2,5)/RS;mk=label(h_maxima(cv2.GaussianBlur(dt,(0,0),.8*RS),hh));w=watershed(-dt+20*gr,mk,mask=k);cnt=np.bincount(w.ravel());w[cnt[w]<20*RS*RS]=0;w[w>0]+=n0;out=np.maximum(out,w);n0=out.max()
    return out
def solid(m): c,_=cv2.findContours(m,0,1);c=np.concatenate(c);return m.sum()/max(cv2.contourArea(cv2.convexHull(c))+.5*cv2.arcLength(cv2.convexHull(c),True),1)
def lift_mask(i,m,x0,y0): # 平面を当てて輪郭を立体へ
    y,x=np.nonzero(m);z=ZS[i][y+y0,x+x0];g=z>0
    if g.sum()<.6*len(x): return None
    e=cv2.erode(m,np.ones((3,3)))[y,x]>0;g&=e if (e&g).sum()>12 else True;X=np.c_[(x+x0-K[2])/K[0],(y+y0-K[3])/K[1],np.ones(len(x))];w=g.copy();md=np.median(z[g]);w&=np.abs(z-md)<.02
    if w.sum()<10: return None
    for _ in range(4): # 1/z = a·x+b·y+c（起こしすぎない）
        A=X[w]-[md*0,0,0];c0=X[w].mean(0);B=np.c_[X[w][:,:2]-c0[:2],np.ones(w.sum())];p=np.linalg.solve(B.T@B+np.diag([1e-6*len(B),1e-6*len(B),0]),B.T@(1/z[w]));r=np.abs(1/((X[:,:2]-c0[:2])@p[:2]+p[2])-z);w=g&(r<max(.0015,1.5*np.median(r[w])))
        if w.sum()<10: return None
    nz=np.array([p[0],p[1],p[2]-p[0]*c0[0]-p[1]*c0[1]]);nz/=np.linalg.norm(nz);v=X.mean(0);v/=np.linalg.norm(v)
    if abs(nz@v)<.3: return None   # 斜めすぎて形が読めない
    cs,_=cv2.findContours(m,0,2);c=max(cs,key=len)[:,0].astype(float)
    if len(c)<8: return None
    k=np.unique(np.linspace(0,len(c)-1,32).astype(int));c=c[k];q=np.c_[(c[:,0]+x0-K[2])/K[0],(c[:,1]+y0-K[3])/K[1]];zz=1/((q-c0[:2])@p[:2]+p[2])
    if (zz<=0).any() or np.ptp(zz)>.08: return None
    return lift(i,c+[x0,y0],zz),R[i]@nz
def props(i):
    P_=[]
    for gt,hh in((.05,.5),(.12,.5),(.12,1.),(.2,.5),(.2,1.5)):
        s=seg(i,ce,gt,hh)
        ob=find_objects(s)
        def add(ids,sl):
            m=np.isin(s[sl],ids).astype(np.uint8);a=int(m.sum())
            if a<40*RS*RS or a>6000*RS*RS: return
            if len(ids)>1: m=cv2.morphologyEx(np.pad(m,2),cv2.MORPH_CLOSE,np.ones((3,3)))[2:-2,2:-2]
            so=solid(m)
            if so<.62: return
            P_.append((sl[1].start,sl[0].start,m,int(m.sum()),so))
        for k,sl in enumerate(ob):
            if sl is None: continue
            add([k+1],sl)
            ex=(slice(max(sl[0].start-2,0),sl[0].stop+2),slice(max(sl[1].start-2,0),sl[1].stop+2));nb=np.unique(s[ex][cv2.dilate((s[ex]==k+1).astype(np.uint8),np.ones((3,3)))>0])
            for j in nb:
                if j>k+1: o=ob[j-1];add([k+1,j],(slice(min(sl[0].start,o[0].start),max(sl[0].stop,o[0].stop)),slice(min(sl[1].start,o[1].start),max(sl[1].stop,o[1].stop))))
    # 同じ形の重複を除く
    P_.sort(key=lambda a:-a[4]);keep=[];key={}
    for a in P_:
        cx=int((a[0]+a[2].shape[1]/2)/6);cy=int((a[1]+a[2].shape[0]/2)/6);dup=False
        for u in(-1,0,1):
            for v in(-1,0,1):
                for b in key.get((cx+u,cy+v),[]):
                    if min(a[3],b[3])/max(a[3],b[3])>.85 and miou(a,b)>.85: dup=True
        if not dup: key.setdefault((cx,cy),[]).append(a);keep.append(a)
    r=[]
    for a in keep:
        l=lift_mask(i,a[2],a[0],a[1])
        if l is not None: r.append(dict(v=i,x=a[0],y=a[1],m=a[2],a=a[3],so=a[4],X=l[0],n=l[1]))
    return r
def miou(a,b):
    x0=max(a[0],b[0]);y0=max(a[1],b[1]);x1=min(a[0]+a[2].shape[1],b[0]+b[2].shape[1]);y1=min(a[1]+a[2].shape[0],b[1]+b[2].shape[0])
    if x1<=x0 or y1<=y0: return 0.
    n_=(a[2][y0-a[1]:y1-a[1],x0-a[0]:x1-a[0]]&b[2][y0-b[1]:y1-b[1],x0-b[0]:x1-b[0]]).sum();return n_/(a[3]+b[3]-n_)

def allprops():
    PR=[]
    for i in UV: PR+=props(i)
    print('候補',len(PR),'%.0f s'%(time.time()-t0),flush=True);BY={i:[k for k,p in enumerate(PR) if p['v']==i] for i in UV};CE=np.array([p['X'].mean(0) for p in PR]);TB={i:KT(np.array([[PR[k]['x']+PR[k]['m'].shape[1]/2,PR[k]['y']+PR[k]['m'].shape[0]/2] for k in BY[i]])) for i in UV};C0=VS.mean(0);di=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None]
    M_=[[] for _ in PR]
    for k,p in enumerate(PR):
        for j in UV:
            if j==p['v'] or di[j]@di[p['v']]<.6: continue
            c=(p['X']-t[j])@R[j];u=np.c_[K[0]*c[:,0]/c[:,2]+K[2],K[1]*c[:,1]/c[:,2]+K[3]];mn=u.min(0);mx=u.max(0)
            if mn.min()<2 or mx[0]>W-3 or mx[1]>H-3 or (mx-mn).max()>200*RS: continue
            o=np.floor(mn).astype(int);m=np.zeros(tuple((np.ceil(mx)-o+2).astype(int)[::-1]),np.uint8);cv2.fillPoly(m,[np.round(u-o).astype(np.int32)],1);a=(o[0],o[1],m,int(m.sum()));b=0;bk=-1
            if a[3]<40*RS*RS: continue
            for q in TB[j].query_ball_point((mn+mx)/2,max(4*RS,.3*np.sqrt(a[3]))):
                g=PR[BY[j][q]];r=min(a[3],g['a'])/max(a[3],g['a'])
                if r>b and np.linalg.norm(CE[BY[j][q]]-CE[k])<.006: v=miou(a,(g['x'],g['y'],g['m'],g['a'])); 
                else: continue
                if v>b: b=v;bk=BY[j][q]
            if b>.6: M_[k].append((bk,b))
    print('対応 %.0f s'%(time.time()-t0),'支えの枚数の分布',np.bincount(np.minimum([len(m) for m in M_],12)),flush=True)
    return PR,M_
NB_=10
def frame(X,n):
    c=X.mean(0);d=np.linalg.svd(X-c)[2];n=n/np.linalg.norm(n);a=d[0]-n*(d[0]@n);a/=np.linalg.norm(a);b=np.cross(n,a);p=np.c_[(X-c)@a,(X-c)@b];lo_,hi=p.min(0),p.max(0);return c+a*(lo_[0]+hi[0])/2+b*(lo_[1]+hi[1])/2,a,b
def desc(X,n): # 輪郭（長さで割った左右の幅）
    o,a,b=frame(X,n);p=np.c_[(X-o)@a,(X-o)@b];L=np.ptp(p[:,0]);q=np.r_[p,p[:1]];e=np.concatenate([q[k]+(q[k+1]-q[k])*np.linspace(0,1,8,endpoint=False)[:,None] for k in range(len(p))]);u=(np.arange(NB_)+.5)/NB_*L-L/2;up=np.zeros(NB_);dn=np.zeros(NB_)
    for k,x in enumerate(u): m=np.abs(e[:,0]-x)<L/NB_*.6;v=e[m,1];up[k],dn[k]=(v.max(),v.min()) if m.any() else (0,0)
    return np.r_[np.log(L*1e3),3*up/L,-3*dn/L],o,a,b
FL=[np.r_[0,1+np.arange(2*NB_)],np.r_[0,NB_-np.arange(NB_),2*NB_-np.arange(NB_)],np.r_[0,1+NB_+np.arange(NB_),1+np.arange(NB_)],np.r_[0,2*NB_-np.arange(NB_),NB_-np.arange(NB_)]]
# 種：支え 4 枚以上。同じ所の重なりは支えの多い物だけ
def inside(P_,p,mg=.0): x=np.c_[(P_-p['o'])@p['ax'],(P_-p['o'])@p['bx']];q=np.c_[(p['X']-p['o'])@p['ax'],(p['X']-p['o'])@p['bx']];n_=np.cross(p['ax'],p['bx']);h=np.abs((P_-p['o'])@n_);import_=np.array([cv2.pointPolygonTest((q*1e4).astype(np.float32),(float(a*1e4),float(b*1e4)),True)/1e4 for a,b in x]);return (import_>-mg)&(h<.004)
def grid(p,f=.8): return np.concatenate([p['o']+(p['X']-p['X'].mean(0))*r+(p['X'].mean(0)-p['o']) for r in(.15,.45,.75)])
def nms(idx,sc,th=.4):
    kp=[]
    for k in idx[np.argsort(-sc)]:
        ok=True
        for j in kp:
            if np.linalg.norm(Ce[j]-Ce[k])<.03 and max(inside(grid(PR[k]),PR[j]).mean(),inside(grid(PR[j]),PR[k]).mean())>th: ok=False;break
        if ok: kp.append(k)
    return np.array(kp)
def dist(A,b): # 4 通りの向きのうち近い方
    e=np.stack([np.linalg.norm((A[:,f]-b)*np.r_[2.,np.full(2*NB_,1/np.sqrt(NB_)*1.5)],axis=1) for f in FL],1);return e.min(1),e.argmin(1)
def fit(k,c): # 平均＋変化の型での当てはまり（小さいほど良い）
    b=(1e9,None)
    for f in FL: x=De[k][f]-c['mu'];a=c['B']@x;r=x-a@c['B'];e=(a**2/c['sv']**2).sum()/len(a)+(r**2).mean()/c['rs']**2+(((Co[k]-c['mc'])/c['cs'])**2).mean()*.5;b=min(b,(e,f),key=lambda z:z[0])
    return b[0]
UU=0
@nb_.njit(fastmath=True)
def build(x,mu,B,P3,N3): # x: 回転3 位置3 logL 係数4 反り そり
    nk=len(B);m=mu.copy()
    for a in range(nk): m+=x[7+a]*B[a]
    L=np.exp(mu[0]+x[6])*1e-3;nb=10;q=np.empty((2*nb+2,2))
    for k in range(nb): q[k+1,0]=(k+.5)/nb-.5;q[k+1,1]=max(m[1+k],.02)/3;q[2*nb+1-k,0]=(k+.5)/nb-.5;q[2*nb+1-k,1]=-max(m[1+nb+k],.02)/3
    q[0,0]=-.5;q[0,1]=(q[1,1]+q[2*nb+1,1])/4;q[nb+1,0]=.5;q[nb+1,1]=(q[nb,1]+q[nb+2,1])/4;return q,L
@nb_.njit(fastmath=True)
def pose(x,R0,o0):
    a,b,c=x[0],x[1],x[2];th=np.sqrt(a*a+b*b+c*c)+1e-12;k=np.array([[0,-c,b],[c,0,-a],[-b,a,0.]])/th;Q=np.eye(3)+np.sin(th)*k+(1-np.cos(th))*(k@k);return R0@Q,o0+R0@x[3:6]*1.
@nb_.njit(fastmath=True)
def score(x,mu,B,sv,R0,o0,GR,ZV,Rv,tv,K,full_):
    q,L=build(x,mu,B,o0,o0);A,o=pose(x,R0,o0);n=len(q);best=np.zeros(len(tv));nv=0;H,W=ZV.shape[1:]
    pt=np.empty((n,3));pi=np.empty((n,3))
    for k in range(n):
        for s in range(2):
            f=1. if s==0 else .6;u=q[k,0]*L*f;v=q[k,1]*L*f;h=x[11]*L*4*(q[k,0]*f)**2+x[12]*L*16*(q[k,1]*f)**2-(x[11]+x[12])*L*.3
            for c in range(3):
                w=o[c]+A[c,0]*u+A[c,1]*v+A[c,2]*h
                if s==0: pt[k,c]=w
                else: pi[k,c]=w
    for i in range(len(tv)):
        d=o-tv[i];d/=np.sqrt((d*d).sum());fc=abs(d[0]*A[0,2]+d[1]*A[1,2]+d[2]*A[2,2])
        if fc<.35: continue
        se=0.;si=0.;vis=0;U=np.empty((n,3));ok=True
        for k in range(n):
            p=pt[k]-tv[i];z=Rv[i,0,2]*p[0]+Rv[i,1,2]*p[1]+Rv[i,2,2]*p[2]
            if z<.05: ok=False;break
            U[k,0]=K[0]*(Rv[i,0,0]*p[0]+Rv[i,1,0]*p[1]+Rv[i,2,0]*p[2])/z+K[2];U[k,1]=K[1]*(Rv[i,0,1]*p[0]+Rv[i,1,1]*p[1]+Rv[i,2,1]*p[2])/z+K[3];U[k,2]=z
            if not(U[k,0]>4 and U[k,1]>4 and U[k,0]<W-4 and U[k,1]<H-4): ok=False;break
        if not ok: continue
        for k in range(n):
            a=int(U[k,0]+.5);b=int(U[k,1]+.5);zs=ZV[i,b,a]
            if zs>0 and zs<U[k,2]-full_: continue
            k1=(k+1)%n;k0=(k-1)%n;tx=U[k1,0]-U[k0,0];ty=U[k1,1]-U[k0,1];l=np.sqrt(tx*tx+ty*ty)+1e-9;nx=-ty/l;ny=tx/l;e=0.
            for r in(-1,0,1):
                aa=int(U[k,0]+nx*r+.5);bb=int(U[k,1]+ny*r+.5);g=0.
                for c in range(3): g+=(GR[i,bb,aa,2*c]*nx+GR[i,bb,aa,2*c+1]*ny)**2
                e=max(e,np.sqrt(g)*(1. if r==0 else .85))
            se+=min(e/.10,1.);p=pi[k]-tv[i];z=Rv[i,0,2]*p[0]+Rv[i,1,2]*p[1]+Rv[i,2,2]*p[2];aa=int(K[0]*(Rv[i,0,0]*p[0]+Rv[i,1,0]*p[1]+Rv[i,2,0]*p[2])/z+K[2]+.5);bb=int(K[1]*(Rv[i,0,1]*p[0]+Rv[i,1,1]*p[1]+Rv[i,2,1]*p[2])/z+K[3]+.5);g=0.
            for c in range(6): g+=GR[i,bb,aa,c]**2
            si+=min(np.sqrt(g)/.10,1.);vis+=1
        if vis<.7*n: continue
        best[nv]=(se-.6*si)/vis;nv+=1
    if nv<3: return -1.,nv
    a=np.sort(best[:nv])[::-1];m=max(3,int(.6*nv));pr=0.
    for c in range(len(B)): pr+=(x[7+c]/sv[c])**2
    pr+=(x[6]/.22)**2+(x[11]/.12)**2+(x[12]/.12)**2
    return a[:m].mean()-.012*pr,nv
@nb_.njit(parallel=True,fastmath=True)
def fitall_(X0,mu,B,sv,R0,o0,GR,ZV,Rv,tv,K,it,tol):
    n=len(X0);S=np.empty(n);NV=np.zeros(n,np.int64);X=X0.copy()
    for p in nb_.prange(n):
        np.random.seed(p);sg=np.array([.18,.18,.18,.0015,.0015,.002,.12,1,1,1,1,.05,.05]);b,v=score(X[p],mu,B,sv,R0[p],o0[p],GR,ZV,Rv,tv,K,tol)
        for q in range(it):
            f=1.*(.12**(q/it));y=X[p].copy()
            for c in range(13):
                if np.random.random()<.4: y[c]+=np.random.normal()*f*(sg[c] if c<7 or c>10 else (sv[c-7] if c-7<len(sv) else 0.))
            s,w=score(y,mu,B,sv,R0[p],o0[p],GR,ZV,Rv,tv,K,tol)
            if s>b: b=s;v=w;X[p]=y
        S[p]=b;NV[p]=v
    return X,S,NV
TOL=.005
def fitall(*a): return fitall_(*a,TOL)
def patch(x,mu,B,R0,o0,st=.0008): # 面の点
    q,L=build(x,mu,B,o0,o0);A,o=pose(x,R0,o0);c=q*L;g=np.stack(np.meshgrid(np.arange(-L/2,L/2,st),np.arange(c[:,1].min(),c[:,1].max(),st),indexing='ij'),-1).reshape(-1,2);cn=(c*1e4).astype(np.float32);g=g[[cv2.pointPolygonTest(cn,(float(a*1e4),float(b*1e4)),False)>=0 for a,b in g]];h=x[11]*4*g[:,0]**2/L+x[12]*16*g[:,1]**2/L-(x[11]+x[12])*L*.3;return o+np.c_[g,h]@A.T
def starts(ci,c,emax): # 候補の全部から：そのままの大きさ／切れ端とみて平均の大きさ（中心をずらす）
    sv=c['sv'];nk=len(sv);X=[];Rr=[];oo=[]
    for k in np.nonzero((E_[:,ci]<emax)|(sup>=2))[0]:
        if np.linalg.norm((Co[k]-c['mc'])/c['cs'])>4: continue
        p=PR[k];fr=E_[k,ci]>=emax;b=(1e9,0,None)
        for g,f in enumerate(FL): x=De[k][f]-c['mu'];x[0]=0;co=c['B']@x;b=min(b,((x**2).sum(),g,co),key=lambda z:z[0])
        sa=1 if b[1] in(0,2) else -1;sb=1 if b[1] in(0,1) else -1;ax=p['ax']*sa;bx=p['bx']*sb;Rm=np.stack([ax,bx,np.cross(ax,bx)],1);dl=np.exp(c['mu'][0])*1e-3-np.exp(De[k][0])*1e-3
        for sh in((0,) if not fr else (-.5,0,.5)):
            v=np.zeros(13)
            if fr: v[3]=sh*max(dl,0)
            else: v[6]=np.clip(De[k][0]-c['mu'][0],-.35,.35);v[7:7+nk]=np.clip(b[2],-2*sv,2*sv)
            X.append(v);Rr.append(Rm);oo.append(Ce[k])
    return np.array(X),np.array(Rr),np.array(oo)
def dedupe(X,Rr,oo,S,dc=.002,an=.94):
    kp=[];tr=None;C_=np.array([o+r@x[3:6] for x,r,o in zip(X,Rr,oo)]);A_=np.array([pose(x,r,o)[0] for x,r,o in zip(X,Rr,oo)]);o_=np.argsort(-S);T3=KT(C_);dead=np.zeros(len(S),bool)
    for a in o_:
        if dead[a]: continue
        kp.append(a)
        for b in T3.query_ball_point(C_[a],dc): dead[b]|=abs(A_[a][:,0]@A_[b][:,0])>an and abs(A_[a][:,2]@A_[b][:,2])>.85
    return np.array(kp)
def select(PT_,S,tq,ov=.4):
    kp=[];C_=np.array([p.mean(0) for p in PT_]);TR={}
    for a in np.argsort(-S):
        if S[a]<tq: break
        ok=True
        for b in kp:
            if np.linalg.norm(C_[a]-C_[b])<.03:
                if b not in TR: TR[b]=KT(PT_[b])
                if (TR[b].query(PT_[a])[0]<.0015).mean()>ov or (KT(PT_[a]).query(PT_[b])[0]<.0015).mean()>ov: ok=False;break
        if ok: kp.append(a)
    return kp
def decoy(X,L_,rg): X9=X.copy();a=rg.uniform(0,2*np.pi,len(X));X9[:,3]+=.55*L_*np.cos(a);X9[:,4]+=.45*L_*np.sin(a);X9[:,2]+=rg.uniform(.5,1.2,len(X))*rg.choice([-1,1],len(X));return X9
def extra(o,a,mc,cs):
    x=o['X'][a];q,L=build(x,o['mu'],o['B'],o['o0'][a],o['o0'][a]);A,oc=pose(x,o['R0'][a],o['o0'][a]);c=q*L;h=x[11]*4*c[:,0]**2/L+x[12]*16*c[:,1]**2/L-(x[11]+x[12])*L*.3;Q=oc+np.c_[c,h]@A.T;P_=o['P'][a][::7];io=[];co=[]
    for i in UV:
        d=Q.mean(0)-t[i];d/=np.linalg.norm(d)
        if abs(d@A[:,2])<.35: continue
        p=(P_-t[i])@R[i];u=(K[0]*p[:,0]/p[:,2]+K[2]+.5).astype(int);v=(K[1]*p[:,1]/p[:,2]+K[3]+.5).astype(int)
        if u.min()<3 or v.min()<3 or u.max()>W-4 or v.max()>H-4: continue
        zs=ZS[i][v,u];vi=~((zs>0)&(zs<p[:,2]-TOL))
        if vi.mean()<.7: continue
        co.append((np.linalg.norm((ab[i][v[vi],u[vi]][:,1:]-mc)/cs,axis=1)<3).mean())
        p=(Q-t[i])@R[i];U=np.c_[K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]];mn=U.min(0);mx=U.max(0);og=np.floor(mn).astype(int);m=np.zeros(tuple((np.ceil(mx)-og+2).astype(int)[::-1]),np.uint8);cv2.fillPoly(m,[np.round(U-og).astype(np.int32)],1);aa=(og[0],og[1],m,int(m.sum()));b=0
        for k in TB[i].query_ball_point((mn+mx)/2,max(4*RS,.3*np.sqrt(aa[3]))): g=PR[BY[i][k]];b=max(b,miou(aa,(g['x'],g['y'],g['m'],g['a']))) if min(aa[3],g['a'])/max(aa[3],g['a'])>b else b
        io.append(b)
    if len(io)<3: return 0,0,len(io)
    io=np.sort(io)[::-1];return io[:max(3,int(.6*len(io)))].mean(),np.median(co),len(io)
def cover(o,mc,cs,st=3): # 仮定ごと・写真ごとの画素（粗い格子）と奥行き
    A=[];mat={}
    for vi_,i in enumerate(UV):
        d=np.linalg.norm((ab[i][...,1:]-mc)/cs,axis=-1);mat[i]=(cv2.blur((d<3).astype(np.float32),(3,3))[::st,::st]>.5)&(cv2.dilate((ZS[i]>0).astype(np.uint8),np.ones((9,9)))[::st,::st]>0)
    for a in range(len(o['X'])):
        r=[];P_=o['P'][a];n_=np.linalg.svd(P_[::9]-P_.mean(0))[2][2]
        for vi_,i in enumerate(UV):
            p=(P_-t[i])@R[i];u=(K[0]*p[:,0]/p[:,2]+K[2]+.5).astype(int);v=(K[1]*p[:,1]/p[:,2]+K[3]+.5).astype(int);d=P_.mean(0)-t[i]
            if abs(d@n_)/np.linalg.norm(d)<.3 or u.min()<3 or v.min()<3 or u.max()>W-4 or v.max()>H-4: continue
            zs=ZS[i][v,u];g=~((zs>0)&(zs<p[:,2]-TOL-.001));k,j=np.unique((v//st)*4096+u//st,return_index=True)
            if g[j].mean()<.3: continue
            k=k[g[j]];z=p[j][g[j],2];r.append((i,k//4096,k%4096,z))
        A.append(r)
    return A,mat
def choose(o,Y,A,mat,add=.35,dup=.9,non=1.,wy=1.,rounds=3):
    shp=next(iter(mat.values())).shape;CN={i:np.zeros(shp,np.int16) for i in mat};n=len(A);on=np.zeros(n,bool)
    def gain(a):
        if len(A[a])<3: return -9
        g=[]
        for i,y,x,z in A[a]: m=mat[i][y,x];c=CN[i][y,x]>0;g.append(((m&~c).sum()-dup*(m&c).sum()-non*(~m).sum())/len(y))
        return np.mean(g)+wy*(Y[a]-.9)
    def put(a,s):
        for i,y,x,z in A[a]: CN[i][y,x]+=s
        on[a]=s>0
    G=np.array([gain(a) for a in range(n)])
    while True: # 後から増えることはないので、上から順に見直す
        a=int(np.argmax(G))
        if G[a]<add: break
        g=gain(a)
        if g<G[a]-1e-9: G[a]=g;continue
        put(a,1);G[a]=-9
    for _ in range(rounds): # 1 つ外して、もっと良い物に替える
        ch=0
        for a in np.nonzero(on)[0]:
            put(a,-1);c0=o['P'][a].mean(0);nb=[b for b in range(n) if not on[b] and np.linalg.norm(o['P'][b].mean(0)-c0)<.012];g=[gain(b) for b in nb];b=nb[int(np.argmax(g))]
            if max(g)>=add: put(b,1);ch+=b!=a
            else: ch+=1
        if not ch: break
    return np.nonzero(on)[0]
