import numpy as np
O=np.loadtxt('/home/claude/hH1/obs.txt'); I=open('/home/claude/hH1/intr.txt').read().split()
fx,fy,cx,cy,k1,k2=map(float,I[:6])
L=open('/home/claude/hH1/poses.txt').read().strip().split('\n')[:-1]
P=[(np.array(l.split()[1:10],float).reshape(3,3),np.array(l.split()[10:13],float)) for l in L]
names=[l.split()[0] for l in L]
allr=[];rows=[]
for i in range(len(P)):
    o=O[O[:,0]==i]
    if len(o)<30: continue
    R,t=P[i]; pc=(o[:,3:6]-t)@R; x=pc[:,0]/pc[:,2]; y=pc[:,1]/pc[:,2]; r2=x*x+y*y; dd=1+k1*r2+k2*r2*r2
    u=fx*x*dd+cx; v=fy*y*dd+cy; du=o[:,1]-u; dv=o[:,2]-v
    ok=np.hypot(du,dv)<8; du,dv,u,v=du[ok],dv[ok],u[ok],v[ok]
    xu=(u-cx)/640; yv=(v-cy)/640; n=len(du); Z=np.zeros(n);E=np.ones(n)
    A=np.r_[np.c_[E,Z,xu,yv,Z],np.c_[Z,E,yv,Z,yv]]; b=np.r_[du,dv]
    c,*_=np.linalg.lstsq(A,b,rcond=None); rr=b-A@c
    rows.append((names[i],np.sqrt(np.mean(b**2)),np.sqrt(np.mean(rr**2)),c[2]*640/640*100/ (1) ,c[3],c[4]))
    allr.append(np.c_[np.hypot(u-cx,v-cy)/640,du*(u-cx)/np.maximum(np.hypot(u-cx,v-cy),1)+dv*(v-cy)/np.maximum(np.hypot(u-cx,v-cy),1)])
rows=np.array([r[1:] for r in rows],float); nm=[r for r in names]
s=rows[:,2]/640*100  # 端(640px)での px → 画角の変化 %
print('写真 %d 枚 再投影の誤差 RMS px@1280：中央値 %.2f → 倍率と行のずれを写真ごとに許すと %.2f'%(len(rows),np.median(rows[:,0]),np.median(rows[:,1])))
print('写真ごとの倍率（画角）の変化 %%: p10 %.2f p50 %.2f p90 %.2f  → 端での px@1280: p90 |%.1f|'%(*np.percentile(s,[10,50,90]),np.percentile(np.abs(rows[:,2]),90)))
print('行に比例するずれ（ローリングシャッター）端から端の px@1280：p50 %.2f p90 %.2f'%tuple(np.percentile(np.abs(rows[:,4])*2*360/640,[50,90])))
a=np.concatenate(allr)
for lo,hi in [(0,.2),(.2,.4),(.4,.6),(.6,.8),(.8,1.2)]:
    k=(a[:,0]>=lo)&(a[:,0]<hi); print('  中心から %.1f〜%.1f：半径方向の残り 平均 %+.2f px (%d 点)'%(lo,hi,a[k,1].mean(),k.sum()))
