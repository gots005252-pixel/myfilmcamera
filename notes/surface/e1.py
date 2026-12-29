# 窓の中の、別の要素の画素を外して記述する。領域の作り方：なし／色と肌理の領域／面の奥行き（正解に近い上限）
from base import *
name=sys.argv[1];o=Rec(name);sift=cv2.SIFT_create(6000,3,.012,10,1.6)
def regions(im,size=24,th=11.): # SLIC → 色と肌理の近い隣をまとめる
    lab=cv2.cvtColor(cv2.GaussianBlur(im,(3,3),0),cv2.COLOR_BGR2LAB);a=cv2.ximgproc.createSuperpixelSLIC(lab,cv2.ximgproc.SLICO,size);a.iterate(6);a.enforceLabelConnectivity(25);l=a.getLabels();n=a.getNumberOfSuperpixels();g=cv2.cvtColor(im,cv2.COLOR_BGR2GRAY).astype(np.float32);tx=np.sqrt(cv2.GaussianBlur((g-cv2.GaussianBlur(g,(0,0),3))**2,(0,0),4));f=np.dstack([lab.astype(np.float32),tx*1.5]);c=np.bincount(l.ravel(),minlength=n).astype(float);m=np.stack([np.bincount(l.ravel(),f[...,k].ravel(),n) for k in range(4)],1)/np.maximum(c,1)[:,None]
    e=np.unique(np.sort(np.r_[np.c_[l[:,:-1].ravel(),l[:,1:].ravel()],np.c_[l[:-1].ravel(),l[1:].ravel()]],1),axis=0);e=e[e[:,0]!=e[:,1]];p=np.arange(n)
    def fd(x):
        while p[x]!=x: p[x]=p[p[x]];x=p[x]
        return x
    d=np.linalg.norm(m[e[:,0]]-m[e[:,1]],axis=1)
    for q in np.argsort(d):
        if d[q]>th*1.5: break
        a_,b_=fd(e[q,0]),fd(e[q,1])
        if a_!=b_ and np.linalg.norm(m[a_]-m[b_])<th: s=c[a_]+c[b_];m[a_]=(m[a_]*c[a_]+m[b_]*c[b_])/s;c[a_]=s;p[b_]=a_
    return np.array([fd(x) for x in range(n)])[l]
g16=(np.arange(16)-7.5)/4;GX,GY=np.meshgrid(g16,g16);GX=GX.ravel();GY=GY.ravel();GW=np.exp(-(GX**2+GY**2)/8)
def describe(gray,kp,same): # same(x,y,中心の番号)→同じ要素か（None＝全部）。戻り：記述子 N×16×8、升ごとの残った割合
    N=len(kp);xy=np.array([k.pt for k in kp],np.float32);sz=np.array([k.size/2 for k in kp]);an=np.radians([k.angle for k in kp]);D=np.zeros((N,16,8),np.float32);C=np.zeros((N,16),np.float32);lv=np.clip(np.round(np.log2(sz/1.6)*2),0,9).astype(int)
    b0=np.clip(np.floor(GX+1.5),-1,3);wx=[];cells=[]
    fx,fy=GX+1.5,GY+1.5;x0,y0=np.floor(fx).astype(int),np.floor(fy).astype(int);sc=[]
    for dx in(0,1):
        for dy in(0,1): X,Y=x0+dx,y0+dy;w=(1-abs(fx-X))*(1-abs(fy-Y));sc.append(((X>=0)&(X<4)&(Y>=0)&(Y<4),X,Y,w))
    A=np.zeros((256,16),np.float32)
    for k,X,Y,w in sc: np.add.at(A,(np.nonzero(k)[0],(Y*4+X)[k]),w[k])
    A*=GW[:,None];As=A.sum(0)
    for l in np.unique(lv):
        q=np.nonzero(lv==l)[0];s=1.6*2**(l/2);im=cv2.GaussianBlur(gray,(0,0),s);gx=cv2.Sobel(im,5,1,0,ksize=1);gy=cv2.Sobel(im,5,0,1,ksize=1);h=3*sz[q][:,None];c,sn=np.cos(an[q])[:,None],np.sin(an[q])[:,None];x=(xy[q,0][:,None]+h*(c*GX-sn*GY)).astype(np.float32);y=(xy[q,1][:,None]+h*(sn*GX+c*GY)).astype(np.float32)
        def rm(a): 
            pad=-len(q)%1;return np.concatenate([cv2.remap(a,x[i:i+4000],y[i:i+4000],1) for i in range(0,len(q),4000)])
        u,v=rm(gx),rm(gy);mg=np.hypot(u,v);th=(np.arctan2(v,u)-an[q][:,None])%(2*np.pi)*8/(2*np.pi);M=np.ones_like(mg) if same is None else same(x,y,xy[q],sz[q]).astype(np.float32);mg=mg*M;t0=np.floor(th).astype(int);f=th-t0;C[q]=(M@A)/As
        for r in range(8): D[q,:,r]=(mg*(((t0%8)==r)*(1-f)+(((t0+1)%8)==r)*f)).astype(np.float32)@A
    return D,C
def fin(D): D=D.reshape(len(D),-1);D=D/(np.linalg.norm(D,axis=1)[:,None]+1e-9);D=np.minimum(D,.2);return np.sqrt(D/(D.sum(1)[:,None]+1e-9))
def mutual(S,r=.8): # S：似方（距離の2乗）。互いに一番で比 r
    j=S.argmin(1);n=np.arange(len(S));b=S[n,j];T=S.copy();T[n,j]=9;s=T.min(1);i=S.argmin(0);k=(i[j]==n)&(b<r*r*s);return n[k],j[k]
def common(Da,Ca,Db,Cb,need=.5): # 両方で残った升だけで比べる：升ごとの重み＝残った割合の積
    a=Da/(np.linalg.norm(Da.reshape(len(Da),-1),axis=1)[:,None,None]+1e-9);b=Db/(np.linalg.norm(Db.reshape(len(Db),-1),axis=1)[:,None,None]+1e-9);a=np.sqrt(np.minimum(a/np.maximum(Ca,.2)[...,None],.4));b=np.sqrt(np.minimum(b/np.maximum(Cb,.2)[...,None],.4));wa=np.sqrt(np.where(Ca>.35,Ca,0))[...,None];wb=np.sqrt(np.where(Cb>.35,Cb,0))[...,None]
    ab=(a*wa).reshape(len(a),-1)@(b*wb).reshape(len(b),-1).T;aa=((a*a).sum(2)*wa[...,0])@wb[...,0].T;bb=wa[...,0]@((b*b).sum(2)*wb[...,0]).T;c=wa[...,0]@wb[...,0].T;return np.where(c>16*need*.6,1-ab/np.sqrt(aa*bb+1e-12),2.).astype(np.float32)*2
res={}
def add(k,v): res.setdefault(k,[]).append(v)
F={}
def feat(i):
    if i in F: return F[i]
    im=o.img(i);g=cv2.cvtColor(im,cv2.COLOR_BGR2GRAY).astype(np.float32)/255;t=time.time();kp=sift.detect((g*255).astype(np.uint8));kp=[k for k in kp if 1.2<k.size/2<14];add('秒 検出',time.time()-t);r={'cv':sift.compute((g*255).astype(np.uint8),kp)[1],'kp':kp,'xy':np.array([k.pt for k in kp])}
    t=time.time();lb=regions(im);add('秒 領域分け',time.time()-t);add('領域の数',len(np.unique(lb)));z=o.depth(i);r['z']=z
    def lab_same(x,y,c,s): a=lb[y.round().astype(int).clip(0,H-1),x.round().astype(int).clip(0,W-1)];b=lb[c[:,1].round().astype(int).clip(0,H-1),c[:,0].round().astype(int).clip(0,W-1)];return a==b[:,None]
    def z_same(x,y,c,s): a=z[y.round().astype(int).clip(0,H-1),x.round().astype(int).clip(0,W-1)];b=z[c[:,1].round().astype(int).clip(0,H-1),c[:,0].round().astype(int).clip(0,W-1)][:,None];return np.where(b>0,(a>0)&(abs(a-b)<.03*b),a==0)
    for n,f in(('全部',None),('色',lab_same),('奥行き',z_same)): t=time.time();r[n]=describe(g,kp,f);add('秒 記述 '+n,time.time()-t)
    q=r['xy'].astype(int);r['edge']=1-r['奥行き'][1].mean(1);r['on']=z[q[:,1].clip(0,H-1),q[:,0].clip(0,W-1)]>0;add('窓に別の要素を含む点 % 色',100*np.mean(r['色'][1].mean(1)<.8));add('窓に別の要素を含む点 % 奥行き',100*np.mean(r['edge']>.2));F[i]=r;return r
for i,j,ang in o.pairs(int(sys.argv[2]),*map(float,sys.argv[3:5])):
    a,b=feat(i),feat(j);Fm=o.fund(i,j);h=lambda p:np.c_[p,np.ones(len(p))]
    def ok(x,y): l=h(x)@Fm.T;m=h(y)@Fm;e=abs((h(y)*l).sum(1));return np.maximum(e/np.hypot(l[:,0],l[:,1]),e/np.hypot(m[:,0],m[:,1]))<1.5
    def ev(n,S,ka=None,kb=None):
        x,y=mutual(S);x=x if ka is None else ka[x];y=y if kb is None else kb[y];g=ok(a['xy'][x],b['xy'][y]) if len(x) else np.zeros(0,bool);ed=(a['edge'][x]>.2);add(n+'｜正しい組',g.sum());add(n+'｜正しい率%',100*g.mean() if len(g) else np.nan);add(n+'｜縁の正しい組',(g&ed).sum());add(n+'｜縁の正しい率%',100*g[ed].mean() if ed.sum()>4 else np.nan);add(n+'｜物の上の正しい組',(g&a['on'][x]).sum());add(n+'｜比べた回数(百万)',S.size/1e6)
    d=lambda n,ka=slice(None),kb=slice(None):2-2*fin(a[n][0][ka])@fin(b[n][0][kb]).T
    rs=lambda q:np.sqrt(q/(q.sum(1)[:,None]+1e-9));ev('0 参考 OpenCV',2-2*rs(a['cv'])@rs(b['cv']).T)
    ev('1 今（窓の全部）',d('全部'))
    for n in('色','奥行き'):
        ev('2 %sで外す（外した分は0）'%n,d(n));ev('3 %sで外す（共通の升だけ比べる）'%n,common(*a[n],*b[n]))
        ka=np.nonzero(a[n][1].mean(1)>.8)[0];kb=np.nonzero(b[n][1].mean(1)>.8)[0];ev('4 %sの境目にかかる点を捨てる'%n,d('全部',ka,kb),ka,kb)
        # 普通の照合に、縁の点だけ外した記述で足す
        S=d('全部');T=common(*a[n],*b[n]);x1,y1=mutual(S);x2,y2=mutual(T);u=set(x1);k=[q for q in range(len(x2)) if x2[q] not in u and y2[q] not in set(y1) and min(a[n][1][x2[q]].mean(),b[n][1][y2[q]].mean())<.8];X=np.r_[x1,x2[k]].astype(int);Y=np.r_[y1,y2[k]].astype(int);g=ok(a['xy'][X],b['xy'][Y]);ed=a['edge'][X]>.2;m='5 今＋%sの縁の点だけ外して足す'%n;add(m+'｜正しい組',g.sum());add(m+'｜正しい率%',100*g.mean());add(m+'｜縁の正しい組',(g&ed).sum());add(m+'｜縁の正しい率%',100*g[ed].mean() if ed.sum()>4 else np.nan);add(m+'｜物の上の正しい組',(g&a['on'][X]).sum());add(m+'｜足した分の正しい率%',100*g[len(x1):].mean() if len(k) else np.nan)
print('==',name,sys.argv[3:5])
ms=sorted({k.split('｜')[0] for k in res if '｜' in k});cs=['正しい組','正しい率%','物の上の正しい組','縁の正しい組','縁の正しい率%','足した分の正しい率%']
print('%-30s'%'',*cs)
for m in ms: print('  %-34s'%m,*['%8.4g'%np.nanmean(res[m+'｜'+c]) if m+'｜'+c in res else '   -' for c in cs])
print('  ',{k:float('%.3g'%np.nanmean(v)) for k,v in res.items() if '｜' not in k})
