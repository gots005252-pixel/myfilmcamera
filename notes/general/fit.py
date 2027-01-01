# 全ての被写体に同じ設定で：今の面 → 薄い楕円の要素（線・板・面を区別しない）→ 写真に合わせる
# 使い方 fit.py <記録> <Harness の出力> <保存名> [枚数] [回数]
import time;from data import *;import torch,torch.nn.functional as Fn;from ras import Ras,fwd
torch.set_flush_denormal(True);torch.set_num_threads(int(os.environ.get("TT","1")));E_=lambda k,v: type(v)(float(os.environ.get(k,v)))
def quat(q): q=Fn.normalize(q,dim=1);w,x,y,z=q.unbind(1);return torch.stack([1-2*(y*y+z*z),2*(x*y-w*z),2*(x*z+w*y),2*(x*y+w*z),1-2*(x*x+z*z),2*(y*z-w*x),2*(x*z-w*y),2*(y*z+w*x),1-2*(x*x+y*y)],1).view(-1,3,3)
def qfrom(n): # 法線 → 向き
    n=n/(np.linalg.norm(n,axis=1)[:,None]+1e-12);u=np.where(np.abs(n[:,1:2])<.9,[0,1.,0],[1.,0,0]);a=np.cross(u,n);a/=np.linalg.norm(a,axis=1)[:,None];b=np.cross(n,a);from scipy.spatial.transform import Rotation as Ro;return Ro.from_matrix(np.stack([a,b,n],2)).as_quat()[:,[3,0,1,2]]
class SS(torch.autograd.Function): # 7x7 の SSIM（b は動かない）
    @staticmethod
    def forward(c,a,b):
        a,b=a.detach().numpy(),b.numpy();p=lambda x:cv2.boxFilter(x,-1,(7,7),borderType=cv2.BORDER_CONSTANT);ma,mb=p(a),p(b);X=2*ma*mb+1e-4;Y=2*(p(a*b)-ma*mb)+9e-4;Z=ma*ma+mb*mb+1e-4;U=p(a*a)-ma*ma+p(b*b)-mb*mb+9e-4;S=X*Y/(Z*U);n=S.size
        gy=X/(Z*U)*2/n;gu=-S/U/n;gm=(2*mb*Y/(Z*U)-S/Z*2*ma)/n-gy*mb-gu*2*ma;c.g=torch.from_numpy(p(gm)+b*p(gy)+2*a*p(gu));return torch.tensor(float(S.mean()))
    @staticmethod
    def backward(c,g): return c.g*g,None
ssim=SS.apply
class Model:
    def __init__(s,d,sp,seed=0):
        rng=np.random.default_rng(seed);s.d=d;s.u=sp/.0012;ar=np.linalg.norm(np.cross(d.V[d.F[:,1]]-d.V[d.F[:,0]],d.V[d.F[:,2]]-d.V[d.F[:,0]]),axis=1).sum()/2;X,n=samp(d.V,d.F,int(ar/sp**2*4),rng)
        q=np.load(os.environ['INIT']) if os.environ.get('INIT') else None
        if q is not None and 'A' in q and q['A'][1]<q['A'][0]-.05: print('探し直した面は写真に合わない（%.0f→%.0f %%）ので使わない'%tuple(100*q['A']));q=None   # 大きい物で崩れる
        if q is not None: # 始めの位置：写真で測れた点（3 mm 以内に SU 個以上）のある所は探し直した面（loop）、無い所は今の面
            V,F=q['V'].astype(float),q['F'].astype(np.int64);ar=np.linalg.norm(np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]),axis=1).sum()/2;X1,n1=samp(V,F,int(ar/sp**2*4),rng)
            k=np.isfinite(KT(q['P']).query(X1,E_('SU',5),distance_upper_bound=.003*s.u)[0][:,-1]);X1,n1=X1[k],n1[k];far=KT(X1).query(X)[0]>.003*s.u;X,n=np.r_[X1,X[far]],np.r_[n1,n[far]];print('始めの位置：測れた所 %.0f %%、今の面から %.0f %%'%(100*k.mean(),100*far.mean()),flush=True)
        k=thin(X,sp*.85);X,n=X[k],n[k]
        a,b=d.V.min(0)-.05*s.u,d.V.max(0)+.05*s.u;fs=.003*s.u;g=np.stack(np.meshgrid(np.arange(a[0],b[0],fs),np.arange(a[2],b[2],fs)),-1).reshape(-1,2);Fl=np.c_[g[:,0],np.full(len(g),d.fl),g[:,1]];s.nobj=len(X)
        P=np.r_[X,Fl];n=np.r_[n,np.tile([0,1.,0],(len(Fl),1))];sz=np.r_[np.full(len(X),sp*.6),np.full(len(Fl),fs*.6)];T=lambda x:torch.tensor(np.asarray(x),dtype=torch.float32)
        s.p=dict(x=T(P),q=T(qfrom(n)),s=T(np.log(np.c_[sz,sz])),o=torch.full((len(P),),1.4),c=T(s.color(P,n)),v=torch.zeros(len(P),3));s.obj=torch.arange(len(P))<len(X);s.x0=s.p['x'].clone();s.pose=torch.zeros(d.N,6);s.gain=torch.zeros(d.N,3);s.off=torch.zeros(d.N,3);s.link();s.opt()
    def color(s,P,n): # 見える写真の色の中央値
        d=s.d;C=np.full((len(d.tr),len(P),3),np.nan,np.float32)
        for a,i in enumerate(d.tr): p=(P-d.t[i])@d.R[i];u=d.K[0]*p[:,0]/p[:,2]+d.K[2];v=d.K[1]*p[:,1]/p[:,2]+d.K[3];g=(u>=0)&(v>=0)&(u<W-1)&(v<H-1)&(p[:,2]>.05);ui,vi=np.round(u[g]).astype(int),np.round(v[g]).astype(int);ok=p[g,2]<d.Z[i][vi,ui]+.004;w=np.nonzero(g)[0][ok];C[a,w]=d.I[i][vi[ok],ui[ok]]/255.
        import warnings;warnings.simplefilter('ignore');c=np.nanmedian(C,0);m=np.isnan(c[:,0]);c[m]=np.nanmedian(c,0);return c
    def tex(s): # 要素ごとの手がかりの強さ（0＝無地 1＝模様あり）：見える写真の、雑音を引いた明暗の変化
        d=s.d
        if not hasattr(d,'G'):
            d.G=[]
            for i in d.tr:
                g=cv2.GaussianBlur(cv2.cvtColor(d.I[i],cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),1.);gx=cv2.Sobel(g,-1,1,0,ksize=3)/8;gy=cv2.Sobel(g,-1,0,1,ksize=3)/8;e=cv2.GaussianBlur(gx*gx+gy*gy,(0,0),3.)
                h=cv2.cvtColor(d.I[i],cv2.COLOR_BGR2GRAY).astype(np.float32);nz=(h-cv2.GaussianBlur(h,(0,0),1.))**2;lv=np.clip(g/16,0,15).astype(int);nz=cv2.GaussianBlur(nz,(0,0),3.);t=np.array([np.percentile(nz[lv==k],10) if (lv==k).sum()>500 else np.nan for k in range(16)]);t=np.where(np.isnan(t),np.nanmedian(t),t);d.G.append(np.sqrt(np.maximum(e/(t[lv]*.05+.05)-1.,0)).astype(np.float32))
        X=s.p['x'].detach().numpy();C=np.full((len(d.tr),len(X)),np.nan,np.float32)
        for a,i in enumerate(d.tr): p=(X-d.t[i])@d.R[i];u=d.K[0]*p[:,0]/p[:,2]+d.K[2];v=d.K[1]*p[:,1]/p[:,2]+d.K[3];g=(u>=0)&(v>=0)&(u<W-1)&(v<H-1)&(p[:,2]>.05);ui,vi=np.round(u[g]).astype(int),np.round(v[g]).astype(int);ok=p[g,2]<d.Z[i][vi,ui]+.004;w=np.nonzero(g)[0][ok];C[a,w]=d.G[a][vi[ok],ui[ok]]
        import warnings;warnings.simplefilter('ignore');m=np.nanmedian(C,0);g=~np.isnan(m);t=KT(X[g]);e,j=t.query(X,60,distance_upper_bound=.008*s.u);v=np.where(np.isfinite(e),np.r_[m[g],np.nan][np.minimum(j,g.sum())],np.nan);return np.nan_to_num(np.nanpercentile(v,75,axis=1))   # まわり 8 mm のいちばん模様のある所で見る（まだら・暗い溝を無地と誤らない）
    def link(s): # 隣とのつながり（向きの近い近所。固定）と、まとめて動かす群
        X=s.p['x'].detach().numpy();n=quat(s.p['q']).detach().numpy()[:,:,2];k=9;e,j=KT(X).query(X,k);i=np.repeat(np.arange(len(X)),k-1);j=j[:,1:].ravel();ok=(np.abs((n[i]*n[j]).sum(1))>.7)&(e[:,1:].ravel()<.006*s.u);s.i,s.j=torch.tensor(i[ok]),torch.tensor(j[ok]);s.tx=torch.tensor(s.tex(),dtype=torch.float32);wp=1/(1+(s.tx/E_('TX',5.))**2);s.wl=1+E_('WP',25.)*torch.minimum(wp[s.i],wp[s.j])
        cs=E_('GRP',.010)*s.u;c=thin(X,cs);s.cen=torch.tensor(X[c],dtype=torch.float32);s.g=torch.tensor(KT(np.c_[X[c],n[c]*cs*.4]).query(np.c_[X,n*cs*.4])[1]);s.gw=torch.zeros(len(c),3);s.gt=torch.zeros(len(c),3)
    def opt(s,old=None):
        s.LR=dict(x=s.u**E_('UX',.5)*.00012*E_('XL',2.5),q=.006,s=.012,o=.04,c=.006,v=.003);pr=[]
        for k in s.p: s.p[k]=s.p[k].detach().requires_grad_();pr.append(dict(params=[s.p[k]],lr=s.LR[k],name=k))
        for k,l in(('gw',.004*E_('GL',2.)),('gt',s.u**E_('UX',.5)*.00004*E_('GL',2.)),('pose',.0002),('gain',.002),('off',.001)): setattr(s,k,getattr(s,k).detach().requires_grad_());pr.append(dict(params=[getattr(s,k)],lr=l,name=k))
        s.ad=torch.optim.Adam(pr,eps=1e-15);s.base=[g['lr'] for g in pr]
    def pos(s): # 群の動き＋1 つずつの動き
        r=s.p['x']-s.cen[s.g];w=s.gw[s.g]*.02 if False else s.gw[s.g];return s.cen[s.g]+r+torch.cross(w,r,dim=1)+s.gt[s.g]
    def render(s,i,box=None,feat=None,obj=False,X=None):
        d=s.d;K=d.K;x0,x1,y0,y1=box or d.box[i];X=s.pos() if X is None else X;R=torch.tensor(d.R[i],dtype=torch.float32);t=torch.tensor(d.t[i],dtype=torch.float32);w=s.pose[i,:3];z0=torch.zeros(());Kx=torch.stack([torch.stack([z0,-w[2],w[1]]),torch.stack([w[2],z0,-w[0]]),torch.stack([-w[1],w[0],z0])]);R=R@(torch.eye(3)+Kx);t=t+s.pose[i,3:]
        p=(X-t)@R;z=p[:,2];ok=(z>.05)
        if obj: ok=ok&s.obj
        Q=quat(s.p['q']);ax=Q[:,:,:2].transpose(1,2)@R*torch.exp(s.p['s'])[...,None];nz=z.clamp(min=.05);u=K[0]*p[:,0]/nz+K[2]-x0;v=K[1]*p[:,1]/nz+K[3]-y0
        J=torch.stack([K[0]*(ax[...,0]-(p[:,0]/nz)[:,None]*ax[...,2])/nz[:,None],K[1]*(ax[...,1]-(p[:,1]/nz)[:,None]*ax[...,2])/nz[:,None]],2) # (n,2 軸,2)
        a=(J[...,0]**2).sum(1);b=(J[...,0]*J[...,1]).sum(1);c=(J[...,1]**2).sum(1);d0=(a*c-b*b).clamp(min=0);e=.25;a,c=a+e,c+e;dt=a*c-b*b;S=torch.stack([c/dt,-b/dt,a/dt],1)
        m1=torch.sqrt((J**2).sum(2).amax(1)+1e-9);o=torch.sigmoid(s.p['o'])*torch.sqrt(((d0+e*(a+c-2*e)*.0+1e-6)/(dt)).clamp(max=1)).clamp(min=0)**.5   # 画素より細い物は薄く
        vd=Fn.normalize(X-t,dim=1);col=s.p['c']+(s.p['v']*vd).sum(1,keepdim=True);n=Q[:,:,2];nc=n@R;nc=nc*torch.where((nc*p).sum(1,keepdim=True)>0,-1.,1.);f=torch.cat([col,z[:,None],nc],1) if feat is None else feat
        bx=3*np.sqrt(np.stack([a.detach().numpy(),c.detach().numpy()],1));un,vn=u.detach().numpy(),v.detach().numpy();ok=ok.numpy()&(un+bx[:,0]>0)&(vn+bx[:,1]>0)&(un-bx[:,0]<x1-x0)&(vn-bx[:,1]<y1-y0);od=np.nonzero(ok)[0];od=od[np.argsort(z.detach().numpy()[od],kind='stable')].astype(np.int64)
        im,T=Ras.apply(torch.stack([u,v],1),S,o,f,bx.astype(np.float64),od,x1-x0,y1-y0);return im,T,(u,v)
    def image(s,i,**k):
        im,T,uv=s.render(i,**k);bg=torch.tensor(s.d.BG[i],dtype=torch.float32)/255;c=(im[...,:3])*torch.exp(s.gain[i])+s.off[i]*(1-T)[...,None]+T[...,None]*bg;return c,im,T,uv
    def target(s,i): x0,x1,y0,y1=s.d.box[i];return torch.tensor(s.d.I[i][y0:y1,x0:x1],dtype=torch.float32)/255
    def loss(s,i,it,n):
        c,im,T,uv=s.image(i);g=s.target(i);l1=(c-g).abs().mean();w=((g.mean(2,keepdim=True)+.03)/.25)**(-.5*E_('DK',1.));w=(w/w.mean()).clamp(max=4.);L=.8*((c-g).abs()*w).mean()+.2*(1-ssim(c,g));X=s.pos();Q=quat(s.p['q']);nn_=Q[:,:,2];dx=X[s.j]-X[s.i];lk=((dx*nn_[s.i]).sum(1)/(.0005*s.u));wl=E_('LK',.02);L=L+wl*(s.wl*(torch.sqrt(1+lk**2)-1)).mean()   # 隣と同じ面にいる
        if wl: L=L+wl*.3*(s.wl*(1-(nn_[s.i]*nn_[s.j]).sum(1).abs())).mean()
        pr=E_('PR',.001);L=L+pr*(torch.sqrt(1+((X-s.x0)/(.001*s.u)).pow(2).sum(1))-1)[s.obj].mean()+pr*5*((X-s.x0)[~s.obj]/(.001*s.u)).pow(2).mean()   # 証拠が無ければ動かない
        a=torch.sigmoid(s.p['o']);L=L+E_('OP',.004)*(it>n*.55)*(a*(1-a))[s.obj].mean()*4+E_('SPA',.0015)*(a*(1+3*(X[:,1]<s.d.fl+.008*s.u)))[s.obj].mean()+.02*(s.pose/.002).pow(2).mean()+.01*s.gain.pow(2).mean();sz=torch.exp(s.p['s']);L=L+.05*Fn.relu(sz/(.0025*s.u)-1)[s.obj].mean()
        return L,l1,uv
    def densify(s,G,it):
        with torch.no_grad():
            X=s.pos();a=torch.sigmoid(s.p['o']);sz=torch.exp(s.p['s']);keep=((a>.06)&(sz.amin(1)>.00003))|~s.obj;g=G*s.obj*keep;nmax=E_('NM',90000);k=min(int(s.obj.sum()*.18),max(0,nmax-int((keep&s.obj).sum())));sp=torch.zeros(len(a),dtype=torch.bool)
            if k>0: th=torch.topk(g,k).values[-1];sp=(g>=th)&(g>0)&(sz.amax(1)>.0003)
            Q=quat(s.p['q']);m=sz.argmax(1);ax=Q[torch.arange(len(m)),:,m]*sz.amax(1)[:,None]*.6;q={}
            for nm in s.p:
                v=X if nm=='x' else s.p[nm].detach();v1,v2=v[keep&~sp].clone(),v[sp].clone();v3=v2.clone()
                if nm=='x': v2=v2+ax[sp];v3=v3-ax[sp]
                if nm=='s': r=torch.arange(int(sp.sum()));v2[r,m[sp]]-=np.log(1.7);v3[r,m[sp]]-=np.log(1.7)
                q[nm]=torch.cat([v1,v2,v3])
            s.x0=torch.cat([s.x0[keep&~sp],s.x0[sp],s.x0[sp]]);s.obj=torch.cat([s.obj[keep&~sp],s.obj[sp],s.obj[sp]]);s.p=q
        s.link();s.opt();return int(sp.sum()),int((~keep).sum())
    def run(s,n=900,verbose=True):
        d=s.d;rng=np.random.default_rng(0);t0=time.time();G=torch.zeros(len(s.obj));C=torch.zeros(len(s.obj));bag=[];ds=[int(n*x) for x in(.2,.35,.5,.65)]
        for it in range(n):
            if not bag: bag=list(rng.permutation(d.tr))
            i=bag.pop();f=.05**(it/n)
            for g,b in zip(s.ad.param_groups,s.base): g['lr']=b*(f if g['name'] in('x','gt','gw','pose') else .3**(it/n))
            s.ad.zero_grad();L,l1,uv=s.loss(i,it,n);uv[0].retain_grad();uv[1].retain_grad();L.backward();gu=torch.sqrt(uv[0].grad**2+uv[1].grad**2);G+=gu;C+=gu>0;s.ad.step()
            with torch.no_grad(): s.p['s'].clamp_(np.log(.00002),np.log(.004*s.u));s.p['c'].clamp_(0,1.5)
            if it in ds: a=s.densify(G/C.clamp(min=1),it);G=torch.zeros(len(s.obj));C=torch.zeros(len(s.obj));print('   %4.0f s %d：割った %d 消した %d 今 %d'%(time.time()-t0,it,*a,int(s.obj.sum())),flush=True)
            if verbose and it%100==99: print('%5.0f s %d L1 %.4f 確かめ用 %.2f dB'%(time.time()-t0,it+1,l1.item(),s.test()),flush=True)
    def test(s,full=False): # 使わない写真：明るさだけ合わせて比べる。物のまわりだけ
        r=[]
        with torch.no_grad():
            for i in s.d.te:
                c,im,T,_=s.image(i);g=s.target(i);x0,x1,y0,y1=s.d.box[i];m=torch.tensor(cv2.dilate(np.isfinite(s.d.Z[i]).astype(np.uint8),np.ones((9,9)))[y0:y1,x0:x1]>0)
                a,b=c[m],g[m];k=[np.polyfit(a[:,q].numpy(),b[:,q].numpy(),1) for q in range(3)];e=torch.stack([a[:,q]*float(k[q][0])+float(k[q][1])-b[:,q] for q in range(3)],1);r.append((-10*np.log10((e**2).mean().item())))
        return np.mean(r) if not full else r
    def points(s,th=.35): # 要素の面の上の点（形の採点用）
        with torch.no_grad(): X=s.pos().numpy();Q=quat(s.p['q']).numpy();z=np.exp(s.p['s'].numpy());a=torch.sigmoid(s.p['o']).numpy();k=np.nonzero(s.obj.numpy()&(a>th))[0]
        w=z[k].prod(1);rng=np.random.default_rng(0);j=k[rng.choice(len(k),200000,p=w/w.sum())];r=np.sqrt(rng.random(len(j)))*1.3;b=rng.random(len(j))*6.283;s.pn=Q[j,:,2];return X[j]+Q[j,:,0]*(z[j,0]*r*np.cos(b))[:,None]+Q[j,:,1]*(z[j,1]*r*np.sin(b))[:,None]
    def cov(s,i):
        with torch.no_grad(): T=s.render(i,obj=True)[1].numpy()
        o=np.zeros((H,W),bool);x0,x1,y0,y1=s.d.box[i];o[y0:y1,x0:x1]=T<.5;return o
    def save(s,f): np.savez(f,u=s.u,X=s.pos().detach().numpy(),obj=s.obj.numpy(),x0=s.x0.numpy(),pose=s.pose.detach().numpy(),gain=s.gain.detach().numpy(),off=s.off.detach().numpy(),**{k:v.detach().numpy() for k,v in s.p.items()})
def thin(X,r): # 間隔 r 以上に間引く
    return _th(X,r,np.floor((X-X.min(0))/r).astype(np.int64))
def _th(X,r,c):
    seen={};out=[]
    for i,(p,k) in enumerate(zip(X.tolist(),map(tuple,c.tolist()))):
        ok=True
        for a in(-1,0,1):
            for b in(-1,0,1):
                for e in(-1,0,1):
                    q=seen.get((k[0]+a,k[1]+b,k[2]+e))
                    if q is not None and (p[0]-q[0])**2+(p[1]-q[1])**2+(p[2]-q[2])**2<r*r: ok=False;break
                if not ok: break
            if not ok: break
        if ok: seen[k]=p;out.append(i)
    return np.array(out)
if __name__=='__main__':
    D,O,tag=sys.argv[1:4];NP=int(sys.argv[4]) if len(sys.argv)>4 else 72;n=int(sys.argv[5]) if len(sys.argv)>5 else 900
    d=load(D,O,NP);sp=E_('SP',.0012);ar=np.linalg.norm(np.cross(d.V[d.F[:,1]]-d.V[d.F[:,0]],d.V[d.F[:,2]]-d.V[d.F[:,0]]),axis=1).sum()/2;sp=max(sp,(ar/45000)**.5);print('写真 %d 面積 %.3f m2 要素の間隔 %.2f mm'%(d.N,ar,sp*1e3),flush=True)
    if d.true: q=samp(d.V,d.F,200000,np.random.default_rng(0));print('今の形 ',shape(d,q[0],lambda i:np.isfinite(d.Z[i]),q),flush=True)
    s=Model(d,sp);print('要素 %d（ほか床 %d） 群 %d'%(s.nobj,len(s.obj)-s.nobj,len(s.cen)),flush=True)
    if os.environ.get('FIX'): # 形は動かさず色だけ（比べる相手）
        for g in s.ad.param_groups:
            if g['name'] in('x','q','s','o','gw','gt'): g['params'][0].requires_grad_(False)
        s.densify=lambda *a:(0,0)
    s.run(n);s.save(tag+'.npz');print('確かめ用 %.2f dB'%s.test())
    if d.true: print('要素の形',shape(d,(q:=s.points()),s.cov,(q,s.pn)),flush=True)
