"""usage: face_view.py <out.png> <textured.glb>... 前面を 3 方向（0・25・−35°）から、明るさを持ち上げて。上段＝貼った絵、下段＝形だけ"""
import sys,os,numpy as np,cv2; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, render
rows=[]
for f in sys.argv[2:]:
  pos,idx,uv,col,tex=load_glb(f); c=(pos.min(0)+pos.max(0))/2
  T=idx.reshape(-1,3); N=np.cross(pos[T[:,1]]-pos[T[:,0]],pos[T[:,2]]-pos[T[:,0]]); N/=np.linalg.norm(N,axis=1,keepdims=True)+1e-12
  sh=(np.clip(N@np.array([.35,.5,.79]),-.3,1)*.7+.3)*255; fp=pos[T.ravel()]; fi=np.arange(len(T)*3); g=np.zeros((1,256,3),np.float32); g[0]=np.arange(256)[:,None]; fu=np.repeat(np.stack([(np.clip(sh,0,255)+.5)/256,np.full(len(T),.5)],1),3,0)
  for (P,I,U,X) in ((pos,idx,uv,tex),(fp,fi.reshape(np.shape(idx)) if np.ndim(idx)>1 else fi,fu,g.astype(tex.dtype))):
    o=[]
    for az,el in ((0,10),(25,20),(-35,10)):
      a=np.radians(az);e=np.radians(el);cam=c+.42*np.array([np.sin(a)*np.cos(e),np.sin(e),np.cos(a)*np.cos(e)]);z=(c-cam)/np.linalg.norm(c-cam);x=np.cross(z,[0,1,0]);x/=np.linalg.norm(x);R=np.stack([x,np.cross(z,x),z],1)
      im,cov,_=render(P,I,U,None if X is g else col,X,R,cam,[1000,1000,260,260,0,0],520,520); im=im.astype(float); im=np.clip((im/255)**(.6 if X is tex else 1)*255,0,255).astype(np.uint8); im[~cov]=255; o.append(im)
    rows.append(np.hstack(o))
cv2.imwrite(sys.argv[1],np.vstack(rows))
