import sys,numpy as np,json;sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
def dpair(p,N=90):  # 左右鏡写しの D 字：外側は縦の直線（x=xc±xo）、内側は半楕円（口へ a だけ張り出す）
    xc,xo,yc,a,b=p[:5];a=max(a,2);b=max(b,4);t=np.linspace(-np.pi/2,np.pi/2,N//2)
    cur=np.c_[xc+xo-a*np.cos(t),yc+b*np.sin(t)];line=np.c_[np.full(N//2,xc+xo),np.linspace(yc+b,yc-b,N//2)]
    R=np.vstack([cur,line]);Lf=np.c_[2*xc-R[:,0],R[:,1]];return np.vstack([R,Lf])
best=None
for xo in (19,21,22):
    for a in (6,9,12):
        x=fit(f'お椀 D 字 xo{xo} a{a}',dpair,[67.7,xo,148,a,24],3)
        if best is None or x['cost']<best['cost']:best=x
print('BEST',json.dumps(best,ensure_ascii=False))
json.dump(best,open('bowl_fit.json','w'),ensure_ascii=False)
