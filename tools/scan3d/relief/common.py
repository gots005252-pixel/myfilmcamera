import sys, numpy as np, cv2, os
sys.path.insert(0,'/home/claude/repo/tools/scan3d')
PH='/home/claude/shots/Scan_20261220_091358/photos/'
def load():
    L=open('/home/claude/hH1/poses.txt').read().strip().split('\n')
    P={}
    for l in L[:-1]:
        s=l.split(); P[s[0]]=(np.array(s[1:10],float).reshape(3,3),np.array(s[10:13],float))
    k=[float(x) for x in L[-1].split()[1:]]
    return P,k
def Kmat(k,W):
    s=W/1280.; fx,fy,cx,cy,k1,k2=k
    return np.array([[fx*s,0,(cx+.5)*s-.5],[0,fy*s,(cy+.5)*s-.5],[0,0,1.]]),np.array([k1,k2,0,0.])
def nrm(n): n=np.array(n,float); return n/np.linalg.norm(n)
FN=nrm([0.01,0.01,1.0]); FD=-0.0636
BN=nrm([0.01,0,-1.0]); BD=-0.0544
def plane_frame(n):
    # 面の座標 e1(右), e2(上)
    up=np.array([0,1.,0]); e1=np.cross(up,n); e1/=np.linalg.norm(e1)
    if n[2]<0: pass
    e2=np.cross(n,e1); return e1,e2
def pick_pairs(P,n,d,nb=3,bmin=.04,bmax=.15,cmin=.7):
    c=-d*n+np.array([-0.02,0.12,0])*0  # 面上の点
    c=np.array([-0.02,0.12,0.]); c=c-(n@c+d)*n
    ks=[];
    for k,(R,t) in P.items():
        v=t-c; cs=n@v/np.linalg.norm(v)
        z=(c-t)@R
        if cs>=cmin and z[2]>0: ks.append((k,cs))
    return ks,c
SD='/home/claude/shots/Scan_20261220_091358/'
def img(k,W=960):
    im=cv2.imread(SD+k); return cv2.resize(im,(W,W*9//16),interpolation=cv2.INTER_AREA)
def grid(n,d,x0=-.09,x1=.05,y0=.02,y1=.22,res=.0005):
    e1,e2=plane_frame(n)
    xs=np.arange(x0,x1,res); ys=np.arange(y1,y0,-res)
    X,Y=np.meshgrid(xs,ys)
    c=np.array([0,0,0.]); 
    # 面上点: x,y 指定 → z を面から
    Z=-(d+n[0]*X+n[1]*Y)/n[2]
    return np.stack([X,Y,Z],-1)  # 面上 (H,W,3)
def warp(k,P,kk,pts,W=960):
    R,t=P[k]; K,dist=Kmat(kk,W)
    pc=(pts.reshape(-1,3)-t)@R
    z=pc[:,2]; x=pc[:,0]/z; y=pc[:,1]/z
    r2=x*x+y*y; dd=1+kk[4]*r2+kk[5]*r2*r2
    u=K[0,0]*x*dd+K[0,2]; v=K[1,1]*y*dd+K[1,2]
    sh=pts.shape[:2]
    im=cv2.cvtColor(img(k,W),cv2.COLOR_BGR2GRAY).astype(np.float32)
    ok=(z>0.02)&(u>2)&(u<W-3)&(v>2)&(v<W*9//16-3)
    out=cv2.remap(im,u.reshape(sh).astype(np.float32),v.reshape(sh).astype(np.float32),cv2.INTER_LINEAR,borderMode=cv2.BORDER_CONSTANT,borderValue=0)
    return out,ok.reshape(sh)

def cover(k,P,kk,n,d,W=960):
    Kc,_=Kmat(kk,W)
    g=grid(n,d,-.085,.045,.03,.21,.003); pc=(g.reshape(-1,3)-P[k][1])@P[k][0]; z=pc[:,2]
    x=pc[:,0]/z;y=pc[:,1]/z;r2=x*x+y*y;dd=1+kk[4]*r2+kk[5]*r2*r2
    u=Kc[0,0]*x*dd+Kc[0,2];v=Kc[1,1]*y*dd+Kc[1,2]
    return ((z>0.02)&(u>0)&(u<W)&(v>0)&(v<W*9//16)).mean()
