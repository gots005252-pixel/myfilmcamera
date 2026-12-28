# 限界を調べる：正しい輪郭（すき間の背景が分かる）があれば、升の細かさでどこまで分離できるか。深度の段階では葉とすき間が合っているか
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2
from backtest import render
D=sys.argv[1];T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')];off=0;V=[];F=[];lab=[]
for i,c in enumerate(cl): V.append(T[c+'|V']);F.append(T[c+'|T']+off);lab+=[i]*len(F[-1]);off+=len(V[-1])
V=np.concatenate(V);F=np.concatenate(F);W,H=1280,720;f=float(open(D+'/scan.json').read().split('"fx": ')[1].split(',')[0]);K=[f,f,639.5,359.5,0,0];N=len(tp['t'])
import os
fn=D+'/z.npy'
if not os.path.exists(fn): np.save(fn,np.stack([np.where(np.isfinite(z),z,0) for z in (render(V,F,None,None,None,tp['R'][i],tp['t'][i],K,W,H)[2] for i in range(N))]).astype(np.float32))
Z=np.load(fn);M=Z>0
def pj(X,i): c=(X-tp['t'][i])@tp['R'][i];return f*c[:,0]/c[:,2]+639.5,f*c[:,1]/c[:,2]+359.5,c[:,2]
val=list(range(3,N,8));tr=[i for i in range(N) if i not in val]
lo,hi=V.min(0)-.004,V.max(0)+.004;lo[1]=.002
for vx in(.004,.002,.001):
    ax=[np.arange(lo[k],hi[k],vx) for k in range(3)];X=np.stack(np.meshgrid(*ax,indexing='ij'),-1).reshape(-1,3).astype(np.float32);keep=np.ones(len(X),bool)
    for i in tr:
        k=np.nonzero(keep)[0];u,v,z=pj(X[k],i);g=(u>1)&(v>1)&(u<W-2)&(v<H-2);d=cv2.distanceTransform((~M[i]).astype(np.uint8),2,3);r=.5*vx*f/z;out=np.zeros(len(k),bool);out[g]=d[v[g].round().astype(int),u[g].round().astype(int)]>r[g];keep[k[out]]=False
    X=X[keep];gap=[];ms=[]
    for i in val:
        u,v,z=pj(X,i);r=max(1,int(np.ceil(vx*f/np.median(z)*.5)));m=np.zeros((H,W),np.uint8);g=(u>r)&(v>r)&(u<W-r-1)&(v<H-r-1);m[v[g].round().astype(int),u[g].round().astype(int)]=1;m=cv2.dilate(m,np.ones((2*r+1,)*2))>0;cz=cv2.morphologyEx(M[i].astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(41,41)))>0;q=cz&~M[i];gap.append((q&m).sum()/q.sum());ms.append((M[i]&~m).sum()/M[i].sum())
    print('正しい輪郭・升 %d mm：すき間の埋まり %.0f%% 物の抜け %.0f%%（使っていない写真 %d 枚で）升 %d'%(vx*1000,100*np.median(gap),100*np.median(ms),len(val),len(X)),flush=True)
