import numpy as np,json,re,subprocess
def floor(p,c,s,pr):
    d=((p[:,0]-c[0])**2+(p[:,2]-c[2])**2);y=p[:,1];k=(d<=4*s*s)&(d>=s*s/4)&(abs(y-pr)<.08);y=y[k]
    if len(y)<40:return np.nan,0
    h=np.bincount(((y-pr+.08)/.002).astype(int),minlength=82);w=np.convolve(h,np.ones(5),'same');yc=pr-.08+(w.argmax()+.5)*.002;q=y[abs(y-yc)<=.004];return np.median(q),len(q)
rng=np.random.default_rng(1)
for nm,d,j in(('S','tS2','S/scan.json'),('F','tF2','S2/Scan_20261223_123932/scan.json'),('M','tM2','S3/Scan_20261223_225450/scan.json')):
    t=open(j).read();b=re.search(r'"center":\s*\[([^\]]*)\],\s*"size":\s*([0-9.]+)',t);c=[float(v) for v in b[1].split(',')];s=float(b[2])
    p=np.loadtxt(d+'/now/pts.txt');sg=p[:,6]*1e3*np.maximum(p[:,7],.35);ok=p[:,5]<2;p,sg=p[ok],sg[ok]
    pr=floor(p,c,s,0)[0]; pr=0 if np.isnan(pr) else pr
    print('==',nm,'点',len(p),'1mm以下 %.0f%% 3mm以下 %.0f%% 6mm以下 %.0f%%'%tuple(100*(sg<=x).mean() for x in(1,3,6)), 'box底 %.2f'%(np.loadtxt('tS2/now/box.txt')[:,1].min()*1e3) if nm=='S' else '')
    for lab,m in(('全部',sg<1e9),('6mm以下',sg<=6),('3mm以下',sg<=3),('1mm以下',sg<=1)):
        q=p[m];y,n=floor(q,c,s,0);r=[floor(q[rng.random(len(q))<.1],c,s,0)[0]*1e3 for _ in range(300)];r=np.array(r);print('  床 %-7s 高さ %.2f mm（%d 点） 1割の点で求めたときのばらつき %.2f mm 失敗 %d/300'%(lab,y*1e3,n,np.nanstd(r),np.isnan(r).sum()))
        e=q[(np.hypot(q[:,0]-c[0],q[:,2]-c[2])<2*s)&(abs(q[:,1]-y)<.03)][:,1]*1e3-y*1e3; print('     床±30mmの点の散らばり：±2mm内 %.0f%%  8mm超 %.0f%%'%(100*(abs(e)<2).mean(),100*(abs(e)>8).mean()))
