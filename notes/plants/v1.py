# スピーカーの網と奥を、アプリの計算と別に確かめる：前面に平行な面へ写真を重ね、深さごとの一致を見る
from com import *
from backtest import load_glb
import json
o=Rec('スピーカー');pos,idx,uv,_,tex=o.G;h,w=tex.shape[:2]
c=uv[idx].mean(1);hole=np.array([ (lambda q:tex[int(q[:,1].min()*h):int(q[:,1].max()*h)+1,int(q[:,0].min()*w):int(q[:,0].max()*w)+1,3].min()<128)(uv[f]) for f in idx])
P=pos[idx[hole]];n=np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]);n=n.sum(0);n/=np.linalg.norm(n);C=P.reshape(-1,3).mean(0)
print('穴のある面',hole.sum(),'中心',C,'向き',n,'範囲',np.ptp(P.reshape(-1,3),0));ex=np.cross([0,1.,0],n);ex/=np.linalg.norm(ex);ey=np.cross(n,ex)
np.savez('w/veil.npz',C=C,n=n,ex=ex,ey=ey,hole=hole)
q=(pos-C)@np.stack([ex,ey,n],1);r=np.hypot(q[:,0],q[:,1]);front=np.zeros(len(pos),bool);front[idx[hole].ravel()]=True
for a in range(0,55,6): k=(r>=a)&(r<a+6);print(r'半径%2d-%2d mm 手前の層 %s 奥の層 %s'%(a,a+6,*[np.round(np.median(q[k&f,2])*1000,1) if (k&f).any() else None for f in(front,~front&(q[:,2]>-.05))])) if False else None
r*=1000;print('半径mm: 手前の層の高さ / ほかの面の高さ(中央,最小,最大)')
for a in range(0,60,6):
    k=(r>=a)&(r<a+6);f=q[k&front,2]*1000;b=q[k&~front&(q[:,2]>-.04),2]*1000;print(a,np.round(np.median(f),1) if len(f) else '-',np.round(np.percentile(b,[50,0,100]),1) if len(b) else '-')
