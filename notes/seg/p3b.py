# 模様の流れ・歪みから、凹凸・距離・しわ・反射・陰影が分かるか
from com import *
rng=np.random.default_rng(1);out={}
# ---- 合成：正解の分かる面（写真から切った模様、高さ h、陰影、つや）を、実際に近い撮り方で写す
F=700.*float(sys.argv[1]);PW=int(240*float(sys.argv[1]));C0=np.array([PW/2,PW/2]);half=.055
def tex(n):
    r=Rec(n);zs=[(np.count_nonzero(r.depth(i)),i) for i in np.linspace(0,len(r.P)-1,8).astype(int)];i=max(zs)[1];M=(r.depth(i)>0).astype(np.uint8);d=cv2.distanceTransform(M,2,5);y,x=np.unravel_index(d.argmax(),d.shape);q=max(30,int(d.max()*.7));im=cv2.imread(r.D+r.P[i][0]);k=im.shape[1]/W
    return cv2.resize(im[int((y-q)*k):int((y+q)*k),int((x-q)*k):int((x+q)*k)],(1024,1024),interpolation=cv2.INTER_CUBIC).astype(np.float32)
def height(kind,a,l):
    if kind=='しわ': f=lambda x,y:a/2*np.sin(2*np.pi*(x+.25*l*np.sin(2*np.pi*y/(4*l)))/l)
    else:
        P=[(x,y) for x in np.arange(-2,3)*l*1.6 for y in np.arange(-2,3)*l*1.6];f=lambda x,y:sum(a*np.exp(-((x-p)**2+(y-q)**2)/(2*(l/2.6)**2)) for p,q in P)
    return f
cams=[]
for az,el in((0,55),(14,55),(-14,55),(0,70),(8,42),(28,55),(-28,55)):
    a,e=np.radians(az),np.radians(el);t=.42*np.array([np.cos(e)*np.sin(a),-np.cos(e)*np.cos(a),np.sin(e)]);z=-t/np.linalg.norm(t);x=np.cross(z,[0,0,1.]);x/=np.linalg.norm(x);cams.append((np.stack([x,np.cross(z,x),z],1),t))
Lt=np.array([.5,.3,.81]);Lt/=np.linalg.norm(Lt)
def grad(f,x,y,e=2e-4): return (f(x+e,y)-f(x-e,y))/(2*e),(f(x,y+e)-f(x,y-e))/(2*e)
def shoot(T,f,shade,spec,noise=2.):
    I=[];gx,gy=np.meshgrid(np.arange(PW),np.arange(PW))
    for R,t in cams:
        d=np.stack([(gx-C0[0])/F,(gy-C0[1])/F,np.ones_like(gx,float)],-1)@R.T;h=0.
        for _ in range(12): k=(h-t[2])/d[...,2];X=t+k[...,None]*d;h=f(X[...,0],X[...,1])
        a=cv2.remap(T,((X[...,0]/half+1)*512).astype(np.float32),((X[...,1]/half+1)*512).astype(np.float32),1,borderMode=cv2.BORDER_REFLECT);p,q=grad(f,X[...,0],X[...,1]);n=np.stack([-p,-q,np.ones_like(p)],-1);n/=np.linalg.norm(n,axis=-1,keepdims=True)
        sh=(.35+.65*np.clip(n@Lt,0,1)/Lt[2]) if shade else 1.;a=a*np.asarray(sh)[...,None] if shade else a
        sp=np.zeros((PW,PW))
        if spec: v=-d/np.linalg.norm(d,axis=-1,keepdims=True);hh=v+np.array([0,.60,.8]);hh/=np.linalg.norm(hh,axis=-1,keepdims=True);sp=110*np.clip((n*hh).sum(-1),0,1)**400;a=a+sp[...,None]
        I.append((np.clip(a+rng.normal(0,noise,a.shape),0,255).astype(np.float32),sp))
    return I
def pose_err(px): # 撮影位置のずれ（画素）
    return [(R,t,rng.normal(0,px,2)) for R,t in cams]
def fit(I,ref,nb,P,tilt,half_px=7,it=14,gt=None):
    # 点 P(n,3) の高さ dz と傾き (p,q) を、模様の位置と歪みが全写真で合うように最小二乗で求める。tilt=False は位置だけ
    st=.42/F;o=np.arange(-half_px,half_px+1)*st;ox,oy=[a.ravel() for a in np.meshgrid(o,o)];n=len(P);x=np.zeros((n,3))
    def samp(x):
        r=[]
        for k in [ref]+nb:
            R,t,e=PO[k];X=np.stack([P[:,:1]+ox,P[:,1:2]+oy,P[:,2:3]+x[:,:1]+x[:,1:2]*ox+x[:,2:3]*oy],-1);q=(X-t)@R;u=F*q[...,0]/q[...,2]+C0[0]+e[0];v=F*q[...,1]/q[...,2]+C0[1]+e[1];a=cv2.remap(I[k][0].mean(2),u.astype(np.float32),v.astype(np.float32),1,borderMode=cv2.BORDER_REPLICATE).astype(float);a-=a.mean(1,keepdims=True);r.append(a/np.sqrt((a*a).sum(1,keepdims=True)+225*2.))
        return np.stack(r)
    res=lambda x:(lambda a:(a[1:]-a[:1]).transpose(1,0,2).reshape(n,-1))(samp(x))
    st_=[1e-4,.02,.02];use=[0,1,2] if tilt else [0];r=res(x);lam=np.full(n,1e-2)
    for _ in range(it):
        Jc=[]
        for c in use: dx=np.zeros((n,3));dx[:,c]=st_[c];Jc.append((res(x+dx)-res(x-dx))/2)
        Jc=np.stack(Jc,-1);A=np.einsum('nij,nik->njk',Jc,Jc);g=np.einsum('nij,ni->nj',Jc,r);D=np.einsum('njj->nj',A);A=A+np.einsum('n,nj,jk->njk',lam,D+1e-6,np.eye(len(use)));d=-np.linalg.solve(A,g[...,None])[...,0];d=np.clip(d,-6,6);y=x.copy()
        for m,c in enumerate(use): y[:,c]+=d[:,m]*st_[c]
        y[:,1:]=np.clip(y[:,1:],-1.5,1.5);r2=res(y);ok=(r2**2).sum(1)<(r**2).sum(1);x[ok]=y[ok];r[ok]=r2[ok];lam=np.where(ok,lam*.3,lam*8).clip(1e-6,1e6)
    return x,(r**2).sum(1)/(len(nb))
G=np.arange(-14,15)*.0020;PX,PY=np.meshgrid(G,G);shape=PX.shape
print('合成：カメラ距離 42 cm、面の1画素 約0.6 mm。誤差は中央値');print('  %-8s %-10s %6s | 高さmm:位置だけ 歪みも | 傾き度(実際の大きさ):位置だけ 歪みも | 傾きの相関 位置だけ 歪みも'%('模様','形','位置ずれ'))
Ts={n:tex(n) for n in('リンゴ','岩','スピーカー')}
for n,T in Ts.items(): print('   ',n,'の模様の強さ(明るさの標準偏差)',round(float((T.mean(2)-cv2.GaussianBlur(T.mean(2),(0,0),40)).std()),1))
for tn in Ts:
    for kind,a,l,px in(('しわ',.0005,.006,.3),('しわ',.001,.010,.3),('しわ',.001,.010,0.),('凹凸',.001,.015,.3)):
        f=height(kind,a,l);I=shoot(Ts[tn],f,True,False);PO=pose_err(px);P=np.stack([PX.ravel(),PY.ravel(),np.full(PX.size,a/2 if kind=='凹凸' else 0.)],1);h=f(P[:,0],P[:,1])-P[:,2];p,q=grad(f,P[:,0],P[:,1]);R={}
        for t in(False,True):
            x,_=fit(I,0,[1,2,3,4,5,6],P,t,int(sys.argv[2]));z=x[:,0].reshape(shape);zf=z-np.median(z-h.reshape(shape))
            if t: s1,s2=x[:,1],x[:,2]
            else: b=cv2.GaussianBlur(z,(0,0),.7);s2,s1=[c.ravel() for c in np.gradient(b,.002)]
            nrm=lambda p,q:np.stack([-p,-q,np.ones_like(p)],-1)/np.sqrt(1+p*p+q*q)[:,None];R[t]=(np.median(np.abs(zf.ravel()-h))*1000,np.median(np.degrees(np.arccos(np.clip((nrm(s1,s2)*nrm(p,q)).sum(-1),-1,1)))),np.corrcoef(np.r_[s1,s2],np.r_[p,q])[0,1])
        flat=np.median(np.degrees(np.arctan(np.hypot(p,q))))
        print('  %-7s %s%.1f×%dmm %4.1fpx | %.2f  %.2f | %.1f度: %.1f  %.1f | %.2f  %.2f'%(tn,kind,a*1000,l*1000,px,R[False][0],R[True][0],flat,R[False][1],R[True][1],R[False][2],R[True][2]));sys.stdout.flush()
if len(sys.argv)>3: sys.exit()
# ---- 反射と陰影：面にそろえて重ねたとき、写真で動く明るさ＝反射、動かず色味が変わらない＝陰影、色味も変わる＝模様
from numpy.linalg import svd
def auc(s,y): o=np.argsort(s);r=np.empty(len(s));r[o]=np.arange(len(s));y=y.astype(bool);return (r[y].mean()-(y.sum()-1)/2)/max(1,(~y).sum())
g=np.linspace(-.035,.035,141);X,Y=np.meshgrid(g,g)
for tn in Ts:
    f=height('しわ',.001,.010);I=shoot(Ts[tn],f,True,True);S=[];Sp=[]
    for (R,t),(im,sp) in zip(cams,I):
        q=(np.stack([X,Y,f(X,Y)],-1)-t)@R;u=(F*q[...,0]/q[...,2]+C0[0]).astype(np.float32);v=(F*q[...,1]/q[...,2]+C0[1]).astype(np.float32);S.append(cv2.remap(im,u,v,1));Sp.append(cv2.remap(sp.astype(np.float32),u,v,1))
    S=np.stack(S);Sp=np.stack(Sp);med=np.median(S,0);d=cv2.GaussianBlur((S[0]-med).mean(2),(0,0),1.);y=(Sp[0]>25)&(np.median(Sp,0)<10);n_=(Sp[0]<3)
    one=S[0].mean(2);k=y|n_;print('反射 %s：見分けの正しさ(0.5=でたらめ 1=完全) 1枚の明るさ %.2f、写真どうしの差 %.2f'%(tn,auc(one[k],y[k]),auc(d[k],y[k])))
    p,q=grad(f,X,Y);n=np.stack([-p,-q,np.ones_like(p)],-1);n/=np.linalg.norm(n,axis=-1,keepdims=True);sh=np.log(.35+.65*np.clip(n@Lt,0,1)/Lt[2]);L=np.log(med+3);A=np.c_[n.reshape(-1,3)]
    lum=L.mean(2);w=np.linalg.lstsq(np.c_[A,np.ones(len(A))],lum.ravel(),rcond=None)[0];est=(np.c_[A,np.ones(len(A))]@w).reshape(lum.shape);print('陰影 %s：実際の陰影との相関 明るさのまま %.2f、面の向きで当てはめ %.2f（陰影の大きさ %.0f%%）'%(tn,np.corrcoef(lum.ravel(),sh.ravel())[0,1],np.corrcoef(est.ravel(),sh.ravel())[0,1],100*sh.std()))
