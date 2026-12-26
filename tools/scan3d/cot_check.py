import numpy as np
from scipy.optimize import least_squares
# ---------- 1) 四辺形の三角網：cot を使う条件式の調整 と 座標の最小二乗（今の解析と同じ型）が同じか
rng=np.random.default_rng(3); P=np.array([[0,0],[1000,40],[1100,420],[60,350.]]); idx=[(0,1,2),(0,2,3),(1,2,3),(1,3,0),(2,3,0),(2,0,1),(3,0,1),(3,1,2)]   # 頂点, 右, 左
def ang(P): 
    o=[]
    for a,b,c in idx: u=P[b]-P[a]; v=P[c]-P[a]; o.append(abs((np.arctan2(v[1],v[0])-np.arctan2(u[1],u[0])+np.pi)%(2*np.pi)-np.pi))
    return np.array(o)
t=ang(P); L=t+rng.normal(0,5e-5,8)
def cond(a):   # 角条件 3 つ＋辺条件（log sin の和）
    A={(i[0],frozenset(i[1:])):x for i,x in zip(idx,a)}; g=lambda v,p,q:A[(v,frozenset((p,q)))]
    return np.array([a.sum()-2*np.pi, g(0,1,2)+(g(1,2,3)+g(1,3,0))+g(2,0,1)-np.pi, g(1,2,3)+(g(2,3,0)+g(2,0,1))+g(3,1,2)-np.pi,
      np.log(np.sin(g(0,1,2)))+np.log(np.sin(g(1,2,3)))+np.log(np.sin(g(2,3,0)))+np.log(np.sin(g(3,0,1)))-np.log(np.sin(g(1,3,0)))-np.log(np.sin(g(2,0,1)))-np.log(np.sin(g(3,1,2)))-np.log(np.sin(g(0,2,3)))])
x=L.copy()
for _ in range(5):
    J=np.array([(cond(x+1e-6*e)-cond(x-1e-6*e))/2e-6 for e in np.eye(8)]).T; w=cond(x)+J@(L-x); x=L-J.T@np.linalg.solve(J@J.T,w)
f=lambda q:ang(np.vstack([P[:2],q.reshape(2,2)]))-L; s=least_squares(f,P[2:].ravel(),x_scale=100,xtol=1e-15,ftol=1e-15,gtol=1e-15); y=L+f(s.x)
print('1) 辺条件の係数が cot と一致 差 %.1e'%np.abs(np.abs(J[3])-1/np.tan(x)).max()); print('   cot を使う条件式の調整 と 座標の最小二乗：角の差 最大 %.1e 秒（補正量 最大 %.1f 秒）'%(np.abs(x-y).max()*206265,np.abs(x-L).max()*206265))
print('   最小二乗の後の辺条件の残り %.1e（前 %.1e）→ さらに cot 補正をしても動く量は 0'%(cond(y)[3],cond(L)[3]))
# ---------- 2,3) 実データ：交会の重み
O=np.loadtxt('a2/obs.txt'); Lp=[l.split() for l in open('a2/poses.txt')]; K=[float(v) for v in Lp[-1][1:]]; R=np.array([p[1:10] for p in Lp[:-1]],float).reshape(-1,3,3); C=np.array([p[10:13] for p in Lp[:-1]],float)
X0,g=np.unique(O[:,3:6],axis=0,return_inverse=True); g=g.ravel(); im=O[:,0].astype(int)
xx=(O[:,1]-K[2])/K[0]; yy=(O[:,2]-K[3])/K[1]; xu,yu=xx,yy
for _ in range(10): r=xu*xu+yu*yu; d=1+K[4]*r+K[5]*r*r; xu,yu=xx/d,yy/d
ray=np.einsum('nij,nj->ni',R[im],np.c_[xu,yu,np.ones(len(O))]); ray/=np.linalg.norm(ray,axis=1,keepdims=True); c=C[im]; n=len(X0); ln=np.bincount(g)
def tri(w):
    M=np.eye(3)[None]-ray[:,:,None]*ray[:,None]; A=np.zeros((n,3,3)); b=np.zeros((n,3)); np.add.at(A,g,M*w[:,None,None]); np.add.at(b,g,np.einsum('nij,nj->ni',M,c)*w[:,None]); return np.linalg.solve(A+1e-12*np.eye(3),b[...,None])[...,0],A
X1,_=tri(np.ones(len(O))); X=X1
for _ in range(4): D=np.linalg.norm(X[g]-c,axis=1); X,A=tri(1/D**2)          # 距離で割った角の誤差＝観測（画素）の最小二乗と 1 次で同じ
X2=X; ev=np.linalg.eigvalsh(A); sig=1/np.sqrt(np.maximum(ev[:,0],1e-12))*0.5/K[0]     # 0.5 画素のときの、いちばん弱い向きの誤差
# 交会角の最大
gam=np.zeros(n); st=np.argsort(g,kind='stable'); sp=np.split(st,np.cumsum(ln)[:-1])
for k,q in enumerate(sp): v=ray[q]; gam[k]=np.degrees(np.arccos(np.clip((v@v.T).min(),-1,1)))
print('2) 点 %d（2 枚だけの点 %d）。同時の調整に入るのは 3 枚以上の点だけで、2 枚の点と弱い点は「重みなし」の交会 1 回'%(n,(ln==2).sum()))
fl=float(open('a2/floor.txt').read()); B=np.loadtxt('a2/box.txt'); mid=B.mean(0)
near=(np.abs(X0[:,1]-fl)<.03)&(np.hypot(X0[:,0]-mid[0],X0[:,2]-mid[2])<.6)&(gam>1)
def plane(Y,s):   # 床の平面を頑健に
    Q=Y[near]; p=np.array([0,fl,0.]); w=np.ones(len(Q))
    for _ in range(20): M=np.c_[Q[:,0],Q[:,2],np.ones(len(Q))]; q=np.linalg.lstsq(M*w[:,None],Q[:,1]*w,rcond=None)[0]; e=Q[:,1]-M@q; w=1/np.sqrt(1+(e/.001)**2)
    return e*1000
E={k:plane(Y,None) for k,Y in (('今の座標',X0),('重みなし',X1),('重みあり',X2))}
for nm,m in (('3 枚以上',ln[near]>=3),('2 枚だけ',ln[near]==2)):
    print('3) 床の点 %s %d 点：'%(nm,m.sum())+'  '.join('%s 中央 %.2f 9割 %.2f mm 1mm以内 %.0f%%'%(k,np.median(np.abs(e[m])),np.quantile(np.abs(e[m]),.9),100*(np.abs(e[m])<1).mean()) for k,e in E.items()))
print('   重みの有無で動いた量 中央 %.3f mm 9割 %.3f mm'%(np.median(np.linalg.norm(X1-X2,axis=1)[near])*1000,np.quantile(np.linalg.norm(X1-X2,axis=1)[near],.9)*1000))
print('4) 交会角と実際の誤差（床からのずれ、重みあり）'); G=gam[near]; e=np.abs(E['重みあり']); sg=sig[near]*1000
for a,b in ((1,3),(3,6),(6,12),(12,25),(25,60),(60,180)):
    m=(G>=a)&(G<b)
    if m.sum()>20: print('   %3d〜%3d° %5d 点 実際 中央 %.2f 9割 %.2f mm | 予想の誤差 %.2f mm | cot(γ/2) %.1f'%(a,b,m.sum(),np.median(e[m]),np.quantile(e[m],.9),np.median(sg[m]),1/np.tan(np.radians(np.median(G[m]))/2)))
np.savez('w/cot.npz',X0=X0,X2=X2,sig=sig,gam=gam,ln=ln)
