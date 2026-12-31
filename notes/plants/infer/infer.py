# 見えない枝の推測：認識できた枝と葉から「この木の枝の付き方・葉の付き方」を学び、葉があるのに枝の無い所と、どの写真からも見えない所へ、
# 学んだ形の枝を足す。写真で空や机が見えている所には置かない。
#   infer(TR,CLS,Z,R,t,K,YR2,rng,...) → 枝の列（元の枝＋推測。inf=True が推測）
import numpy as np,numba as nb
from scipy.spatial import cKDTree as KT
from scipy.ndimage import gaussian_filter
plen=lambda P:np.linalg.norm(np.diff(P,axis=0),axis=1).sum()
def cum(P): return np.r_[0,np.cumsum(np.linalg.norm(np.diff(P,axis=0),axis=1))]
def at(P,r,s): # 根元から長さ s の点・向き・太さ
    c=cum(P);x=np.array([np.interp(s,c,P[:,k]) for k in range(3)]);h=max(.004,.1*c[-1]);a=np.array([np.interp(max(s-h,0),c,P[:,k]) for k in range(3)]);b=np.array([np.interp(min(s+h,c[-1]),c,P[:,k]) for k in range(3)]);return x,(b-a)/(np.linalg.norm(b-a)+1e-9),np.interp(s,c,r)
def resamp(P,st): c=cum(P);n=max(2,int(c[-1]/st+.5)+1);x=np.linspace(0,c[-1],n);return np.stack([np.interp(x,c,P[:,k]) for k in range(3)],1)
@nb.njit(parallel=True,fastmath=True)
def look3(X,CLS,Z,R,t,K,mg): # 点ごとに：空・机が透けて見える写真の割合、何かに隠れる写真の割合
    N,h,w=Z.shape;F=np.zeros(len(X),np.float32);HD=np.zeros(len(X),np.float32);BK=np.zeros(len(X),np.float32)
    for p in nb.prange(len(X)):
        n=0;f=0;g=0;b_=0
        for i in range(N):
            a=X[p,0]-t[i,0];b=X[p,1]-t[i,1];c=X[p,2]-t[i,2];z=R[i,0,2]*a+R[i,1,2]*b+R[i,2,2]*c
            if z<.05: continue
            u=int(np.floor(K[0]*(R[i,0,0]*a+R[i,1,0]*b+R[i,2,0]*c)/z+K[2]+.5));v=int(np.floor(K[1]*(R[i,0,1]*a+R[i,1,1]*b+R[i,2,1]*c)/z+K[3]+.5))
            if u<0 or v<0 or u>=w or v>=h: continue
            n+=1;zs=Z[i,v,u]
            if CLS[i,v,u]==1 and abs(zs-z)<1.5*mg: b_+=1
            if CLS[i,v,u]==2 or zs>z+mg: f+=1
            elif 0<zs<z-mg: g+=1
        F[p]=f/max(n,1);HD[p]=g/max(n,1);BK[p]=b_
    return F,HD,BK
look=lambda *a:look3(*a)[:2]
def leafpts(CLS,Z,R,t,K,YR2,vx=.002): # 葉の画素を立体に戻し、2 枚以上で見える升だけ
    L=[]
    for i in range(len(Z)):
        v,u=np.nonzero((CLS[i]==0)&(Z[i]>0));z=Z[i][v,u];p=np.c_[(u-K[2])/K[0]*z,(v-K[3])/K[1]*z,z]@R[i].T+t[i];p=p[p[:,1]>YR2+.004];L.append(np.unique(np.floor(p/vx).astype(int),axis=0))
    q,c=np.unique(np.concatenate(L),axis=0,return_counts=True);return (q[c>=2]+.5)*vx
def rest(TR,CLS,R,t,K,mg=1.3): # 認識できた枝で説明のつく「枝の色」を消した写し（残り＝まだ枝になっていない切れ端）
    import cv2;C=np.where(CLS==3,1,CLS).astype(np.uint8)
    for i in range(len(C)):
        m=np.zeros(C[i].shape,np.uint8)
        for b in TR:
            P=resamp(b['P'],.002);p=(P-t[i])@R[i];r=np.interp(np.linspace(0,1,len(P)),np.linspace(0,1,len(b['r'])),b['r']);g=p[:,2]>.05
            for q,e in zip(p[g],r[g]): cv2.circle(m,(int(K[0]*q[0]/q[2]+K[2]+.5),int(K[1]*q[1]/q[2]+K[3]+.5)),int(mg*K[0]*e/q[2]+2),1,-1)
        C[i][(m>0)&(C[i]==1)]=0
    return C
def orders(TR):
    for b in TR: b['od']=0 if b['pa']<0 else TR[b['pa']]['od']+1
def learn(TR,LP): # 見えている枝から学ぶ
    M={};orders(TR)
    for b in TR: b['tr']=b['g']/(2e6*np.median(b['r'])*plen(b['P'])) if 'g' in b else 1.   # 確かさ：覆えた枝の色の面積／枝の面積
    for o in sorted({b['od'] for b in TR} -{0}):
        ex=[]
        for k,b in enumerate(TR):
            if b['od']!=o or plen(b['P'])<.008: continue
            q=TR[b['pa']];c=cum(q['P']);kt=KT(resamp(q['P'],.0005));s=min(kt.query(b['P'][0])[1]*.0005,c[-1]);x,d,r=at(q['P'],q['r'],s);P=resamp(b['P'],.002);v=P[-1]-P[0];th=np.arctan2(v[2],v[0])-np.arctan2(d[2],d[0]);th=(th+np.pi)%(2*np.pi)-np.pi
            ex.append(dict(tr=b['tr'],P=P-P[0],L=plen(P),f=s/c[-1],s=s,Lp=c[-1],th=th,rr=np.median(b['r'])/r,rl=np.median(b['r'])/plen(P),tp=np.clip(b['r'][-1]/b['r'][0],.2,1),pa=b['pa'],el=v[1]/(np.linalg.norm(v)+1e-9)))
        if len(ex)<2: continue
        ex.sort(key=lambda e:-e['tr']);ex=[e for i,e in enumerate(ex) if i<2 or e['tr']>=.05]   # 手本は確かな枝だけ
        f=np.array([e['f'] for e in ex]);l=np.log([e['L']/e['Lp'] for e in ex]);A=np.c_[np.ones(len(f)),f-.6];w=np.linalg.solve(A.T@A+np.diag([0,1.]),A.T@l);sg=max(np.std(l-A@w),.12)
        # 子と子の間隔：同じ親で続く 2 本（取りこぼしがあるので短い方の 4 割の所を使う）
        g=[]
        for p in {e['pa'] for e in ex}: s=np.sort([e['s'] for e in ex if e['pa']==p]);g+=list(np.diff(s))
        M[o]=dict(ex=ex,w=w,sg=sg,f0=max(0,np.percentile(f,5)-.05),gap=np.percentile(g,40) if len(g)>3 else .008,rr=np.median([e['rr'] for e in ex]),rl=np.median([e['rl'] for e in ex]))
    # 葉は枝からどれだけ離れるか：いちばん先の段の枝のまわりで、葉の濃さが山の 35 % に落ちる距離
    o=max(M) if M else 1;h=[];r=np.arange(0,.025,.001)
    for b in TR:
        if b['od']<1 or b['od']<o-(len([1 for x in TR if x['od']==o and x['tr']>=.05])<3) or b['tr']<.05: continue
        d,_=KT(resamp(b['P'],.001)).query(LP);n=np.histogram(d,r)[0];Lb=plen(b['P']);h.append(n/(np.pi*(r[1:]**2-r[:-1]**2)*Lb+4/3*np.pi*(r[1:]**3-r[:-1]**3)))
    h=np.mean(h,0) if len(h) else np.ones(len(r)-1);h=np.convolve(h,[.25,.5,.25],'same');k=int(np.argmax(h[1:12]))+1;j=k
    while j<len(h)-1 and h[j]>.35*h[k]: j+=1
    M['rho']=float(np.clip(r[j],.045*np.ptp(LP[:,1]),.07*np.ptp(LP[:,1])));return M
class Sc: # 点数のための場
    def __init__(s,LP,rho,see): s.L=LP;s.w=np.ones(len(LP));s.rho=rho;s.kt=KT(LP);s.see=see;s.lo=LP.min(0)-.03;s.n=np.ceil((LP.max(0)+.03-s.lo)/.002).astype(int);s.blur()
    def blur(s): g=np.zeros(s.n,np.float32);np.add.at(g,tuple(((s.L-s.lo)/.002).astype(int).T),s.w);s.G=gaussian_filter(g,s.rho/.002*.7)
    def rough(s,Q): i=((Q-s.lo)/.002).astype(int);ok=((i>=0)&(i<s.n)).all(-1);i=np.clip(i,0,s.n-1);return np.where(ok,s.G[i[...,0],i[...,1],i[...,2]],0)
    def near(s,P,rho=None): rho=rho or s.rho;j=np.unique(np.concatenate(s.kt.query_ball_point(P,2*rho)).astype(int));d=KT(P).query(s.L[j])[0] if len(j) else np.zeros(0);return j,np.exp(-np.log(2)*(d/rho)**4)
    def gain(s,P,rho=None): j,k=s.near(P,rho);return (s.w[j]*k).sum()
    def eat(s,P,rho=None): j,k=s.near(P,rho);s.w[j]*=1-k
def infer(TR,CLS,Z,R,t,K,YR2,rng,mg=.004,tau=.35,tau1=.4,use_photo=True,use_leaf=True,NC=3000,deep=1,verbose=print,fixn=None,tau0=1.1,WB=.8,DUP=.004):
    TR=[dict(P=np.array(b['P'],float),r=np.array(b['r'],float),pa=int(b['pa']),inf=False,**({'g':b['g']} if 'g' in b else {})) for b in TR];LP=leafpts(CLS,Z,R,t,K,YR2);M=learn(TR,LP);rho=M['rho'];os_=sorted(k for k in M if k!='rho')
    see=lambda X:look(np.asarray(X,float),CLS,Z,R,t,K,mg)
    f0=max(.04,float(np.percentile([see(resamp(b['P'],.002))[0].mean() for b in TR if b['pa']>=0],60)));verbose('空に出る割合の許し %.2f'%f0)   # 認識できた枝でも、位置のずれで少しは空に出る
    for j in range(deep): # もう一段先は、いちばん先の段の形を縮めて使う（枝は同じ付き方をくり返すという仮定）
        o=os_[-1]
        M[o+1]=dict(M[o]);os_.append(o+1)
    S=Sc(LP,rho,see);[S.eat(resamp(b['P'],.002)) for b in TR if b['od']>=1];orders(TR)
    # 枝 1 本が受け持つ葉の量（見えている同じ段の枝の中央値）を物差しにする
    T0=Sc(LP,rho,see);ro=lambda o:rho*(2. if o==1 else 1.)
    for o in os_: g=[T0.gain(resamp(b['P'],.002)[1:],ro(o)) for b in TR if b['od']==o and b['tr']>=.05];M[o]['g']=np.median(g) if len(g)>1 else M[o-1]['g']*np.exp(M[o]['w'][0])
    verbose('葉の升 %d、葉の届く距離 %.0f mm、段 %s、1 本の葉の量 %s、枝の無い葉 %.0f%%'%(len(LP),1e3*rho,[(o,len(M[o]['ex'])) for o in os_],[int(M[o]['g']) for o in os_],100*S.w.mean()))
    CR=rest(TR,CLS,R,t,K)
    for b in TR:
        if b['pa']>=0: b['s']=KT(resamp(TR[b['pa']]['P'],.0005)).query(b['P'][0])[1]*.0005
    for iq,o in enumerate(([1,2,1,2])+[o for o in os_ if o>2] if fixn is None and 2 in os_ else os_):
        m=M[o];rho_=ro(o);add=0;LIM=fixn[o] if fixn is not None else 400
        for rd in range(400):
            if add>=LIM: break
            par=[k for k,b in enumerate(TR) if b['od']==o-1 and plen(b['P'])>.012]
            if not par: break
            pl=np.array([plen(TR[k]['P']) for k in par]);C=[];Q=[]
            for c in range(NC if rd==0 or rd%6==0 else 500):
                k=par[rng.choice(len(par),p=pl/pl.sum())];b=TR[k];L=plen(b['P']);e=m['ex'][rng.integers(len(m['ex']))];f=rng.uniform(m['f0'],1);s=f*L
                x,d,r=at(b['P'],b['r'],s);ln=np.exp(m['w'][0]+m['w'][1]*(f-.6)+rng.normal()*m['sg'])*L;P=e['P']*(ln/e['L']);sd=-1 if rng.random()<.5 else 1
                th=np.arctan2(d[2],d[0])+sd*e['th']+rng.normal(0,.25) if o>1 else rng.uniform(-np.pi,np.pi);a0=np.arctan2(P[-1,2],P[-1,0])
                if sd<0 and o>1: P=P*[1,1,-1];a0=-a0
                q=th-a0;c_,s_=np.cos(q),np.sin(q);P=np.c_[c_*P[:,0]-s_*P[:,2],P[:,1],s_*P[:,0]+c_*P[:,2]]
                # 上下の傾きを少し変える
                P[:,1]+=np.hypot(P[:,0],P[:,2])*rng.normal(0,.12);P=x+P;C.append(dict(P=P,s=s,k=k,r=np.linspace(1,e['tp'],len(P))/(.5+.5*e['tp'])*min(np.sqrt(m['rr']*r*m['rl']*plen(P)),.8*r),L=plen(P)));Q.append(resamp(P,max(plen(P)/7.01,1e-4))[:8])
            def quick(PL): # 早い点数：葉の濃さの平均×長さ、空に出る罰
                Q=np.stack([np.stack([np.interp(np.linspace(0,1,8),cum(p)/plen(p),p[:,k]) for k in range(3)],1) for p in PL]);F,HD,BK=look3(Q.reshape(-1,3),CR,Z,R,t,K,mg);F=F.reshape(-1,8);ln=np.array([plen(p) for p in PL])
                return np.maximum(F-f0,0).mean(1)/.10,HD.reshape(-1,8).mean(1),S.rough(Q).mean(1)*ln,np.minimum(BK.reshape(-1,8)[:,1:]/3,1).mean(1)
            if use_photo: bad,hid,g,bk=quick([c['P'] for c in C])
            else: bad=np.zeros(len(C));hid=bad;g=bad
            # 兄弟との間隔：近すぎる物は損
            cr=np.zeros(len(C))
            for i,c in enumerate(C):
                for y in TR:
                    if y['pa']==c['k'] and 's' in y:
                        if abs(y['s']-c['s'])<.6*m['gap'] and (o==1 or (y['P'][-1]-y['P'][0])@(c['P'][-1]-c['P'][0])>.5*plen(y['P'])*c['L']): cr[i]+=1
            if not use_leaf: ok=np.nonzero(cr==0)[0];best=(1.,C[ok[0]]) if len(ok) else (-9,None)
            else:
                kT=KT(np.concatenate([resamp(b['P'],.0015) for b in TR]));best=(-9,None);gs=np.percentile(g,99)+1e-9
                for i in np.argsort(-(g/gs+WB*bk-.7*np.minimum(bad,3)-9*(cr>0)))[:10]:
                    if cr[i]>0: continue
                    c=C[i];P=c['P'];q0=-9;x=P[0].copy();L=c['L']
                    for it in range(4): # 学んだ形を少しずつ曲げて、葉と写真に合わせる
                        T=.5**it;PL=[P]
                        for _ in range(60):
                            u=(cum(P)/plen(P))[:,None];p=P-x;a=rng.normal(0,.35)*T;ca,sa=np.cos(a),np.sin(a);p=np.c_[ca*p[:,0]-sa*p[:,2],p[:,1],sa*p[:,0]+ca*p[:,2]]*np.exp(rng.normal(0,.15)*T);p=p+u*rng.normal(0,.14,3)*T*L+np.sin(np.pi*u)*rng.normal(0,.08,3)*T*L;PL.append(x+p)
                        ln=np.array([plen(p) for p in PL]);b_,h_,g_,k_=quick(PL);e=g_/gs+WB*k_-.7*b_-.3*(np.log(ln/L)/m['sg'])**2*.5;j=int(np.argmax(e));P=PL[j];bb,hh,kk=b_[j],h_[j],k_[j]
                    q=resamp(P,.002);q=q[len(q)//4+1:]   # ほかの枝と重なって走る物は置かない
                    if len(q) and (kT.query(q)[0]<DUP).mean()>.35: continue
                    v=S.gain(resamp(P,.002),rho_)/m['g']+.15*hh-.6*bb+WB*kk
                    if bb<1 and v>best[0]: best=(v,{**c,'P':P,'L':plen(P)})
            if best[1] is None or best[0]<((tau0 if iq==0 else tau1) if o==1 else tau) and fixn is None:
                if rd%6==0: break
                continue
            c=best[1];TR.append(dict(P=c['P'],r=np.maximum(c['r'],.0003),pa=c['k'],inf=True,s=c['s'],od=o,v=best[0]));add+=1;S.eat(resamp(c['P'],.002)) if o>1 else S.eat(resamp(c['P'],.002),rho)
            if use_leaf: S.blur();CR=rest(TR[-1:],CR,R,t,K,1.6)
        verbose('段 %d：推測で %d 本、枝の無い葉の残り %.0f%%'%(o,add,100*S.w.mean()))
        if S.w.mean()<.04: break
    ds=[plen(b['P']) for b in TR]
    for k in range(len(TR)-1,-1,-1): # 先にある枝の長さの合計（子は必ず親より後ろにあるとは限らないので、たどって足す）
        p=TR[k]['pa'];L=plen(TR[k]['P'])
        while p>=0: ds[p]+=L;p=TR[p]['pa']
    for k in sorted(range(len(TR)),key=lambda k:TR[k]['od']):
        b=TR[k]
        if b['inf']: q=TR[b['pa']];c=1.6*np.max(q['r'])*np.sqrt(ds[k]/ds[b['pa']])/b['r'][0];b['r']=np.maximum(b['r']*min(1,c),.0003)
    return TR,M,S
