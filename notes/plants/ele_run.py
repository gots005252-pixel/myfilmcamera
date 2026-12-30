exec(open('sheet.py').read())
ab=np.stack([feat(LB[i]) for i in UV])
def stage1():
    global ce;ce=centers(5);PR,M_=allprops()
    for p in PR:
        m=p['m'].astype(bool);p['d'],p['o'],p['ax'],p['bx']=desc(p['X'],p['n']);p['c']=np.median(ab[p['v']][p['y']:p['y']+m.shape[0],p['x']:p['x']+m.shape[1]][m],0)[1:]
    return PR,np.array([len(m) for m in M_])
pf='/tmp/pr_%s.pkl'%TAG
if os.path.exists(pf) and '--new' not in sys.argv: PR,sup=pickle.load(open(pf,'rb'))
else: PR,sup=stage1();pickle.dump((PR,sup),open(pf,'wb'))
De=np.array([p['d'] for p in PR]);Co=np.array([p['c'] for p in PR]);Ce=np.array([p['o'] for p in PR]);BY={i:[k for k,p in enumerate(PR) if p['v']==i] for i in UV};TB={i:KT(np.array([[PR[k]['x']+PR[k]['m'].shape[1]/2,PR[k]['y']+PR[k]['m'].shape[0]/2] for k in BY[i]])) for i in UV};ZV,Rv,tv=ZS,R,t
print('切り分け %d、%.0f s'%(len(PR),time.time()-t0),flush=True)
def discover():
    ms=4
    while (sup>=ms).sum()<60 and ms>2: ms-=1
    g=(sup>=ms);left=nms(np.nonzero(g)[0],sup[g].astype(float));CL_=[]
    for r in range(8):
        if len(left)<6: break
        wh=lambda k:(dist(De[left],De[k])[0]<.6)&(np.linalg.norm(Co[left]-Co[k],axis=1)<9);n_=[wh(k).sum() for k in left];k=left[int(np.argmax(n_))]
        if max(n_)<6: break
        mu=De[k];mc=Co[k];th=.6
        for _ in range(6):
            e,f=dist(De[left],mu);m=(e<th)&(np.linalg.norm(Co[left]-mc,axis=1)<9)
            if m.sum()<4: break
            A=np.stack([De[j][FL[g]] for j,g in zip(left[m],f[m])]);mu=A.mean(0);mc=np.median(Co[left[m]],0);th=.75
        if m.sum()<4: break
        U,Sg,Vh=np.linalg.svd(A-mu,full_matrices=False);kk=min(4,len(A)-2);wd=(mu[1:1+NB_]+mu[1+NB_:]).max()/3;CL_.append(dict(mu=mu,B=Vh[:kk],sv=np.maximum(Sg[:kk]/np.sqrt(len(A)),.05),rs=np.sqrt(max(((A-mu-(A-mu)@Vh[:kk].T@Vh[:kk])**2).mean(),1e-4)),mc=mc,n=len(A),cs=np.maximum(Co[left[m]].std(0),2.),wd=wd));print('  要素 %d：%d 個、長さ %.1f 幅 %.1f mm 色 %s'%(len(CL_),len(A),np.exp(mu[0]),np.exp(mu[0])*wd,mc.round(0)),flush=True);left=left[~m]
    return CL_
def fitset(st,c,it): # 置いて合わせ、間引き、点を付ける
    X,Rr,oo=st;mu,B,sv=c['mu'],c['B0'],c['sv'];X,S,nv=fitall(X,mu,B,sv,Rr,oo,GR,ZV,Rv,tv,k4,it);k=dedupe(X,Rr,oo,S);k=k[S[k]>.25][:1500];return X[k],Rr[k],oo[k],S[k]
def grade_(o,c):
    P_=[patch(o['X'][a],o['mu'],o['B'],o['R0'][a],o['o0'][a]) for a in range(len(o['X']))];g=np.array([len(p)>12 for p in P_]);
    for k in('X','R0','o0','S'): o[k]=o[k][g]
    o['P']=[p for p,q in zip(P_,g) if q];cs=np.maximum(c['cs'],3.);F=np.array([extra(o,a,c['mc'],cs) for a in range(len(o['X']))]);o['F']=F;o['Y']=np.where(F[:,1]>.5,F[:,0]+.5*o['S'],-1);k=o['Y']>.55
    for q in('X','R0','o0','S','F','Y'): o[q]=o[q][k]
    o['P']=[p for p,q in zip(o['P'],k) if q];return o
def join(a,b): 
    if a is None: return b
    r=dict(a)
    for q in('X','R0','o0','S','F','Y'): r[q]=np.concatenate([a[q],b[q]])
    r['P']=a['P']+b['P'];return r
def world(o,a): A,oc=pose(o['X'][a],o['R0'][a],o['o0'][a]);return A,oc
def copies(o,on,c,seed): # 並び：隣どうしの位置関係を、選んだ全部へ写す＋同じ所の向き違い
    W_=[world(o,a) for a in on];P_=np.array([w[1] for w in W_]);kt=KT(P_);X=[];Rr=[];oo=[];rg=np.random.default_rng(seed);L=np.exp(c['mu'][0])*1e-3
    for a,(A,p) in enumerate(W_):
        nb=[b for b in kt.query_ball_point(p,1.6*L) if b!=a]
        for b in nb: # b から見た a の関係を a に（列を延ばす）、鏡も
            Bm,pb=W_[b];rel=Bm.T@(p-pb);dR=Bm.T@A
            for M in(1,-1): X.append(o['X'][on[a]]*np.r_[np.zeros(6),np.ones(7)]);Rr.append(A@dR if M>0 else A@dR.T);oo.append(p+(A@rel if M>0 else p-pb))
    # 残り：葉の色なのに覆われていない所
    return np.array(X).reshape(-1,13),np.array(Rr).reshape(-1,3,3),np.array(oo).reshape(-1,3)
def leftover(o,on,A,mat,c,seed,st=3,mx=1200):
    rg=np.random.default_rng(seed);X=[];Rr=[];oo=[];W_=[world(o,a) for a in on];kt=KT(np.array([w[1] for w in W_]))
    pts=[]
    for i in UV:
        m=mat[i].copy()
        for a in on:
            for j,y,x,z in A[a]:
                if j==i: m[y,x]=False
        m=cv2.erode(m.astype(np.uint8),np.ones((3,3)));y,x=np.nonzero(m);
        if len(y)==0: continue
        k=rg.choice(len(y),min(len(y),150),False);uv=np.c_[x[k]*st,y[k]*st];z=ZS[i][uv[:,1],uv[:,0]];g=z>0;pts.append(lift(i,uv[g],z[g]))
    if not pts: return np.zeros((0,13)),np.zeros((0,3,3)),np.zeros((0,3))
    pts=np.concatenate(pts);pts=pts[np.unique(np.round(pts/.0025).astype(int),axis=0,return_index=True)[1]];pts=pts[rg.permutation(len(pts))[:mx//4]]
    for p in pts:
        for j in kt.query(p,min(4,len(on)))[1].reshape(-1): a=rg.uniform(-.5,.5);X.append(o['X'][on[j]]*np.r_[np.zeros(6),np.ones(7)]);Rr.append(W_[j][0]@np.array([[np.cos(a),-np.sin(a),0],[np.sin(a),np.cos(a),0],[0,0,1.]]));oo.append(p)
    return np.array(X),np.array(Rr),np.array(oo)
def runclass(ci,c,cname,st0=None,rounds=4,add=.3,verbose=True):
    B=np.ascontiguousarray(c['B']).copy();B[:,0]=0;c['B0']=B;st=st0 if st0 is not None else starts(ci,c,8.);o=None
    for rd in range(rounds):
        if len(st[0])==0: break
        X,Rr,oo,S=fitset(st,c,400);n=grade_(dict(X=X,R0=Rr,o0=oo,S=S,mu=c['mu'],B=B),c);o=join(o,n)
        k=dedupe(o['X'],o['R0'],o['o0'],o['Y'],.0012,.97)
        for q in('X','R0','o0','S','F','Y'): o[q]=o[q][k]
        o['P']=[o['P'][a] for a in k];A,mat=cover(o,c['mc'],np.maximum(c['cs'],3.));on=choose(o,o['Y'],A,mat,add,.9,1.,2.)
        if verbose: J=[judge(o['P'][a]) for a in on];al={j[0] for j in map(judge,o['P']) if j[1]};rep_('%d 回目（候補 %d、その中に正しい %s %d）'%(rd+1,len(o['X']),cname,len(al)),J,cname);print('    %.0f s'%(time.time()-t0),flush=True)
        if len(on)<4: break
        a_=copies(o,on,c,rd);b_=leftover(o,on,A,mat,c,rd);st=tuple(np.concatenate([u,v]) for u,v in zip(a_,b_))
    o['on']=on;return o,A,mat
if __name__=='__main__':
    CLS=discover();SH=[(k,c) for k,c in enumerate(CLS) if c['wd']>.25];E_=np.array([[fit(k,c) for c in CLS] for k in range(len(PR))]);RES={}
    k,c=max(SH,key=lambda a:a[1]['n']);print('いちばん多い板の要素',k+1);RES['葉']=(runclass(k,c,'葉'),c)
    pickle.dump((CLS,E_,{q:(r[0][0],r[1]) for q,r in RES.items()}),open('/tmp/run_%s.pkl'%TAG,'wb'))
