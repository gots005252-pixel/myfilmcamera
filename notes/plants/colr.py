# すき間を色で見分けられるか：今のモデルの輪郭を手がかりに、物とまわりの色の分布で分ける（正解は使わない）
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2
from backtest import load_glb,render
D,O=sys.argv[1:3];Z=np.load(D+'/z.npy');N,H,W=Z.shape;L=[l.split() for l in open(O+'/poses.txt') if not l.startswith('K')];K=[float(x) for x in open(O+'/intr.txt').read().split()[:6]];G=load_glb(O+'/textured.glb');out=[]
for p in L[4::8]:
    i=int(p[0][-8:-4]);im=cv2.imread(D+'/'+p[0]);M=Z[i]>0;c=render(G[0],G[1],None,None,None,np.array(p[1:10],float).reshape(3,3),np.array(p[10:13],float),K,W,H)[1].astype(np.uint8)
    big=cv2.dilate(c,np.ones((25,25)));m=np.where(big==0,cv2.GC_BGD,np.where(c>0,cv2.GC_PR_FGD,cv2.GC_PR_BGD)).astype(np.uint8);y,x=np.nonzero(big);a,b,e,g=max(y.min()-90,0),y.max()+90,max(x.min()-90,0),x.max()+90
    I=cv2.fastNlMeansDenoisingColored(im[a:b,e:g],None,6,10,5,11);mm=m[a:b,e:g].copy();bm,fm=np.zeros((1,65)),np.zeros((1,65));cv2.grabCut(I,mm,None,bm,fm,6,cv2.GC_INIT_WITH_MASK);q=np.zeros((H,W),bool);q[a:b,e:g]=(mm&1)>0
    gap=(cv2.morphologyEx(M.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(41,41)))>0)&~M;out.append(((gap&(c>0)).sum()/gap.sum(),(gap&q).sum()/gap.sum(),(M&~(c>0)).sum()/M.sum(),(M&~q).sum()/M.sum()))
o=100*np.median(out,0);print('すき間の埋まり：今のモデル %.0f%% → 色で分けた場合 %.0f%%／物の抜け %.0f%% → %.0f%%'%tuple(o))
