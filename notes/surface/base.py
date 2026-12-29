import sys,os,time,numpy as np,cv2,warnings;warnings.filterwarnings('ignore');sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d');cv2.setNumThreads(1)
from backtest import load_glb
REC={'水飲み場':('S2/Scan_20261223_123932/','q6F'),'岩':('S4/Scan_20261226_101404/','q6R'),'リンゴ':('S5/Scan_20261227_173243/','q6A'),'スピーカー':('S/','q6S')}
W,H=1280,720
class Rec:
    def __init__(o,n):
        o.name=n;D,O=REC[n];o.D='/home/claude/'+D;o.O='/home/claude/'+O;L=[l.split() for l in open(o.O+'/poses.txt')];k=[float(x) for x in L[-1][1:]];o.K=np.array([[k[0],0,k[2]],[0,k[1],k[3]],[0,0,1]]);o.dist=np.array([k[4],k[5],0,0.]);o.f=[p[0] for p in L[:-1]]
        o.R=np.array([np.array(p[1:10],float).reshape(3,3) for p in L[:-1]]);o.t=np.array([[float(x) for x in p[10:13]] for p in L[:-1]]);o._i={};g=load_glb(o.O+'/model.glb');o.V,o.Fc=g[0].astype(float),g[1];o.c=np.median(o.V,0);o._z={}
    def img(o,i):
        if i not in o._i: o._i[i]=cv2.undistort(cv2.resize(cv2.imread(o.D+o.f[i]),(W,H),interpolation=cv2.INTER_AREA),o.K,o.dist)
        return o._i[i]
    def proj(o,X,i): q=(X-o.t[i])@o.R[i];z=q[...,2];return o.K[0,0]*q[...,0]/z+o.K[0,2],o.K[1,1]*q[...,1]/z+o.K[1,2],z
    def depth(o,i): # 面の頂点を置いた奥行き（穴は縮めて埋める）
        if i not in o._z:
            u,v,z=o.proj(o.V,i);k=(z>.05)&(u>2)&(v>2)&(u<W-3)&(v<H-3);r=max(1,int(np.ceil(np.median(z[k])and .0035*o.K[0,0]/np.median(z[k])/1.2)));d=np.full((H,W),9.,np.float32);np.minimum.at(d,(v[k].round().astype(int),u[k].round().astype(int)),z[k].astype(np.float32));d=cv2.erode(d,np.ones((2*r+1,)*2));m=cv2.erode((d<8).astype(np.uint8),np.ones((2*r-1,)*2));o._z[i]=np.where(m>0,d,0)
        return o._z[i]
    def fund(o,i,j): R=o.R[j].T@o.R[i];t=o.R[j].T@(o.t[i]-o.t[j]);T=np.array([[0,-t[2],t[1]],[t[2],0,-t[0]],[-t[1],t[0],0]]);k=np.linalg.inv(o.K);return k.T@T@R@k
    def pairs(o,n,lo=8,hi=25,seed=0):
        v=o.t-o.c;v/=np.linalg.norm(v,axis=1)[:,None];a=np.degrees(np.arccos(np.clip(v@v.T,-1,1)));I,J=np.nonzero((a>lo)&(a<hi)&(np.arange(len(v))[:,None]<np.arange(len(v))));k=np.random.default_rng(seed).permutation(len(I))[:n];return [(I[q],J[q],a[I[q],J[q]]) for q in k]
