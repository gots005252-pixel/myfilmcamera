# 面ごとに 2 枚の組で平面掃引（前・背・左・右・天）。tools/scan3d/relief/pairs.py の一般化
import sys; sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d/relief')
from common import load, Kmat, img, SD
import numpy as np, cv2, pickle, itertools, json
P,kk=load(); W=960; HH=540; K,_=Kmat(kk,W)
X0,X1,Y0,Y1,Z0,Z1=-.0880,.0473,.0227,.2117,-.0554,.0636
cx,cy,cz=(X0+X1)/2,(Y0+Y1)/2,(Z0+Z1)/2; hx,hy,hz=(X1-X0)/2,(Y1-Y0)/2,(Z1-Z0)/2
FACES={'front':((cx,cy,Z1),(0,0,1),(1,0,0),(0,1,0),hx,hy),'back':((cx,cy,Z0),(0,0,-1),(-1,0,0),(0,1,0),hx,hy),
 'left':((X0,cy,cz),(-1,0,0),(0,0,1),(0,1,0),hz,hy),'right':((X1,cy,cz),(1,0,0),(0,0,-1),(0,1,0),hz,hy),'top':((cx,Y1,cz),(0,1,0),(1,0,0),(0,0,-1),hx,hz)}
face=sys.argv[1]; c,n,e1,e2,hu,hv=[np.array(x,float) if isinstance(x,tuple) else x for x in FACES[face]]
res=.001; us=np.arange(-hu,hu,res); vs=np.arange(hv,-hv,-res); U,V=np.meshgrid(us,vs)
pts=c+U[...,None]*e1+V[...,None]*e2
S=json.load(open(SD+'scan.json')); TT={p['file']:p['timeNs']/1e9 for p in S['photos']}
cache={}
def gray(k):
    if k not in cache: cache[k]=cv2.cvtColor(img(k,W),cv2.COLOR_BGR2GRAY).astype(np.float32)
    return cache[k]
def proj(k,p):
    R,t=P[k]; pc=(p.reshape(-1,3)-t)@R; z=pc[:,2]; x=pc[:,0]/z; y=pc[:,1]/z
    r2=x*x+y*y; dd=1+kk[4]*r2+kk[5]*r2*r2
    return K[0,0]*x*dd+K[0,2], K[1,1]*y*dd+K[1,2], z
def warpc(k,p):
    u,v,z=proj(k,p); sh=p.shape[:2]
    o=cv2.remap(gray(k),u.reshape(sh).astype(np.float32),v.reshape(sh).astype(np.float32),cv2.INTER_LINEAR,borderMode=cv2.BORDER_CONSTANT,borderValue=0)
    return o,((z>.02)&(u>3)&(u<W-4)&(v>3)&(v<HH-4)).reshape(sh)
def bf(a): return cv2.boxFilter(a,-1,(7,7),borderType=cv2.BORDER_REPLICATE)
cand=[]
for k,(R,t) in P.items():
    v=t-c; cs=n@v/np.linalg.norm(v)
    if cs<.6: continue
    _,ok=warpc(k,pts[::10,::10]) if False else (None,None)
    u,vv,z=proj(k,pts[::8,::8]); cov=np.mean((z>.02)&(u>0)&(u<W)&(vv>0)&(vv<HH))
    if cov>=.9: cand.append(k)
def ang(a,b): return np.degrees(np.arccos(np.clip((np.trace(P[a][0].T@P[b][0])-1)/2,-1,1)))
pairs=[(a,b) for a,b in itertools.combinations(cand,2) if .03<=np.linalg.norm(P[a][1]-P[b][1])<=.15 and 3<=ang(a,b)<=35]
# 多すぎるときは同じ周（時間差 5 s 未満）を全部、残りを間引く
sh=[p for p in pairs if abs(TT[p[0]]-TT[p[1]])<5]; lg=[p for p in pairs if abs(TT[p[0]]-TT[p[1]])>=5]
lg=lg[::max(1,len(lg)//max(1,25-len(sh)))][:max(0,25-len(sh))]; pairs=sh+lg
print(face,'cands',len(cand),'pairs',len(pairs),'(same lap %d)'%len(sh),flush=True)
hs=np.arange(-40,31); out=[]
for a,b in pairs:
    cost=np.full((len(hs),)+pts.shape[:2],-1,np.float32); tex=None
    for i,h in enumerate(hs):
        p=pts+h*1e-3*n; r,okr=warpc(a,p); g,okg=warpc(b,p)
        mr=bf(r); vr=bf(r*r)-mr*mr; mg=bf(g); vg=bf(g*g)-mg*mg; cv=bf(r*g)-mr*mg
        cost[i]=np.where(okr&okg&(vr>4)&(vg>4),cv/np.sqrt(np.maximum(vr*vg,1e-3)),-1)
    best=cost.argmax(0); cf=cost.max(0)
    bi=np.clip(best,1,len(hs)-2); rr,cc=np.indices(best.shape)
    q0,q1,q2=cost[bi-1,rr,cc],cost[bi,rr,cc],cost[bi+1,rr,cc]; den=q0-2*q1+q2
    with np.errstate(all='ignore'): off=np.clip(np.where(np.abs(den)>1e-6,.5*(q0-q2)/den,0),-.5,.5)
    Hm=np.where((cf>0.5)&(best>0)&(best<len(hs)-1),hs[bi]+off,np.nan).astype(np.float32)
    ra,_=warpc(a,pts); rb,_=warpc(b,pts); _,_,za=proj(a,pts)
    out.append(dict(a=a,b=b,B=float(np.linalg.norm(P[a][1]-P[b][1])),ang=float(ang(a,b)),dt=abs(TT[a]-TT[b]),Z=float(np.median(za)),H=Hm,
        Ia=ra.astype(np.float16),Ib=rb.astype(np.float16),tex=np.sqrt(np.maximum(bf(ra*ra)-bf(ra)**2,0)).astype(np.float16)))
pickle.dump(dict(pairs=out,face=face,res=res),open(f'/home/claude/ana/face_{face}.pkl','wb'))
print(face,'done',flush=True)
