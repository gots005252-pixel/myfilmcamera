"""usage: zoom.py <glb> <out> az el [az el ...]  close-up renders"""
import sys,os,numpy as np,cv2
import os; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, render
pos,idx,uv,col,tex=load_glb(sys.argv[1]); c=(pos.min(0)+pos.max(0))/2
a=[float(x) for x in sys.argv[3:]]; outs=[]
for az,el in zip(a[::2],a[1::2]):
  A=np.radians(az); E=np.radians(el); d=0.38
  cm=c+d*np.array([np.sin(A)*np.cos(E),np.sin(E),np.cos(A)*np.cos(E)])
  zf=(c-cm)/np.linalg.norm(c-cm); x=np.cross(zf,[0,1,0]); x/=np.linalg.norm(x); y=np.cross(zf,x)
  img,cov,_=render(pos,idx,uv,col,tex,np.stack([x,y,zf],1),cm,[1400,1400,380,380,0,0],760,760)
  im=img.astype(np.uint8); im[~cov]=255; outs.append(im)
cv2.imwrite(sys.argv[2],np.hstack(outs),[cv2.IMWRITE_JPEG_QUALITY,85])
