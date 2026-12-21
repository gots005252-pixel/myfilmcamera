# 背面：凹んだ背板の縁（四角）、ラベル、端子 2 つ（赤・黒のつまみ）を、背面寄り 2 枚の正射画像で 2D に当てる
import numpy as np,cv2,json,sys
from scipy.optimize import minimize
from fit2dlib import grad,c2d,nm
from pfit import poly
def rect(p,N=240):
    a,b,w,h,th=p;T=np.radians(th);R=np.array([[np.cos(T),-np.sin(T)],[np.sin(T),np.cos(T)]])
    return poly((np.array([[-1,-1],[1,-1],[1,1],[-1,1]])*[w/2,h/2])@R.T+[a,b],N)
res={}
for nmn,p0,st in(('背板の縁',[91.5,67,172,116,0],[1,1,2,2,0.5]),('ラベル',[96.5,67.4,24.5,49.3,0],[1,1,1,1,0.5]),
               ('端子 赤',[40,62,8,8,0],[1,1,1,1,3]),('端子 黒',[48.5,62,8,8,0],[1,1,1,1,3]),('端子台',[44,68,20,20,0],[1,1,2,2,2])):
    R=[]
    for j in(0,1):
        g=cv2.cvtColor(cv2.imread(f'back_h+0_{j}.png'),cv2.COLOR_BGR2GRAY).astype(np.float32);G=grad(np.log(g+4))
        best=min((nm(lambda p:c2d(G,rect(p)),np.array(p0)+d,st) for d in([0,0,0,0,0],[1,1,-1,-1,0],[-1,-1,1,1,0])),key=lambda r:r.fun)
        R.append(list(best.x)+[best.fun])
    R=np.array(R);res[nmn]=dict(mean=R[:,:5].mean(0).round(2).tolist(),diff=np.abs(R[0,:5]-R[1,:5]).round(2).tolist(),cost=R[:,5].round(3).tolist());print(nmn,res[nmn],flush=True)
json.dump(res,open('back2d.json','w'),ensure_ascii=False)
