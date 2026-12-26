import numpy as np
from scipy.optimize import least_squares
# 4 点の四辺形（点 0・1 は既知）。各点で器械は水平、方位の零は未知。視線の向きの誤差は等方（カメラと同じ）σ
rng=np.random.default_rng(0); base=np.array([[0,0],[1,.05],[1.1,.8],[.05,.9]]); idx=[(0,1,2),(0,2,3),(1,2,3),(1,3,0),(2,3,0),(2,0,1),(3,0,1),(3,1,2)]; pr=[(a,b) for a in range(4) for b in range(4) if a!=b]; wr=lambda x:(x+np.pi)%(2*np.pi)-np.pi
def dirs(P): d=np.array([P[b]-P[a] for a,b in pr]); h=np.hypot(d[:,0],d[:,1]); return np.arctan2(d[:,1],d[:,0]),np.arctan2(d[:,2],h),h
def cond(a):
    A={(i[0],frozenset(i[1:])):x for i,x in zip(idx,a)}; g=lambda v,p,q:A[(v,frozenset((p,q)))]; S=lambda *k:np.log(np.sin(g(*k)))
    return np.array([a.sum()-2*np.pi,a[0]+a[2]+a[3]+a[5]-np.pi,a[2]+a[4]+a[5]+a[7]-np.pi,S(0,1,2)+S(1,2,3)+S(2,3,0)+S(3,0,1)-S(1,3,0)-S(2,0,1)-S(3,1,2)-S(0,2,3)])
def run(z,s,gross=0,m=400):
    T=np.c_[base,z]; H0,V0,_=dirs(T); E={'cot':[],'lsq':[],'rob':[]}
    for _ in range(m):
        H=H0+rng.normal(0,s,12)/np.cos(V0); V=V0+rng.normal(0,s,12)
        if gross: k=rng.integers(12); H[k]+=gross*s*rng.choice([-1,1])/np.cos(V0[k])
        D=dict(zip(pr,H)); x=np.array([abs(wr(D[(a,c)]-D[(a,b)])) for a,b,c in idx]); L=x.copy()
        for _ in range(4):
            J=np.array([(cond(x+1e-6*e)-cond(x-1e-6*e))/2e-6 for e in np.eye(8)]).T; x=L-J.T@np.linalg.solve(J@J.T,cond(x)+J@(L-x))
        # 辺を正弦定理で順に求め、平面の位置 → 高さは高低角から（観測の平均）
        b=T[1,:2]-T[0,:2]; l=np.hypot(*b); az=np.arctan2(b[1],b[0]); P=T.copy()
        a01_2=x[0]; a1_2=x[2]+x[3]; l02=l*np.sin(a1_2)/np.sin(x[5]); P[2,:2]=T[0,:2]+l02*np.array([np.cos(az+a01_2),np.sin(az+a01_2)])
        a0=x[0]+x[1]; l03=l*np.sin(x[3])/np.sin(x[6]); P[3,:2]=T[0,:2]+l03*np.array([np.cos(az+a0),np.sin(az+a0)])
        Vd=dict(zip(pr,V)); 
        for k in(2,3): P[k,2]=np.mean([T[q,2]+np.tan(Vd[(q,k)])*np.hypot(*(P[k,:2]-T[q,:2])) for q in(0,1)]+[T[q,2]-np.tan(Vd[(k,q)])*np.hypot(*(P[k,:2]-T[q,:2])) for q in(0,1)])
        E['cot'].append(np.linalg.norm(P[2:]-T[2:],axis=1))
        def f(p):
            Q=T.copy(); Q[2:]=T[2:]+p[:6].reshape(2,3); h,v,_=dirs(Q); st=np.array([a for a,_ in pr]); return np.r_[wr(h+p[6:][st]-H)*np.cos(v),v-V]/s
        for k,lo in(('lsq','linear'),('rob','cauchy')): q=least_squares(f,np.zeros(10),loss=lo,x_scale=np.r_[np.ones(6)*.01,np.ones(4)*.01]).x; Q=T[2:]+q[:6].reshape(2,3); E[k].append(np.linalg.norm(Q-T[2:],axis=1))
    return {k:np.sqrt(np.mean(np.square(v)))*1000 for k,v in E.items()}
s=1e-3
for nm,z in(('ほぼ平ら（高低差 5%）',[0,.02,.05,.03]),('起伏あり（高低差 60%）',[0,.5,.1,.6]),('急（高低差 150%）',[0,1.3,.2,1.5])): r=run(np.array(z,float),s); print(nm,'cot %.2f  最小二乗 %.2f mm  比 %.2f'%(r['cot'],r['lsq'],r['cot']/r['lsq']))
r=run(np.array([0,.5,.1,.6]),s,30); print('起伏あり＋1つだけ30倍の誤り  cot %.1f  最小二乗 %.1f  頑健な最小二乗 %.1f mm'%(r['cot'],r['lsq'],r['rob']))
r=run(np.array([0,.02,.05,.03]),s,30); print('平ら＋1つだけ30倍の誤り  cot %.1f  最小二乗 %.1f  頑健な最小二乗 %.1f mm'%(r['cot'],r['lsq'],r['rob']))
