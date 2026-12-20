# 前面の平面掃引を「2 枚の組ごと」に行い、誤差を分解する材料を保存する
import sys; sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d/relief')
from common import *
import pickle, itertools, json
P,kk=load(); W=960; HH=540
side=sys.argv[1] if len(sys.argv)>1 else 'front'
n,d=(FN,FD) if side=='front' else (BN,BD)
res=.001; x0,x1,y0,y1=-.09,.05,.02,.22
pts=grid(n,d,x0,x1,y0,y1,res)
K,_=Kmat(kk,W)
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
    ok=(z>.02)&(u>3)&(u<W-4)&(v>3)&(v<HH-4)
    return o,ok.reshape(sh)
def bf(a): return cv2.boxFilter(a,-1,(7,7),borderType=cv2.BORDER_REPLICATE)
ks,c=pick_pairs(P,n,d,cmin=.6); cosd=dict(ks)
ks=[a for a,_ in ks if cover(a,P,kk,n,d)>=.9]
def ang(a,b): return np.degrees(np.arccos(np.clip((np.trace(P[a][0].T@P[b][0])-1)/2,-1,1)))
pairs=[(a,b) for a,b in itertools.combinations(ks,2) if .03<=np.linalg.norm(P[a][1]-P[b][1])<=.15 and 3<=ang(a,b)<=35]
print('cands',len(ks),'pairs',len(pairs),flush=True)
hs=np.arange(-40,31)
out=[]
for a,b in pairs:
    cost=np.full((len(hs),)+pts.shape[:2],-1,np.float32)
    for i,h in enumerate(hs):
        p=pts+h*1e-3*n
        r,okr=warpc(a,p); g,okg=warpc(b,p)
        mr=bf(r); vr=bf(r*r)-mr*mr; mg=bf(g); vg=bf(g*g)-mg*mg; cv=bf(r*g)-mr*mg
        z=cv/np.sqrt(np.maximum(vr*vg,1e-3))
        cost[i]=np.where(okr&okg&(vr>4)&(vg>4),z,-1)
    best=cost.argmax(0); cf=cost.max(0)
    bi=np.clip(best,1,len(hs)-2); rr,cc=np.indices(best.shape)
    q0,q1,q2=cost[bi-1,rr,cc],cost[bi,rr,cc],cost[bi+1,rr,cc]
    den=q0-2*q1+q2; off=np.clip(np.where(np.abs(den)>1e-6,.5*(q0-q2)/den,0),-.5,.5)
    Hm=np.where((cf>0.5)&(best>0)&(best<len(hs)-1),hs[bi]+off,np.nan).astype(np.float32)
    ra,_=warpc(a,pts); rb,_=warpc(b,pts); ua,va,za=proj(a,pts)
    out.append(dict(a=a,b=b,B=float(np.linalg.norm(P[a][1]-P[b][1])),ang=float(ang(a,b)),dt=abs(TT[a]-TT[b]),
        Z=float(np.median(za)),H=Hm,cf=cf.astype(np.float16),Ia=ra.astype(np.float16),Ib=rb.astype(np.float16),
        ua=ua.reshape(pts.shape[:2]).astype(np.float16),va=va.reshape(pts.shape[:2]).astype(np.float16),
        tex=np.sqrt(np.maximum(bf(ra*ra)-bf(ra)**2,0)).astype(np.float16)))
    print(a[-8:-4],b[-8:-4],'B %.1f cm ang %.0f valid %.2f'%(out[-1]['B']*100,out[-1]['ang'],np.isfinite(Hm).mean()),flush=True)
pickle.dump(dict(pairs=out,x0=x0,y1=y1,res=res,n=n,d=d),open(f'/home/claude/ana/pairs_{side}.pkl','wb'))
