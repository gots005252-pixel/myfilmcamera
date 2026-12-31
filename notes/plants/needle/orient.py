# 松葉の向き：葉の画素ごとの細い筋の向き（2 倍角の複素数）と、放射状に集まる中心らしさ
import numpy as np,cv2
from scipy.signal import fftconvolve
def field(im,sg=.8,si=1.6): # 向きの場 Q（|Q|＝確かさ 0〜1）と葉の重み
    f=cv2.GaussianBlur(im,(0,0),.7).astype(np.float32)/255;L=cv2.cvtColor(f,cv2.COLOR_BGR2LAB);l=L[...,0];leaf=1/(1+np.exp((L[...,1]/(l+10)*40+3.5)/.8))
    g=np.log(l+4)*25;gx=cv2.Scharr(cv2.GaussianBlur(g,(0,0),sg),-1,1,0)/32;gy=cv2.Scharr(cv2.GaussianBlur(g,(0,0),sg),-1,0,1)/32
    b=lambda a:cv2.GaussianBlur(a,(0,0),si);xx,yy,xy=b(gx*gx),b(gy*gy),b(gx*gy);tr=xx+yy;Q=-((xx-yy)+2j*xy)/(tr+.15)   # 筋は勾配と直角
    return (Q*leaf).astype(np.complex64),leaf.astype(np.float32),L
def burst(Q,leaf,rho): # 半径 rho（画素）の放射の中心らしさ
    h=int(rho+1);y,x=np.mgrid[-h:h+1,-h:h+1].astype(np.float32);r=np.hypot(x,y);g=(1/(r+.15*rho))*(r<rho)*(r>.08*rho);e=np.where(r>0,(x+1j*y)/np.maximum(r,1e-6),0)
    K=(g*np.conj(e*e)).astype(np.complex64)   # 向き 2θ と 2φ がそろう分
    a=fftconvolve(Q,K[::-1,::-1],mode='same').real;w=fftconvolve(leaf,g.astype(np.float32)[::-1,::-1],mode='same');return a/(w+.08*g.sum()),w/g.sum()
