import numpy as np,cv2
from scipy.optimize import minimize
MM=0.125;cx,cy=68.1,59.9
a=np.load('orthoF_h+10.npy');H,W=a.shape;yy,xx=np.mgrid[0:H,0:W];X=xx*MM;Y=yy*MM;r=np.hypot(X-cx,Y-cy)
m=(r<30);x=X[m];y=Y[m];v=a[m]-a[m].mean()
def amp(k):return -abs(np.mean(v*np.exp(-2j*np.pi*(k[0]*x+k[1]*y))))
ks=[]
for p,an in ((2.46,-45.0),(2.514,46.3)):
    k0=np.array([np.cos(np.radians(an)),np.sin(np.radians(an))])/p;rr=minimize(amp,k0,method='Nelder-Mead',options=dict(xatol=1e-5));ks.append(rr.x)
for k in ks:print('period %.4f mm angle %.2f°'%(1/np.linalg.norm(k),np.degrees(np.arctan2(k[1],k[0]))))
B=np.array(ks);ph=(np.c_[x,y]@B.T)%1.0;G=48;ij=(ph*G).astype(int)%G
cell=np.zeros((G,G));cn=np.zeros((G,G));np.add.at(cell,(ij[:,0],ij[:,1]),v);np.add.at(cn,(ij[:,0],ij[:,1]),1);cell/=np.maximum(cn,1)
i0,j0=np.unravel_index(cell.argmin(),cell.shape);cell=np.roll(cell,(G//2-i0,G//2-j0),(0,1))  # 暗い所（桟の交点）を中央に
lo,hi=np.percentile(cell,3),np.percentile(cell,97);thr=(lo+hi)/2;bright=cell>thr
print('明るい側の面積率 %.2f'%bright.mean())
# 桟（暗い帯）の幅：中央（交点）から半区画ずれた所の断面
q=G//4;c1=cell[:,q];c2=cell[q,:]
print('桟の幅 %.2f / %.2f mm'%((c1<thr).sum()/G/np.linalg.norm(ks[0]),(c2<thr).sum()/G/np.linalg.norm(ks[1])))
big=cv2.resize(cv2.normalize(np.tile(cell,(3,3)),None,0,255,cv2.NORM_MINMAX).astype(np.uint8),(288,288),interpolation=cv2.INTER_CUBIC)
cv2.imwrite('cell.png',big)
