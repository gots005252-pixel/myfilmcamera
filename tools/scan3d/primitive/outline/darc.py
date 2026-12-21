# お椀の外側の D 面の弧（x=xc±xo の縦の面にある半楕円 b×c）を、斜めの写真（その側が見える）の勾配で当てはめ → 出っ張り c を決める
import sys,numpy as np,cv2,json;sys.path.insert(0,__import__('os').path.dirname(__file__))
from pfit import P,proj,img,to3d,gr
from common import faces,face_frame
from scipy.optimize import minimize
box=np.load('box.npy');C,F=faces(box);idx=F['w1'];o,ea,eb,n=face_frame(C,idx);e1=ea/np.linalg.norm(ea)
ctr=to3d(np.array([[67.6,146.5]]),0)[0]
def az(k):d=P[k]['t']-ctr;d/=np.linalg.norm(d);return np.degrees(np.arctan2(d@e1,d@n)),d@n
VR=[k for k in range(len(P)) if az(k)[1]>0.15 and az(k)[0]>15];VL=[k for k in range(len(P)) if az(k)[1]>0.15 and az(k)[0]<-15]
def arc(xx,yc,b,c,z0,N=120):
    t=np.linspace(-np.pi/2,np.pi/2,N);return np.c_[np.full(N,xx),yc+b*np.sin(t),z0+c*np.cos(t)]
def W3(X):return to3d(X[:,:2],0)+np.outer(X[:,2]*1e-3,n)
def c3(X,views):
    r=[];Xw=W3(X)
    for k in views:
        uv,z=proj(P[k],Xw);gx,gy=gr(k);ok=(uv[:,0]>2)&(uv[:,0]<gx.shape[1]-3)&(uv[:,1]>2)&(uv[:,1]<gx.shape[0]-3)
        if ok.mean()<0.8:continue
        t=np.gradient(uv,axis=0);t/=np.linalg.norm(t,axis=1)[:,None]+1e-9
        A=cv2.remap(gx,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0];B=cv2.remap(gy,uv[ok,0:1].astype(np.float32),uv[ok,1:2].astype(np.float32),cv2.INTER_LINEAR)[:,0]
        r.append(np.minimum(np.abs(-A*t[ok,1]+B*t[ok,0]),1))
    return 1-float(np.mean(np.concatenate(r))) if r else 1.0
xc=67.6
print('views R',len(VR),'L',len(VL))
res={}
for side,sg,views in(('右',1,VR),('左',-1,VL)):
    # まず c を掃引（xo,yc,b は前回の値）
    prof=[(c,round(c3(arc(xc+sg*21.93,149.75,26.66,c,0),views),3)) for c in (2,5,8,11,14,17,20,24,28,32)]
    c0=min(prof,key=lambda q:q[1])[0];print(side,'c 掃引',prof,flush=True)
    f=lambda p:c3(arc(xc+sg*p[0],p[1],p[2],p[3],p[4]),views)
    p0=np.array([21.93,149.75,26.66,c0,0.0]);S0=np.vstack([p0]+[p0+np.eye(5)[i]*[1,2,2,3,2][i] for i in range(5)])
    r=minimize(f,p0,method='Nelder-Mead',options=dict(initial_simplex=S0,maxiter=2000,xatol=0.02,fatol=1e-5))
    ev=[k for k in views if k%2==0];od=[k for k in views if k%2==1]
    q=r.x;res[side]=dict(xo=q[0],yc=q[1],b=q[2],c=q[3],z0=q[4],cost=r.fun,even=c3(arc(xc+sg*q[0],*q[1:]),ev),odd=c3(arc(xc+sg*q[0],*q[1:]),od),
        sens={f'c{d:+d}':round(c3(arc(xc+sg*q[0],q[1],q[2],q[3]+d,q[4]),views),3) for d in(-6,-3,3,6)})
    print(side,{k:(round(v,3) if isinstance(v,float) else v) for k,v in res[side].items()},flush=True)
json.dump(res,open('darc.json','w'),ensure_ascii=False,default=float)
