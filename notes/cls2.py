import numpy as np
D=np.load('w/cls.npy',allow_pickle=True)[0]
def get(n):
    p,e,f,sg,r,s2=D[n]; m=np.isin(f,[5,0]) if n[0]=='ス' else np.ones(len(e),bool); return s2[m],np.abs(e[m])+.05,e[m]
A,B=get('スピーカー'),get('マグ')
# 階級 k：log(予測) を区切り、階級ごとに 1 つのばらつき（Student t, ν=2）を持つ。区切りは学習側の尤度最大
def nll(e,s): return np.log(s)+1.5*np.log(1+(e/s)**2/2)
G=np.exp(np.linspace(-2,3.5,150))
def fit(s,e,k):
    o=np.argsort(s);s,e=s[o],e[o];n=len(s);L=np.cumsum(np.vstack([np.zeros(len(G)),nll(e[:,None],G[None])]),0);cand=np.unique(np.linspace(0,n,41).astype(int));m=len(cand);C=np.full((m,m),1e18);V=np.zeros((m,m))
    for i in range(m):
        for j in range(i+1,m):
            if cand[j]-cand[i]<12: continue
            d=L[cand[j]]-L[cand[i]];C[i,j]=d.min();V[i,j]=G[d.argmin()]
    F=np.full((k+1,m),1e18);F[0,0]=0;Pk=np.zeros((k+1,m),int)
    for q in range(1,k+1):
        for j in range(1,m): v=F[q-1]+C[:,j];F[q,j]=v.min();Pk[q,j]=v.argmin()
    b=[];v=[];j=m-1
    for q in range(k,0,-1): i=Pk[q,j];v.append(V[i,j]);b.append(s[min(cand[i],n-1)]);j=i
    return np.array(b[::-1][1:]),np.array(v[::-1])
def cont(s,e):  # 連続：σ=√(a²+(b s)²)
    best=(1e18,)
    for a in np.exp(np.linspace(-2.5,1,30)):
        for b in np.exp(np.linspace(-3,1,40)): v=nll(e,np.hypot(a,b*s)).sum();best=min(best,(v,a,b))
    return best[1:]
rng=np.random.default_rng(0)
def loc(e,w):  # 重みつきの、外れに強い位置
    x=np.sum(w*e)/w.sum()
    for _ in range(8): r=(e-x)*np.sqrt(w);u=w/(1+r*r/2);x=np.sum(u*e)/u.sum()
    return x
def trial(e,sig,n=25,T=4000):
    c=0;o=[]
    for _ in range(T): i=rng.integers(0,len(e),n);o.append(loc(e[i],1/sig[i]**2))
    return np.sqrt(np.mean(np.square(o)))
print('階級数｜別の物での当てはまり(小さいほど良い) S→M  M→S ｜ 25 点で面の位置を決めたときの誤差 mm  M  S｜境目[mm]')
for k in (1,2,3,4,5,6,8):
    b1,v1=fit(A[0],A[1],k);b2,v2=fit(B[0],B[1],k);sM=v1[np.searchsorted(b1,B[0])];sS=v2[np.searchsorted(b2,A[0])]
    print('%d ｜ %.3f %.3f ｜ %.2f %.2f ｜ S %s σ%s  M %s σ%s'%(k,nll(B[1],sM).mean(),nll(A[1],sS).mean(),trial(B[2],sM),trial(A[2],sS),np.round(b1,1),np.round(v1,1),np.round(b2,1),np.round(v2,1)))
c1,c2=cont(*A[:2]),cont(*B[:2]);sM=np.hypot(c1[0],c1[1]*B[0]);sS=np.hypot(c2[0],c2[1]*A[0]);print('連続｜ %.3f %.3f ｜ %.2f %.2f ｜ a,b %s %s'%(nll(B[1],sM).mean(),nll(A[1],sS).mean(),trial(B[2],sM),trial(A[2],sS),np.round(c1,2),np.round(c2,2)))
for n in('枚数3以上だけ',):
    for nm,X in(('マグ',B),('スピーカー',A)):
        p=D[nm][0]; f=D[nm][2]; m=np.isin(f,[5,0]) if nm[0]=='ス' else np.ones(len(p),bool); g=p[m][:,3]>=3; print(n,nm,'%.2f'%trial(X[2][g],np.full(g.sum(),1.5)),'点',g.sum(),'/',len(g))
for t in(1,1.5,2,3): print('予測 %.1f mm 以下だけ：マグ %.2f（%d 点）スピーカー %.2f（%d 点）'%(t,trial(B[2][B[0]<t],np.ones((B[0]<t).sum())),(B[0]<t).sum(),trial(A[2][A[0]<t],np.ones((A[0]<t).sum())),(A[0]<t).sum()))
