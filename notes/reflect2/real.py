import sys;sys.path[:0]=['/home/claude/w','/home/claude/refl'];import os;os.chdir('/home/claude')
from com import *;from core import *
REC.update({'マグ':('S3/Scan_20261223_225450/','jM',3.)})
def gains(o): # 写真ごとの明るさ・色味の差：場面全体の特徴点から
    f='refl/gain_%s.npy'%o.O
    if os.path.exists(f): return np.load(f)
    ob=o.ob;u,ix=np.unique(ob[:,3:],axis=0,return_inverse=True);ix=ix.ravel();n=len(o.P);C=np.zeros((len(ob),3),np.float32)
    for i in range(n):
        im=cv2.GaussianBlur(cv2.imread(o.D+o.P[i][0]).astype(np.float32),(0,0),2);k=np.nonzero(ob[:,0]==i)[0];sc=im.shape[1]/1280;a=np.round((ob[k,1]+.5)*sc-.5).astype(int).clip(0,im.shape[1]-1);b=np.round((ob[k,2]+.5)*sc-.5).astype(int).clip(0,im.shape[0]-1);C[k]=im[b,a][:,::-1]
    ok=(C.min(1)>8)&(C.max(1)<245);L=2.2*np.log(C.clip(1,255)/255);g=np.zeros((n,3));v=ob[:,0].astype(int);cn=np.bincount(ix[ok],minlength=len(u))
    for _ in range(25):
        m=np.stack([np.bincount(ix[ok],(L-g[v])[ok,c],len(u))/np.maximum(cn,1) for c in range(3)],1);r=L-m[ix]
        for i in range(n): k=ok&(v==i)&(cn[ix]>2);g[i]=np.median(r[k],0) if k.sum()>20 else g[i]
        g-=np.median(g,0)
    np.save(f,np.exp(g));return np.exp(g)
def collect(o,X,N,sg=.8,cmin=.3,tol=.007):
    g=gains(o);V=len(o.P);P=len(X);I=np.zeros((V,P,3),np.float32);W=np.zeros((V,P),np.float32)
    for i in range(V):
        u,v,q=o.proj(X,i);k=(q>.05)&(u>3)&(v>3)&(u<W_-4)&(v<H_-4);z=o.depth(i);ui,vi=np.where(k,u,0),np.where(k,v,0);zz=np.where(z>0,z,9);zm=cv2.erode(zz,np.ones((3,3)))[vi.astype(int),ui.astype(int)];vis=k&(q<zm+tol+.006*q);im=cv2.GaussianBlur(cv2.imread(o.D+o.P[i][0]).astype(np.float32),(0,0),sg);sc=im.shape[1]/W_;pad=-P%512;f=lambda a:np.pad(a.astype(np.float32),(0,pad)).reshape(-1,512);c=cv2.remap(im,f((ui+.5)*sc-.5),f((vi+.5)*sc-.5),1).reshape(-1,3)[:P,::-1];I[i]=(c.clip(0,255)/255)**2.2/g[i];W[i]=vis*np.where(c.max(1)>250,.3,1.)
    C=np.array(o.t);cs,r=geo(X,N,C);W=W*(cs>cmin);return I,W,cs,r,C
W_,H_=960,540
def surf(n):
    if n=='マグ':
        o=Rec('マグ');h=np.linspace(.004,.080,150);a=np.linspace(0,2*np.pi,420,endpoint=False);hh=np.linspace(-.010,.084,7);rr=np.array([33.7,34.8,36.0,37.2,38.3,39.5,40.3])/1e3;R=np.interp(h,hh,rr);sl=np.gradient(R,h);H,A=np.meshgrid(h,a,indexing='ij');Rm=R[:,None];X=np.stack([-.003+Rm*np.cos(A),H,.019+Rm*np.sin(A)],-1);N=np.stack([np.cos(A),-sl[:,None]*np.ones_like(A),np.sin(A)],-1);return o,X[::-1],N[::-1]
    if n.startswith('手すり'):
        o=Rec('水飲み場');c,d,r,L=((np.array([-.048,.671,.271]),np.array([.97,-.01,.25]),.0165,.163),(np.array([-.185,.678,-.036]),np.array([-.24,-.01,.97]),.0159,.260))[n.endswith('横')];d/=np.linalg.norm(d);e=np.cross([0,1.,0],d);e/=np.linalg.norm(e);f=np.cross(d,e);s=np.linspace(-.44*L,.44*L,int(L*1000));a=np.linspace(-np.pi,np.pi,110,endpoint=False);A,S_=np.meshgrid(a,s,indexing='ij');N=np.sin(A)[...,None]*e+np.cos(A)[...,None]*f*np.sign(f[1]);return o,c+S_[...,None]*d+r*N,N
    o=Rec('スピーカー');p,i=o.G[0],o.G[1];t=p[i];nn_=np.cross(t[:,1]-t[:,0],t[:,2]-t[:,0]);ar=np.linalg.norm(nn_,axis=1);nn_/=np.maximum(ar,1e-12)[:,None];c=t.mean(1);k=(np.abs(nn_[:,1])>.97)&(c[:,1]>.17);y=np.average(c[k,1],weights=ar[k]);A=np.c_[c[k,0],c[k,2],np.ones(k.sum())]*ar[k,None]**.5;s=np.linalg.lstsq(A,c[k,1]*ar[k]**.5,rcond=None)[0];N0=np.array([-s[0],1,-s[1]]);N0/=np.linalg.norm(N0);q=c[k];xz=np.repeat(q[:,[0,2]],np.maximum(1,(ar[k]/ar[k].min()).clip(1,40).astype(int)),0);rc=cv2.minAreaRect(xz.astype(np.float32)*1000);cc,(w,h),an=rc;print('上面の高さ %.1f mm 大きさ %.0f×%.0f mm'%(y*1000,w,h));m=8;u,v=np.meshgrid(np.arange(-w/2+m,w/2-m,1.),np.arange(-h/2+m,h/2-m,1.));a=np.radians(an);x=(cc[0]+u*np.cos(a)-v*np.sin(a))/1e3;z=(cc[1]+u*np.sin(a)+v*np.cos(a))/1e3;X=np.stack([x,s[0]*x+s[1]*z+s[2],z],-1);return o,X,np.broadcast_to(N0,X.shape).copy()
sr=lambda a:np.clip(a,0,1)**(1/2.2)
def study(n):
    o,X,N=surf(n);sh=X.shape[:2];Xf,Nf=X.reshape(-1,3),N.reshape(-1,3);I,W,cs,r,C=collect(o,Xf,Nf);
    if n=='マグ': # 取っ手のある方位は除き、写真ごとの自動補正の差（3色の比）を、面の色との中央値で合わせる
        az_=np.degrees(np.arctan2(Nf[:,2],Nf[:,0]))%360;hd=(az_>150)&(az_<215);W[:,hd]=0
    nv=(W>0).sum(0);good=nv>=10;print('==',n,'点',len(Xf),'10枚以上に写る点 %.0f%%'%(100*good.mean()),'1点の写真 中央',int(np.median(nv[good])))
    rng=np.random.default_rng(0);k=np.nonzero(good)[0];k=rng.choice(k,min(2200,len(k)),False);bn,bw=basis(r[:,k]);Ik,Wk,ck=I[:,k],W[:,k],cs[:,k];use=np.array([v for v in range(len(I)) if (W[v]>0).any()]);ho=use[2::5];Wt=Wk.copy();Wt[ho]=0
    if n=='マグ':
        half=np.arange(len(k))%2==0;G_=np.ones((len(I),1,3),np.float32);full=Wk*half   # 補正の差は半分の点だけで決め、残り半分で採点
        for _ in range(8):
            J=Ik/G_;Dd,Ee,Wr,aa=fit_gloss(J,full,ck,bn,bw,it=2);Pq=Dd+aa[...,None]*look(Ee,bn,bw)
            for v in use:
                m=full[v]>0
                if m.sum()>30: G_[v,0]*=np.median((J[v]/np.maximum(Pq[v],1e-3))[m],0)
            G_/=np.median(G_[use],0)
        print('写真ごとの自動補正の差（R,G,B 比の幅 10〜90%）',np.round(np.percentile(G_[use,0],[10,90],axis=0),2).tolist());Ik=Ik/G_;I=I/G_
    if n=='マグ' and os.environ.get('TAB'): # 机の映り込みを計算して引く。机の色はマグの近くの机の点の中央値
        gg=np.linspace(-.12,.12,40);xx_,zz_=np.meshgrid(gg-.003,gg+.019);m=np.hypot(xx_+.003,zz_-.019)>.06;Pt=np.stack([xx_[m],np.full(m.sum(),-.010),zz_[m]],-1);It,Wt_,*_=collect(o,Pt,np.tile([0,1.,0],(m.sum(),1)));It=It/G_;Lt=np.median(It[Wt_>0],0);print('机の色',np.round(Lt,3));Tb=table(Xf,r,cs,-.010,Lt);I=I-Tb;Ik=Ik-Tb[:,k]
    D,E,_,a=fit_gloss(Ik,Wt,ck,bn,bw);Tm,Em,_=fit_metal(Ik,Wt,bn,bw);D0=np.stack([wmed(Ik[...,c],Wt) for c in range(3)],-1);h=np.zeros(Wk.shape,bool);h[ho]=True;h&=(Wk>0)&(Wt.sum(0)>5);h&=(np.arange(len(k))%2==1)|(n!='マグ');er=lambda q:float(np.mean(np.minimum(np.abs(sr(Ik)-sr(q)).mean(2)[h],.2))*255);p0=np.broadcast_to(D0,Ik.shape);p1=D+a[...,None]*look(E,bn,bw);p2=Tm*look(Em,bn,bw);e=[er(p0),er(p1),er(p2)];cc=lambda q:np.corrcoef((sr(Ik)-sr(p0)).mean(2)[h],(sr(q)-sr(p0)).mean(2)[h])[0,1]
    print('使っていない写真の予測誤差(8bit)：色だけ %.1f、色＋反射 %.1f、金属 %.1f ／明るさの変化との相関 %.2f %.2f → 判定：%s'%(*e,cc(p1),cc(p2),['つや消し','つやのある塗装・陶器','金属'][int(np.argmin([e[0]*.97,e[1],e[2]]))]))
    # 再現性：カメラの方位で写真を2群に分け、それぞれから面の色を出す
    ce=Xf[k].mean(0);az=np.arctan2(*(C-ce)[:,[2,0]].T);best=None
    for t in np.linspace(0,np.pi,12,endpoint=False): s_=np.sin(az-t)>0;c_=np.minimum((Wk[s_]>0).sum(0),(Wk[~s_]>0).sum(0));m=(c_>=5).sum();best=max(best or(0,0),(m,t))
    s_=np.sin(az-best[1])>0;both=((Wk[s_]>0).sum(0)>=5)&((Wk[~s_]>0).sum(0)>=5)
    def two(f): A=[f(Wk*(q[:,None])) for q in(s_,~s_)];return float(np.median(np.abs(sr(A[0])-sr(A[1]))[both].mean(1))*255)
    metal=np.argmin(e)==2;med=lambda w,q=.5:np.stack([wmed(Ik[...,c],w,q) for c in range(3)],-1)
    if both.sum()>50: print('再現性（2群の面の色の差 8bit、点 %d）：1枚ずつの中央値 %.1f、暗い側20%% %.1f、分離 %.1f'%(both.sum(),two(med),two(lambda w:med(w,.2)),two(lambda w:fit_metal(Ik,w,bn,bw)[0]*np.median(D0)*2 if metal else fit_gloss(Ik,w,ck,bn,bw)[0])))
    # 全部の写真で解き、全点に展開
    if metal: _,E,_=fit_metal(Ik,Wk,bn,bw)
    else: _,E,_,_=fit_gloss(Ik,Wk,ck,bn,bw)
    nn_,ww=basis(r);Lk=look(E,nn_,ww);F=fres(cs)/.04
    if metal: S=None;T=((W[...,None]*Lk*I).sum(0)+1e-4)/((W[...,None]*Lk*Lk).sum(0)+2e-4);Do=T
    else: Rr=I-F[...,None]*Lk;Do=np.stack([wmed(Rr[...,c],W) for c in range(3)],-1).clip(0)
    M0=np.stack([wmed((I+Tb if n=='マグ' and os.environ.get('TAB') else I)[...,c],W) for c in range(3)],-1);TB_=(Tb if n=='マグ' and os.environ.get('TAB') else 0);I=I+TB_;Lk=Lk+TB_/np.maximum(F,1e-6)[...,None];pickle.dump(dict(sh=sh,D=Do,med=M0,E=E,W=W,I=I.astype(np.float16),Lk=Lk.astype(np.float16),F=F.astype(np.float16),good=good,metal=metal,X=X,N=N),open('refl/%s.pkl'%n,'wb'));return o
if __name__=='__main__':
    for n in sys.argv[1:]: study(n);sys.stdout.flush()
