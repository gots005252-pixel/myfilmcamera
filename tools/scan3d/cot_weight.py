import numpy as np
z=np.load('w/cot.npz'); X=z['X2']; s=z['sig']*1000; gam=z['gam']; fl=float(open('a2/floor.txt').read()); B=np.loadtxt('a2/box.txt'); mid=B.mean(0); rng=np.random.default_rng(0)
near=(np.abs(X[:,1]-fl)<.03)&(np.hypot(X[:,0]-mid[0],X[:,2]-mid[2])<.6)&(gam>1); Q=X[near]; sq=s[near]
def plane(Q,w0):
    M=np.c_[Q[:,0]-mid[0],Q[:,2]-mid[2],np.ones(len(Q))]; w=w0.copy()
    for _ in range(25): k=np.sqrt(w); q=np.linalg.lstsq(M*k[:,None],Q[:,1]*k,rcond=None)[0]; e=(Q[:,1]-M@q)*1000; w=w0/(1+(e/1.5)**2)**2
    return q[2]*1000,np.degrees(np.hypot(q[0],q[1]))
W={'重みなし':np.ones(len(Q)),'角の重み':1/(sq**2+.5**2)}
for n in (30,100,400):
    for k,w in W.items():
        r=[plane(Q[i],w[i]) for i in (rng.choice(len(Q),n,False) for _ in range(300))]; r=np.array(r); print('床 点%4d %s 高さのばらつき(9割幅の半分) %.2f mm  傾き 中央 %.2f°'%(n,k,np.ptp(np.quantile(r[:,0],[.05,.95]))/2,np.median(np.hypot(r[:,1],0))))
print('全点の床',{k:round(plane(Q,w)[0],2) for k,w in W.items()})
# 箱の側面・背面・天面（前面は網とホーンの出っ張りがあるので除く）
from scipy.spatial import ConvexHull
eq=np.unique(np.round(ConvexHull(B).equations,4),axis=0); F=[]
for e in eq:
    if not any(e[:3]@f[:3]>.97 for f in F): F.append(e)
big=[e for e in F if np.abs(e[:3]).max()>.98]
for e in big:
    nm='前' if e[2]>.9 else '後' if e[2]<-.9 else '天' if e[1]>.9 else '底' if e[1]<-.9 else '右' if e[0]>0 else '左'
    if nm in '底': continue
    d=(X@e[:3]+e[3])*1000; oth=np.max([X@q[:3]+q[3] for q in big if q is not e],0)<-.004; m=(np.abs(d)<12)&oth&(X[:,1]>fl+.008)&(gam>1)
    if m.sum()<15: print(nm,'点',m.sum()); continue
    a=np.abs(d[m]); o=s[m]; cut=np.median(o); print('面 %s 点 %d：確かな半分(予想<%.2f mm) 1mm以内 %.0f%%  残り半分 %.0f%%'%(nm,m.sum(),cut,100*(a[o<=cut]<1).mean(),100*(a[o>cut]<1).mean()))
    r={k:[] for k in('なし','角')}
    for _ in range(400):
        i=rng.choice(m.sum(),max(8,m.sum()//4),False)
        for k,w0 in(('なし',np.ones(len(i))),('角',1/(o[i]**2+.5**2))):
            x=d[m][i]; c=np.median(x); 
            for _ in range(15): w=w0/(1+((x-c)/1.5)**2)**2; c=(w*x).sum()/w.sum()
            r[k].append(c)
    print('     面の位置のばらつき（点の1/4で決めたとき）'+'  '.join('%s ±%.2f mm'%(k,np.ptp(np.quantile(v,[.05,.95]))/2) for k,v in r.items()))
