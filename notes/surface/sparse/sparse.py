# なめらかな土台＋点在する粗い要素。土台は要素に引きずられないように決め、要素は「ある」と写真で確かめられた所だけに置く
from crease import *
def knn(X,N,k=8): d,j=KT(X).query(X,k+1);j=j[:,1:];return j,(N[j]*N[:,None]).sum(2)>.5
def mrf(C,hs,nb,ok,mu,lam,trunc,it=60,z0=None): # 高さの番号を各点に付ける：似方が高いほど得、隣と違うほど損（頭打ち）、土台（0）でないと一定の損 mu
    n,L=C.shape;U=-C.copy();U+=mu*(np.abs(hs)>1e-9);D=np.minimum(np.abs(hs[:,None]-hs[None])/(hs[1]-hs[0])*lam,trunc).astype(np.float32);P=np.exp(-(U-U.min(1)[:,None])/.05);P/=P.sum(1)[:,None];w=ok.astype(np.float32)
    for t in range(it): # 平均場（少しずつ温度を下げる）
        T=max(.05*.93**t,.006);M=(P[nb]*w[...,None]).sum(1)@D;E=U+M;Q=np.exp(-(E-E.min(1)[:,None])/T);Q/=Q.sum(1)[:,None];P=.5*P+.5*Q
    return P@hs,P.argmax(1)
def comps(m,nb,ok): # つながった要素
    lab=np.full(len(m),-1);c=0
    for s in np.nonzero(m)[0]:
        if lab[s]>=0: continue
        st=[s];lab[s]=c
        while st:
            i=st.pop()
            for j in nb[i][ok[i]]:
                if m[j] and lab[j]<0: lab[j]=c;st.append(j)
        c+=1
    return lab,c
def elements(vw,X,N,scene,step,use,sc=1.,rg=.005,mu=.03,lam=.012,trunc=.10,mask=None,z=2.,minpt=4,nw=7,sp_=.0008,log=False):
    """土台 X からの高さの場。戻り：高さ、要素の番号（-1＝土台）、要素の数。要素は半分の写真で見つけ、残りの半分で確かめる"""
    use=list(use);A,B=use[::2],use[1::2];hs=np.arange(-10,11)*(rg*sc/10);nb,ok=knn(X,N);z0=np.zeros(len(X),int)
    vol=lambda u:volume(vw,X,N,scene,step,hs,u,nw=nw,sp_=sp_*sc,lab=z0,cmin=.35)[0]
    Ca,Cb=vol(A),vol(B);C=(Ca+Cb)/2;G=C-C[:,10:11];h,_=mrf(G,hs,nb,ok,mu,lam,trunc);el=np.abs(h)>.45*(hs[1]-hs[0]);lab,K=comps(el,nb,ok);keep=np.zeros(K,bool);i=np.arange(len(X))
    # 要素ごとの確かめ：一方の写真だけで決めた高さで、もう一方の写真の似方が土台より上がるか
    ga=np.zeros(len(X))
    for P,Q in((Ca,Cb),(Cb,Ca)):
        hp,_=mrf(P-P[:,10:11],hs,nb,ok,mu*.7,lam,trunc,it=40);t=np.clip(hp/(hs[1]-hs[0])+10,0,19.999);a=t.astype(int);f=t-a;ga+=.5*(Q[i,a]*(1-f)+Q[i,a+1]*f-Q[:,10])
    for q in range(K):
        m=lab==q
        if m.sum()<minpt: continue
        g=ga[m];keep[q]=g.mean()>.01 and g.mean()>z*g.std()/np.sqrt(max(m.sum()/5,1))
    k=np.append(keep,False)[lab];h=np.where(k,h,0);lab=np.where(k,lab,-1);u,lab=np.unique(lab,return_inverse=True);lab=lab-(1 if u[0]==-1 else 0);return h,lab,int(keep.sum()),K,G
def base(vw,X,N,scene,step,use,rounds,mask=True,skip=None): # 土台だけ：run2 の「細かい面に分ける」を使わず、外れた点（要素）の重みを下げて大きな面を決める
    w=np.ones(len(X))
    for rd,(rg,sp_,tol,mr) in enumerate(rounds):
        lab=partition(X,N,tol,maxr=mr);K=lab.max()+1
        if rd:
            o=np.full(K,2)
            if rd==len(rounds)-1: o=choose2(vw,X,N,lab,w,scene,step,use,sp_,mask)
            X,N=snap(X,N,lab,o,w)
        else: o=np.full(K,2)
        hs=np.linspace(-rg,rg,25);C=volume(vw,X,N,scene,step,hs,use,lab=lab,mask=mask,sp_=sp_)[0];pt=Patches(X,N,lab,2)
        if skip is not None: C=np.where(skip[:,None],0,C)
        s=rg/7;d,x=surfacewise(C,hs,pt,None,sig=(3*s,2*s,1.2*s,.8*s));w=np.maximum(np.array([np.interp(a,hs,c) for a,c in zip(d,C)]),0)+.02;X=X+d[:,None]*N;N=snap(X,N,lab,2,w)[1]
        if skip is not None: w=np.where(skip,.02,w)
    return dict(X=X,N=N,lab=lab,o=o,big=np.ones(K,bool),w=w)

# ---- 模様・色で要素を見つけ、要素ごとにまとめて高さを測る
def looks(vw,X,N,scene,step,use,sc=1.): # 点ごとの見た目：色（明るさは周りとの差で使う）と肌理の強さ。写真ごとの値の中央値（つやの映り込みに強い）
    n=len(X);V=np.full((len(use),n,4),np.nan,np.float32)
    for a,k in enumerate(use):
        z=vw.zbuf(scene,k,step);u,v,d=vw.proj(X,k);l=vw.t[k]-X;c=(l*N).sum(1)/np.linalg.norm(l,axis=1);m=(c>.4)&(u>8)&(v>8)&(u<vw.W-9)&(v<vw.H-9);ui,vi=np.where(m,u,0).round().astype(int),np.where(m,v,0).round().astype(int);m&=d<z[vi,ui]+.006;px=vw.f/np.median(d[m]) if m.any() else 1;s=max(.7,.0012*sc*px);L=vw.lab[k];S=cv2.GaussianBlur(L,(0,0),s);g=L[...,0];t=np.sqrt(cv2.GaussianBlur((g-cv2.GaussianBlur(g,(0,0),s*1.3))**2,(0,0),s*1.3));F=np.dstack([S,8*np.log(t+1.)])
        V[a,m]=F[vi[m],ui[m]]
    # 写真ごとの明るさの差を、その写真で見える点の中央値でそろえる
    med=np.nanmedian(V,0)
    for _ in range(3): V=V-np.nanmedian(V-med,1)[:,None];med=np.nanmedian(V,0)
    return np.nan_to_num(med),np.isfinite(V[...,0]).sum(0)
def anomalies(F,cnt,X,N,step,sc=1.,rad=.016,hi=4.5,lo=2.5,maxd=.034): # まわり（半径 rad）の中央値からの外れ。土台の見た目はゆっくり変わるとみなす
    tr=KT(X);nn=tr.query(X,min(len(X),int(3.1*(rad*sc/step)**2)))[1];ok=(N[nn]*N[:,None]).sum(2)>.6;W=np.where(ok[...,None],F[nn],np.nan);m=np.nanmedian(W,1);D=F-m;s=1.48*np.nanmedian(np.abs(D),0)+np.array([1.2,.6,.6,.5]);z=np.sqrt(((D/s)**2).sum(1)/2);z=np.where(cnt>=3,z,0);nb,okk=knn(X,N);zs=(z+(z[nb]*okk).sum(1))/(1+okk.sum(1));lab,K=comps(zs>lo,nb,okk);out=np.full(len(X),-1);c=0
    for q in range(K):
        i=np.nonzero(lab==q)[0]
        if len(i)<4 or zs[i].max()<hi: continue
        if np.linalg.norm(X[i]-X[i].mean(0),axis=1).max()*2>maxd*sc: continue
        out[i]=c;c+=1
    return out,c,zs
def lift(vw,X,N,scene,step,use,el,K,sc=1.,rg=.006,nw=7,sp_=.0008,order=2):
    """要素ごとに、その要素の画素だけの窓で高さを測る。写真の半分ずつで山の高さが合い、土台のままより似方が上がるときだけ採用。上がらなければ平らな模様（印刷・汚れ）"""
    use=list(use);m=np.nonzero(el>=0)[0];h=np.zeros(len(X));res=[]
    if len(m)==0: return h,np.zeros(K,int)
    hs=np.arange(-12,13)*(rg*sc/12);dh=hs[1]-hs[0];lab=el[m];st=np.zeros(K,int);Xm,Nm=X[m],N[m];vol=lambda u:volume(vw,Xm,Nm,scene,step,hs,u,nw=nw,sp_=sp_*sc,lab=lab,mask=True,cmin=.35,tol=.010)[0];Ca,Cb=vol(use[::2]),vol(use[1::2]);C=(Ca+Cb)/2
    pt=Patches(Xm,Nm,lab,order,link=0.);d=np.zeros(len(m))
    for q in range(K):
        i=lab==q;ca,cb,c=(np.convolve(a[i].mean(0),[.25,.5,.25],'same') for a in(Ca,Cb,C));k=c[1:-1].argmax()+1;ka,kb=ca[1:-1].argmax()+1,cb[1:-1].argmax()+1;gain=min(ca[k]-ca[12],cb[k]-cb[12]);n=i.sum()
        if abs(ka-kb)<=2 and 1<k<23 and abs(hs[k])>.0007*sc and gain>.015: d[i]=hs[k];st[q]=1
    for s in(.0015*sc,.0008*sc,.0005*sc): # 要素の中の形（2 次まで）
        G=np.maximum(C,0)*np.exp(-.5*((hs[None]-d[:,None])/s)**2);w=G.sum(1);y=(G*hs).sum(1)/(w+1e-9);r,_=pt.solve(d+2*(y-d),w+1e-4,0.,reg=1e-3+.05*np.median(w));d=np.where(st[lab]==1,r.clip(-rg*sc,rg*sc),0)
    h[m]=d;return h,st

def local(vw,X,N,scene,step,use,sc=1.,rounds=((.003,.0009),(.0015,.0009)),z=1.5,near=25): # 場所ごとに、裏付けのある所だけ起伏を足す（半分の写真で決めた高さを、残り半分で確かめ、まわり near 点の平均で判定）
    use=list(use);A,B=use[::2],use[1::2];z0=np.zeros(len(X),int);i=np.arange(len(X));tot=np.zeros(len(X),bool)
    for rg,sp_ in rounds:
        hs=np.linspace(-rg*sc,rg*sc,25);Ca,Cb=(volume(vw,X,N,scene,step,hs,u,lab=z0,sp_=sp_*sc)[0] for u in(A,B));g=np.zeros(len(X))
        for P,Q in((Ca,Cb),(Cb,Ca)): d,_=field(P,hs,X,N,.8);t=np.clip((d+rg*sc)/(hs[1]-hs[0]),0,23.999);a=t.astype(int);f=t-a;g+=.5*(Q[i,a]*(1-f)+Q[i,a+1]*f-Q[:,12])
        nn=KT(X).query(X,near)[1];ok=(N[nn]*N[:,None]).sum(2)>.5;w=ok.sum(1);m=(g[nn]*ok).sum(1)/w;s=np.sqrt(((g[nn]-m[:,None])**2*ok).sum(1)/w)/np.sqrt(np.maximum(w/6,1));acc=((m>z*s)&(m>.002)).astype(float)
        nb,k=knn(X,N)
        for _ in range(3): acc=(acc+(acc[nb]*k).sum(1))/(1+k.sum(1))   # 境目はなだらかに
        d,_=field((Ca+Cb)/2,hs,X,N,.8);X=X+(d*acc)[:,None]*N;N=np.where((acc>.02)[:,None],normals(X,N,16),N);tot|=acc>.5
    return X,N,tot
