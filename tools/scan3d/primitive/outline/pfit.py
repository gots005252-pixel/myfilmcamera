# 部品の輪郭（前面の 2D 形状、mm）＋高さ h（面からの出っ張り、mm）を、多視点の輪郭エッジとの距離で当てはめる
import numpy as np,cv2,sys,json
sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from c2 import P,proj,img
from common import faces,face_frame
from scipy.optimize import minimize
box=np.load('box.npy');C,F=faces(box);idx=F['w1'];o,ea,eb,n=face_frame(C,idx)
e1=ea/np.linalg.norm(ea);e2=eb/np.linalg.norm(eb)
VW=[k for k,p in enumerate(P) if ((p['t']-C[idx].mean(0))@n)/np.linalg.norm(p['t']-C[idx].mean(0))>0.5]
GR={}
def gr(k):  # 明るさの対数の勾配（黒い物でも明暗の比で縁が出る）。網目は σ=2 でならす
    if k not in GR:
        L=cv2.GaussianBlur(np.log(img(k).astype(np.float32)+4),(0,0),2.0)
        gx=cv2.Sobel(L,cv2.CV_32F,1,0,ksize=3);gy=cv2.Sobel(L,cv2.CV_32F,0,1,ksize=3)
        s0=np.percentile(np.hypot(gx,gy),97);GR[k]=(gx/s0,gy/s0)
    return GR[k]
def to3d(xy,h):return o+np.outer(xy[:,0]*1e-3,e1)+np.outer(xy[:,1]*1e-3,e2)+h*1e-3*n
def cost(xy,h,views=None):
    # 輪郭に直交する明暗の勾配の強さ（0〜1）の平均を最大化 → 1−平均を最小化。輪郭は閉じた点列
    r=[];X=to3d(xy,h);Xn=to3d(np.roll(xy,-1,0),h)
    for k in (views or VW):
        uv,z=proj(P[k],X);uvn,_=proj(P[k],Xn);gx,gy=gr(k);ok=(uv[:,0]>2)&(uv[:,0]<gx.shape[1]-3)&(uv[:,1]>2)&(uv[:,1]<gx.shape[0]-3)
        if ok.sum()<len(xy)*0.8:continue
        t=uvn-uv;t/=np.linalg.norm(t,axis=1)[:,None]+1e-9;nx,ny=-t[:,1],t[:,0]
        a=cv2.remap(gx,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
        b=cv2.remap(gy,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
        r.append(np.minimum(np.abs(a*nx[ok]+b*ny[ok]),1))
    return 1-float(np.mean(np.concatenate(r))) if r else 1.0
# 形の語彙
def circle(p,N=120):cx,cy,r=p[:3];r=max(r,2.5);t=np.linspace(0,2*np.pi,N,endpoint=False);return np.c_[cx+r*np.cos(t),cy+r*np.sin(t)]
def rrect(p,N=160):
    cx,cy,w,h,rc=p[:5];rc=np.clip(rc,2,min(w,h)/2-0.1);pts=[]
    for qx,qy,a0 in((1,1,0),(-1,1,90),(-1,-1,180),(1,-1,270)):
        c=np.array([cx+qx*(w/2-rc),cy+qy*(h/2-rc)]);t=np.radians(np.linspace(a0,a0+90,N//4))
        pts.append(c+rc*np.c_[np.cos(t),np.sin(t)])
    return np.vstack(pts)
def poly(V,N=200):
    V=np.asarray(V);seg=np.roll(V,-1,0)-V;L=np.linalg.norm(seg,axis=1);s=np.linspace(0,L.sum(),N,endpoint=False);cl=np.r_[0,np.cumsum(L)]
    i=np.searchsorted(cl,s,side='right')-1;return V[i]+seg[i]*((s-cl[i])/L[i])[:,None]
def sympoly(p,xc):  # 左右対称の多角形：右半分の頂点 (dx,y) を鏡写し
    R=np.array(p).reshape(-1,2);right=np.c_[xc+R[:,0],R[:,1]];left=np.c_[xc-R[::-1,0],R[::-1,1]];return np.vstack([right,left])
def fit(name,shape,p0,h0,hs=(-25,-20,-15,-10,-6,-3,0,3,6,10,15),step=None):
    p0=np.array(p0,float)
    # 高さを粗く掃引 → 形と高さを同時に
    best=min(((cost(shape(p0),h),h) for h in hs));h=best[1]
    f=lambda q:cost(shape(q[:-1]),q[-1]-50)
    x0=np.r_[p0,h+50];st=np.r_[np.maximum(np.abs(p0)*0.05,1.0),3.0];S0=np.vstack([x0]+[x0+np.eye(len(x0))[i]*st[i] for i in range(len(x0))])
    r=minimize(f,x0,method='Nelder-Mead',options=dict(maxiter=3000,xatol=0.02,fatol=1e-4,initial_simplex=S0))
    q=r.x.copy();q[-1]-=50;ev=[k for k in VW if k%2==0];od=[k for k in VW if k%2==1]
    prof=[(hh,round(cost(shape(q[:-1]),hh),3)) for hh in np.r_[q[-1]-6,q[-1]-3,q[-1],q[-1]+3,q[-1]+6]]
    # 対照：形を 3 mm 外へずらした時（偶然でない一致か）
    out=dict(name=name,p=np.round(q[:-1],2).tolist(),h=round(q[-1],2),cost=round(r.fun,3),odd=round(cost(shape(q[:-1]),q[-1],od),3),
             h_profile=prof)
    print(json.dumps(out,ensure_ascii=False),flush=True);return out

def ellpair(p,N=80):  # 左右鏡写しの楕円 2 つ（xc は外から与える）
    xc,dx,yc,a,b=p[:5];t=np.linspace(0,2*np.pi,N,endpoint=False);a=max(a,2);b=max(b,2)
    R=np.c_[xc+dx+a*np.cos(t),yc+b*np.sin(t)];L=np.c_[xc-dx-a*np.cos(t),yc+b*np.sin(t)];return np.vstack([R,L])
def null(n=30,seed=0):
    rng=np.random.default_rng(seed);v=[]
    for _ in range(n):
        r=rng.uniform(4,25);v.append(cost(circle([rng.uniform(r,135-r),rng.uniform(115+r,183-r) if rng.random()<0.3 else rng.uniform(r,183-r),r]),rng.uniform(-15,10)))
    return np.percentile(v,[5,50])
