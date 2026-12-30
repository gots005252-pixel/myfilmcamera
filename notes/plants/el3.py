# 3) くり返し要素を見つけ（種類は教えない）、平均の形と変化の型を学び、それで全候補を選び直す
s=open('el1.py').read();exec(s[:s.index("if __name__")]);PR,M_,UV=pickle.load(open('/tmp/el2.pkl','rb'));sup=np.array([len(m) for m in M_]);NB_=10
def frame(X,n):
    c=X.mean(0);d=np.linalg.svd(X-c)[2];n=n/np.linalg.norm(n);a=d[0]-n*(d[0]@n);a/=np.linalg.norm(a);b=np.cross(n,a);p=np.c_[(X-c)@a,(X-c)@b];lo_,hi=p.min(0),p.max(0);return c+a*(lo_[0]+hi[0])/2+b*(lo_[1]+hi[1])/2,a,b
def desc(X,n): # 輪郭（長さで割った左右の幅）
    o,a,b=frame(X,n);p=np.c_[(X-o)@a,(X-o)@b];L=np.ptp(p[:,0]);q=np.r_[p,p[:1]];e=np.concatenate([q[k]+(q[k+1]-q[k])*np.linspace(0,1,8,endpoint=False)[:,None] for k in range(len(p))]);u=(np.arange(NB_)+.5)/NB_*L-L/2;up=np.zeros(NB_);dn=np.zeros(NB_)
    for k,x in enumerate(u): m=np.abs(e[:,0]-x)<L/NB_*.6;v=e[m,1];up[k],dn[k]=(v.max(),v.min()) if m.any() else (0,0)
    return np.r_[np.log(L*1e3),3*up/L,-3*dn/L],o,a,b
FL=[np.r_[0,1+np.arange(2*NB_)],np.r_[0,NB_-np.arange(NB_),2*NB_-np.arange(NB_)],np.r_[0,1+NB_+np.arange(NB_),1+np.arange(NB_)],np.r_[0,2*NB_-np.arange(NB_),NB_-np.arange(NB_)]]
ab={i:None for i in UV}
for k,p in enumerate(PR):
    i=p['v']
    if ab[i] is None: ab[i]=feat(lab_(i))
    p['d'],p['o'],p['ax'],p['bx']=desc(p['X'],p['n']);m=p['m'].astype(bool);p['c']=np.median(ab[i][p['y']:p['y']+m.shape[0],p['x']:p['x']+m.shape[1]][m],0)[1:]
De=np.array([p['d'] for p in PR]);Co=np.array([p['c'] for p in PR]);Ce=np.array([p['o'] for p in PR])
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
q_=np.array([p['q'] for p in PR]);tk=np.array([p['k'] for p in PR])
def show(nm,kp): ok=[k for k in kp if q_[k]>.6];print('%s：%d 個、正しい %d（%.0f%%）、別々の 葉 %d/63 花びら %d/90'%(nm,len(kp),len(ok),100*len(ok)/max(1,len(kp)),len({tk[k] for k in ok if KI[tk[k]]=='葉'}),len({tk[k] for k in ok if KI[tk[k]]=='花びら'})),flush=True)
sd=nms(np.nonzero(sup>=4)[0],sup[sup>=4].astype(float));show('種（形は見ない、支え 4 枚以上）',sd)
def dist(A,b): # 4 通りの向きのうち近い方
    e=np.stack([np.linalg.norm((A[:,f]-b)*np.r_[2.,np.full(2*NB_,1/np.sqrt(NB_)*1.5)],axis=1) for f in FL],1);return e.min(1),e.argmin(1)
left=sd.copy();CLS=[]
for r in range(5):
    if len(left)<6: break
    dc=lambda k:np.linalg.norm(Co[left]-Co[k],axis=1)
    n_=[((dist(De[left],De[k])[0]<.6)&(dc(k)<9)).sum() for k in left];k=left[np.argmax(n_)]
    if max(n_)<6: break
    mu=De[k];mc=Co[k];th=.6
    for _ in range(6): e,f=dist(De[left],mu);m=(e<th)&(np.linalg.norm(Co[left]-mc,axis=1)<9);A=np.stack([De[j][FL[g]] for j,g in zip(left[m],f[m])]);mu=A.mean(0);mc=np.median(Co[left[m]],0);th=.75
    U,Sg,Vh=np.linalg.svd(A-mu,full_matrices=False);kk_=min(4,len(A)-2);sv=Sg[:kk_]/np.sqrt(len(A));rs=np.sqrt(max(((A-mu-(A-mu)@Vh[:kk_].T@Vh[:kk_])**2).mean(),1e-4));CLS.append(dict(mu=mu,B=Vh[:kk_],sv=np.maximum(sv,.05),rs=rs,mc=mc,n=len(A),cs=np.maximum(Co[left[m]].std(0),2.)))
    from collections import Counter
    print('要素 %d：くり返し %d 個、平均の長さ %.1f mm・幅 %.1f mm、長さのばらつき ±%.0f%%、中身（正解）'%(r+1,len(A),np.exp(mu[0]),np.exp(mu[0])*(mu[1:1+NB_]+mu[1+NB_:]).max()/3,100*A[:,0].std()),dict(Counter([KI[tk[j]] if q_[j]>.6 else '切れ端など' for j in left[m]])),flush=True);left=left[~m]
def fit(k,c): # 平均＋変化の型での当てはまり（小さいほど良い）
    b=(1e9,None)
    for f in FL: x=De[k][f]-c['mu'];a=c['B']@x;r=x-a@c['B'];e=(a**2/c['sv']**2).sum()/len(a)+(r**2).mean()/c['rs']**2+(((Co[k]-c['mc'])/c['cs'])**2).mean()*.5;b=min(b,(e,f),key=lambda z:z[0])
    return b[0]
E_=np.array([[fit(k,c) for c in CLS] for k in range(len(PR))]);el=E_.argmin(1);eb=E_.min(1)
for ms,me in((4,3.),(2,2.5),(2,4.),(1,2.),(1,3.)):
    i_=np.nonzero((sup>=ms)&(eb<me))[0];sc=np.minimum(sup[i_],8)/8+np.exp(-eb[i_]/3);show('学んだ形で選ぶ：支え %d 枚以上・形の外れ %.1f 以内'%(ms,me),nms(i_,sc))
i_=np.nonzero(sup>=2)[0];show('（比べる）形を見ない、支え 2 枚以上',nms(i_,sup[i_].astype(float)))
pickle.dump((PR,M_,UV,CLS,E_,sup),open('/tmp/el3.pkl','wb'))
