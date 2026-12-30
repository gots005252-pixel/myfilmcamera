import sys,json;from surf import *
D='/home/claude/mx';tp=np.load(D+'/true_pose.npz');fx=json.load(open(D+'/scan.json'))['colorIntrinsics']['fx'];rng=np.random.default_rng(0)
R,t=tp['R'].copy(),tp['t'].copy();R0,t0=R.copy(),t.copy();n=len(t)
for k in range(n): # 撮影位置の誤差 0.3 mm・0.03°
    w=rng.normal(0,np.radians(.03)/1.7,3);K=np.array([[0,-w[2],w[1]],[w[2],0,-w[0]],[-w[1],w[0],0]]);R[k]=np.linalg.svd((np.eye(3)+K)@R[k])[0]@np.linalg.svd((np.eye(3)+K)@R[k])[2];t[k]+=rng.normal(0,.0003/1.7,3)
im=[cv2.imread(D+'/photos/%04d.jpg'%i) for i in range(n)];g=[cv2.cvtColor(a,cv2.COLOR_BGR2GRAY) for a in im];lab=[cv2.cvtColor(a.astype(np.float32)/255,cv2.COLOR_BGR2LAB) for a in im]
C0=np.array([0,.026,0]);r0=.075;NAMES=[('無','模')[c%2]+str((0,.15,.4,1.)[c//2]) for c in range(8)]
def cls(d): # 方向 → 区画（縁を除く）
    a=np.degrees(np.arctan2(d[:,2],d[:,0]))%360;x=a/22.5;e=np.degrees(np.arcsin(np.clip(d[:,1],-1,1)));f=x%1;return np.where((f>.14)&(f<.86)&(e>2)&(e<58),(x.astype(int)%16)%8,-1)
# a) 特徴点の密度
def dens(th):
    s=cv2.SIFT_create(0,3,th);N=np.zeros(8);A=np.zeros(8)
    for k in range(n):
        q=np.array([p.pt for p in s.detect(g[k],None)]);v=np.random.default_rng(k).normal(size=(20000,3));v/=np.linalg.norm(v,axis=1)[:,None];c=cls(v);P=C0+r0*v;V=t0[k]-P;cs=(V*v).sum(1)/np.linalg.norm(V,axis=1);z=(P-t0[k])@R0[k];u=fx*z[:,0]/z[:,2]+639.5;w=fx*z[:,1]/z[:,2]+359.5;m=(cs>.6)&(u>9)&(w>9)&(u<1270)&(w<710)&(c>=0);A+=np.bincount(c[m],minlength=8)*4*np.pi*(r0*100)**2/20000
        if len(q)==0: continue
        d=np.c_[(q-[639.5,359.5])/fx,np.ones(len(q))]@R0[k].T;d/=np.linalg.norm(d,axis=1)[:,None];o=t0[k]-C0;b=d@o;h=b*b-(o@o-r0*r0);ok=h>0;l=-b[ok]-np.sqrt(h[ok]);X=(o+l[:,None]*d[ok])/r0;cs=-(X*d[ok]).sum(1);c=cls(X);m=(cs>.6)&(c>=0);N+=np.bincount(c[m],minlength=8)
    return N/A
dl=dens(.04);dw=dens(.01)
# b) 高さ：なめらかな土台（球）から ±3 mm、写真を半分ずつ
nn=26000;i=np.arange(nn);y=1-2*(i+.5)/nn;ph=i*np.pi*(3-5**.5);d=np.c_[np.sqrt(1-y*y)*np.cos(ph),y,np.sqrt(1-y*y)*np.sin(ph)];d=d[(y>0)&(y<.9)];c=cls(d);k=c>=0;X=C0+r0*d;vw=Views([cv2.GaussianBlur(a.astype(np.float32),(0,0),.6) for a in g],R,t,fx,639.5,359.5);hs=np.linspace(-.003,.003,31);step=.0016
def meas(use):
    C,tx,cv,_=volume(vw,X,d,X,step,hs,use,nw=9,sp_=.0004,tol=.006);b=C.argmax(1);mx=C.max(1);far=np.abs(np.arange(31)[None]-b[:,None])>3;sec=np.where(far,C,-1).max(1);ok=(b>0)&(b<30)&(mx>.5)&(mx-sec>.04)&(tx>1.5);j=np.arange(len(C));bb=b.clip(1,29);l,q,r=C[j,bb-1],C[j,bb],C[j,bb+1];return hs[bb]+np.clip(.5*(l-r)/(l-2*q+r-1e-9),-.5,.5)*(hs[1]-hs[0]),ok,tx
h1,o1,tx=meas(range(0,n,2));h2,o2,_=meas(range(1,n,2));tr=KT(X)
# c) 明暗と色のむら：正面寄りの写真で、2〜8 mm の帯のむら
def band():
    L=np.full((n,len(X)),np.nan);A=L.copy()
    for k in range(n):
        s=fx*.001/np.linalg.norm(t0[k]-C0);B=cv2.GaussianBlur(lab[k],(0,0),max(.6,s*.7))-cv2.GaussianBlur(lab[k],(0,0),s*4);u,w,z=vw.proj(X,k);V=t[k]-X;cs=(V*d).sum(1)/np.linalg.norm(V,axis=1);m=(cs>.6)&(u>9)&(w>9)&(u<1270)&(w<710);q=B[w[m].astype(int),u[m].astype(int)];L[k,m]=q[:,0];A[k,m]=np.hypot(q[:,1],q[:,2])
    return L,A
L,A=band()
print('区画  | 特徴点/cm² 標準・弱い点も | 測れた%% | 起伏 rms mm 全部・両半分で共通の分 | 明るさのむら L* ・色のむら ab')
rows=[]
for q in np.array([0,2,4,6,1,3,5,7]):
    m=c==q;b=m&o1&o2;H1,H2=h1*1e3,h2*1e3
    # 5 mm の範囲の中央を引いて土台のずれを除く
    P=np.nonzero(b)[0];e1=e2=np.zeros(0)
    if len(P)>50:
        T_=KT(X[P]);nb=T_.query_ball_point(X[P],.007);a1=np.array([H1[P[j]].mean() for j in nb]);a2=np.array([H2[P[j]].mean() for j in nb]);e1,e2=H1[P]-a1,H2[P]-a2;cl_=lambda z:np.clip(z,-2.5,2.5);e1,e2=cl_(e1),cl_(e2)
    s=np.sqrt((e1**2).mean()) if len(e1) else np.nan;cv_=np.sqrt(max(0,(e1*e2).mean())) if len(e1) else np.nan
    print('%-6s | %5.1f %6.1f | %3.0f | %.2f %.2f 相関 %.2f | %.2f %.2f'%(NAMES[q],dl[q],dw[q],100*b[m].mean(),s,cv_,np.corrcoef(e1,e2)[0,1] if len(e1) else np.nan,np.nanstd(L[:,m]),np.sqrt(np.nanmean(A[:,m]**2))))
np.savez('mix.npz',X=X,d=d,c=c,h1=h1,h2=h2,o1=o1,o2=o2,tx=tx,L=np.nanstd(L,0),A=np.nanmean(A,0))
