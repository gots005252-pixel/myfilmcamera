# 前面の縦の縁（左・右）と天板側の縁：円弧（半径 R、前の面 zf）の輪郭線を、その縁が輪郭になる写真で当てはめ。
# 溝：正面寄りの写真で、縁から 0〜20 mm 内側の線を位置×深さで掃引
import sys,io,contextlib,json;sys.path.insert(0,'.')
with contextlib.redirect_stdout(io.StringIO()):
    import aaxis as A0
import numpy as np,cv2
def c3(X,views,minfrac=0.3):
    r=[];Xw=A0.W3(X)
    for k in views:
        uv,z=A0.proj(A0.P[k],Xw);gx,gy=A0.gr(k);ok=(uv[:,0]>2)&(uv[:,0]<gx.shape[1]-3)&(uv[:,1]>2)&(uv[:,1]<gx.shape[0]-3)&(z>0)
        if ok.mean()<minfrac:continue
        t=np.gradient(uv,axis=0);t/=np.linalg.norm(t,axis=1)[:,None]+1e-9
        A=cv2.remap(gx,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0];B=cv2.remap(gy,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
        r.append(np.minimum(np.abs(-A*t[ok,1]+B*t[ok,0]),1))
    return 1-float(np.mean(np.concatenate(r))) if r else 1.0
from scipy.optimize import minimize
P=A0.P;Wd,Hd=135.9,183.5
cams={k:np.array([(P[k]['t']-A0.o)@A0.e1*1000,(P[k]['t']-A0.o)@(A0.eb/np.linalg.norm(A0.eb))*1000,(P[k]['t']-A0.o)@A0.n*1000]) for k in range(len(P))}
# 縁ごとの 2D 断面座標：s＝縁から内側への距離、z＝手前。写真の位置も同じ断面に
EDG={'左':dict(s=lambda c:-c[0],line=lambda s,z:np.c_[np.full(80,s),np.linspace(25,165,80),np.full(80,z)]),
     '右':dict(s=lambda c:c[0]-Wd,line=lambda s,z:np.c_[np.full(80,Wd-s),np.linspace(25,165,80),np.full(80,z)]),
     '天':dict(s=lambda c:c[1]-Hd,line=lambda s,z:np.c_[np.linspace(20,116,80),np.full(80,Hd-s),np.full(80,z)])}
def sil(R,zf,cs,cz):
    # 円の中心 (R, zf-R)（s,z 断面、外側が s<0）。写真 (cs,cz) から引いた接線の接点のうち、縁の 1/4 円（s≤R, z≥zf-R）
    ce=np.array([R,zf-R]);q=np.array([-cs,cz])-ce   # 外側を −s にとる
    q=np.array([cs,cz])-ce;d=np.linalg.norm(q)
    if d<=R:return None
    a=np.arccos(R/d);b=np.arctan2(q[1],q[0]);best=None
    for t in(b+a,b-a):
        p=ce+R*np.array([np.cos(t),np.sin(t)])
        if p[0]<=R+1e-6 and p[1]>=zf-R-1e-6:best=p
    return best
res={}
for nm,E in EDG.items():
    vs=[k for k in range(len(P)) if -E['s'](cams[k])>20 and cams[k][2]>20]   # 縁が背景に対する輪郭になる写真（縁より内側の前から）
    # 断面座標：s 内側＋、写真の s は外側が負
    def f(p):
        R,zf=p;r=[]
        if R<0.5:return 1
        for k in vs:
            c=cams[k];cs=-E['s'](c);pt=sil(R,zf,cs,c[2])
            if pt is None:continue
            r.append(c3(E['line'](pt[0],pt[1]),[k]))
        return np.mean(r) if len(r)>3 else 1
    grid=[(f([R,zf]),R,zf) for R in(2,4,6,8,10,12,15) for zf in(-6,-4,-2,0,1,2)];grid.sort()
    best=min((minimize(f,[g[1],g[2]],method='Nelder-Mead',options=dict(initial_simplex=[[g[1],g[2]],[g[1]+1.5,g[2]],[g[1],g[2]+1]])) for g in grid[:3]),key=lambda r:r.fun)
    R,zf=best.x;res[nm]=dict(R=round(R,2),zf=round(zf,2),cost=round(best.fun,3),views=len(vs),sens={f'R{d:+d}':round(f([R+d,zf]),3) for d in(-2,2)},grid=[(round(g[0],3),g[1],g[2]) for g in grid[:3]])
    print(nm,res[nm],flush=True)
    # 溝：正面寄りの写真で、内側 0〜20 mm の線を深さ 0〜−6 で掃引
    VF=[k for k in range(len(P)) if A0.az(k)[1]>0.6]
    M=np.array([[c3(E['line'](s,z),VF) for s in np.arange(0,20.01,0.25)] for z in(1,0,-1,-2,-3,-4,-6,-9)])
    b=M.min(0);ss=np.arange(0,20.01,0.25);pk=[(round(b[i],3),float(ss[i]),[1,0,-1,-2,-3,-4,-6,-9][M[:,i].argmin()]) for i in range(1,len(b)-1) if b[i]<=b[max(0,i-3):i+4].min() and b[i]<0.6]
    res[nm]['groove_lines']=pk;print(nm,'溝の候補（値, 内側 mm, 深さ）',pk,flush=True)
json.dump(res,open('fillet.json','w'),ensure_ascii=False,default=float)
