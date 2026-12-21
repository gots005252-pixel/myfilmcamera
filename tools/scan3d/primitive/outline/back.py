# 背面：端子の穴（同心円の段＋端子台）と、フック掛けの金具（円板・鍵穴・ねじ 2 本）
import os;os.environ['FACE']='w0'
import sys,numpy as np,json;sys.path.insert(0,'.')
from pfitf import *
print('views',len(VW))
out={}
# 1) 大穴：中心を当て直し、半径×高さの掃引
c0=fit('大穴の縁',circle,[39.8,67.0,28.5],0)
ca,cb=c0['p'][:2]
rs=np.arange(6,33,0.5);hs=np.arange(-40,4,1.0)
M=np.array([[cost(circle([ca,cb,r],N=int(max(60,r*6))),h) for r in rs] for h in hs]);np.save('back_rings.npy',M)
bh=M.min(0);hh=hs[M.argmin(0)];nl=np.percentile(M,20)
pk=[(float(rs[i]),float(hh[i]),round(float(bh[i]),3)) for i in range(len(rs)) if bh[i]==bh[max(0,i-3):i+4].min() and bh[i]<nl]
out['big']=dict(edge=c0,rings=pk);print('BIG center',round(ca,2),round(cb,2),'rings (r,h,cost)',pk,flush=True)
# 2) 端子台：長方形（中心・幅・高さ・回転）を深さ −30〜−5 で
best=None
for h0 in(-25,-18,-12,-6):
    for w,hgt in((24,16),(20,12),(28,20)):
        x=fit('端子台',lambda p:poly(np.array([[-1,-1],[1,-1],[1,1],[-1,1]])*np.array([p[2],p[3]])/2@np.array([[np.cos(np.radians(p[4])),np.sin(np.radians(p[4]))],[-np.sin(np.radians(p[4])),np.cos(np.radians(p[4]))]])+[p[0],p[1]],160),[ca,cb,w,hgt,2],h0)
        if best is None or x['cost']<best['cost']:best=x
out['terminal']=best;print('TERM',best['p'],best['h'],best['cost'],best['odd'],flush=True)
# 3) フック掛けの金具：円板、中央の穴、ねじ 2 本（円板の中心に対称）
d=fit('金具の円板',circle,[141.8,66.1,15.0],1);da,db=d['p'][:2]
kh=min((fit('鍵穴の丸',circle,[da+dy,db,r],h) for dy in(-4,0,4) for r in(2.5,4) for h in(0,-3)),key=lambda x:x['cost'])
sc=min((fit('ねじ 2 本',lambda p:np.vstack([circle([da+p[0]*np.cos(np.radians(p[1])),db+p[0]*np.sin(np.radians(p[1])),p[2]]),circle([da-p[0]*np.cos(np.radians(p[1])),db-p[0]*np.sin(np.radians(p[1])),p[2]])]),[10,th,2.2],1) for th in(0,90)),key=lambda x:x['cost'])
out['hook']=dict(disc=d,keyhole=kh,screws=sc)
print('HOOK disc',d['p'],d['h'],d['cost'],'| keyhole',kh['p'],kh['h'],kh['cost'],'| screws (dist,angle,r)',sc['p'],sc['h'],sc['cost'],flush=True)
print('null',null(30,3).round(3))
json.dump(out,open('back_fit.json','w'),ensure_ascii=False,default=float)
