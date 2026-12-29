import sys;sys.path.insert(0,'/home/claude/scr')
import numpy as np,cv2
from lib import box,load,face,proj,image
O='/home/claude/q6S';ax,pos=box(O);nm,R,t,K=load(O);q=np.load('realf_スピーカー.npz');NA,XA=q['NA'],q['XA']
from scipy.spatial import cKDTree as KT;tk=KT(XA);g=q['g'];ims=[]
for i,j,s in((1,1,'天板'),(0,0,'側面-'),(0,1,'側面+'),(2,0,'前後-'),(2,1,'前後+')):
    n=ax[i]*(1 if j else -1);r=[]
    for k in('XP','XS','X'): Y=q[k];d,m=tk.query(Y);a=(NA[m]@n>.95)&(np.abs(XA[m]@ax[i]-pos[i,j])<.003)&g;h=(Y[a]@ax[i]-pos[i,j])*(1 if j else -1)*1e3;r.append('%s 符号つき中央 %+.2f 絶対値の中央 %.2f'%({'XP':'点','XS':'面','X':'面+起伏'}[k],np.median(h),np.median(np.abs(h))))
    V=t-(face(ax,pos,i,j)[0].reshape(-1,3).mean(0));c=(V@n)/np.linalg.norm(V,axis=1);b=int(c.argmax());F=face(ax,pos,i,j)[0];u,v,_=proj(F,R[b],t[b],K);im=cv2.imread('/home/claude/S/'+nm[b]);z=im.shape[1]/1280;p=cv2.remap(im,(u*z).astype(np.float32),(v*z).astype(np.float32),1)[::-1];ims.append(cv2.resize(cv2.convertScaleAbs(p,alpha=1.6,beta=10),(300,int(300*p.shape[0]/p.shape[1]))))
    print(s,'点',a.sum(),'斜め45°以内の写真',(c>.7).sum(),r,'面の番号',np.unique(q['lab'][a],return_counts=True)[1][:0].size or len(np.unique(q['lab'][a])))
h=max(a.shape[0] for a in ims);cv2.imwrite('why.png',np.hstack([cv2.copyMakeBorder(a,0,h-a.shape[0],0,8,cv2.BORDER_CONSTANT) for a in ims]))
