# 平面の掃引（精密姿勢）。面の位置の補正 → 画素ごとの見かけの奥行き
import numpy as np,cv2,sys
sys.path.insert(0,__import__('os').path.dirname(__file__));from c2 import P,proj,img
from common import faces,face_frame
box=np.load('box.npy');C,F=faces(box)
fn=sys.argv[1];DS=[float(x) for x in sys.argv[2].split(',')];MM=float(sys.argv[3]) if len(sys.argv)>3 else 1.5
idx=F[fn];o,ea,eb,n=face_frame(C,idx)
W,H=int(np.linalg.norm(ea)*1000/MM),int(np.linalg.norm(eb)*1000/MM)
src=np.array([[0,0],[W,0],[W,H],[0,H]],np.float32)
gy,gx=np.mgrid[0:H,0:W].astype(np.float32);grid=np.dstack([gx,gy]).reshape(-1,1,2)
views=[k for k,p in enumerate(P) if ((p['t']-C[idx].mean(0))@n)/np.linalg.norm(p['t']-C[idx].mean(0))>0.35]
G={}
def gimg(k):
    if k not in G:
        g=np.log(img(k).astype(np.float32)+2);G[k]=g-cv2.GaussianBlur(g,(0,0),6)
    return G[k]
def H_of(k,d):
    uv,z=proj(P[k],np.array([o,o+ea,o+ea+eb,o+eb])+d*1e-3*n);return cv2.getPerspectiveTransform(src,uv.astype(np.float32))
Hf={k:H_of(k,0) for k in views};cost=[];cnts=[]
for d in DS:
    st=[]
    for k in views:
        Hd=H_of(k,d);r=cv2.warpPerspective(gimg(k),Hd,(W,H),flags=cv2.WARP_INVERSE_MAP|cv2.INTER_LINEAR,borderValue=np.nan)
        fc=cv2.perspectiveTransform(grid,np.linalg.inv(Hf[k])@Hd).reshape(H,W,2);e=10/MM
        ok=(fc[...,0]>e)&(fc[...,0]<W-e)&(fc[...,1]>e)&(fc[...,1]<H-e);r[~ok]=np.nan;st.append(r)
    st=np.array(st);ok=~np.isnan(st);cnt=ok.sum(0);s0=np.where(ok,st,0);mu=s0.sum(0)/np.maximum(cnt,1)
    var=np.where(ok,(st-mu)**2,0).sum(0)/np.maximum(cnt,1)*cnt/np.maximum(cnt-1,1);pw=np.where(ok,st**2,0).sum(0)/np.maximum(cnt,1)
    c=cv2.blur(var,(7,7))/(cv2.blur(pw,(7,7))+1e-4);c[cnt<6]=np.nan;cost.append(c);cnts.append(cnt)
    print(fn,'d',d,'cost med %.3f p10 %.3f'%(np.nanmedian(c),np.nanpercentile(c,10)),'views med',int(np.median(cnt)),flush=True)
np.savez_compressed(f'vd2_{fn}.npz',cost=np.array(cost),cnt=np.array(cnts),DS=DS,MM=MM,views=len(views))
