# 2D の形（写真 3 枚の平均）を固定して高さを多視点で掃引し、実際の写真に各部品を各高さで投影して描く
import sys,numpy as np,cv2,json;sys.path.insert(0,__import__('os').path.dirname(__file__))
from pfit import cost,to3d,P,proj,img,VW,circle
from shapes2 import oct2,trap4
R=json.load(open('fit2d.json'));O=np.array(R['oct'][1:])[:,:6].mean(0);T=np.array(R['trap'][1:])[:,:5].mean(0)
F3=json.load(open('fit3.json'));out={'octagon_2d':O.round(2).tolist(),'trap_2d':T.round(2).tolist()}
for nm,xy in (('octagon',oct2(O)),('trap',trap4(T,60))):
    hs=np.arange(-6,10.5,0.5);pr=np.array([cost(xy,h) for h in hs]);i=pr.argmin()
    out[nm+'_h']=float(hs[i]);out[nm+'_hprof']=[(float(a),round(b,3)) for a,b in zip(hs[::2],pr[::2])];print(nm,'h',hs[i],'cost',round(pr[i],3),'prof',out[nm+'_hprof'],flush=True)
json.dump(out,open('fit8.json','w'))
# 実写への投影（正面寄り 2 枚）
for k in (VW[10],VW[13]):
    c=cv2.cvtColor(cv2.createCLAHE(3,(8,8)).apply(img(k)),cv2.COLOR_GRAY2BGR)
    def draw(xy,h,col,t=2):
        uv,_=proj(P[k],to3d(xy,h));cv2.polylines(c,[uv.astype(np.int32)],True,col,t)
    draw(oct2(O),out['octagon_h'],(0,255,0),2)
    tr=trap4(T,60);[draw(tr[i*60:(i+1)*60],out['trap_h'],(0,200,255),2) for i in range(4)]
    for s in F3['screws']:draw(circle(s['head']['p']),s['head']['h'],(0,255,0),1)
    for r in F3['rings']:
        if r['cost']<0.55:draw(circle(r['p']),r['h'],(255,0,255),1)
    uv,_=proj(P[k],to3d(np.array([[0,0],[135.9,125]]),0));x0,y0=np.maximum(uv.min(0).astype(int)-20,0);x1,y1=uv.max(0).astype(int)+20
    cv2.imwrite(f'real_{P[k]["file"][-8:-4]}.jpg',c[y0:y1,x0:x1]);print('saved',P[k]['file'])
