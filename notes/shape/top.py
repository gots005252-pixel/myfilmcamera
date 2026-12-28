exec(open('/home/claude/shp/sh.py').read())
from real import Rec
d=pickle.load(open('refl/スピーカー上面.pkl','rb'));o=Rec('スピーカー');C=np.array(o.t);s=d['sh'];print('格子',s,'写真',d['I'].shape,len(C),'金属',d['metal'])
X=d['X'].reshape(-1,3);N=d['N'].reshape(-1,3);I=d['I'].astype(np.float32);W=d['W'].astype(np.float32);g=np.nonzero((W>0).sum(0)>=10)[0];print('点',len(g));X,N,I,W=X[g],N[g],I[:,g],W[:,g];n0=N[0]
V=C[:,None]-X[None];V/=np.linalg.norm(V,axis=2,keepdims=True);Xc=X.mean(0);a=np.cross(n0,[1,0,0.]);a/=np.linalg.norm(a);b=np.cross(n0,a);rng=np.random.default_rng(0)
u=(X-Xc)@a;half=(np.floor(u/.012)%2).astype(bool) # 12mm幅の帯で交互に学習用／判定用
def far(r,X,rho):
    if rho is None: return r
    q=(X-Xc)[None]+rho*r;return q/np.linalg.norm(q,axis=-1,keepdims=True)
def fit(idx,rho,I):
    c=(V[:,idx]*n0).sum(2);r=far(2*c[...,None]*n0-V[:,idx],X[idx],rho);bn,bw=basis(r);D,E,Wx,al=fit_gloss(I[:,idx],W[:,idx],c,bn,bw,lam=.004,it=5);return E,D,r
def cost(idx,E,rho,I,cand):
    ME=raster(E);out=np.zeros((len(cand),len(idx)),np.float32);w=W[:,idx];J=I[:,idx];sw=np.maximum(w.sum(0),1e-6)
    for k,m in enumerate(cand):
        c=(V[:,idx]*m).sum(2);r=far(2*c[...,None]*m-V[:,idx],X[idx],rho);e=J-samp(ME,r)*(fres(c)/.04)[...,None];md=(w[...,None]*e).sum(0)/sw[:,None];z=np.minimum(np.abs(e-md).mean(2)/(.006+.12*J.mean(2)),3.);out[k]=(w*z).sum(0)/sw
    return out
G=np.arange(-20,20.1,2);PQ=np.array([(x,y) for x in G for y in G]);t=np.tan(np.radians(PQ));cand=n0+t[:,:1]*a+t[:,1:]*b;cand/=np.linalg.norm(cand,axis=1,keepdims=True)
def ev(I,nm,rho):
    res=[]
    for tr,te in((half,~half),(~half,half)):
        tr,te=np.nonzero(tr)[0],np.nonzero(te)[0];tr=rng.choice(tr,min(len(tr),1500),False);te=te[::max(1,len(te)//800)];E,_,_=fit(tr,rho,I);c=cost(te,E,rho,I,cand)
        Y=X[te];uv=np.c_[(Y-Xc)@a,(Y-Xc)@b]
        one=PQ[c.argmin(0)];win=[]
        for q in uv: k=np.hypot(*(uv-q).T)<.010;win.append(PQ[c[:,k].mean(1).argmin()])
        res.append((np.median(np.hypot(*one.T)),np.median(np.hypot(*np.array(win).T)),np.hypot(*PQ[c.mean(1).argmin()]),np.mean(c[len(c)//2]),np.mean(c.min(0))))
    r=np.mean(res,0);print('%s：平らからのずれ 1点ずつ %.1f°、半径10mmでまとめて %.1f°、全体で %.1f°｜食い違い 平ら %.3f 最良 %.3f'%(nm,*r))
best=[]
for rho in(None,3.,1.5,.8):
    E,D,r=fit(np.nonzero(half)[0][:1500],rho,I);te=np.nonzero(~half)[0][::4];best.append((float(cost(te,E,rho,I,[n0]).mean()),rho))
print('距離の選び',best);rho=min(best,key=lambda x:x[0])[1];ev(I,'天板（光り方から）',rho)
J=I.copy()
for v in range(len(I)): k=np.nonzero(W[v]>0)[0];J[v,k]=J[v,rng.permutation(k)]
ev(J,'対照：同じ写真の中で点を入れ替え',rho)
J=I[rng.permutation(len(I))];ev(J,'対照：写真の順を入れ替え',rho)
print('適当に選んだときのずれ %.1f°'%np.median(np.hypot(*PQ.T)))
