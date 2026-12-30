# 4) 平均の形を 1 つずつ置き、何枚もの写真の輪郭に合うまで動かし・変形し、合う物だけ残す
s=open('el3.py').read();exec(s[:s.index("left=sd.copy()")].replace("show('種","0 and show('種"));PR_,M_,UV,CLS,E_,sup=pickle.load(open('/tmp/el3.pkl','rb'))
UV=np.array(UV);GR=np.zeros((len(UV),H,W,6),np.float32)
for a,i in enumerate(UV):
    d=cv2.GaussianBlur(lab_(i),(0,0),.8)
    for b in range(3):
        for c in(0,1): GR[a,...,b*2+c]=cv2.Sobel(d[...,b],cv2.CV_32F,1-c,c,ksize=3)/8/(d[...,0]+6)
# 輪郭の 40 点を (u, 側, 係数) で表す
UU=np.linspace(-.5,.5,NB_+1);UU=(UU[1:]+UU[:-1])/2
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
            if not(U[k,0]>3 and U[k,1]>3 and U[k,0]<W-4 and U[k,1]<H-4): ok=False;break
        if not ok: continue
        for k in range(n):
            a=int(U[k,0]+.5);b=int(U[k,1]+.5);zs=ZV[i,b,a]
            if zs>0 and zs<U[k,2]-.005: continue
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
def fitall(X0,mu,B,sv,R0,o0,GR,ZV,Rv,tv,K,it):
    n=len(X0);S=np.empty(n);NV=np.zeros(n,np.int64);X=X0.copy()
    for p in nb_.prange(n):
        np.random.seed(p);sg=np.array([.18,.18,.18,.0015,.0015,.002,.12,1,1,1,1,.05,.05]);b,v=score(X[p],mu,B,sv,R0[p],o0[p],GR,ZV,Rv,tv,K,0)
        for q in range(it):
            f=1.*(.12**(q/it));y=X[p].copy()
            for c in range(13):
                if np.random.random()<.4: y[c]+=np.random.normal()*f*(sg[c] if c<7 or c>10 else (sv[c-7] if c-7<len(sv) else 0.))
            s,w=score(y,mu,B,sv,R0[p],o0[p],GR,ZV,Rv,tv,K,0)
            if s>b: b=s;v=w;X[p]=y
        S[p]=b;NV[p]=v
    return X,S,NV
ZV=ZS[UV];Rv=R[UV].copy();tv=t[UV].copy()
def patch(x,mu,B,R0,o0,st=.0008): # 面の点
    q,L=build(x,mu,B,o0,o0);A,o=pose(x,R0,o0);c=q*L;g=np.stack(np.meshgrid(np.arange(-L/2,L/2,st),np.arange(c[:,1].min(),c[:,1].max(),st),indexing='ij'),-1).reshape(-1,2);cn=(c*1e4).astype(np.float32);g=g[[cv2.pointPolygonTest(cn,(float(a*1e4),float(b*1e4)),False)>=0 for a,b in g]];h=x[11]*4*g[:,0]**2/L+x[12]*16*g[:,1]**2/L-(x[11]+x[12])*L*.3;return o+np.c_[g,h]@A.T
# 正解の 1 枚ごとの点
TP_=[samp(VT,TF[FI==k],500) for k in range(NI)];TI=np.repeat(np.arange(NI),500);TT_=KT(np.concatenate(TP_))
oth=[samp(TV[k],T[c+'|T'],30000) for k,c in enumerate(cl) if c not in('葉','花びら')];TO=KT(np.concatenate(oth))
def judge(Q): # (対応する正解, 合っているか)
    d,j=TT_.query(Q);k_=TI[j];k_=np.where((d<.0025)&(TO.query(Q)[0]>d-.0003),k_,-1);c=np.bincount(k_+1,minlength=NI+1)[1:];k=c.argmax();pr=c[k]/len(Q);cv=(KT(Q).query(TP_[k])[0]<.0025).mean();return k,pr>.6 and cv>.6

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
def rep_(nm,kp,J,S):
    ok=[a for a in kp if J[a][1]];print('  %s：%d 枚、正しい %d（%.0f%%）、別々の 葉 %d/63 花びら %d/90'%(nm,len(kp),len(ok),100*len(ok)/max(1,len(kp)),len({J[a][0] for a in ok if KI[J[a][0]]=='葉'}),len({J[a][0] for a in ok if KI[J[a][0]]=='花びら'})),flush=True)
if __name__=='__main__':
    OUT=[];CI=[int(x) for x in sys.argv[4].split(',')]
    for ci in CI:
        c=CLS[ci];sv=c['sv'];X,Rr,oo=starts(ci,c,8.);B=np.ascontiguousarray(c['B']).copy();B[:,0]=0;mu=c['mu'].copy();t1=time.time();print('要素 %d：置いてみる数 %d'%(ci+1,len(X)),flush=True)
        for rd in range(3):
            L_=np.exp(mu[0])*1e-3;X,S,nv=fitall(X,mu,B,sv,Rr,oo,GR,ZV,Rv,tv,k4,300 if rd==0 else 500);k=dedupe(X,Rr,oo,S);k=k[S[k]>.2][:700];X,Rr,oo,S=X[k],Rr[k],oo[k],S[k];rg=np.random.default_rng(rd);kd=rg.choice(len(X),min(300,len(X)),False);S9=fitall(decoy(X[kd],L_,rg),mu,B,sv,Rr[kd],oo[kd],GR,ZV,Rv,tv,k4,300)[1]
            PT_=[patch(X[a],mu,B,Rr[a],oo[a]) for a in range(len(X))];g=np.array([len(p)>20 for p in PT_]);X,Rr,oo,S=X[g],Rr[g],oo[g],S[g];PT_=[p for p,q in zip(PT_,g) if q];J=[judge(p) for p in PT_];th=np.quantile(S9,.9);print(' 学び %d 回目：残り %d、おとり 9 割点 %.2f、平均の長さ %.1f mm、候補中の 葉 %d 花びら %d（%.0f s）'%(rd+1,len(X),th,L_*1e3,len({j[0] for j in J if j[1] and KI[j[0]]=='葉'}),len({j[0] for j in J if j[1] and KI[j[0]]=='花びら'}),time.time()-t1),flush=True)
            for tq in(.35,.45,.55,.65): rep_('しきい値 %.2f'%tq,select(PT_,S,tq),J,S)
            # 学び直し：点数の高い物で平均・変化の型を更新
            kp=select(PT_,S,max(th,.55))[:60]
            if len(kp)<8: break
            if rd<2:
                D_=np.array([np.r_[mu[0]+x[6],(mu+x[7:7+len(B)]@B)[1:]] for x in X[kp]]);m2=D_.mean(0);U,Sg,Vh=np.linalg.svd((D_-m2)[:,1:],full_matrices=False);B2=np.c_[np.zeros(len(B)),Vh[:len(B)]];sv2=np.maximum(Sg[:len(B)]/np.sqrt(len(kp)),.05);y=(np.array([(mu+x[7:7+len(B)]@B) for x in X])-m2)@B2.T;X=X.copy();X[:,6]+=mu[0]-m2[0];X[:,7:7+len(B)]=y;mu,B,sv=m2,np.ascontiguousarray(B2),sv2
        OUT.append(dict(ci=ci,X=X,R0=Rr,o0=oo,S=S,J=J,P=PT_,B=B,mu=mu,sv=sv,th=th))
    pickle.dump(OUT,open('/tmp/el4.pkl','wb'))
