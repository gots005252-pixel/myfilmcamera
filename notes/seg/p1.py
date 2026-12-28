# 領域分けを全体の準備（手掛かり）に使う：照合の候補・物の切り出し・深度
from com import *
import scipy.sparse as sp,scipy.sparse.linalg as sl
o=Rec(sys.argv[1]);res={};add=lambda k,v:res.setdefault(k,[]).append(v);rng=np.random.default_rng(0);V=list(np.linspace(0,len(o.P)-1,8).astype(int))
floor=float(open(o.O+'/floor.txt').read().split()[0])
def feat(i): k=o.ob[:,0]==i;return (o.ob[k,1]+.5)*s-.5,(o.ob[k,2]+.5)*s-.5,o.ob[k,3:]
def desc(i):
    im=o.img(i);lab=cv2.cvtColor(im,cv2.COLOR_BGR2LAB).astype(np.float32);lb,n=slic(im,32);c=np.bincount(lb.ravel(),minlength=n).clip(1);m=np.stack([np.bincount(lb.ravel(),lab[...,k].ravel(),n)/c for k in range(3)],1)
    b=cv2.GaussianBlur(lab,(0,0),4);u,v,X=feat(i);u=u.astype(int).clip(0,W-1);v=v.astype(int).clip(0,H-1);return m[lb[v,u]],b[v,u],X,(lb,n,m)
for i in V:
    nb=o.nbr(i);T=time.time();A=desc(i);im=o.img(i)
    # 1) 照合：本当の組を98%残す基準で、違う組をいくつ除けるか
    key={tuple(np.round(x,5)):k for k,x in enumerate(A[2])}
    for j in nb[:2]:
        B=desc(j);p=[(key[tuple(np.round(x,5))],k) for k,x in enumerate(B[2]) if tuple(np.round(x,5)) in key]
        if len(p)<40: continue
        p=np.array(p);a=p[:,0];b=p[:,1];r=rng.permutation(b)
        for nm,q in(('領域の色',0),('点のまわりの色',1)):
            f=np.array([.5,1,1]);d=lambda a,b:np.linalg.norm((A[q][a]-B[q][b])*f,axis=1);th=np.quantile(d(a,b),.98);add('照合 %s：違う組を除けた%%'%nm,100*np.mean(d(a,r)>th))
    # 2) 物の切り出し：床より上の点＝物、床の点＝まわり を種に、色の近い隣へ広げる
    z=o.depth(i);M=z>0
    if M.sum()<2000: continue
    u,v,X=feat(i);R=np.abs(o.G[0]-o.c).max(0)*1.15;fg=(np.abs(X-o.c)<R).all(1)&(X[:,1]>floor+.008);bg=~fg
    lb,n=slic(im,16);lab=cv2.cvtColor(im,cv2.COLOR_BGR2LAB);c=np.bincount(lb.ravel(),minlength=n).clip(1);m=np.stack([np.bincount(lb.ravel(),lab[...,k].ravel().astype(float),n)/c for k in range(3)],1)
    e=np.unique(np.concatenate([np.c_[lb[:,:-1].ravel(),lb[:,1:].ravel()],np.c_[lb[:-1].ravel(),lb[1:].ravel()]]),axis=0);e=e[e[:,0]!=e[:,1]]
    li=lb[v.astype(int).clip(0,H-1),u.astype(int).clip(0,W-1)]
    def spread(w):
        g=sp.coo_matrix((w,(e[:,0],e[:,1])),(n,n));g=g+g.T;d=np.bincount(li,minlength=n)*1.;y=np.bincount(li,fg*2.-1,n);Lp=sp.diags(np.asarray(g.sum(1)).ravel()+d+1e-6)-g;return sl.spsolve(Lp.tocsc(),y)[lb]>0
    iou=lambda q:100*(q&M).sum()/(q|M).sum()
    add('切り出し 色の近い隣へ広げる 一致%',iou(spread(np.exp(-np.linalg.norm(m[e[:,0]]-m[e[:,1]],axis=1)/6)+1e-4)));add('切り出し 色を見ない 一致%',iou(spread(np.ones(len(e)))))
    h=np.zeros((H,W),np.uint8)
    if fg.sum()>3: cv2.fillConvexPoly(h,cv2.convexHull(np.c_[u[fg],v[fg]].astype(np.int32)),1)
    add('切り出し 点を囲む 一致%',iou(h>0))
    # 3) 深度：物を 200 画素の切り抜きにして面を探す
    y,x=np.nonzero(M);x0,x1,y0,y1=x.min()-6,x.max()+6,y.min()-6,y.max()+6;g=max(x1-x0,y1-y0)/200.;nx,ny=int((x1-x0)/g),int((y1-y0)/g);gx,gy=np.meshgrid(x0+np.arange(nx)*g,y0+np.arange(ny)*g)
    fx,fy=gx.astype(np.float32),gy.astype(np.float32);smp=lambda a,u,v:cv2.remap(a,u.astype(np.float32),v.astype(np.float32),cv2.INTER_LINEAR,borderMode=cv2.BORDER_REPLICATE)
    zr=cv2.remap(z,fx,fy,cv2.INTER_NEAREST);mk=zr>0;ry=o.ray(gx,gy)@o.R[i].T
    def pre(k):
        a=o.img(k);a=cv2.GaussianBlur(a,(0,0),max(.01,.45*(g if g>1 else .01))).astype(np.float32);return np.stack([a.mean(2),(a[...,2]-a[...,1])*.7,(a[...,1]*.5+a[...,2]*.5-a[...,0])*.5],-1)
    I=smp(pre(i),fx,fy);J=[pre(k) for k in nb];zz=o.proj(X[fg],i)[2];z0,z1=(np.quantile(zz,.02)*.93,np.quantile(zz,.98)*1.07) if fg.sum()>5 else (zr[mk].min()*.93,zr[mk].max()*1.07)
    N=96;D=1/np.linspace(1/z0,1/z1,N);bx=lambda a,r:cv2.boxFilter(a,-1,(2*r+1,)*2,borderType=cv2.BORDER_REPLICATE)
    def ncc(I,Q,r):
        mi,mq=bx(I,r),bx(Q,r);cv=(bx(I*Q,r)-mi*mq).sum(2);a=(bx(I*I,r)-mi*mi).sum(2).clip(0);b=(bx(Q*Q,r)-mq*mq).sum(2).clip(0);return cv/np.sqrt((a+1)*(b+1))
    Tm={};C={2:[],5:[]};warp=lambda zc,k:(lambda q:np.where((q[2]>0)&(q[0]>1)&(q[1]>1)&(q[0]<W-2)&(q[1]<H-2),1,0)[...,None]*smp(J[k],q[0],q[1]).astype(np.float32))(o.proj(ry*zc[...,None]+o.t[i],nb[k]))
    for d in D:
        S={2:[],5:[]}
        for k in range(len(nb)):
            Q=warp(np.full((ny,nx),d),k).astype(np.float32)
            for r in S: t0=time.time();S[r].append(ncc(I,Q,r));Tm[r]=Tm.get(r,0)+time.time()-t0
        for r in S: C[r].append(np.sort(np.stack(S[r]),0)[-2:].mean(0))
    C={r:np.stack(C[r]).astype(np.float32) for r in C}
    small=cv2.resize(im[max(y0,0):y1,max(x0,0):x1],(nx,ny),interpolation=cv2.INTER_AREA);gd=cv2.ximgproc.createGuidedFilter(small,5,60.)
    t0=time.time();C['色']=np.stack([gd.filter(a) for a in C[2]]);tg=time.time()-t0;C['平均']=np.stack([bx(a,5) for a in C[2]])
    def ev(nm,zq,ok):
        e=np.abs(zq-zr)*1000<o.tol;add(nm+' 正%',100*(ok&e&mk).sum()/mk.sum());add(nm+' 誤%',100*(ok&~e&mk).sum()/mk.sum())
    Z={}
    for nm,k,th in(('深度 5×5（今）',2,.5),('深度 11×11',5,.5),('深度 5×5＋まわりの平均',"平均",.35),('深度 5×5＋色の近い所の平均',"色",.35)):
        a=C[k].argmax(0);b=C[k].max(0);Z[nm]=(D[a],b>th);ev(nm,*Z[nm])
    # 4) 領域ごとの平面で補い、縁まで含めた相関で確かめる
    def fill(l,nn,nm):
        zq,ok=Z['深度 5×5（今）'];iz=1/zq;out=zq.copy();oo=ok.copy();yy2,xx2=np.mgrid[0:ny,0:nx];hyp=np.zeros((ny,nx))
        for j in range(nn):
            m=l==j
            if not m.any(): continue
            big=cv2.dilate(m.astype(np.uint8),np.ones((9,9)))>0;q=big&ok
            if q.sum()<12: continue
            Y,X2=yy2[q],xx2[q];Az=np.c_[X2,Y,np.ones(len(Y))];b=iz[q];best=None
            for _ in range(40):
                kk=rng.choice(len(b),3,replace=False)
                try: p=np.linalg.solve(Az[kk],b[kk])
                except np.linalg.LinAlgError: continue
                c_=(np.abs(Az@p-b)<.004*b.mean()).sum()
                if best is None or c_>best[0]: best=(c_,p)
            if best is None or best[0]<10: continue
            kk=np.abs(Az@best[1]-b)<.004*b.mean();p=np.linalg.lstsq(Az[kk],b[kk],rcond=None)[0];hyp[m]=(p[0]*xx2+p[1]*yy2+p[2])[m]
        g2=(hyp>1/(z1*1.1))&(hyp<1/(z0*.9));zh=np.where(g2,1/np.where(g2,hyp,1),z1);sc=[]
        Qs=[warp(zh,k).astype(np.float32) for k in range(len(nb))]
        for j in range(nn):
            m=l==j
            if not (m&g2).any(): continue
            big=cv2.dilate(m.astype(np.uint8),np.ones((7,7)))>0;a=I[big]-I[big].mean(0);r=[]
            for Q in Qs: b=Q[big]-Q[big].mean(0);r.append((a*b).sum()/np.sqrt(((a*a).sum()+big.sum())*((b*b).sum()+big.sum())))
            if np.sort(r)[-2:].mean()>.6: w=m&g2&~ok;out[w]=zh[w];oo|=w
        ev(nm,out,oo)
    ls,ns=slic(small,16);t0=time.time();fill(ls,ns,'今＋色の領域の平面で補う');add('補う 秒/枚(試作)',time.time()-t0);gr=np.add.outer((np.arange(ny)//16)*(nx//16+1),np.arange(nx)//16);fill(gr,gr.max()+1,'今＋格子の平面で補う')
    add('秒 5×5',Tm[2]);add('秒 色の近い所の平均(追加)',tg)
show(o.name,res)
