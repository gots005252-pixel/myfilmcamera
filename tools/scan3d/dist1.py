import numpy as np,cv2
rng=np.random.default_rng(1); f=930.; N=16; M=80
rod=lambda w:cv2.Rodrigues(np.asarray(w,float))[0]
def look(c,t): z=(t-c)/np.linalg.norm(t-c); x=np.cross(z,[0,1,0]); x/=np.linalg.norm(x); return np.stack([x,np.cross(z,x),z],1)
def res(R,C,X,ob,vis): q=np.einsum('nij,nki->nkj',R,X[None]-C[:,None]); return ((f*q[...,:2]/q[...,2:])-ob)[vis]
out={k:[] for k in('補正前','一度で配る','2回','最小二乗(収束)')}
for t in range(12):
    X=rng.uniform(-.12,.12,(M,3)); a=np.arange(N)*2*np.pi/N; el=np.tile([.05,.35],N//2); C=.5*np.c_[np.cos(a)*np.cos(el),np.sin(el),np.sin(a)*np.cos(el)]; R=np.array([look(c,np.zeros(3)) for c in C]); vis=rng.random((N,M))<.45
    q=np.einsum('nij,nki->nkj',R,X[None]-C[:,None]); ob=f*q[...,:2]/q[...,2:]+rng.normal(0,.5,(N,M,2)); R0=np.array([rod(rng.normal(0,.9*np.pi/180/1.7,3))@r for r in R]); C0=C+rng.normal(0,.006/1.7,(N,3))
    X0=np.zeros((M,3))
    for m in range(M):
        A=np.zeros((3,3));b=np.zeros(3)
        for n in np.where(vis[:,m])[0]: d=R0[n]@np.r_[ob[n,m]/f,1]; d/=np.linalg.norm(d); P=np.eye(3)-np.outer(d,d); A+=P; b+=P@C0[n]
        X0[m]=np.linalg.solve(A+1e-9*np.eye(3),b)
    def err(R_,C_,X_):   # 相似変換で合わせた後の点の誤差
        A=X_-X_.mean(0);B=X-X.mean(0);U,S,V=np.linalg.svd(B.T@A);Q=U@np.diag([1,1,np.sign(np.linalg.det(U@V))])@V;s=S.sum()/(A*A).sum();return np.sqrt(((s*A@Q.T-B)**2).sum(1).mean())*1000
    out['補正前'].append(err(R0,C0,X0)); Rk,Ck,Xk=R0,C0,X0
    for k in range(8):
        r0=res(Rk,Ck,Xk,ob,vis).ravel(); p=6*N+3*M; J=np.zeros((len(r0),p)); h=1e-6
        for j in range(p):
            R1,C1,X1=Rk.copy(),Ck.copy(),Xk.copy()
            if j<6*N:
                n,c=divmod(j,6)
                if c<3: w=np.zeros(3);w[c]=h;R1[n]=rod(w)@R1[n]
                else: C1[n,c-3]+=h
            else: X1[(j-6*N)//3,(j-6*N)%3]+=h
            J[:,j]=(res(R1,C1,X1,ob,vis).ravel()-r0)/h
        pri=np.zeros(p); pri[:6*N]=np.tile([1/.009]*3+[1/.0035]*3,N)*.5*0+np.tile([.5/.009]*3+[.5/.0035]*3,N)   # ARCore の位置 6 mm・向き 0.9° の確かさ（画素 0.5 と比べた重み）
        d=np.linalg.solve(J.T@J+np.diag(pri**2)+1e-9*np.eye(p),-J.T@r0); Rk=np.array([rod(d[6*n:6*n+3])@Rk[n] for n in range(N)]); Ck=Ck+d[:6*N].reshape(N,6)[:,3:]; Xk=Xk+d[6*N:].reshape(M,3)
        if k==0: out['一度で配る'].append(err(Rk,Ck,Xk))
        if k==1: out['2回'].append(err(Rk,Ck,Xk))
    out['最小二乗(収束)'].append(err(Rk,Ck,Xk))
print('1) 模擬（16 枚・80 点、位置 6 mm・向き 0.9° の狂い、画素の雑音 0.5）'); [print('   %-12s 点の誤差 %.2f mm'%(k,np.median(v))) for k,v in out.items()]
