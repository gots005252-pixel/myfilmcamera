import sys,numpy as np,cv2
import os; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from backtest import load_glb, render
import scipy.sparse as sp, scipy.sparse.csgraph as cg
pos,idx,uv,col,tex=load_glb(sys.argv[1])
e=np.r_[idx[:,[0,1]],idx[:,[1,2]],idx[:,[2,0]]]
A=sp.coo_matrix((np.ones(len(e)),(e[:,0],e[:,1])),shape=(len(pos),)*2); _,vc=cg.connected_components(A,directed=False)
rng=np.random.RandomState(3); cc=rng.randint(30,255,(vc.max()+1,3)).astype(np.float32)
vcol=np.c_[cc[vc],np.full(len(pos),255)].astype(np.float32)
c=(pos.min(0)+pos.max(0))/2; a=[float(x) for x in sys.argv[3:]]; outs=[]
for az,el in zip(a[::2],a[1::2]):
  A_=np.radians(az); E=np.radians(el); cm=c+0.38*np.array([np.sin(A_)*np.cos(E),np.sin(E),np.cos(A_)*np.cos(E)])
  zf=(c-cm)/np.linalg.norm(c-cm); x=np.cross(zf,[0,1,0]); x/=np.linalg.norm(x); y=np.cross(zf,x); R=np.stack([x,y,zf],1); K=[1400,1400,380,380,0,0]
  i1,c1,_=render(pos,idx,uv,col,tex,R,cm,K,760,760); i2,c2,_=render(pos,idx,None,vcol,None,R,cm,K,760,760)
  i1=i1.astype(np.uint8); i1[~c1]=255; i2=i2.astype(np.uint8); i2[~c2]=255; outs.append(np.hstack([i1,i2]))
cv2.imwrite(sys.argv[2],np.vstack(outs),[cv2.IMWRITE_JPEG_QUALITY,80])
