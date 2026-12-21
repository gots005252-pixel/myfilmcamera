# 床の映り込みで側面・背面の見え方の変化を説明できるか（Fresnel×床の明るさ）
import numpy as np,cv2,json
from common import faces,face_frame,photos,pose,D,proj,S,box_world
box=np.load('box.npy');C,F=faces(box)
def lin(g):return ((g/255.0+0.055)/1.055)**2.4
imgs={}
def img(k):
    if k not in imgs:imgs[k]=lin(cv2.resize(cv2.imread(D+photos[k]['file'],0),None,fx=S,fy=S,interpolation=cv2.INTER_AREA).astype(np.float32))
    return imgs[k]
def samp(k,uv):
    im=img(k);H,W=im.shape;ok=(uv[:,0]>1)&(uv[:,0]<W-2)&(uv[:,1]>1)&(uv[:,1]<H-2)
    v=np.full(len(uv),np.nan,np.float32)
    if ok.any():v[ok]=cv2.remap(im,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
    return v
NP=len(photos);cams=np.array([pose(p)[1] for p in photos])
# 箱の影絵（投影の凸包）を少し太らせて床の標本から外す
hulls={}
for k in range(NP):
    uv,z=proj(photos[k],C);hulls[k]=cv2.convexHull(uv.astype(np.float32))
def outside(k,uv,margin=12):
    h=hulls[k];return np.array([cv2.pointPolygonTest(h,(float(a),float(b)),True)<-margin for a,b in uv])
# 床の地図 y=0
g=np.arange(-0.6,0.6,0.005);GX,GZ=np.meshgrid(g,g);G=np.c_[GX.ravel(),np.zeros(GX.size),GZ.ravel()]
FL=np.full((NP,len(G)),np.nan,np.float32)
for k in range(NP):
    uv,z=proj(photos[k],G);v=samp(k,uv);v[z<0.05]=np.nan
    ok=~np.isnan(v);idx=np.where(ok)[0];o=outside(k,uv[idx]);v[idx[~o]]=np.nan;FL[k]=v
# 写真ごとの明るさの倍率（床の中央値に対する比）
med=np.nanmedian(FL,0);gain=np.array([np.nanmedian(FL[k]/med) for k in range(NP)])
FLc=FL/gain[:,None];floor=np.nanmedian(FLc,0).reshape(GX.shape);cnt=(~np.isnan(FLc)).sum(0).reshape(GX.shape)
floor[cnt<5]=np.nan
np.save('floor.npy',floor);cv2.imwrite('floor.png',np.nan_to_num(np.clip(floor**(1/2.2)*255,0,255)).astype(np.uint8))
def floorE(P):
    i=((P[:,2]+0.6)/0.005);j=((P[:,0]+0.6)/0.005)
    ok=(i>=0)&(i<len(g)-1)&(j>=0)&(j<len(g)-1);e=np.full(len(P),np.nan)
    e[ok]=cv2.remap(floor.astype(np.float32),j[ok,None].astype(np.float32),i[ok,None].astype(np.float32),cv2.INTER_LINEAR)[:,0]
    return e
res={};per={}
for fn in ['u0','u1','w0','w1','top']:
    idx=F[fn];o,ea,eb,n=face_frame(C,idx);La,Lb=np.linalg.norm(ea),np.linalg.norm(eb)
    a=np.arange(0.012,La-0.012,0.003);b=np.arange(0.012,Lb-0.012,0.003);AA,BB=np.meshgrid(a,b)
    X=o+np.outer(AA.ravel()/La,ea)+np.outer(BB.ravel()/Lb,eb)
    I=np.full((NP,len(X)),np.nan);E=np.full((NP,len(X)),np.nan);TH=np.full((NP,len(X)),np.nan)
    for k in range(NP):
        c=cams[k];v=c-X;dist=np.linalg.norm(v,axis=1);cs=(v@n)/dist
        if np.median(cs)<0.25:continue
        uv,z=proj(photos[k],X);I[k]=samp(k,uv)/gain[k]
        dv=-v/dist[:,None];r=dv-2*(dv@n)[:,None]*n
        s=np.where(r[:,1]<-1e-3,-X[:,1]/np.minimum(r[:,1],-1e-3),np.nan);P=X+s[:,None]*r
        E[k]=floorE(np.nan_to_num(P,nan=99));E[k][np.isnan(s)]=np.nan;TH[k]=cs
    # 画素ごとの中央値を引いて、Fresnel(Schlick)×床で説明できるか
    def fres(cs,F0):return F0+(1-F0)*(1-cs)**5
    m=~np.isnan(I)&~np.isnan(E)
    dI=I-np.nanmedian(I,0)
    best=None
    for F0 in [0.0,0.01,0.02,0.04,0.06,0.08,0.1,0.15,0.2,0.3]:
        pr=np.where(m,fres(TH,F0)*E,np.nan);dP=pr-np.nanmedian(pr,0)
        x=dP[m];y=dI[m]
        if len(x)<100:break
        k_=np.sum(x*y)/np.sum(x*x);r2=1-np.sum((y-k_*x)**2)/np.sum((y-y.mean())**2)
        if best is None or r2>best[1]:best=(F0,r2,k_,np.corrcoef(x,y)[0,1])
    hit=np.isnan(E)&~np.isnan(I)
    res[fn]=dict(samples=int(m.sum()),floor_hit_frac=float(m.sum()/max(1,(~np.isnan(I)).sum())),F0=best[0] if best else None,R2=round(best[1],3) if best else None,scale=round(best[2],3) if best else None,corr=round(best[3],3) if best else None,
                 diffuse_med=float(np.nanmedian(I)),var_explained_note='dI vs dPred')
    print(fn,res[fn],flush=True)
    np.savez_compressed(f'env_{fn}.npz',I=I,E=E,TH=TH,AA=AA,BB=BB)
json.dump(res,open('envrefl.json','w'),indent=1)
