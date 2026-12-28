# レースと外景の分離： I_v(p) = L(x) + τ(x) B(y)。 x＝レースの面の点、y＝その奥の外景の点。奥行きも写真から
import sys;sys.path.insert(0,'/home/claude/lace');from io_ import rd;import numpy as np,cv2,time,pickle,os;os.chdir('/home/claude/lace')
P=np.load('in/pose.npz');f=float(P['f']);rng=np.random.default_rng(4);W,H=1280,960;cx,cy=W/2-.5,H/2-.5;Rf=16;N=[i for i in range(32) if os.path.exists('in/%02d.exr'%i)];GAIN=1/.72;t00=time.time();say=lambda *a:print('%4.0fs'%(time.time()-t00),*a,flush=True)
def shot(i): # 8bit JPEG の写真にする（白飛び・雑音・ぼけ入り）→ 線形に戻す
    p='in/s%02d.jpg'%i
    if not os.path.exists(p): r=np.random.default_rng(i);a=cv2.GaussianBlur(rd('in/%02d.exr'%i),(0,0),.55)*GAIN;a=np.clip(a,0,1)**(1/2.2)*255+r.normal(0,1.6,a.shape);cv2.imwrite(p,np.clip(a[...,::-1],0,255).astype(np.uint8),[1,94])
    return (cv2.imread(p)[...,::-1].astype(np.float32)/255)**2.2
I={i:shot(i) for i in N};R={};T={}
for i in N: # 撮影位置の誤差（調整後の残りに相当：0.5mm・0.02度）
    w=rng.normal(0,np.radians(.02),3);R[i]=P['R'][i]@cv2.Rodrigues(w)[0];T[i]=P['t'][i]+rng.normal(0,.0005,3)
R[Rf],T[Rf]=P['R'][Rf],P['t'][Rf]
yy,xx=np.mgrid[0:H,0:W].astype(np.float32);ray0=np.stack([(xx-cx)/f,(yy-cy)/f,np.ones_like(xx)],-1)
rm=lambda a,u,v,m=1:cv2.remap(a,u.astype(np.float32),v.astype(np.float32),m,borderMode=cv2.BORDER_CONSTANT,borderValue=(np.nan,)*3)
def to(D,i,ray=ray0): X=(ray*D[...,None])@R[Rf].T+T[Rf];q=(X-T[i])@R[i];return f*q[...,0]/q[...,2]+cx,f*q[...,1]/q[...,2]+cy
def behind(u,v,i,D,z0): # 写真 i の画素 (u,v) の視線が、基準写真で奥行き D の面に当たる画素
    d=np.stack([(u-cx)/f,(v-cy)/f,np.ones_like(u)],-1)@(R[i].T@R[Rf]);c=(T[i]-T[Rf])@R[Rf];z=np.full(u.shape,z0,np.float32) if np.isscalar(z0) else z0
    for _ in range(9): s=(z-c[2])/d[...,2];p=c+s[...,None]*d;a=f*p[...,0]/p[...,2]+cx;b=f*p[...,1]/p[...,2]+cy;z=cv2.remap(D,a.astype(np.float32),b.astype(np.float32),0,borderMode=cv2.BORDER_REPLICATE)
    return a.astype(np.float32),b.astype(np.float32)
box=lambda a,r:cv2.boxFilter(a,-1,(r,r));G=lambda a,s:cv2.GaussianBlur(a,(0,0),s);near=sorted(N,key=lambda i:np.linalg.norm(T[i]-T[Rf]))
CF='st1.pkl';box=lambda a,r:cv2.boxFilter(a,-1,(r,r));G=lambda a,s:cv2.GaussianBlur(a,(0,0),s)
if os.path.exists(CF):
    Dl,edge,cov,M,T=pickle.load(open(CF,'rb'));near=sorted(N,key=lambda i:np.linalg.norm(T[i]-T[Rf]));A={i:rm(I[i],*to(Dl,i),2) for i in N};hp=lambda a:(lambda l:G(l,.7)-G(l,3.5))(np.log(np.nan_to_num(a).mean(2).clip(0)+.02))
else:
    exec(open('st1.py').read());pickle.dump((Dl,edge,cov,M,T),open(CF,'wb'))
bg0=np.stack([G(M[...,c],18) for c in range(3)],-1);dens=G((M.mean(2)-bg0.mean(2)),1.);thr=.10*np.median(M[cov]);flo=(dens>thr*1.0)&cov;flo=cv2.morphologyEx(flo.astype(np.uint8),cv2.MORPH_OPEN,np.ones((5,5)));flo=cv2.dilate(flo,np.ones((9,9)))>0;say('花柄とみなした割合 %.2f'%(flo&cov).sum().__truediv__(cov.sum()));cv2.imwrite('m.jpg',np.hstack([(np.clip(M[...,::-1],0,1)**.45*255).astype(np.uint8),np.repeat((flo*255).astype(np.uint8)[...,None],3,2)])[::2,::2])
core=cv2.erode((dens>.45*np.quantile(dens[cov],.985)).astype(np.uint8)*cov.astype(np.uint8),np.ones((3,3)))>0;say('花の芯 %.2f'%(core.sum()/cov.sum()))
# 布の明るさ F：ほとんど透けない花の芯の明るさを、なめらかに広げる
def cloth(tc,Bm): return np.stack([G((((M[...,c]-tc*Bm[...,c])/(1-tc))*core).astype(np.float32),13)/np.maximum(G(core.astype(np.float32),13),1e-4) for c in range(3)],-1)
def fillF(F): w=np.clip(G(core.astype(np.float32),13)/.03,0,1)[...,None];wide=np.stack([G((M[...,c]*core).astype(np.float32),60)/np.maximum(G(core.astype(np.float32),60),1e-4) for c in range(3)],-1);return np.clip(F*w+wide*(1-w),.01,1.2).astype(np.float32)
F0=fillF(cloth(.06,np.full((H,W,3),.25,np.float32)))
# レースを引いた写真 E（網の部分だけ、透過率 t0 で割る）。t0 と F は後で連立で直す
t0=.62;S_={};ins_={}
netL=np.where(flo[...,None],0,M);wn=(~flo&cov).astype(np.float32);Bbar=np.stack([G(np.nan_to_num(M[...,c])*wn,45)/np.maximum(G(wn,45),1e-3) for c in range(3)],-1);Bbar=np.clip((Bbar-(1-t0)*F0)/t0,0,1)   # 重ねてぼけた外景の平均
Lt=(M-t0*Bbar)
for i in N:
    a,b=behind(xx,yy,i,Dl,1.02);left=(a<0)|(b<0)|(b>=H);cv=a<=edge;m_=np.nan_to_num(rm(Lt.astype(np.float32),a,b));fl=np.nan_to_num(rm(flo.astype(np.float32),a,b))>.3;e=np.where(cv[...,None],(I[i]-m_)/t0,I[i]);w=((~fl)&~left&(np.abs(a-edge)>5)).astype(np.float32);g=G(w,1.5);e=np.stack([G((e[...,c]*w).astype(np.float32),1.5)/np.maximum(g,1e-3) for c in range(3)],-1);e[g<.4]=np.nan;S_[i]=cv2.resize(np.clip(e,-.2,1.2).astype(np.float32),(W//2,H//2),interpolation=cv2.INTER_NEAREST)
r2=ray0[::2,::2]+np.array([.5/f,.5/f,0],np.float32);hh,hw=H//2,W//2
def plane(z): # 世界の z=一定の面（窓と平行）の、基準写真での奥行き
    d=r2@R[Rf].T;return ((z-T[Rf][2])/d[...,2]).astype(np.float32)
def cost(D,mask=None,mx=.12,k=5):
    a=[]
    for i in near[:28]:
        u,v=to(D,i,r2);q=cv2.remap(S_[i],((u-.5)/2).astype(np.float32),((v-.5)/2).astype(np.float32),1,borderMode=cv2.BORDER_CONSTANT,borderValue=(np.nan,)*3)
        if mask is not None: mk=cv2.remap(mask[i],((u-.5)/2).astype(np.float32),((v-.5)/2).astype(np.float32),1);q[mk>.2]=np.nan
        a.append(q)
    a=np.stack(a);n=np.isfinite(a[...,0]).sum(0);md=np.sort(np.where(np.isfinite(a),a,9e3),0);q=np.take_along_axis(md,np.minimum((n*.5).astype(int),np.maximum(n-1,0))[None,...,None],0)[0];e=np.nanmean(np.minimum(np.abs(a-q).mean(3),mx),0);e=np.where(n>=5,e,mx*.5).astype(np.float32);return box(e,k),q,n
# 2a) 窓枠：窓に平行な面を手前から奥へ動かし、輪郭がいちばん鋭くなる位置
nd=110;ds=1/np.linspace(1/2.6,1/120,nd);C=np.stack([cost(np.full((hh,hw),d,np.float32))[0] for d in ds]);cfar=C.min(0)
zs=np.arange(-.05,-.40,-.01);cz=np.stack([cost(plane(z))[0] for z in zs]);sc=np.array([np.clip(cfar-c_-.012,0,.04)[15:-15,15:-15].mean() for c_ in cz]);k_=int(np.argmax(sc));zf=float(zs[k_]);say('窓枠の面 z=%.2f m（正解 -0.15〜-0.19）'%zf,np.round(sc[::4]*1e3,2));Df=plane(zf);cfr=cz[max(0,k_-3):k_+4].min(0)
fm=((cfr<.8*cfar)&(cfr<.05)&(cfar>.016)).astype(np.uint8);fm=cv2.medianBlur(fm,7);fm=cv2.morphologyEx(fm,cv2.MORPH_CLOSE,np.ones((9,9)));n_,lb,stt,_=cv2.connectedComponentsWithStats(fm);fm=(stt[lb,4]>400)&(fm>0);say('窓枠の割合 %.2f'%fm.mean())
fmF=cv2.resize(fm.astype(np.float32),(W,H),interpolation=cv2.INTER_LINEAR);DfF=cv2.resize(Df,(W,H));fmi={}
for i in N: a,b=behind(xx,yy,i,DfF,1.2);q=cv2.remap(cv2.dilate(fmF,np.ones((5,5))),a,b,1,borderMode=cv2.BORDER_REPLICATE);fmi[i]=cv2.resize(q,(hw,hh))
# 2b) 外景：窓枠に隠れた画素を除いて、2.6m より遠い所だけ
C=np.stack([cost(np.full((hh,hw),d,np.float32),fmi)[0] for d in ds]);P1,P2=.0010,.012
def sgm(C):
    S=np.zeros_like(C)
    for ax,rev in((2,0),(2,1),(1,0),(1,1)):
        Cn=np.moveaxis(C,ax,0);Cn=Cn[::-1] if rev else Cn;L_=np.empty_like(Cn);L_[0]=Cn[0]
        for k in range(1,len(Cn)): p=L_[k-1];mn=p.min(0);u_=np.vstack([p[1:],np.full((1,p.shape[1]),9.)]);l_=np.vstack([np.full((1,p.shape[1]),9.),p[:-1]]);L_[k]=Cn[k]+np.minimum(np.minimum(p,np.minimum(u_,l_)+P1),mn+P2)-mn
        L_=L_[::-1] if rev else L_;S+=np.moveaxis(L_,0,ax)
    return S
Db=ds[sgm(C).argmin(0)].astype(np.float32);Db=cv2.medianBlur(Db,5);Db=cv2.resize(Db,(W,H),interpolation=cv2.INTER_NEAREST);say('外景の奥行き 分布',np.round(np.percentile(Db,[5,25,50,75,95]),1));del C
# 3) 連立：3層。各写真の画素は レース × (窓枠 または 外景)
fr=fmF>.5;fw={};bw={};ff={};Bv={};Fv={};fvis={};bwf={}
for i in N:
    u,v=to(Dl,i);fw[i]=behind(u,v,i,Db,8.);ff[i]=behind(u,v,i,DfF,1.2);u2,v2=to(Db,i);Bv[i]=rm(I[i],u2,v2,2);bw[i]=behind(u2,v2,i,Dl,1.02);q=behind(u2,v2,i,DfF,1.2);fvis[i]=cv2.remap(cv2.dilate(fmF,np.ones((5,5))),*q,1,borderMode=cv2.BORDER_REPLICATE)<.1;u3,v3=to(DfF,i);Fv[i]=rm(I[i],u3,v3,2);bwf[i]=behind(u3,v3,i,Dl,1.02)
def solve(it):
    tau=np.where(cov,np.where(core,.06,t0),1.).astype(np.float32);F=F0;L=np.where(cov[...,None],(1-tau[...,None])*F,0).astype(np.float32);B=FR=None;tc=.06
    def layer(V,wh,vis,B):
        num=den=0
        for i in N:
            u,v=wh[i];cv=u<=edge;ins=(u>=-1)&(v>=-1)&(v<H);ta=np.where(cv,cv2.remap(tau,u,v,1,borderMode=cv2.BORDER_REPLICATE),1.);La=cv2.remap(L,u,v,1,borderMode=cv2.BORDER_REPLICATE)*cv[...,None];ok=np.isfinite(V[i][...,0])&(ins|~cv)&(True if vis is None else vis[i]);y=np.where(ok[...,None],V[i],0);w=ta**2
            if B is not None: e=np.abs(y-La-ta[...,None]*B).mean(2);w=w/(1+(e/(.01+.05*B.mean(2)))**2)
            w=w*ok*np.where(y.max(2)>.97,np.where(cv,.05,1.),1.);num=num+(w/np.maximum(ta,.05))[...,None]*(y-La);den=den+w
        b=np.clip(num/np.maximum(den,1e-6)[...,None],0,1.2).astype(np.float32);return b,den
    for k in range(it):
        B,db=layer(Bv,bw,fvis,B);FR,_=layer(Fv,bwf,None,FR)
        n=sa=sb=sbb=sab=0
        for i in N:
            isf=cv2.remap(fmF,*ff[i],1,borderMode=cv2.BORDER_REPLICATE);edge_=(isf>.15)&(isf<.85);b=np.where((isf>.5)[...,None],np.nan_to_num(rm(FR,*ff[i])),rm(B,*fw[i]));a=A[i];ok=np.isfinite(a[...,0])&np.isfinite(b[...,0])&~edge_&(np.nan_to_num(a).max(2)<.97);w=ok[...,None].astype(np.float32);a=np.nan_to_num(a);b=np.nan_to_num(b);n=n+w;sa=sa+w*a;sb=sb+w*b;sbb=sbb+w*b*b;sab=sab+w*a*b
        n=np.maximum(n,1e-3);ma,mb=sa/n,sb/n;vb=(sbb-n*mb*mb).sum(2);cab=(sab-n*ma*mb).sum(2);t1=cab/(vb+.05);k_=core&(vb>np.quantile(vb[core],.6));tc=float(np.clip(np.median((cab/(vb+1e-3))[k_]),0,.25));F=fillF(np.stack([G((((ma[...,c]-tc*mb[...,c])/(1-tc))*core).astype(np.float32),13)/np.maximum(G(core.astype(np.float32),13),1e-4) for c in range(3)],-1))
        g=mb-F;gg=(g*g).sum(2);tp=np.clip(((ma-F)*g).sum(2)/np.maximum(gg,3e-3),.02,1);nt=cov&~flo;tg=float(np.median(t1[nt&(vb>np.quantile(vb[nt],.5))]));wp=1.2*np.minimum(gg/.05,1.);tn=(cab+wp*tp+.15*np.where(flo,tp,tg))/(vb+wp+.15);tau=np.where(cov,np.clip(tn,.02,1),1.).astype(np.float32);wL=np.where(n>=6,.5,0.);L=np.where(cov[...,None],np.clip(ma-tau[...,None]*mb,0,1.2)*wL+(1-wL)*(1-tau[...,None])*F,0).astype(np.float32);say('くり返し %d 花の透過率 %.2f（正解 0.05〜0.1）網の透過率 %.2f（正解 0.65）'%(k,tc,tg))
    return tau,L,B,FR,F
tau,L,B,FR,Fz=solve(8);W_=np.where(fr[...,None],FR,B);pickle.dump(dict(tau=tau,L=L,B=W_,out=B,frame=FR,fm=fr,Dl=Dl,Db=np.where(fr,DfF,Db),cov=cov,edge=edge,F=Fz,I=I[Rf]),open('out.pkl','wb'))
