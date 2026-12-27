import numpy as np,json,re,subprocess
def floor(p,c,s,pr):
    d=((p[:,0]-c[0])**2+(p[:,2]-c[2])**2);y=p[:,1];k=(d<=4*s*s)&(d>=s*s/4)&(abs(y-pr)<.08);y=y[k]
    if len(y)<40:return np.nan,0
    h=np.bincount(((y-pr+.08)/.002).astype(int),minlength=82);w=np.convolve(h,np.ones(5),'same');yc=pr-.08+(w.argmax()+.5)*.002;q=y[abs(y-yc)<=.004];return np.median(q),len(q)
def wf(p,c,s,pr,W):
    d=((p[:,0]-c[0])**2+(p[:,2]-c[2])**2);y=p[:,1];k=(d<=4*s*s)&(d>=s*s/4)&(abs(y-pr)<.08);y=y[k];w=W[k]
    if len(y)<40:return np.nan
    h=np.bincount(((y-pr+.08)/.002).astype(int),weights=w,minlength=82);H=np.convolve(h,np.ones(5),'same');yc=pr-.08+(H.argmax()+.5)*.002;n=abs(y-yc)<=.004;q,v=y[n],w[n];o=np.argsort(q);return q[o][np.searchsorted(np.cumsum(v[o]),v.sum()/2)]
rng=np.random.default_rng(1)
for nm,d,j in(('S','tS2','S/scan.json'),('F','tF2','S2/Scan_20261223_123932/scan.json'),('M','tM2','S3/Scan_20261223_225450/scan.json')):
    t=open(j).read();b=re.search(r'"center":\s*\[([^\]]*)\],\s*"size":\s*([0-9.]+)',t);c=[float(v) for v in b[1].split(',')];s=float(b[2])
    p=np.loadtxt(d+'/now/pts.txt');sg=p[:,6]*1e3*np.maximum(p[:,7],.35);ok=p[:,5]<2;p,sg=p[ok],sg[ok]
    pr=floor(p,c,s,0)[0]; pr=0 if np.isnan(pr) else pr
    print('==',nm,'点',len(p),'1mm以下 %.0f%% 3mm以下 %.0f%% 6mm以下 %.0f%%'%tuple(100*(sg<=x).mean() for x in(1,3,6)), 'box底 %.2f'%(np.loadtxt('tS2/now/box.txt')[:,1].min()*1e3) if nm=='S' else '')
    n=p[:,3]
    cl=lambda *b:np.searchsorted(b,sg)
    V={'1段（今）':np.ones(len(sg)),'2段 1mm':np.array([1,.06])[cl(1)],'3段 1・3mm':np.array([1,.25,.04])[cl(1,3)],'4段 1・3・6':np.array([1,.25,.06,.02])[cl(1,3,6)],'連続':1/(1+(sg/.8)**2),'3枚以上だけ':(n>=3)*1.+1e-9}
    for lab,W in V.items():
        r=[]
        for _ in range(300): k=rng.random(len(p))<.1; r.append(wf(p[k],c,s,0,W[k])*1e3)
        r=np.array(r);print('  %-10s 高さ %.2f  1割の点：中央 %.2f ばらつき %.2f'%(lab,wf(p,c,s,0,W)*1e3,np.median(r),r.std()), '半径別',[ '%.1f'%(wf(p,c,s*f,0,W)*1e3) for f in (.7,1,1.4)])
