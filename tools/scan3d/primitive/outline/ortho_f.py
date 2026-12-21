# 前面の正射画像を浮動小数で（正面寄り 20 枚の対数の平均、高さ h の面に投影）
import numpy as np,cv2,sys
sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from c2 import P,proj,img
from common import faces,face_frame
box=np.load('box.npy');C,F=faces(box);idx=F['w1'];o,ea,eb,n=face_frame(C,idx)
MM=0.125;h=float(sys.argv[1]) if len(sys.argv)>1 else 0.0
W,H=int(np.linalg.norm(ea)*1000/MM),int(np.linalg.norm(eb)*1000/MM);src=np.array([[0,0],[W,0],[W,H],[0,H]],np.float32)
cs=sorted([(((p['t']-C[idx].mean(0))@n)/np.linalg.norm(p['t']-C[idx].mean(0)),k) for k,p in enumerate(P)],reverse=True)
acc=np.zeros((H,W),np.float32);cnt=np.zeros((H,W),np.float32);one=[]
for c,k in cs[:int(sys.argv[2]) if len(sys.argv)>2 else 20]:
    uv,z=proj(P[k],np.array([o,o+ea,o+ea+eb,o+eb])+h*1e-3*n);Hm=cv2.getPerspectiveTransform(src,uv.astype(np.float32))
    L=np.log(img(k).astype(np.float32)+4)
    r=cv2.warpPerspective(L,Hm,(W,H),flags=cv2.WARP_INVERSE_MAP|cv2.INTER_CUBIC,borderValue=-1);m=r>0
    acc[m]+=r[m];cnt[m]+=1
    if not one:one.append(r)
a=acc/np.maximum(cnt,1);np.save(f'orthoF_h{h:+.0f}.npy',a);np.save('ortho1.npy',one[0]);print(W,H)
