# ホーンのお椀＝3 軸の異なる楕円体（半軸 a:x・b:y・c:z）を、外側の縦の面 x=xc±xo で半分に切った凸の形（左右鏡写し）。
# 各写真で模型の奥行き画像を点の z バッファで作り、奥行きの段差・面の折れの位置で写真の明暗の勾配の強さを測って当てはめる
import sys,numpy as np,cv2,json;sys.path.insert(0,__import__('os').path.dirname(__file__))
from pfit import P,proj,img,to3d,gr
from common import faces,face_frame
from scipy.optimize import minimize
box=np.load('box.npy');C,F=faces(box);idx=F['w1'];o,ea,eb,n=face_frame(C,idx)
VW=[k for k,p in enumerate(P) if ((p['t']-C[idx].mean(0))@n)/np.linalg.norm(p['t']-C[idx].mean(0))>0.3]
SC=0.5
def model(p,nu=70,nv=50):
    xc,xo,yc,a,b,c,z0=p;a,b,c=abs(a),abs(b),abs(c)
    u=np.linspace(0,np.pi/2,nu);v=np.linspace(-np.pi/2,np.pi/2,nv);U,V=np.meshgrid(u,v)   # u: 外の面(0)→口側(π/2)
    ex=a*np.sin(U)*np.cos(V);ey=b*np.sin(V);ez=c*np.cos(U)*np.cos(V)   # 楕円体の内側の半分（手前 z≥z0）
    # 外側の平らな D 面（x=xo、y-z の半楕円の内部）
    s=np.linspace(0,1,25);t=np.linspace(-np.pi/2,np.pi/2,nv);Sg,T=np.meshgrid(s,t)
    dy=b*Sg*np.sin(T);dz=c*Sg*np.cos(T)
    pts=[];lab=[]
    for sg in(1,-1):
        X=np.c_[(xc+sg*(xo-ex)).ravel(),(yc+ey).ravel(),(z0+ez).ravel()];pts.append(X);lab.append(np.full(len(X),1 if sg>0 else 2))
        Dp=np.c_[np.full(dy.size,xc+sg*xo),(yc+dy).ravel(),(z0+dz).ravel()];pts.append(Dp);lab.append(np.full(len(Dp),3 if sg>0 else 4))
    # 板（お椀の外側 15 mm まで）
    gx,gy=np.meshgrid(np.arange(xc-xo-14,xc+xo+14,0.7),np.arange(yc-b-14,yc+b+14,0.7));B=np.c_[gx.ravel(),gy.ravel(),np.zeros(gx.size)]
    pts.append(B);lab.append(np.zeros(len(B)))
    return np.vstack(pts),np.concatenate(lab)
def edges_view(k,X,L):
    # 奥行き画像（0.5 倍）を点で塗り、ラベルの境（部品の境・遮り）を縁とする
    W3=to3d(X[:,:2],0)+np.outer(X[:,2]*1e-3,n);uv,z=proj(P[k],W3);uv=uv*SC
    gx,gy=gr(k);Hh,Ww=int(gx.shape[0]*SC),int(gx.shape[1]*SC)
    m=(uv[:,0]>1)&(uv[:,0]<Ww-2)&(uv[:,1]>1)&(uv[:,1]<Hh-2);uv,z,L=uv[m],z[m],L[m]
    if m.sum()<200:return np.zeros(0),np.zeros(0)
    x0,y0=np.floor(uv.min(0)).astype(int)-2;x1,y1=np.ceil(uv.max(0)).astype(int)+3
    zb=np.full((y1-y0,x1-x0),np.inf);lb=np.full(zb.shape,-1)
    ii=(uv[:,1]-y0).astype(int);jj=(uv[:,0]-x0).astype(int);o_=np.argsort(-z)  # 奥から塗り、手前が上書き
    for dd in((0,0),(0,1),(1,0),(1,1)):
        zb[ii[o_]+dd[0],jj[o_]+dd[1]]=z[o_];lb[ii[o_]+dd[0],jj[o_]+dd[1]]=L[o_]
    e=np.zeros(lb.shape,bool);e[:-1]|=lb[:-1]!=lb[1:];e[:,:-1]|=lb[:,:-1]!=lb[:,1:];e&=(lb>=0)
    zz=np.where(np.isfinite(zb),zb,0);e|=(np.abs(np.diff(zz,axis=0,append=zz[-1:]))>0.003)|(np.abs(np.diff(zz,axis=1,append=zz[:,-1:]))>0.003)
    e&=np.isfinite(zb);
    yy,xx=np.nonzero(e);return (xx+x0)/SC,(yy+y0)/SC
def cost(p,views=None):
    X,L=model(p);r=[]
    for k in (views or VW):
        xs,ys=edges_view(k,X,L)
        if len(xs)<20:continue
        gx,gy=gr(k);m=cv2.remap(np.hypot(gx,gy),xs.astype(np.float32)[:,None],ys.astype(np.float32)[:,None],cv2.INTER_LINEAR)[:,0]
        r.append(np.minimum(m,1).mean())
    return 1-float(np.mean(r))
if __name__=='__main__':
    print('views',len(VW))
    best=None
    for p0 in ([67.6,21.9,149.75,16.2,26.7,7,0],[67.6,21.9,149.75,18,25,10,0],[67.6,22,150,14,28,5,1],[67.6,21.2,149,19.4,24.1,10,0.1]):
        p0=np.array(p0,float);st=np.array([0.5,1,1.5,2,2,2,1]);S0=np.vstack([p0]+[p0+np.eye(7)[i]*st[i] for i in range(7)])
        r=minimize(cost,p0,method='Nelder-Mead',options=dict(initial_simplex=S0,maxiter=500,xatol=0.05,fatol=1e-4))
        print('init',p0.tolist(),'→',np.round(r.x,2).tolist(),'cost %.4f'%r.fun,flush=True)
        if best is None or r.fun<best.fun:best=r
    p=best.x;ev=[k for k in VW if k%2==0];od=[k for k in VW if k%2==1]
    out=dict(p=np.round(p,2).tolist(),names='xc,xo,yc,a,b,c,z0',cost=round(best.fun,4),odd=round(cost(p,od),4),even=round(cost(p,ev),4))
    # 比べる：c を 0（平ら）・凹（c<0 は abs で同じになるので z0 側に反転して試す）は別途。各半軸を ±20% 変えた時
    out['sens']={nm:[round(cost(np.r_[p[:i],p[i]*f,p[i+1:]]),4) for f in(0.8,1.2)] for i,nm in enumerate(out['names'].split(',')) if nm in('a','b','c')}
    print(json.dumps(out,ensure_ascii=False));json.dump(out,open('bowl3d.json','w'),ensure_ascii=False)
