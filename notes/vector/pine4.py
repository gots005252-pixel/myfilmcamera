# 枝（細い掃引体）と、松葉のかたまり（棚）
from common import *;from raster import *;from prim import *;from sweep import *;from scipy.spatial import cKDTree as KT
sp=setup('pine');vw=sp.vw;D=pickle.load(open('/home/claude/vec/pine_P.pkl','rb'));X,N=D['X'],D['N'];cls=pickle.load(open('/home/claude/vec/pine2.pkl','rb'))['cls'];T=pickle.load(open('/home/claude/vec/pine3.pkl','rb'));o,p,free=T['o'],T['p'],T['free']
def test(k,P,n=0): d,j=sp.tt.query(sp.f(P.reshape(-1,3)));d*=1e3;t=sp.TC[j];print(k,'中央 %.2f 9割 %.2f mm 係数 %d'%(np.median(d),np.percentile(d,90),n),{sp.cl[i]:round(float((t==i).mean()),2) for i in np.unique(t) if (t==i).mean()>.05},flush=True)
c,_,_,_,r=o.parts(p);rm=r.mean(1);d,j=KT(c).query(X);rest=free&~((d<1.35*rm[j]+.0015));print('幹を除いた残り',rest.sum(),'素材',np.bincount(cls[rest]))
res,fr=find(X,N,rest,scales=(.003,.005,.008),n=800,rmax=.010,maxn=14,log=1);B=[]
for q in res:
    C,R=q['C'],q['R'];L=q['L']
    if len(C)<6: continue
    if KT(c).query(C[0])[0]>KT(c).query(C[-1])[0]: C,R=C[::-1],R[::-1]
    g=KT(c).query(C[0]);b=Sweep(C,R,K=min(5,max(4,len(C)//4)),KR=2,M=0,KS=2,nu=30,nv=16);test('  枝 %.0f mm 幹まで %.0f mm 太さ %.1f mm 点 %d'%(L*1e3,(g[0]-rm[g[1]])*1e3,2e3*np.median(R),q['n']),b.eval(b.p0),len(b.p0));B.append((b,q))
F=X[cls==1];print('松葉の標本',len(F));d,_=KT(F).query(F,9);print(np.percentile(d[:,8]*1e3,[10,50,90,97]).round(1))
import scipy.sparse as ss;from scipy.sparse.csgraph import connected_components as cc
for e in(.004,.006,.008):
    P=KT(F).query_pairs(e,output_type='ndarray');n,l=cc(ss.coo_matrix((np.ones(len(P)),P.T),(len(F),)*2),False);b=np.bincount(l);i=np.argsort(-b)[:10];print(e,[(b[k],F[l==k].mean(0).round(3).tolist(),np.ptp(F[l==k],0).round(3).tolist()) for k in i if b[k]>100])
t=np.unique(sp.TC);print({sp.cl[i]:int((sp.TC==i).sum()) for i in t})
pickle.dump(dict(B=B),open('/home/claude/vec/pine4.pkl','wb'))
