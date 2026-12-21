# 正面寄りの写真 1 枚ずつを高さ h の面に投影（2D の当てはめ用）
import numpy as np,cv2,sys
sys.path.insert(0,__import__('os').path.dirname(__file__));from c2 import P,proj,img
from common import faces,face_frame
box=np.load('box.npy');C,F=faces(box);idx=F['w1'];o,ea,eb,n=face_frame(C,idx)
MM=0.125;h=float(sys.argv[1]);nk=int(sys.argv[2])
W,H=int(np.linalg.norm(ea)*1000/MM),int(np.linalg.norm(eb)*1000/MM);src=np.array([[0,0],[W,0],[W,H],[0,H]],np.float32)
cs=sorted([(((p['t']-C[idx].mean(0))@n)/np.linalg.norm(p['t']-C[idx].mean(0)),k) for k,p in enumerate(P)],reverse=True)
for j,(c,k) in enumerate(cs[:nk]):
    uv,z=proj(P[k],np.array([o,o+ea,o+ea+eb,o+eb])+h*1e-3*n);Hm=cv2.getPerspectiveTransform(src,uv.astype(np.float32))
    r=cv2.warpPerspective(np.log(img(k).astype(np.float32)+4),Hm,(W,H),flags=cv2.WARP_INVERSE_MAP|cv2.INTER_CUBIC,borderValue=-1)
    np.save(f'ok_{j}.npy',r);print(j,P[k]['file'],round(c,3))
