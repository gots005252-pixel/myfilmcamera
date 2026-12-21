# 精密化した姿勢（Harness の poses.txt）と内部パラメータ（歪みつき）
import numpy as np,cv2,json,os
D=os.environ['SCAN']+'/';O=os.environ['HOUT']+'/'
fx,fy,cx,cy,k1,k2,W0=[float(x) for x in open(O+'intr.txt').read().split()]
s=1920/W0;K=np.array([[fx*s,0,cx*s],[0,fy*s,cy*s],[0,0,1]]);dist=np.array([k1,k2,0,0])
P=[]
for line in open(O+'poses.txt'):
    p=line.split()
    if len(p)==13:P.append(dict(file=p[0],R=np.array(p[1:10],float).reshape(3,3),t=np.array(p[10:13],float)))
def proj(p,Xw):
    X=(Xw-p['t'])@p['R'];uv=X@K.T;return uv[:,:2]/uv[:,2:3],X[:,2]
_c={}
def img(i,gray=True):
    if i not in _c:
        im=cv2.imread(D+P[i]['file'],0 if gray else 1);_c[i]=cv2.undistort(im,K,dist)
    return _c[i]
