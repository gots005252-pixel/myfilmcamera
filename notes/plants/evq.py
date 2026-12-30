# 形だけの採点（部分ごとの 2 mm 以内と余分）： evq.py <scan> <poses のある出力> <glb>…
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np
from scipy.spatial import cKDTree as KT
from backtest import load_glb
D,O=sys.argv[1:3];T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')];rng=np.random.default_rng(0)
def algn(O):
    L=[l.split() for l in open(O+'/poses.txt') if not l.startswith('K')];ix=[int(p[0][-8:-4]) for p in L];A=np.array([p[10:13] for p in L],float);B=tp['t'][ix];ma,mb=A.mean(0),B.mean(0);U,S,Vt=np.linalg.svd((B-mb).T@(A-ma));E=np.diag([1,1,np.sign(np.linalg.det(U@Vt))]);R=U@E@Vt;s=(S*np.diag(E)).sum()/((A-ma)**2).sum();return lambda X:s*(X-ma)@R.T+mb
def samp(V,F,n): a=V[F];w=np.linalg.norm(np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]),axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None],w.sum()/2
P=[];lab=[]
for i,c in enumerate(cl): x,a=samp(T[c+'|V'],T[c+'|T'],40000);P.append(x);lab+=[i]*len(x)
P=np.concatenate(P);lab=np.array(lab);tt=KT(P)
# 花ごと
fl=P[lab==cl.index('花びら')] if '花びら' in cl else None
if fl is not None:
    from scipy.cluster.vq import kmeans2
    g=KT(fl);comp=-np.ones(len(fl),int);n=0
    for i in range(0,len(fl)):
        if comp[i]>=0: continue
        st=[i];comp[i]=n
        while st:
            for j in g.query_ball_point(fl[st.pop()],.0035):
                if comp[j]<0: comp[j]=n;st.append(j)
        n+=1
for a in sys.argv[3:]:
    O_,fn=(a.split(':')+[None])[:2] if ':' in a else (O,a);f=algn(O_);g=load_glb(fn);M,ar=samp(f(g[0].astype(float)),g[1],250000);M=M[M[:,1]>.004];tm=KT(M);h=tm.query(P)[0]*1e3;d=tt.query(M)[0]*1e3
    print('%-22s 面積 %5.0f cm² | 2mm以内 %s | 余分 2mm超 %2.0f%% 5mm超 %2.0f%%'%(fn.split('/')[-2]+'/'+fn.split('/')[-1][:12],ar*1e4,' '.join('%s %2.0f'%(c,100*(h[lab==i]<2).mean()) for i,c in enumerate(cl)),100*(d>2).mean(),100*(d>5).mean()),'| 花ごと 3mm以内',' '.join('%.0f'%(100*(h[lab==cl.index('花びら')][comp==q]<3).mean()) for q in range(n)) if fl is not None else '',flush=True)
