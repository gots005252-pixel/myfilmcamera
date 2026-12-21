import numpy as np
from pfit import poly
AX=np.array([67.74,60.35])
def ellipse(p,N=160):
    cx,cy,a,b,th=p[:5];t=np.linspace(0,2*np.pi,N,endpoint=False);T=np.radians(th)
    x=a*np.cos(t);y=b*np.sin(t);return np.c_[cx+x*np.cos(T)-y*np.sin(T),cy+x*np.sin(T)+y*np.cos(T)]
def oct2(p,N=240):  # 左右対称、上の切り ct・下の切り cb を別に
    cx,yt,yb,hw,ct,cb=p[:6];ct=np.clip(ct,0.5,hw-1);cb=np.clip(cb,0.5,hw-1)
    return poly([[cx+hw-ct,yt],[cx+hw,yt+ct],[cx+hw,yb-cb],[cx+hw-cb,yb],[cx-hw+cb,yb],[cx-hw,yb-cb],[cx-hw,yt+ct],[cx-hw+ct,yt]],N)
def trap4(p,N=40):  # 軸から対角線方向に d1〜d2、幅 w1（内）・w2（外）の台形を 4 隅に
    d1,d2,w1,w2,rot=p[:5];pts=[]
    for k in range(4):
        a=np.radians(45+90*k+rot);u=np.array([np.cos(a),np.sin(a)]);v=np.array([-u[1],u[0]])
        V=[AX+u*d1-v*w1/2,AX+u*d2-v*w2/2,AX+u*d2+v*w2/2,AX+u*d1+v*w1/2]
        pts.append(poly(V,N))
    return np.vstack(pts)
