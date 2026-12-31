# 枝ぶり：候補の点を根元からつなぎ、「枝の色の画素を過不足なく覆う」枝だけを足して木にする。足したあと枝ごとに曲がりと太さを合わせ直す
exec(open('link.py').read().split("if __name__")[0])
Q2=2;h2,w2=H//Q2,W//Q2;CLS=np.zeros((N,h2,w2),np.uint8)   # 0 葉・不明、1 枝の色、2 何もない（机・空）
for i in range(N):
    x0,x1,y0,y1=BX[i];g=lambda k:BUF[OFF[i,k,0]:OFF[i,k,0]+OFF[i,k,1]*OFF[i,k,2]].reshape(OFF[i,k,1:]);p,tb,lf=g(12),g(13),g(14);c=np.where(lf>128,0,np.where(p>110,1,2)).astype(np.uint8)
    f=np.zeros((H,W),np.uint8);f[y0:y1,x0:x1]=c;f=f[Q2//2::Q2,Q2//2::Q2][:h2,:w2]
    zs=ZS[i][:h2,:w2];yy,xx=np.mgrid[0:h2,0:w2];d=np.stack([(xx*Q2+1-K[2])/K[0],(yy*Q2+1-K[3])/K[1],np.ones(xx.shape)],-1)@R[i].T;Y=t[i][1]+d[...,1]*zs;low=(zs>0)&(Y<YR2+.001)   # 鉢と土の画素は問わない
    f[low|((f==1)&(zs==0)&(cv2.distanceTransform((zs==0).astype(np.uint8),2,3)>6))]=0;CLS[i]=f
CNT=np.zeros((N,h2,w2),np.int16);MK=np.zeros((N,h2,w2),np.int32);ID=[0];LE,LL_,LC=float(os.environ.get('LE','1.')),float(os.environ.get('LL','.02')),float(os.environ.get('LC','.012'))
@nb.njit(parallel=True,fastmath=True)
def cov_(P,r,R,t,K,cls,cnt,mk,id,mode,le,ll,q2): # 円を並べて描く。戻り値＝新しく覆えた枝の面積−余分（mm²、写真 1 枚あたり）
    N,h,w=cls.shape;g=np.zeros(N)
    for i in nb.prange(N):
        for k in range(len(P)):
            a=P[k,0]-t[i,0];b=P[k,1]-t[i,1];c=P[k,2]-t[i,2];z=R[i,0,2]*a+R[i,1,2]*b+R[i,2,2]*c
            if z<.05: continue
            u=(K[0]*(R[i,0,0]*a+R[i,1,0]*b+R[i,2,0]*c)/z+K[2]-1)/q2;v=(K[1]*(R[i,0,1]*a+R[i,1,1]*b+R[i,2,1]*c)/z+K[3]-1)/q2;e=max(K[0]*r[k]/z/q2,.6);ar=(z/K[0]*q2*1e3)**2
            for y in range(max(int(np.ceil(v-e)),0),min(int(v+e),h-1)+1):
                s=np.sqrt(max(e*e-(y-v)**2,0.))
                for x in range(max(int(np.ceil(u-s)),0),min(int(u+s),w-1)+1):
                    if mk[i,y,x]==id: continue
                    mk[i,y,x]=id
                    if mode!=0: cnt[i,y,x]+=mode
                    elif cnt[i,y,x]==0: l=cls[i,y,x];g[i]+=ar if l==1 else (-le*ar if l==2 else -ll*ar)
    return g.sum()/N
def disc(P,r): # 折れ線 → 円の列
    p=[];q=[]
    for k in range(len(P)-1):
        l=np.linalg.norm(P[k+1]-P[k]);n=max(1,int(l/max(.0006,.45*min(r[k],r[k+1]))+.5));f=(np.arange(n)/n)[:,None];p.append(P[k]*(1-f)+P[k+1]*f);q.append(r[k]*(1-f[:,0])+r[k+1]*f[:,0])
    p.append(P[-1:]);q.append(r[-1:]);return np.concatenate(p),np.concatenate(q)
def cov(P,r,mode=0): ID[0]+=1;p,q=disc(P,r);return cov_(p,q,R,t,k4,CLS,CNT,MK,ID[0],mode,LE,LL_,Q2)
plen=lambda P:np.linalg.norm(np.diff(P,axis=0),axis=1).sum()
def smooth_(P,r,st): # 等間隔に取り直す
    s=np.r_[0,np.cumsum(np.linalg.norm(np.diff(P,axis=0),axis=1))];n=max(2,int(s[-1]/st+.5)+1);x=np.linspace(0,s[-1],n);return np.stack([np.interp(x,s,P[:,k]) for k in range(3)],1),np.interp(x,s,r)
rg=np.random.default_rng(int(os.environ.get("SEED","0")))
def trim(b,q): # 親の太さの中を並んで走る部分を切り、出てくる所で親の中心線につなぐ
    p,r=disc(q['P'],q['r']);kt=KT(p);d,j=kt.query(b['P']);lim=1.02*r+np.where(r>.004,.0035,.0008);o=np.nonzero(d>lim[j])[0]
    if len(o)==0 or plen(b['P'][o[0]:])<.005: return False   # 全部が親の中か、ごく短い
    k=o[0];i=np.nonzero(d[:max(2,int(.6*len(d)))]<=lim[j[:max(2,int(.6*len(d)))]])[0]
    if len(i) and i[-1]+1<len(d): k=i[-1]+1
    if k>0: v=b['P'][k]-b['P'][k-1];s=[f for f in np.linspace(0,1,9) if (lambda x:kt.query(x)[0]<=lim[kt.query(x)[1]])(b['P'][k-1]+v*f)];x=b['P'][k-1]+v*(max(s) if s else 0)
    else: x=b['P'][0]
    m=kt.query(x)[1];w=b['P'][min(k+1,len(b['P'])-1)]-b['P'][k];w/=np.linalg.norm(w)+1e-9;c=p[max(0,m-30):m+30];c=c[np.linalg.norm(c-x,axis=1)<2.2*r[m]] if len(c) else c
    a=p[m]
    if len(c): # 枝の向きを延ばした線にいちばん近い、親の中心線の点
        e=x-c;l=np.linalg.norm(e,axis=1)+1e-9;a=c[np.argmax((e@w)/l-.15*l/r[m])]
    b['P']=np.r_[[a],[x] if np.linalg.norm(x-b['P'][k])>.0015 else np.zeros((0,3)),b['P'][k:]];n=len(b['P'])-len(b['r'][k:]);b['r']=np.r_[np.full(n,b['r'][k]),b['r'][k:]];return True
def energy(P,r): # 折れ・太さの急な変化は損。先ほど細い
    if len(P)<3: return 0.
    d=np.diff(P,axis=0);l=np.linalg.norm(d,axis=1)+1e-9;c=(d[1:]*d[:-1]).sum(1)/(l[1:]*l[:-1]);m=.5*(l[1:]+l[:-1])*1e3;rr=np.log(r);return 1e3*r.mean()*(8.*(1-c).sum()+20.*np.maximum(.3-c,0).sum()+2.*np.maximum(rr[1:]-rr[:-1],0).sum()+.5*np.abs(np.diff(rr,2)).sum())
def fitb(P,r,it,fix=None): # 枝 1 本を写真に合わせ直す（自分は除いて測る）
    f=lambda P,r:cov(P,r)-LC*plen(P)*1e3-LAM*energy(P,r);b=f(P,r);n=len(P)
    for q in range(it):
        T=.2**(q/it);P2=P.copy();r2=r.copy();u=rg.random();k=rg.integers(n);w=np.exp(-.5*((np.arange(n)-k)/rg.choice([.4,1.,2.5]))**2)
        if u<.6: P2+=w[:,None]*rg.normal(0,1,3)*T*(.0008+.3*r[k])
        elif u<.9: r2=np.clip(r2*np.exp(w*rg.normal()*.2*T),.0004,.018)
        else:
            if n>3 and rg.random()<.5: P2,r2=P2[:-1],r2[:-1]
            else: P2=np.r_[P2,[2*P2[-1]-P2[-2]+rg.normal(0,.0008,3)]];r2=np.r_[r2,r2[-1]*.9]
        if fix is not None: P2[0]=fix[0][np.argmin(np.linalg.norm(fix[0]-P2[0],axis=1))]
        if fix is not None: r2=np.minimum(r2,np.maximum(CAP*fix[1][np.argmin(np.linalg.norm(fix[0]-P2[0],axis=1))],.0006))   # 子は親より細い
        v=f(P2,r2)
        if v>b: b=v;P=P2;r=r2;n=len(P)
    return P,r,b
LAM=.25;CAP=float(os.environ.get("CAP",".95"))
def grow(rounds=int(os.environ.get('RD','5')),th=float(os.environ.get('TH_','.06')),GM=.018):
    k=thin(X,Dd,rr,np.where(MV>=2,S,0),th);k=k[X[k,1]>YR2-.002];Pn,Dn,rn,sn=X[k],Dd[k],rr[k],S[k];TR=[]   # 木：dict(P,r,pa)
    A=[];B=[];kt=KT(Pn)
    for i in range(len(Pn)):
        d,j=kt.query(Pn[i],20,distance_upper_bound=GM);A+=[min(i,b) for a,b in zip(d,j) if np.isfinite(a) and b!=i];B+=[max(i,b) for a,b in zip(d,j) if np.isfinite(a) and b!=i]
    e=np.unique(np.c_[A,B],axis=0);C,G=edge(e[:,0],e[:,1],Pn,Dn,rn,sn,R,t,k4,B0,BUF,OFF,ZS,FULL);log('点 %d、つなぎ %d'%(len(Pn),len(e)))
    c=np.array([BC[0],BC[2]]);sc=sn*np.minimum(rn/.006,1.5)*np.exp(-((Pn[:,1]-YR2)/.02))*np.exp(-(np.hypot(*(Pn[:,[0,2]]-c).T)/.04)**2);root=int(np.argmax(sc))
    for rd in range(rounds):
        global CAP;CAP=.9 if rd==rounds-1 else 9.   # 子は親より細い（最後の合わせ直しだけ。途中で縛ると細い枝を取りこぼす）
        # 今の木の点を、距離 0 の出発点として足す
        n=len(Pn)
        if TR: TP=np.concatenate([b['P'] for b in TR]);Tr=np.concatenate([b['r'] for b in TR]);Tb=np.concatenate([np.full(len(b['P']),k) for k,b in enumerate(TR)]);dd,jj=KT(TP).query(Pn,6,distance_upper_bound=.03);
        rows=[*e[:,0],*e[:,1]];cols=[*e[:,1],*e[:,0]];val=[*C,*C]
        if TR:
            a_,b_=np.nonzero(np.isfinite(dd));AA=np.repeat(np.arange(n),1)
            Pa=np.r_[Pn,TP];ra=np.r_[rn,Tr];Da=np.r_[Dn,np.concatenate([np.gradient(b['P'],axis=0)/(np.linalg.norm(np.gradient(b['P'],axis=0),axis=1)[:,None]+1e-9) for b in TR])];C2,_=edge(a_.astype(np.int64),(jj[a_,b_]+n).astype(np.int64),Pa,Da,np.r_[rn,np.minimum(Tr,.004)],np.r_[sn,Tr*0+.3],R,t,k4,B0,BUF,OFF,ZS,FULL);io=dd[a_,b_]<ra[jj[a_,b_]+n]*1.1;C2=np.where(io,1e-6,C2);S0=n+len(TP)
            rows+=[S0]*len(TP)+list(jj[a_,b_]+n);cols+=list(range(n,S0))+list(a_);val+=[1e-9]*len(TP)+list(C2);src=S0;nt=S0+1
        else: Pa,ra=Pn,rn;src=root;nt=n
        dist,pre=dijkstra(coo_matrix((val,(rows,cols)),(nt,nt)).tocsr(),indices=src,return_predecessors=True);act=np.zeros(nt,int)-1   # act：その点を含む新しい枝
        def path(a): # 新しい部分（根元側が先頭）
            p=[a]
            while pre[a]>=0 and pre[a]!=src and act[a]<0 and a<n: a=pre[a];p.append(a)
            if not TR and a!=root and act[a]<0 and pre[a]==src: p.append(src)
            return p[::-1]
        def pg(a):
            p=path(a)
            if len(p)<2: return -9,p
            P_=Pa[p];r_=ra[p].copy();r_[0]=min(r_[0],r_[1]*1.3);r_=np.minimum.accumulate(r_*1.15)/1.0 if len(r_)>2 else r_;r_=np.minimum(r_,ra[p]);return cov(P_,r_)-LC*plen(P_)*1e3,p
        cand=[a for a in np.argsort(dist)[:n+1] if a<n and np.isfinite(dist[a]) and a!=root];ub=np.array([pg(a)[0] for a in cand]);cand=np.array(cand);log('回 %d：候補 %d'%(rd,len(cand)));new=[]
        while len(new)<120:
            while True:
                j=int(np.argmax(ub))
                if ub[j]<=GMIN: break
                g_,p=pg(cand[j])
                if g_>=np.partition(ub,-2)[-2]-1e-9 or g_>=ub[j]-1e-9: break
                ub[j]=g_
            if ub[j]<=GMIN: break
            ub[j]=-9;P_,r_=Pa[p],ra[p].copy();r_[0]=min(r_[0],r_[1]*1.3);cov(P_,r_,1);k_=len(TR)+len(new);act[[q for q in p[1:] if q<nt]]=k_;new.append(dict(P=P_,r=r_,p=p,pa=(-1 if p[0]==root and not TR else (act[p[0]] if p[0]<n else Tb[p[0]-n])),g=g_))
            if not TR and p[0]==root: act[root]=max(act[root],0)
        for b in new: cov(b['P'],b['r'],-1)
        # 新しい枝を合わせ直して木へ
        nb0=len(TR);TR+=new
        for b in new: b['P'],b['r']=smooth_(b['P'],b['r'],max(.0035,min(.008,1.2*np.median(b['r']))));
        def drop(k):
            TR.pop(k)
            for x in TR: x['pa']-=x['pa']>k
        for k in range(len(TR)-1,nb0-1,-1):
            if TR[k]['pa']>=0 and not trim(TR[k],TR[TR[k]['pa']]):
                for x in TR:
                    if x['pa']==k: x['pa']=TR[k]['pa']
                drop(k)
        for b in TR[nb0:]: cov(b['P'],b['r'],1)
        for ps_ in range(2):
            for k,b in enumerate(TR):
                cov(b['P'],b['r'],-1);fx=None
                if b['pa']>=0: q=TR[b['pa']];fx=disc(q['P'],q['r']);b['r']=np.minimum(b['r'],max(CAP*fx[1][np.argmin(np.linalg.norm(fx[0]-b['P'][0],axis=1))],.0006))
                b['P'],b['r'],b['g']=fitb(b['P'],b['r'],240,fx);cov(b['P'],b['r'],1)
            # 得が無くなった枝は外す（子は親へ付け替え）
            for k in range(len(TR)-1,0,-1):
                b=TR[k];cov(b['P'],b['r'],-1);ok_=trim(b,TR[b['pa']]) if b['pa']>=0 else True;b['g']=cov(b['P'],b['r'])-LC*plen(b['P'])*1e3
                if (b['g']<GMIN or not ok_) and not any(x['pa']==k for x in TR):
                    drop(k)
                else: cov(b['P'],b['r'],1)
        tot=sum(((CNT>0)&(CLS==v)).sum() for v in(1,));log('枝 %d 本、枝の色の画素のうち覆えた %.0f%%、描いた所のうち空 %.0f%%'%(len(TR),100*tot/(CLS==1).sum(),100*((CNT>0)&(CLS==2)).sum()/max(1,((CNT>0)&(CLS>0)).sum())))
        if SKT: paths_=[b['P'] for b in TR];score(paths_,'回 %d'%rd)
        pickle.dump(TR,open('/tmp/tree_%s.pkl'%TAG,'wb'))
    return TR
GMIN=float(os.environ.get('GMIN','.05'))
if __name__=='__main__':
    sc_=open('score.py').read();exec(sc_[:sc_.index("if SKT:")])
    TR=grow()
    P=None;paths=[]
    r_=[]
    for i in(0,N//2,N*2//3):
        im=I0[i].copy();m=CLS[i];im3=np.zeros_like(I0[i]);im3=cv2.resize(np.stack([(m==2)*90,(m==0)*70,(m==1)*160],-1).astype(np.uint8),(W,H),interpolation=0)
        for b in TR: 
            u,z=proj(b['P'],i);c=[(0,0,255),(0,200,255),(255,200,0),(255,0,255),(255,255,255)][min(4,b.get('od',0) or (0 if b['pa']<0 else 1))]
            for a in(im,im3): cv2.polylines(a,[np.round(u*8).astype(np.int32)],False,c,2,8,3)
        u,_=proj(BC[None],i);x,y=u[0].astype(int);c_=np.s_[max(y-420,0):y+300,max(x-480,0):x+480];r_.append(np.vstack([cv2.resize(a[c_],(760,570)) for a in(im,im3)]))
    cv2.imwrite('o.jpg',np.hstack(r_))
