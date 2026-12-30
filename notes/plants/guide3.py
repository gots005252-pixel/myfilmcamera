exec(open('guide2.py').read().split("if __name__=='__main__':")[0])
import os
kw=dict(kind='eig',guided=True,more=True,sg=25.)
if not os.path.exists('g3.npy'):
    r=[]
    for i in range(N): a,_=one(i,**kw);r.append(np.c_[np.full(len(a),i),a])
    np.save('g3.npy',np.concatenate(r))
A_=np.load('g3.npy');ii=A_[:,0].astype(int);X=np.zeros((len(A_),3))
for i in range(N): k=ii==i;a=A_[k];X[k]=np.c_[(a[:,1]-K[2])/K[0]*a[:,3],(a[:,2]-K[3])/K[1]*a[:,3],a[:,3]]@R[i].T+t[i]
rng=np.random.default_rng(0)
def samp(V,F,n): a=V[F];w=np.linalg.norm(np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]),axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None]
P=[];lb=[]
for c,(v,cc) in enumerate(zip(TV,cl)): P.append(samp(v,T[cc+'|T'],40000));lb+=[c]*40000
P=np.concatenate(P);lb=np.array(lb);tt=KT(P)
# 2 枚以上の写真で同じ所に出た点だけ
ib=(np.abs(X[:,0])<.15)&(np.abs(X[:,2])<.15)&(X[:,1]<.29);j=KT(X).query_ball_point(X[ib],.0015,workers=2);two=np.array([len(np.unique(ii[q])) for q in j]);Xb=X[ib];ab=Xb[:,1]>fl+.005
def rep(n,Y):
    d=tt.query(Y)[0]*1e3;h=KT(Y).query(P)[0]*1e3;print('%-24s 点 %7d 正解から 2mm以内 %.0f%% 4mm超 %.0f%% | 正解の面のうち 2mm 以内に点 %s'%(n,len(Y),100*(d<2).mean(),100*(d>4).mean(),' '.join('%s %.0f'%(c,100*(h[lb==q]<2).mean()) for q,c in enumerate(cl))),flush=True)
o3=P3[(P3[:,1]>fl+.005)&(np.abs(P3[:,0])<.15)&(np.abs(P3[:,2])<.15)&(P3[:,1]<.29)];rep('今の特徴点',o3);rep('拾った点 全部',Xb[ab]);rep('　2 枚以上で一致',Xb[ab&(two>=2)]);rep('　3 枚以上で一致',Xb[ab&(two>=3)])
# すき間の空き：点までの視線が通った升
from backtest import load_glb
vx=.0018;lo=np.array([-.16,fl,-.16]);n=np.array([178,164,178]);cnt=np.zeros(n,np.int16)
keep=np.zeros(len(X),bool);keep[np.nonzero(ib)[0][two>=2]]=True;tab=np.abs(X[:,1]-fl)<.004;keep|=tab
for i in range(N):
    k=np.nonzero((ii==i)&keep)[0];m=np.zeros(n,bool);d=X[k]-t[i];l=np.linalg.norm(d,axis=1);d/=l[:,None]
    for s in np.arange(.05,1.2,.0012):
        w=s<l-.004
        if not w.any(): break
        q=np.floor((t[i]+d[w]*s-lo)/vx).astype(int);q=q[((q>=0)&(q<n)).all(1)];m[tuple(q.T)]=True
    cnt+=m
g=load_glb('/home/claude/x0/model.glb');M=samp(g[0].astype(float),g[1],300000);M=M[M[:,1]>fl+.006];dM=tt.query(M)[0]*1e3;q=np.clip(np.floor((M-lo)/vx).astype(int),0,n-1);c=cnt[tuple(q.T)]
print('今の模型の面：余分（正解から 4mm 超）%.0f%%'%(100*(dM>4).mean()))
for v in(1,2,3,5): 
    r=c>=v;left=~r;tm=KT(M[left]);h=tm.query(P)[0]*1e3;print('  %d 枚以上で見通せた所を外す： 余分の %.0f%% が消える／本物の面(2mm以内)の %.0f%% を失う／残りの余分 %.0f%% ／ 2mm以内 %s'%(v,100*r[dM>4].mean(),100*r[dM<2].mean(),100*(dM[left]>4).mean(),' '.join('%s %.0f'%(a,100*(h[lb==z]<2).mean()) for z,a in enumerate(cl))))
