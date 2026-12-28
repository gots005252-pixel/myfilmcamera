exec(open('/home/claude/shp/sh.py').read())
from rd import load
D_='/home/claude/shp/in/';P_=np.load(D_+'pose.npz');f=float(P_['f']);R,T=P_['R'],P_['t'];n=[i for i in range(48) if os.path.exists(D_+'%02d.exr'%i) or os.path.exists(D_+'%02d.npz'%i)];rng=np.random.default_rng(0);EX=1.4;sr=lambda a:np.clip(a,0,1)**(1/2.2);W_,H_=800,450
A={i:load(i,D_) for i in n};Tn=T+rng.normal(0,.0004,T.shape)
st=.0025;gx=np.arange(-.114,.1141,st);gz=np.arange(-.074,.0741,st);X0,Z0=np.meshgrid(gx,gz);sh=X0.shape;X=np.stack([X0,np.full(sh,.02),Z0],-1).reshape(-1,3)
def hgt(x,z):
    g=lambda cx,cz,a,q:a*np.exp(-((x-cx)**2+(z-cz)**2)/(2*q*q));c=lambda cx,cz,a,R:a*np.clip(1-((x-cx)**2+(z-cz)**2)/R**2,0,1)**2;w=np.clip(1-((x)/38)**2,0,1)**2*np.clip(1-((z-38)/32)**2,0,1)**2
    return g(-75,-38,-.6,10)+g(0,-38,.6,10)+g(75,-38,-.2,5)+c(-75,38,3,33)+c(75,38,-3,33)+.18*np.sin(2*np.pi*x/20)*w
HT=hgt(X0*1e3,Z0*1e3);sx=(hgt(X0*1e3+.1,Z0*1e3)-hgt(X0*1e3-.1,Z0*1e3))/.2;sz=(hgt(X0*1e3,Z0*1e3+.1)-hgt(X0*1e3,Z0*1e3-.1))/.2
I=[];M=[]
for i in n:
    a=sr(cv2.GaussianBlur(A[i]['I'],(0,0),.6)*EX)*255+np.random.default_rng(i).normal(0,1.5,A[i]['I'].shape);_,b=cv2.imencode('.jpg',a.clip(0,255).astype(np.uint8)[...,::-1],[1,94]);b=cv2.imdecode(b,1)[...,::-1].astype(np.float32);b=cv2.GaussianBlur((b/255)**2.2/EX,(0,0),1.1);q=(X-Tn[i])@R[i];u=(f*q[:,0]/q[:,2]+W_/2-.5).astype(np.float32);v=(f*q[:,1]/q[:,2]+H_/2-.5).astype(np.float32);I.append(cv2.remap(b,u.reshape(sh),v.reshape(sh),1).reshape(-1,3));M.append((u>4)&(v>4)&(u<W_-5)&(v<H_-5))
I=np.stack(I);W0=np.stack(M).astype(np.float32);W0*=np.where(I.max(2)*EX>.93,.3,1.);C=Tn[n];Vd=C[:,None]-X[None];Vd/=np.linalg.norm(Vd,axis=2,keepdims=True)
X_c=np.array([0,.02,0]);RHO=None
def far(r,X): # まわりの光は有限の距離 RHO にある：点の位置による向きの差を直す
    if RHO is None: return r
    q=(X-X_c)[None]+RHO*r;return q/np.linalg.norm(q,axis=-1,keepdims=True)
def refl(N): c=(Vd*N[None]).sum(2);return c,far(2*c[...,None]*N[None]-Vd,X)
nrm=lambda p,q:(lambda a:a/np.linalg.norm(a,axis=1,keepdims=True))(np.stack([-p,np.ones_like(p),-q],1))
def light(N,I,sub): c,r=refl(N);bn,bw=basis(r[:,sub]);D,E,W,a=fit_gloss(I[:,sub],W0[:,sub],c[:,sub],bn,bw,lam=.004,it=5);pr=D+a[...,None]*look(E,bn,bw);return E,float(np.mean(np.abs(I[:,sub]-pr))),r
def step(p,q,E,I,rad,k,agg): # 各点で傾きの候補を比べる
    ME=raster(E);g=np.linspace(-rad,rad,k);best=np.full(len(p),9e9);bp,bq=p.copy(),q.copy();cc=np.zeros((k,k,len(p)),np.float32)
    for a,dp in enumerate(g):
        for b,dq in enumerate(g):
            c,r=refl(nrm(p+dp,q+dq));L=samp(ME,r)*(fres(c)/.04)[...,None];e=I-L;m=(W0[...,None]*e).sum(0)/W0.sum(0)[:,None];z=np.abs(e-m).mean(2);z=np.minimum(z/(.006+.12*I.mean(2)),3.);cc[a,b]=cv2.GaussianBlur((W0*z).sum(0).reshape(sh)/W0.sum(0).reshape(sh),(0,0),agg).ravel()
    ix=cc.reshape(k*k,-1).argmin(0);a,b=ix//k,ix%k;j=np.arange(len(p));sb=lambda l,m,r:np.where(l-2*m+r>1e-6,.5*(l-r)/np.maximum(l-2*m+r,1e-6),0).clip(-.5,.5);h=g[1]-g[0];a1,b1=a.clip(1,k-2),b.clip(1,k-2);da=np.where(a==a1,sb(cc[a1-1,b,j],cc[a1,b,j],cc[a1+1,b,j]),0);db=np.where(b==b1,sb(cc[a,b1-1,j],cc[a,b1,j],cc[a,b1+1,j]),0);return p+g[a]+da*h,q+g[b]+db*h,cc.reshape(k*k,-1).min(0)
def integ(p,q): # 傾き → 高さ mm（最小二乗）、面の傾きは引く
    import scipy.sparse as sp,scipy.sparse.linalg as sl;h,w=sh;id_=np.arange(h*w).reshape(sh);P,Q=p.reshape(sh),q.reshape(sh);r=[];ro=[]
    def add(i,j,d): r.append(d);ro.append((i,j))
    add(id_[:,:-1].ravel(),id_[:,1:].ravel(),((P[:,:-1]+P[:,1:])/2*st*1e3).ravel());add(id_[:-1].ravel(),id_[1:].ravel(),((Q[:-1]+Q[1:])/2*st*1e3).ravel());i=np.concatenate([a for a,_ in ro]);j=np.concatenate([b for _,b in ro]);d=np.concatenate(r);m=len(d);G=sp.csr_matrix((np.r_[-np.ones(m),np.ones(m)],(np.r_[np.arange(m),np.arange(m)],np.r_[i,j])),(m,h*w));return sl.spsolve((G.T@G+1e-9*sp.eye(h*w)).tocsc(),G.T@d).reshape(sh)
B_=np.c_[X0.ravel(),Z0.ravel(),np.ones(X0.size)];flat=((np.abs(sx)+np.abs(sz))<.004).ravel();detr=lambda H:H-(B_@np.linalg.lstsq(B_[flat],H.ravel()[flat],rcond=None)[0]).reshape(sh)
def run(I,rho,it=5,verb=True):
    global RHO;RHO=rho;p=np.zeros(len(X));q=p.copy();sub=rng.choice(len(X),1700,False)
    for k in range(it):
        E,er,_=light(nrm(p,q),I,sub);rad,kk,ag=((.24,13,1.3),(.16,11,1.),(.08,9,.9),(.05,9,.8),(.03,7,.8))[min(k,4)];p,q,c=step(p,q,E,I,rad,kk,ag);sm=lambda a:cv2.GaussianBlur(a.reshape(sh).astype(np.float32),(0,0),.7).ravel().astype(float);p,q=sm(p),sm(q);p-=np.median(p);q-=np.median(q)
    return p,q,E,light(nrm(p,q),I,sub)[1]
def score(p,q,nm):
    N=nrm(p,q);Nt=nrm(sx.ravel(),sz.ravel());e=np.degrees(np.arccos(np.clip((N*Nt).sum(1),-1,1)));b=~flat;e0=np.degrees(np.arccos(np.clip(Nt[:,1],-1,1)));H=detr(integ(p,q));k=lambda a,b_:np.corrcoef(a,b_)[0,1];print('%s：向きの誤差 凹凸のある所 %.1f°（平らと仮定 %.1f°）、平らな所 %.1f°｜傾きの相関 %.2f 高さの相関 %.2f 高さの誤差 %.2f mm（平らと仮定 %.2f）'%(nm,np.median(e[b]),np.median(e0[b]),np.median(e[flat]),k(np.r_[p[b],q[b]],np.r_[sx.ravel()[b],sz.ravel()[b]]),k(H.ravel(),HT.ravel()),np.sqrt(np.mean((H-HT)**2)),np.sqrt(np.mean(HT**2))))
    r=[]
    for t,cx,cz,a in(('へこみ0.6',-75,-38,14),('ふくらみ0.6',0,-38,14),('小へこみ0.2',75,-38,8),('丘3',-75,38,20),('くぼみ3',75,38,20)): d=np.hypot(X0*1e3-cx,Z0*1e3-cz);c0=d<4;rg=(d>a+(12 if a>=20 else 9))&(d<a+(19 if a>=20 else 16));r.append('%s: %+.2f（正解 %+.2f）'%(t,H[c0].mean()-H[rg].mean(),HT[c0].mean()-HT[rg].mean()))
    w=(np.abs(X0)<.026)&(np.abs(Z0-.038)<.012);r.append('波の相関 %.2f'%k((H-cv2.GaussianBlur(H,(0,0),6))[w],(HT-cv2.GaussianBlur(HT,(0,0),6))[w]));print('   ','、'.join(r));return H
if __name__=='__main__':
    print('写真',len(n),'点',len(X));import time;t=time.time();er=[]
    for rho in(None,2.5,1.8,1.4,1.1): RHO=rho;er.append((light(nrm(np.zeros(len(X)),np.zeros(len(X))),I,np.nonzero(flat)[0][::3])[1],rho))
    print('光までの距離の選び（食い違い、距離 m）',[(round(e*1e3,2),r) for e,r in er]);rho=min(er,key=lambda a:a[0])[1]
    p,q,E,e=run(I,rho);H=score(p,q,'光り方から逆算');print('  計算 %.0f 秒'%(time.time()-t));J=I[rng.permutation(len(n))];p2,q2,_,_=run(J,rho);score(p2,q2,'対照（写真の順を入れ替え）');pickle.dump((H,HT,p,q,sh),open('shp/board.pkl','wb'))
    v=lambda h,m:cv2.applyColorMap(np.clip(127.5+127.5*h/m,0,255).astype(np.uint8),cv2.COLORMAP_TURBO);u=lambda a:cv2.resize(a,None,fx=8,fy=8,interpolation=cv2.INTER_CUBIC);cv2.imwrite('shp/b.jpg',np.vstack([np.hstack([u(v(HT,3.)),u(v(H,3.))]),np.hstack([u(v(HT,.7)),u(v(H,.7))])]))
