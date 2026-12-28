# 元画像の特徴点＋色の領域 → 全写真の切り出し → 粗い立体 → 深度の探す範囲と切り抜きに使う
from com import *
import scipy.sparse as sp,scipy.sparse.linalg as sl
o=Rec(sys.argv[1]);res={};add=lambda k,v:res.setdefault(k,[]).append(v);floor=float(open(o.O+'/floor.txt').read().split()[0]);R0=np.abs(o.G[0]-o.c).max(0)*1.15
def feat(i): k=o.ob[:,0]==i;return (o.ob[k,1]+.5)*s-.5,(o.ob[k,2]+.5)*s-.5,o.ob[k,3:]
def mask(i,color):
    u,v,X=feat(i);fg=(np.abs(X-o.c)<R0).all(1)&(X[:,1]>floor+.008);im=o.img(i);lb,n=slic(im,16);lab=cv2.cvtColor(im,cv2.COLOR_BGR2LAB);c=np.bincount(lb.ravel(),minlength=n).clip(1);m=np.stack([np.bincount(lb.ravel(),lab[...,k].ravel().astype(float),n)/c for k in range(3)],1)
    e=np.unique(np.concatenate([np.c_[lb[:,:-1].ravel(),lb[:,1:].ravel()],np.c_[lb[:-1].ravel(),lb[1:].ravel()]]),axis=0);e=e[e[:,0]!=e[:,1]];li=lb[v.astype(int).clip(0,H-1),u.astype(int).clip(0,W-1)]
    w=np.exp(-np.linalg.norm(m[e[:,0]]-m[e[:,1]],axis=1)/6)+1e-4 if color else np.ones(len(e));g=sp.coo_matrix((w,(e[:,0],e[:,1])),(n,n));g=g+g.T;d=np.bincount(li,minlength=n)*1.;y=np.bincount(li,fg*2.-1,n)
    return sl.spsolve((sp.diags(np.asarray(g.sum(1)).ravel()+d+1e-6)-g).tocsc(),y)[lb]>0
iou=lambda a,b:100*(a&b).sum()/max(1,(a|b).sum())
VW=np.unique(np.linspace(0,len(o.P)-1,40).astype(int));V=VW[np.linspace(0,len(VW)-1,8).astype(int)]
N=72;ax=[np.linspace(o.c[k]-R0[k],o.c[k]+R0[k],N) for k in range(3)];ax[1]=np.linspace(max(floor,o.c[1]-R0[1]),o.c[1]+R0[1],N);X=np.stack(np.meshgrid(*ax,indexing='ij'),-1).reshape(-1,3);vx=max((a[1]-a[0]) for a in ax)
def hull(ms,th):
    a=np.zeros(len(X));b=np.zeros(len(X))
    for i,m in ms.items(): u,v,q=o.proj(X,i);k=(u>1)&(v>1)&(u<W-2)&(v<H-2)&(q>.05);b[k]+=1;a[k]+=m[v[k].astype(int),u[k].astype(int)]
    return (a>=th*b)&(b>=len(ms)*.4)
def front(h,i):
    u,v,q=o.proj(X[h],i);r=int(np.ceil(vx*o.K[0]/np.median(q)/2))+1 if h.any() else 1;zf=np.full((H,W),9.,np.float32);k=(u>r)&(v>r)&(u<W-r-1)&(v<H-r-1);ui,vi=u[k].astype(int),v[k].astype(int);od=np.argsort(-q[k]);zf[vi[od],ui[od]]=q[k][od];return cv2.erode(zf,np.ones((2*r+1,)*2))
T=time.time();ms={i:mask(i,True) for i in VW};tm=(time.time()-T)/len(VW);add('切り出し 秒/枚',tm)
def robust(ms):
    h=hull(ms,.7);k=ms
    for _ in range(2):
        q={i:iou(front(h,i)<8,ms[i]) for i in ms};c=np.median(list(q.values()));k={i:ms[i] for i in ms if q[i]>=min(c-12,75)};k=k if len(k)>=8 else ms;h=hull(k,.8)
    return h,k
h,keep=robust(ms);add('外れて除いた写真%',100*(1-len(keep)/len(ms)))
mg={i:mask(i,False) for i in VW};hg=robust(mg)[0];ref=hull({i:o.depth(i)>0 for i in VW},.9)
add('粗い立体 色あり 体積の一致%',iou(h,ref));add('粗い立体 色なし 体積の一致%',iou(hg,ref))
F={i:front(h,i)<8 for i in VW};add('自己検査：立体の影と切り出しの一致%',np.median([iou(F[i],ms[i]) for i in VW]))
for i in V:
    z=o.depth(i);M=z>0
    if M.sum()<2000: continue
    add('切り出し1枚 一致%',iou(ms[i],M));add('立体の影 一致%',iou(F[i],M));nb=o.nbr(i);im=o.img(i);u,v,Xf=feat(i);fg=(np.abs(Xf-o.c)<R0).all(1)&(Xf[:,1]>floor+.008)
    y,x=np.nonzero(M);x0,x1,y0,y1=x.min()-20,x.max()+20,y.min()-20,y.max()+20;g=max(x1-x0,y1-y0)/220.;nx,ny=int((x1-x0)/g),int((y1-y0)/g);gx,gy=np.meshgrid(x0+np.arange(nx)*g,y0+np.arange(ny)*g);fx,fy=gx.astype(np.float32),gy.astype(np.float32)
    smp=lambda a,u,v:cv2.remap(a,u.astype(np.float32),v.astype(np.float32),cv2.INTER_LINEAR,borderMode=cv2.BORDER_REPLICATE);zr=cv2.remap(z,fx,fy,cv2.INTER_NEAREST);mk=zr>0;ry=o.ray(gx,gy)@o.R[i].T;bx=lambda a:cv2.boxFilter(a,-1,(5,5),borderType=cv2.BORDER_REPLICATE)
    def pre(k): a=o.img(k);a=cv2.GaussianBlur(a,(0,0),max(.01,.45*g if g>1 else .01)).astype(np.float32);return np.stack([a.mean(2),(a[...,2]-a[...,1])*.7,(a[...,1]*.5+a[...,2]*.5-a[...,0])*.5],-1)
    I=smp(pre(i),fx,fy);J=[pre(k) for k in nb];mi=bx(I);va=(bx(I*I)-mi*mi).sum(2).clip(0)
    def sweep(lo,hi,n):
        C=[];T=time.time()
        for t in np.linspace(0,1,n):
            zc=1/(1/lo+(1/hi-1/lo)*t);S=[]
            for k in range(len(nb)):
                a,b,q=o.proj(ry*zc[...,None]+o.t[i],nb[k]);Q=smp(J[k],a,b)*((a>1)&(b>1)&(a<W-2)&(b<H-2))[...,None].astype(np.float32);mq=bx(Q);S.append((bx(I*Q)-mi*mq).sum(2)/np.sqrt((va+1)*((bx(Q*Q)-mq*mq).sum(2).clip(0)+1)))
            C.append(np.sort(np.stack(S),0)[-2:].mean(0))
        C=np.stack(C);a=C.argmax(0);t=a/(n-1);return 1/(1/lo+(1/hi-1/lo)*t),(C.max(0)>.5)&(a>0)&(a<n-1),time.time()-T
    def ev(nm,zq,ok,t): e=np.abs(zq-zr)*1000<o.tol;add(nm+' 正%',100*(ok&e&mk).sum()/mk.sum());add(nm+' 誤（物の上）%',100*(ok&~e&mk).sum()/mk.sum());add(nm+' 誤（物の外）%',100*(ok&~mk).sum()/mk.sum());add(nm+' 秒',t)
    zz=o.proj(Xf[fg],i)[2]
    if fg.sum()<5: continue
    lo,hi=np.quantile(zz,.02)*.93,np.quantile(zz,.98)*1.07;c=np.ones((ny,nx));ev('今の範囲 96段',*sweep(c*lo,c*hi,96))
    zf=cv2.remap(front(h,i),fx,fy,cv2.INTER_NEAREST);k=zf<8;d=max(R0)*1.2;a=np.where(k,np.maximum(zf-.25*d,lo*.95),lo);b=np.where(k,np.minimum(zf+.5*d,hi*1.02),hi)
    for n in(96,48): q,ok,t=sweep(a,b,n);ev('粗い立体で範囲を絞る %d段'%n,q,ok&k,t)
    q,ok,t=sweep(c*lo,c*hi,96);ev('範囲は今のまま切り抜くだけ',q,ok&k,t)
    cv2.imwrite('w/p2_%s_%d.jpg'%(o.O,i),np.hstack([im,np.where(ms[i][...,None],im,(255,200,255)).astype(np.uint8),np.where(F[i][...,None],im,(255,200,255)).astype(np.uint8)])[::2,::2])
show(o.name,res)
