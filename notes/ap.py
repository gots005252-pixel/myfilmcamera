# rk.py 出力 glb...：写真｜貼り付けた模型｜陰影だけ
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2
from backtest import load_glb,render
D='/home/claude/S5/Scan_20261227_173243/';t=sys.argv[2];L=[l.split() for l in open(t+'/poses.txt')];
K=[float(x) for x in (L[-1][1:] if L[-1][0]=='K' else open(t+'/intr.txt').read().split()[:6])];P=[l for l in L if l[0]!='K']
import re
c=[float(v) for v in re.search(r'"center":\s*\[([^\]]*)',open(D+'scan.json').read())[1].split(',')]
G=[load_glb(g) for g in sys.argv[3:]];print([type(x) if not hasattr(x,'shape') else x.shape for x in G[0]]);R=[]
def az(p): return np.degrees(np.arctan2(float(p[12])-c[2],float(p[10])-c[0]))
def el(p): return np.degrees(np.arctan2(float(p[11])-0,np.hypot(float(p[12])-c[2],float(p[10])-c[0])))
def dist(p): return np.linalg.norm(np.array(p[10:13],float)-np.array(c))
for a in (-150,-60,30,120):
    p=min(P,key=lambda q:abs((az(q)-a+180)%360-180)+abs(el(q)-35)*1.0+dist(q)*10);print(p[0],az(p),el(p),dist(p));s=.625
    row=[cv2.resize(cv2.imread(D+p[0]),(800,450),interpolation=3)]
    for g in G:
        img,cov,_=render(*g,np.array(p[1:10],float).reshape(3,3),np.array(p[10:13],float),[K[0]*s,K[1]*s,(K[2]+.5)*s-.5,(K[3]+.5)*s-.5,K[4],K[5]],800,450);b=np.clip(img,0,255).astype(np.uint8);b[~cov]=(255,200,255);row.append(b)
    R.append(np.hstack(row))
cv2.imwrite(sys.argv[1],np.vstack(R),[1,88])
