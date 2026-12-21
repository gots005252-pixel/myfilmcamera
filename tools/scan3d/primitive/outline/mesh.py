# 網：(1) 深さごとの網目の周期の強さ → 網の面の高さ（半径ごと＝ドームの形） (2) 1 枚の正面写真を格子の 1 区画に畳み込み、穴の形と大きさ
import numpy as np,cv2,glob
MM=0.125;cx,cy=68.1,59.9
p1,a1,p2,a2=2.46,-45.0,2.514,46.3
k1=np.array([np.cos(np.radians(a1)),np.sin(np.radians(a1))])/p1;k2=np.array([np.cos(np.radians(a2)),np.sin(np.radians(a2))])/p2
files=sorted(glob.glob('orthoF_h*.npy'),key=lambda s:int(s.split('_h')[1][:-4]))
H0,W0=np.load(files[0]).shape;yy,xx=np.mgrid[0:H0,0:W0];X=xx*MM;Y=yy*MM;r=np.hypot(X-cx,Y-cy)
rings=[(0,10),(10,20),(20,30),(30,38),(38,43)]
res={rg:[] for rg in rings};hs=[]
for fn in files:
    h=int(fn.split('_h')[1][:-4]);a=np.load(fn);hs.append(h)
    for rg in rings:
        m=(r>=rg[0])&(r<rg[1]);v=a[m]-a[m].mean()
        # 網目の周期の成分の強さ（2 方向の基本波の複素振幅 / 全体の標準偏差）
        e=sum(abs(np.mean(v*np.exp(-2j*np.pi*(k[0]*X[m]+k[1]*Y[m])))) for k in (k1,k2))
        res[rg].append(e/v.std())
hs=np.array(hs)
print('網の高さ（網目の周期が最もはっきりする h）:')
for rg in rings:
    s=np.array(res[rg]);i=s.argmax()
    # 放物線で山の頂
    if 0<i<len(s)-1 and hs[i+1]-hs[i]==hs[i]-hs[i-1]:
        d=(s[i-1]-s[i+1])/(2*(s[i-1]-2*s[i]+s[i+1]));hp=hs[i]+d*(hs[i+1]-hs[i])
    else:hp=hs[i]
    print(f' r {rg[0]}–{rg[1]} mm: h {hp:+.1f}  (strength {s[i]:.3f}, at h=0 {s[list(hs).index(0)]:.3f})')
# 区画の平均（1 枚の正面写真）
a=np.load('ortho1.npy');m=(r<40)&(a>0)
B=np.array([k1,k2])  # 位相 = B @ x
ph=(np.c_[X[m],Y[m]]@B.T)%1.0;v=a[m]
G=64;ij=(ph*G).astype(int);cell=np.zeros((G,G));cn=np.zeros((G,G))
np.add.at(cell,(ij[:,0],ij[:,1]),v);np.add.at(cn,(ij[:,0],ij[:,1]),1);cell/=np.maximum(cn,1)
cell=np.roll(cell,(-np.unravel_index(cell.argmin(),cell.shape)[0],-np.unravel_index(cell.argmin(),cell.shape)[1]),(0,1))  # 暗い格子点を角に
lo,hi=np.percentile(cell,5),np.percentile(cell,95);thr=(lo+hi)/2;hole=cell>thr
print(f'穴（明るい側）の面積率 {hole.mean():.2f}、区画 {p1:.2f}×{p2:.2f} mm、格子の角 {a2-a1:.1f}°')
# 穴の幅（区画の中央を通る 2 方向の断面で、しきい値を超える長さ）
mid=G//2;w1=(cell[:,mid]>thr).sum()/G*p1;w2=(cell[mid,:]>thr).sum()/G*p2
print(f'穴の幅 {w1:.2f} / {w2:.2f} mm → 桟の幅 {p1-w1:.2f} / {p2-w2:.2f} mm')
nholes=np.pi*44.6**2/(p1*p2*np.sin(np.radians(a2-a1)));print(f'網の内側 r 44.6 の穴の数 約 {nholes:.0f}')
c8=cv2.resize(cv2.normalize(np.tile(cell,(2,2)),None,0,255,cv2.NORM_MINMAX).astype(np.uint8),(256,256),interpolation=cv2.INTER_CUBIC);cv2.imwrite('cell.png',c8)
