import sys,os,numpy as np,cv2,pickle;sys.path[:0]=['/home/claude/myfilmcamera/tools/scan3d'];cv2.setNumThreads(2)
from backtest import load_glb
SC='/home/claude/scan-data/Scan_20261225_222515/'
def load(O):
    L=[l.split() for l in open(O+'/poses.txt')];K=np.array([float(x) for x in L[-1][1:]]);P=L[:-1]
    return [p[0] for p in P],np.array([np.array(p[1:10],float).reshape(3,3) for p in P]),np.array([[float(x) for x in p[10:13]] for p in P]),K
def proj(X,R,t,K): # 幅1280 の画素（OpenCV の約束）
    q=(X-t)@R;z=q[...,2];x=q[...,0]/z;y=q[...,1]/z;r=x*x+y*y;d=1+K[4]*r+K[5]*r*r;return K[0]*x*d+K[2],K[1]*y*d+K[3],z
def box(O):
    g=load_glb(O+'/textured.glb');T=g[0][g[1]].astype(float);n=np.cross(T[:,1]-T[:,0],T[:,2]-T[:,0]);a=np.linalg.norm(n,axis=1);k=a>1e-9;n=n[k]/a[k,None];a=a[k];c=T[k].mean(1)
    h=np.abs(n[:,1])<.05;th=np.arctan2(n[h,2],n[h,0]);y=np.angle((a[h]*np.exp(4j*th)).sum())/4
    ax=np.array([[np.cos(y),0,np.sin(y)],[0,1,0],[-np.sin(y),0,np.cos(y)]]);pos=np.zeros((3,2))
    for i in range(3):
        for j,s in enumerate((-1,1)):
            m=(np.abs(n@ax[i])>.998);p=c[m]@ax[i];w=a[m];md=np.average(p,weights=w);q=(p>md)==(s>0);hs=np.histogram(p[q],np.arange(-.6,.6,.0005),weights=w[q]);b=hs[1][hs[0].argmax()];r=np.abs(p-b-.00025)<.0012;pos[i,j]=np.average(p[r],weights=w[r])
    return ax,pos
PX=.00025
def face(ax,pos,i,j,m=.004): # 面の格子（縁 m を除く）と外向きの法線
    u,v=[(1,2),(0,1),(0,1)][0] if 0 else {0:(2,1),1:(0,2),2:(0,1)}[i];a=np.arange(pos[u,0]+m,pos[u,1]-m,PX);b=np.arange(pos[v,0]+m,pos[v,1]-m,PX);A,B=np.meshgrid(a,b);X=pos[i,j]*ax[i]+A[...,None]*ax[u]+B[...,None]*ax[v];return X,ax[i]*(1 if j else -1),ax[u],ax[v]
_im={}
def image(f):
    if f not in _im: _im[f]=((cv2.imread(SC+f).astype(np.float32).mean(2)/255)**2.2)
    return _im[f]
def gb(a,s): return cv2.GaussianBlur(a,(0,0),s/PX)
def norm(q,m,s=.004): q=np.where(m,q,0).astype(np.float32);sd=np.sqrt(gb(q*q,s)/np.maximum(gb(m.astype(np.float32),s),1e-3));return np.where(m,q/(sd+.35*np.median(sd[m])+1e-9),0).astype(np.float32)
def stack(F,names,R,t,K,cmin=.4,keep=None):
    X,N=F[0],F[1];sh=X.shape[:2];D={};W={};S={}
    for i,f in enumerate(names):
        if keep is not None and i not in keep: continue
        V=t[i]-X;d=np.linalg.norm(V,axis=2);c=(V@N)/d;u,v,z=proj(X,R[i],t[i],K);im=image(f);s=im.shape[1]/1280;u=(u+.5)*s-.5;v=(v+.5)*s-.5;M=(c>cmin)&(z>.05)&(u>4)&(v>4)&(u<im.shape[1]-5)&(v<im.shape[0]-5)
        if M.mean()<.25: continue
        I=cv2.remap(im,u.astype(np.float32),v.astype(np.float32),cv2.INTER_CUBIC).clip(0,1);m=M.astype(np.float32);w=gb(m,.0025)+1e-6;L=gb(I*m,.0025)/w;H=gb(I-L,.00025);M=cv2.erode(M.astype(np.uint8),np.ones((9,9)))>0;res=np.median(d[M])/(K[0]*s)*1e3/np.sqrt(np.median(c[M]))
        D[i]=np.clip(norm(H/(L+.004),M),-4,4);W[i]=(M/res**2).astype(np.float32);S[i]=res
    r0=np.median(list(S.values()));bad=[i for i in S if S[i]>1.4*r0]
    for i in bad: D.pop(i);W.pop(i)
    return D,W
def fuse(D,W,ix): w=sum(W[k] for k in ix);return sum(W[k]*D[k] for k in ix)/np.maximum(w,1e-9),w
def shift(d,w,ref,rw,rmax=.0024): # d を動かして ref に合わせる量（格子、副画素）と確かさ
    m=((w>0)&(rw>0)).astype(np.float32);a=d*m;b=(ref*m).astype(np.float32);Rr=int(rmax/PX);c=cv2.matchTemplate(cv2.copyMakeBorder(b,Rr,Rr,Rr,Rr,cv2.BORDER_CONSTANT),a.astype(np.float32),cv2.TM_CCORR);y,x=np.unravel_index(c.argmax(),c.shape);n=c[y,x]/(np.sqrt((a*a).sum()*(b*b).sum())+1e-9)
    if not(0<x<2*Rr and 0<y<2*Rr): return 0,0,0
    yy,xx=np.mgrid[:c.shape[0],:c.shape[1]];far=np.hypot(yy-y,xx-x)>.0012/PX
    if n<.15 or c[y,x]<1.25*c[far].max(): return 0,0,0
    s=lambda l,q,r:np.clip(.5*(l-r)/(l-2*q+r+1e-12),-.5,.5);return x-Rr+s(c[y,x-1],c[y,x],c[y,x+1]),y-Rr+s(c[y-1,x],c[y,x],c[y+1,x]),n
def mv(a,dx,dy): return cv2.warpAffine(a,np.float32([[1,0,dx],[0,1,dy]]),(a.shape[1],a.shape[0]))
def align(D,W,ix,it=3):
    sh={k:(0,0,0) for k in ix};Da=dict(D);Wa=dict(W);S0=sum(W[k]*D[k] for k in ix);w0=sum(W[k] for k in ix)
    for _ in range(it):
        for k in ix:
            S0=S0-Wa[k]*Da[k];w0=w0-Wa[k];r=np.where(w0>1e-6,S0/np.maximum(w0,1e-9),0);q=shift(D[k],W[k],r,w0)
            if q[2]: sh[k]=q
            Da[k]=mv(D[k],*sh[k][:2]);Wa[k]=mv(W[k],*sh[k][:2]);S0=S0+Wa[k]*Da[k];w0=w0+Wa[k]
    return Da,Wa,sh
def split_corr(D,W,seed=0,n=4): # 写真を 2 群に分けて重ねた地図どうしの相関
    ix=np.array(list(D));o=[]
    for s in range(n):
        p=np.random.default_rng(seed+s).permutation(ix);a,wa=fuse(D,W,p[::2]);b,wb=fuse(D,W,p[1::2]);m=(wa>0)&(wb>0);o.append(np.corrcoef(a[m],b[m])[0,1])
    return np.mean(o)
