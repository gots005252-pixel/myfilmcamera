"""usage: view.py <textured.glb> <out.png> [az...]  z-buffer render from given azimuths (deg), el -25"""
import sys,numpy as np,cv2
import os; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, render
pos,idx,uv,col,tex=load_glb(sys.argv[1])
azs=[float(a) for a in sys.argv[3:]] or [0,90,180,270]
c=(pos.min(0)+pos.max(0))/2; outs=[]
for az in azs:
  a=np.radians(az); el=np.radians(25); d=0.55
  cam=c+d*np.array([np.sin(a)*np.cos(el),np.sin(el),np.cos(a)*np.cos(el)])
  zf=(c-cam)/np.linalg.norm(c-cam); x=np.cross(zf,[0,1,0]); x/=np.linalg.norm(x); y=np.cross(zf,x)
  R=np.stack([x,y,zf],1)  # cam->world columns
  W,H=640,640; K=[1100,1100,320,320,0,0]
  img,cov,_=render(pos,idx,uv,col,tex,R,cam,K,W,H)
  im=img.astype(np.uint8); im[~cov]=255; outs.append(im)
cv2.imwrite(sys.argv[2],np.hstack(outs))
