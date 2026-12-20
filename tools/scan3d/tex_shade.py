import sys,numpy as np,cv2
import os; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, render
pos,idx,uv,col,tex=load_glb(sys.argv[1])
# flat shading by triangle normal: duplicate verts per triangle
P=pos[idx].reshape(-1,3); I=np.arange(len(P)).reshape(-1,3)
n=np.cross(P[I[:,1]]-P[I[:,0]],P[I[:,2]]-P[I[:,0]]); n/=np.linalg.norm(n,axis=1,keepdims=True)+1e-12
L=np.array([0.4,0.8,0.45]); L/=np.linalg.norm(L); sh=np.clip(n@L,0,1)*0.75+0.2
cc=np.repeat(np.stack([sh*255,sh*230,sh*200],1),3,0); vcol=np.c_[cc,np.full(len(P),255)].astype(np.float32)
c=(pos.min(0)+pos.max(0))/2; a=[float(x) for x in sys.argv[3:]]; outs=[]
for az,el in zip(a[::2],a[1::2]):
  A=np.radians(az); E=np.radians(el); cm=c+0.45*np.array([np.sin(A)*np.cos(E),np.sin(E),np.cos(A)*np.cos(E)])
  zf=(c-cm)/np.linalg.norm(c-cm); x=np.cross(zf,[0,1,0]); x/=np.linalg.norm(x); y=np.cross(zf,x)
  i,cv,_=render(P,I,None,vcol,None,np.stack([x,y,zf],1),cm,[1300,1300,380,380,0,0],760,760); i=i.astype(np.uint8); i[~cv]=255; outs.append(i)
cv2.imwrite(sys.argv[2],np.hstack(outs),[cv2.IMWRITE_JPEG_QUALITY,85])
