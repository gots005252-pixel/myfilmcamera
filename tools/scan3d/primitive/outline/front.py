# 前面の正射画像（精密姿勢・歪み補正、正面寄り 8 枚の中央値、0.25 mm/px）
import numpy as np,cv2,sys
sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from c2 import P,proj,img
from common import faces,face_frame
box=np.load('box.npy');C,F=faces(box);idx=F['w1'];o,ea,eb,n=face_frame(C,idx)
MM=0.25;W,H=int(np.linalg.norm(ea)*1000/MM),int(np.linalg.norm(eb)*1000/MM)
src=np.array([[0,0],[W,0],[W,H],[0,H]],np.float32)
cs=[(((p['t']-C[idx].mean(0))@n)/np.linalg.norm(p['t']-C[idx].mean(0)),k) for k,p in enumerate(P)];cs.sort(reverse=True)
st=[]
for c,k in cs[:8]:
    uv,z=proj(P[k],np.array([o,o+ea,o+ea+eb,o+eb]));Hm=cv2.getPerspectiveTransform(src,uv.astype(np.float32))
    st.append(cv2.warpPerspective(img(k,False),Hm,(W,H),flags=cv2.WARP_INVERSE_MAP|cv2.INTER_LINEAR))
m=np.median(np.array(st),0).astype(np.uint8);cv2.imwrite('front.png',m)
print(W,H,[k for c,k in cs[:8]],[round(c,2) for c,k in cs[:8]])
