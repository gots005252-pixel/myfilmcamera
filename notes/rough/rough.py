import numpy as np,sys
from scipy.spatial import cKDTree as KT
print('物  格子mm  測れた%  模様弱い%  見えない等%  | 場所ごとの測れた割合 1割/中央/9割 | 測れた所のざらつき mm 1割/中央/9割 (格子比 中央) 当てはめ雑音mm')
for n,st in(('sm',1.625),('A',1.5),('R',5.565),('F',6.33)):
    a=np.loadtxt('/home/claude/dw_%s.txt'%n);X=a[:,:3]*1e3;N=a[:,3:6];w=a[:,6];m=a[:,7]*1e3;t=a[:,8];ok=w>0
    tr=KT(X);rng=np.random.default_rng(0);c=rng.choice(len(X),min(1500,len(X)),False);R=6*st;sh=[];ro=[];nz=[]
    for i in c:
        j=np.array(tr.query_ball_point(X[i],R));j=j[(N[j]@N[i])>.6];seen=j[t[j]>=0]
        if len(seen)<30: continue
        sh.append(ok[seen].mean());k=j[ok[j]]
        if len(k)<30 or ok[seen].mean()<.4: continue
        P=X[k]+m[k,None]*N[k]-X[i];n_=N[i];e=np.cross(n_,[0,1,0] if abs(n_[1])<.9 else [1,0,0]);e/=np.linalg.norm(e);g=np.cross(n_,e);u,v,h=P@e/R,P@g/R,P@n_
        B=np.stack([u*0+1,u,v,u*u,u*v,v*v],1);W=np.ones(len(h))
        for _ in range(5): x=np.linalg.lstsq(B*W[:,None],h*W,rcond=None)[0];r=h-B@x;s=1.48*np.median(abs(r))+1e-4;W=1/np.sqrt(1+(r/(2*s))**2)
        q=KT(P).query(P,2)[1][:,1];ro.append(s);nz.append(1.48*np.median(abs(r-r[q]))/1.414)
    f=lambda z:' / '.join('%.2f'%q for q in np.percentile(z,[10,50,90])) if len(z) else '-'
    print(n,st,'%.0f'%(100*ok.mean()),'%.0f'%(100*((t>=0)&(t<4)).mean()),'%.0f'%(100*(t<0).mean()),'|',f(sh),'|',f(ro),'(%.2f)'%(np.median(ro)/st) if ro else '-','%.2f'%np.median(nz) if nz else '-',len(ro))
