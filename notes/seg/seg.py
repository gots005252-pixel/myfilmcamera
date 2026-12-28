# 色で領域に分けてから粗い奥行きを作る案の測定。正解＝仕上げの模型の奥行き（物の上だけ）
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2,time,warnings;warnings.filterwarnings('ignore')
import scipy.sparse as sp,scipy.sparse.linalg as sl
from scipy.interpolate import LinearNDInterpolator
from backtest import load_glb,render
name,D,O,tol=sys.argv[1],sys.argv[2],sys.argv[3],float(sys.argv[4])
L=[l.split() for l in open(O+'/poses.txt')];K=[float(x) for x in (L[-1][1:] if L[-1][0]=='K' else open(O+'/intr.txt').read().split()[:6])];P=[l for l in L if l[0]!='K']
ob=np.loadtxt(O+'/obs.txt');G=load_glb(O+'/textured.glb');W,H=960,540;s=.75
Kr=[K[0]*s,K[1]*s,(K[2]+.5)*s-.5,(K[3]+.5)*s-.5,K[4],K[5]]
def proj(X,R,t):
    q=(X-t)@R;z=q[:,2];x=q[:,0]/z;y=q[:,1]/z;r=x*x+y*y;d=1+Kr[4]*r+Kr[5]*r*r;return Kr[0]*x*d+Kr[2],Kr[1]*y*d+Kr[3],z
yy,xx=np.mgrid[0:H,0:W];res={};V=[]
def add(k,v): res.setdefault(k,[]).append(v)
def slic(lab,size):
    a=cv2.ximgproc.createSuperpixelSLIC(lab,cv2.ximgproc.SLICO,size);a.iterate(8);a.enforceLabelConnectivity(25);return a.getLabels(),a.getNumberOfSuperpixels()
def graph(lb,n,lab,u,v,iz,sig):
    # 領域ごとに 1/z の平面。隣どうしは境目で合わせる（色が違うほど弱く）
    c=np.bincount(lb.ravel(),minlength=n).clip(1);cx=np.bincount(lb.ravel(),xx.ravel(),n)/c;cy=np.bincount(lb.ravel(),yy.ravel(),n)/c
    m=np.stack([np.bincount(lb.ravel(),lab[...,k].ravel().astype(float),n)/c for k in range(3)],1)
    a=np.concatenate([lb[:,:-1].ravel(),lb[:-1].ravel()]);b=np.concatenate([lb[:,1:].ravel(),lb[1:].ravel()]);bx=np.concatenate([xx[:,:-1].ravel(),xx[:-1].ravel()]);by=np.concatenate([yy[:,:-1].ravel(),yy[:-1].ravel()])
    k=a!=b;a,b,bx,by=a[k],b[k],bx[k],by[k];w=np.exp(-np.linalg.norm(m[a]-m[b],axis=1)/sig) if sig else np.ones(len(a));w=.15*np.maximum(w,1e-3)
    q=np.linspace(0,len(a)-1,min(len(a),40000)).astype(int);a,b,bx,by,w=a[q],b[q],bx[q],by[q],w[q];S=100.
    def row(l,x,y,w,o): i=np.arange(len(l))+o;return np.concatenate([i]*3),np.concatenate([l*3,l*3+1,l*3+2]),np.concatenate([w,w*(x-cx[l])/S,w*(y-cy[l])/S])
    li=lb[v.astype(int),u.astype(int)];r1=row(li,u,v,np.ones(len(u)),0);r2=row(a,bx,by,w,len(u));r3=row(b,bx,by,-w,len(u));N=len(u)+len(a)
    e=np.arange(n);R=[*zip(r1,r2,r3)];A=sp.csr_matrix((np.concatenate(R[2]),(np.concatenate(R[0]),np.concatenate(R[1]))),(N,3*n))
    A=sp.vstack([A,sp.csr_matrix((np.full(2*n,.02),(np.arange(2*n),np.concatenate([e*3+1,e*3+2]))),(2*n,3*n))]).tocsr();rhs=np.concatenate([iz,np.zeros(A.shape[0]-len(u))])
    x=sl.spsolve((A.T@A+1e-9*sp.eye(3*n)).tocsc(),A.T@rhs).reshape(-1,3)
    return x[lb,0]+x[lb,1]*(xx-cx[lb])/S+x[lb,2]*(yy-cy[lb])/S
for i in np.linspace(0,len(P)-1,8).astype(int):
    p=P[i];R=np.array(p[1:10],float).reshape(3,3);t=np.array(p[10:13],float);im=cv2.resize(cv2.imread(D+p[0]),(W,H),interpolation=cv2.INTER_AREA)
    _,cov,z=render(G[0],G[1],None,None,None,R,t,Kr,W,H);V.append((im,R,t,cov,z))
    o=ob[ob[:,0]==i];u=(o[:,1]+.5)*s-.5;v=(o[:,2]+.5)*s-.5;_,_,zz=proj(o[:,3:],R,t);k=(zz>.05)&(u>1)&(v>1)&(u<W-2)&(v<H-2);u,v,iz=u[k],v[k],1/zz[k]
    M=cov&np.isfinite(z)
    if M.sum()<2000: continue
    add('点/物',int(M[v.astype(int),u.astype(int)].sum()));lab=cv2.cvtColor(im,cv2.COLOR_BGR2LAB)
    def ev(k,q):
        e=np.abs(1/np.maximum(q[M],1e-3)-z[M])*1000;g=np.isfinite(q[M]);e=np.where(g,e,1e9);add(k+' 中央mm',np.median(e));add(k+' 許容内%',100*np.mean(e<tol))
    T=time.time();q=LinearNDInterpolator(np.c_[u,v],iz)(xx,yy);ev('三角網',q)
    ed=cv2.morphologyEx(M.astype(np.uint8),cv2.MORPH_GRADIENT,np.ones((3,3)))>0
    for size in(16,32,64):
        T=time.time();lb,n=slic(cv2.GaussianBlur(lab,(3,3),0),size);add('分割 秒 %d'%size,time.time()-T);gr=(yy//size)*((W+size-1)//size)+xx//size;gn=gr.max()+1
        for nm,l,nn in(('色',lb,n),('格子',gr,gn)):
            # 領域が1つの平面で表せるか（正解に当てる）
            e=np.full((H,W),np.nan)
            for j in np.unique(l[M]):
                m=(l==j)&M
                if m.sum()<20: continue
                A=np.c_[xx[m],yy[m],np.ones(m.sum())];x=np.linalg.lstsq(A,1/z[m],rcond=None)[0];e[m]=np.abs(1/(A@x)-z[m])*1000
            add('平面当て %s%d 許容内%%'%(nm,size),100*np.nanmean(e[M]<tol))
            b=np.zeros((H,W),bool);b[:,:-1]|=l[:,:-1]!=l[:,1:];b[:-1]|=l[:-1]!=l[1:];d=cv2.distanceTransform((~b).astype(np.uint8),2,3);add('輪郭に境目 %s%d %%'%(nm,size),100*np.mean(d[ed]<=1.5))
            g=M.astype(float);f=np.bincount(l.ravel(),g.ravel(),nn)/np.bincount(l.ravel(),minlength=nn).clip(1);add('領域だけで切り抜いた一致 %s%d %%'%(nm,size),100*((f[l]>.5)&M).sum()/((f[l]>.5)|M).sum())
        if size<64:
            T=time.time();ev('領域網 色%d'%size,graph(lb,n,lab,u,v,iz,12.));add('領域網 秒 %d'%size,time.time()-T);ev('領域網 色無視%d'%size,graph(lb,n,lab,u,v,iz,0));ev('領域網 格子%d'%size,graph(gr,gn,lab,u,v,iz,0))
# 明暗：同じ場所を2枚で見たときの、絶対の値と隣との差
rng=np.random.default_rng(0)
B=[(cv2.cvtColor(cv2.GaussianBlur(a[0],(5,5),0),cv2.COLOR_BGR2LAB).astype(float),np.log(cv2.GaussianBlur(a[0],(5,5),0).astype(float)+4)) for a in V]
for i in range(len(V)):
    j=(i+1)%len(V);im,R,t,M,z=V[i];ys,xs=np.nonzero(M)
    if len(ys)<2000: continue
    for dist in(12,):
        k=rng.choice(len(ys),6000);y,x=ys[k],xs[k];an=rng.uniform(0,6.283,6000);y2=(y+dist*np.sin(an)).astype(int).clip(0,H-1);x2=(x+dist*np.cos(an)).astype(int).clip(0,W-1);g=M[y2,x2];y,x,y2,x2=y[g],x[g],y2[g],x2[g]
        def back(x,y):
            a=(x-Kr[2])/Kr[0];b=(y-Kr[3])/Kr[1];c,d=a,b
            for _ in range(5): r=c*c+d*d;f=1+Kr[4]*r+Kr[5]*r*r;c,d=a/f,b/f
            zz=z[y,x];return np.c_[c*zz,d*zz,zz]@R.T+t
        def see(X):
            _,R2,t2,M2,z2=V[j];u,v,q=proj(X,R2,t2);ok=(q>.05)&(u>2)&(v>2)&(u<W-3)&(v<H-3);u=np.where(ok,u,0).round().astype(int);v=np.where(ok,v,0).round().astype(int);return u,v,ok&(np.abs(z2[v,u]-q)<.004+.004*q)
        a,b,c=see(back(x,y));a2,b2,c2=see(back(x2,y2));k=c&c2
        if k.sum()<200: continue
        l1,l2=B[i][1].mean(2),B[j][1].mean(2);A1,A2=l1[y,x][k],l2[b,a][k];N1=(l1[y,x]-l1[y2,x2])[k];N2=(l2[b,a]-l2[b2,a2])[k]
        add('明暗：絶対の対応(相関)',np.corrcoef(A1,A2)[0,1]);add('明暗：絶対の食い違い',np.median(np.abs(A1-A2)));add('明暗：隣との差の食い違い',np.median(np.abs(N1-N2)));add('明暗：隣との差の相関',np.corrcoef(N1,N2)[0,1])
        h=np.abs(N1)>.15;add('明暗差がはっきりした組%',100*h.mean());add('明暗の順が一致%',100*np.mean(np.sign(N1[h])==np.sign(N2[h])))
print('==',name,'許容',tol,'mm')
for k,v in res.items(): print('  %-34s %.3g'%(k,np.median(v)))
