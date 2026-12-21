# 固定金具の八角形・ねじ（頭の円＋六角穴）・ユニットの輪（中心を自由に）→ 中心の並びで軸の傾き
import sys,numpy as np,json;sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
def octa(p,N=200):  # 長方形の 4 隅を c だけ 45° に切った八角形、回転 th（度）
    cx,cy,w,h,c,th=p[:6];c=np.clip(c,1,min(w,h)/2-1);a,b=w/2,h/2
    V=np.array([[a-c,-b],[a,-b+c],[a,b-c],[a-c,b],[-a+c,b],[-a,b-c],[-a,-b+c],[-a+c,-b]])
    t=np.radians(th);R=np.array([[np.cos(t),-np.sin(t)],[np.sin(t),np.cos(t)]]);return poly(V@R.T+[cx,cy],N)
def hexa(p,N=60):
    cx,cy,s,th=p[:4];s=max(s,0.6);t=np.radians(th+np.arange(6)*60);return poly(np.c_[cx+s*np.cos(t),cy+s*np.sin(t)],N)
out={}
best=None
for c in (8,11,14):
    x=fit(f'金具 八角形 c{c}',octa,[68,58,103,103,c,0],3)
    if best is None or x['cost']<best['cost']:best=x
out['octagon']=best;print('OCT',best['p'],best['h'],best['cost'],flush=True)
scr=[]
for nm,xy in (('左上',[29.5,22.25]),('右上',[105.35,22.33]),('左下',[29.53,98.23]),('右下',[106.09,98.78])):
    head=fit(f'ねじの頭 {nm}',circle,xy+[3.9],1)
    hb=None
    for th in (0,20,40):
        x=fit(f'六角穴 {nm} th{th}',hexa,head['p'][:2]+[1.3,th],head['h'])
        if hb is None or x['cost']<hb['cost']:hb=x
    scr.append(dict(name=nm,head=head,hexsocket=hb));print('SCREW',nm,head['p'],head['h'],head['cost'],'| hex',hb['p'],hb['h'],hb['cost'],flush=True)
out['screws']=scr
rings=[]
for r,h in ((48.6,2),(47.4,2),(44.9,4),(29,-4),(13.4,-14),(9.1,-16),(5.9,-12)):
    x=fit(f'輪 r{r}',circle,[68.1,59.9,r],h);rings.append(x);print('RING',x['p'],x['h'],x['cost'],flush=True)
out['rings']=rings
json.dump(out,open('fit3.json','w'),ensure_ascii=False,indent=0)
