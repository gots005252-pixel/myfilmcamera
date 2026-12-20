"""tex_diag.py の出力（diag.npz）の集計：アトラスと写真の中央値の差・明るさ／色味・面ごと・切れ端の境目の差。usage: tex_ana.py <out>/diag.npz"""
import numpy as np, cv2, sys
d=np.load(sys.argv[1]); VL,VC,VA,atl,chart,cen,n,area,F,P=[d[k] for k in 'VL VC VA atl chart cen n area F P'.split()]
nt,nv=VC.shape; vis=VC>0
nview=vis.sum(1); print('tris',nt,'views per tri med',np.median(nview),'zero',(nview==0).sum(),'<3',(nview<3).sum())
med=np.nanmedian(VL,1)
# per-view global brightness gain (L ratio vs tri median)
dLv=VL[:,:,0]-med[:,None,0]; gv=np.nanmedian(dLv,0); print('per-view L offset vs median: p10/p50/p90',np.nanpercentile(gv,[10,50,90]).round(1))
# spread across views (MAD, Lab dist)
dist=np.linalg.norm(VL-med[:,None,:],axis=2); spread=np.nanmedian(dist,1)
E=np.linalg.norm(atl-med,axis=1); dL=atl[:,0]-med[:,0]; dab=np.linalg.norm(atl[:,1:]-med[:,1:],axis=1)
w=area/area.sum()
def wm(x,m): m=m&np.isfinite(x); return (x[m]*w[m]).sum()/w[m].sum()
ok=np.isfinite(E)&(nview>=3)
print('atlas vs median dE: area-wt mean %.1f  med %.1f p90 %.1f | dL med %.1f  |dL| p90 %.1f  dab p90 %.1f'%(wm(E,ok),np.median(E[ok]),np.percentile(E[ok],90),np.median(dL[ok]),np.percentile(abs(dL[ok]),90),np.percentile(dab[ok],90)))
print('view spread (median dist of views to median) med %.1f p90 %.1f'%(np.median(spread[ok]),np.percentile(spread[ok],90)))
# box fit -> geometry error
y0=P[:,1].min(); mid=cen[np.abs(cen[:,1]-y0-0.09)<0.02]
(cx,cz),(a,b),ang=cv2.minAreaRect(mid[:,[0,2]].astype(np.float32)); th=np.radians(ang); c,s=np.cos(th),np.sin(th)
q=cen-[cx,0,cz]; u=q[:,0]*c+q[:,2]*s; ww=-q[:,0]*s+q[:,2]*c; yy=cen[:,1]-y0
half=np.array([max(a,b)/2,0.0945,min(a,b)/2]) if a>b else np.array([min(a,b)/2,0.0945,max(a,b)/2])
# use real dims oriented as rect
hw=np.array([a/2,0.0945,b/2]); L3=np.abs(np.stack([u,yy-0.0945,ww],1))-hw; gerr=np.abs(L3.max(1))*1000
print('rect a %.1f b %.1f mm'%(a*1000,b*1000))
for lo,hi in [(0,1.5),(1.5,3),(3,6),(6,99)]:
    m=ok&(gerr>=lo)&(gerr<hi); print('geom err %4.1f-%4.1f mm: area %.2f  atlas dE %.1f  spread %.1f  |dL| %.1f dab %.1f'%(lo,hi,w[m].sum(),wm(E,m),wm(spread,m),wm(abs(dL),m),wm(dab,m)))
# which face
ax=np.argmax(np.abs(n),1); face=np.where(ax==1,'top',np.where(ax==0,np.where(n[:,0]>0,'+x','-x'),np.where(n[:,2]>0,'+z','-z')))
for f in ['top','+x','-x','+z','-z']:
    m=ok&(face==f); print('%-3s area %.2f atlas dE %.1f spread %.1f |dL| %.1f dab %.1f geom p50 %.1f'%(f,w[m].sum(),wm(E,m),wm(spread,m),wm(abs(dL),m),wm(dab,m),np.median(gerr[m])))
# seams: adjacent tris across charts
from collections import defaultdict
ed=defaultdict(list)
for t in range(nt):
    for k in range(3):
        a_,b_=sorted((F[t,k],F[t,(k+1)%3])); ed[(a_,b_)].append(t)
same=[];cross=[]
for v in ed.values():
    if len(v)!=2: continue
    t1,t2=v; 
    if not(np.isfinite(atl[t1]).all() and np.isfinite(atl[t2]).all()): continue
    dd=np.linalg.norm(atl[t1]-atl[t2]); dm=np.linalg.norm(med[t1]-med[t2]) if np.isfinite(med[t1]).all() and np.isfinite(med[t2]).all() else np.nan
    (cross if chart[t1]!=chart[t2] else same).append((dd,dm))
same=np.array(same);cross=np.array(cross)
print('neighbor atlas dE: same chart %.1f (median-of-views %.1f) | across chart %.1f (median-of-views %.1f) | cross edges %d of %d'%(np.median(same[:,0]),np.nanmedian(same[:,1]),np.median(cross[:,0]),np.nanmedian(cross[:,1]),len(cross),len(cross)+len(same)))
cs=np.bincount(chart); print('charts',len(np.unique(chart)),'tris/chart: 1-tri charts',(cs==1).sum(),'<=3',(cs[cs>0]<=3).sum(),'largest',cs.max())
# chosen view quality: best cos among views vs ?
print('best cos per tri med %.2f; tris whose best cos<0.5: %.2f area'%(np.median(VC.max(1)[ok]),w[ok&(VC.max(1)<0.5)].sum()))
np.save(sys.argv[1].replace('diag.npz','E.npy'),np.c_[E,spread,gerr,dL,dab])
