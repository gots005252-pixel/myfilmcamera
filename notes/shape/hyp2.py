exec(open('/home/claude/shp/sh.py').read())
from real import Rec
rng=np.random.default_rng(0)
def cv(X,Nh,I,W,C,metal,folds=4): # 形の仮説 Nh で光の地図を作り、使っていない写真を当てる誤差（写真ごと）
    cs,r=geo(X,Nh,C);bn,bw=basis(r);w0=W*(cs>.15);use=np.nonzero((W>0).any(1))[0];out={}
    for f in range(folds):
        ho=use[f::folds];wt=w0.copy();wt[ho]=0
        if metal: T,E,_=fit_metal(I,wt,bn,bw);P=T*look(E,bn[ho],bw[ho])
        else: D,E,_,a=fit_gloss(I,wt,cs,bn,bw);P=D+a[ho][...,None]*look(E,bn[ho],bw[ho])
        e=np.abs(np.clip(P,0,1)**(1/2.2)-np.clip(I[ho],0,1)**(1/2.2)).mean(2)*255
        for j,v in enumerate(ho):
            k=W[v]>0
            if k.sum()>15: out[v]=np.mean(np.minimum(e[j,k],60))
    return out
def table_(nm,hyps,base,X,I,W,C,metal):
    R={h:cv(X,N,I,W,C,metal) for h,N in hyps.items()};b=R[base];print('==',nm)
    for h,q in R.items():
        v=[k for k in q if k in b];d=np.array([q[k]-b[k] for k in v]);bs=[d[rng.integers(0,len(d),len(d))].mean() for _ in range(2000)];print('  %-14s 予測誤差 %.2f  基準との差 %+.2f（95%% %+.2f〜%+.2f）'%(h,np.mean([q[k] for k in v]),d.mean(),*np.percentile(bs,[2.5,97.5])),flush=True)
    return {h:np.mean(list(q.values())) for h,q in R.items()}
def shuf(I,W):
    J=I.copy()
    for v in range(len(I)): k=np.nonzero(W[v]>0)[0];J[v,k]=J[v,rng.permutation(k)]
    return J
Z={};A_=sys.argv[1];o=Rec('水飲み場');C=np.array(o.t)
for n in(('手すり横',) if A_=='r' else ()):
    d=pickle.load(open('refl/%s.pkl'%n,'rb'));s=d['sh'];X=d['X'].reshape(-1,3);N=d['N'].reshape(-1,3);W=d['W'];g=np.nonzero((W>0).sum(0)>=10)[0];g=rng.choice(g,min(1500,len(g)),False);X,N,I,W=X[g],N[g],d['I'][:,g],W[:,g]
    e=np.linalg.svd(N,full_matrices=False)[2];ax=e[2];a=np.cross(ax,[0,1.,0]);a/=np.linalg.norm(a);b=np.cross(ax,a);th=np.arctan2(N@b,N@a)
    mk=lambda t:np.cos(t)[:,None]*a+np.sin(t)[:,None]*b
    H={'円柱':N}
    for m in(4,6,8,12): p=2*np.pi/m;H['%d角柱'%m]=min((mk(np.round((th-f)/p)*p+f) for f in (0,p/2)),key=lambda q:0) if 0 else mk(np.round(th/p)*p)
    for k in(.7,1.4): H['だ円 %.1f'%k]=mk(np.arctan2(np.sin(th)*k,np.cos(th)))
    for t in(10,20): H['%d°回した円柱'%t]=mk(th+np.radians(t))
    Z[n]=table_(n,H,'円柱',X,I,W,C,True);Z[n+'対照']=table_(n+' 対照（点を入れ替え）',{k:H[k] for k in('円柱','4角柱','6角柱')},'円柱',X,shuf(I,W),W,C,True)
if A_=='t':
    d=pickle.load(open('refl/スピーカー上面.pkl','rb'));o=Rec('スピーカー');C=np.array(o.t);X=d['X'].reshape(-1,3);N=d['N'].reshape(-1,3);W=d['W'];g=np.nonzero((W>0).sum(0)>=10)[0];g=rng.choice(g,1500,False);X,N,I,W=X[g],N[g],d['I'][:,g],W[:,g];n0=N[0];a=np.cross(n0,[1,0,0.]);a/=np.linalg.norm(a);b=np.cross(n0,a);q=X-X.mean(0);L=.06;H={}
    for sag in(-4,-2,-1,-.5,0,.5,1,2,4): k=2*sag/1e3/L**2;m=n0+k*((q@a)[:,None]*a+(q@b)[:,None]*b);H['平ら' if sag==0 else '中央が%+.1fmm'%sag]=m/np.linalg.norm(m,axis=1,keepdims=True)
    Z['天板']=table_('スピーカー天板（縁まで60mm）',H,'平ら',X,I,W,C,False);Z['天板対照']=table_('天板 対照（点を入れ替え）',{k:H[k] for k in('平ら','中央が-4.0mm','中央が+4.0mm')},'平ら',X,shuf(I,W),W,C,False)
pickle.dump(Z,open('shp/hyp_%s.pkl'%A_,'wb'))
