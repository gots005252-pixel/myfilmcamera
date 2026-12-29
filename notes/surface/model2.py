from model import *
FINE=(.018,.0008)
def fit(vw,X,N,lab,scene,step,use,rg,sp_,mask,sig=None,wc=.3,order=2): hs=np.linspace(-rg,rg,25);C,tx,cv,mf=volume(vw,X,N,scene,step,hs,use,lab=lab,mask=mask,sp_=sp_);s=rg/7;pt=Patches(X,N,lab,order);d,x=surfacewise(C,hs,pt,tx,wc=wc,sig=sig or (3*s,2*s,1.2*s,.8*s));return d,C,hs
def at0(vw,X,N,lab,scene,step,use,sp_,mask): return volume(vw,X,N,scene,step,np.zeros(1),use,lab=lab,mask=mask,sp_=sp_)[0][:,0]
def refit(X,N,lab,k=20): return normals(X,N,k)
def sub(X,N,coarse,which,tol=FINE[1],mr=FINE[0]): # which の面だけ、細かい面に分け直す
    lab=np.full(len(X),-1);n=0;f=partition(X,N,tol,maxr=mr,seed=.007)
    for q in np.unique(coarse):
        m=coarse==q
        if which[q]:
            for a in np.unique(f[m]): lab[m&(f==a)]=n;n+=1
        else: lab[m]=n;n+=1
    # 小さすぎる切れ端は近くの面へ
    c=np.bincount(lab,minlength=n);bad=c[lab]<14
    if bad.any() and (~bad).any(): d,j=KT(X[~bad]).query(X[bad]);lab[bad]=lab[~bad][j]
    return np.unique(lab,return_inverse=True)[1]
def better(a,b,lab,K,margin,z=2.5,ind=6.): # 面ごとに a が b より確かに良いか：点ごとの差の平均が、そのばらつきに比べて十分大きいか（隣の点は窓が重なるので、独立な数は 1/ind とみなす）
    d=a-b;n=np.bincount(lab,minlength=K).clip(1);m=np.bincount(lab,d,K)/n;v=np.bincount(lab,(d-m[lab])**2,K)/n;return (m>margin)&(m>z*np.sqrt(v/np.maximum(n/ind,1)))
def choose2(vw,X,N,lab,w,scene,step,use,sp_,mask,flat=.0003): # 平面との差が flat（二乗平均）未満なら平面。それ以外は 2 次、写真で確かに良くなるときだけ 3 次
    K=lab.max()+1;P=[snap(X,N,lab,o,w) for o in(1,2,3)];n=np.bincount(lab,minlength=K).clip(1);sag=np.sqrt(np.bincount(lab,((P[1][0]-P[0][0])**2).sum(1),K)/n);S=[np.maximum(at0(vw,*P[k],lab,scene,step,use,sp_,False),-.2) for k in(1,2)]
    r=np.where(sag<flat,1,2);r[better(S[1],S[0],lab,K,.002)&(r==2)]=3;return r
def run2(vw,X,N,scene,step,use,mask=True,rounds=((.007,.0012,.0015,.05),(.003,.0009,.0010,.08),(.0015,.0009,.0006,.15)),margin=.002,verbose=False,color=None,cth=1e9):
    use=list(use);A,B=use[::2],use[1::2];w=np.ones(len(X));out=[]
    for rd,(rg,sp_,tol,mr) in enumerate(rounds):
        co=partition(X,N,tol,maxr=mr,color=color,cth=cth);K=co.max()+1;cnt=np.bincount(co,minlength=K);last=rd==len(rounds)-1
        # 大きな面 1 枚か、細かい面に分けるか：半分の写真で決めた形を、残り半分の写真で採点
        S=[]
        X1,N1=snap(X,N,co,2,w) if rd else (X,N)   # 大きな面 1 枚の候補は、式の面に置き換えてから比べる
        for lab,Xc,Nc in((co,X1,N1),(sub(X,N,co,np.ones(K,bool)),X,N)):
            s=0
            for u,v in((A,B),(B,A)): d,_,_=fit(vw,Xc,Nc,lab,scene,step,u,rg,sp_,mask);Y=Xc+d[:,None]*Nc;s=s+np.maximum(at0(vw,Y,refit(Y,Nc,co),co,scene,step,v,.0009,False),-.2)/2
            S.append(s)
        fine=better(S[1],S[0],co,K,margin);lab=sub(X,N,co,fine) if fine.any() else co;n=lab.max()+1;big=np.zeros(n,bool);
        for q in np.unique(co[~fine[co]]): big[np.unique(lab[co==q])]=True
        if rd: # 大きな面は、平面・2次・3次の式そのものに置き換える（難しい式は、別の写真で良くなるときだけ）
            o=np.full(n,2)
            if last: o=np.where(big,choose2(vw,X,N,lab,w,scene,step,use,sp_,mask),2)
            Y,M=snap(X,N,lab,np.maximum(o,1),w);k=big[lab];X=np.where(k[:,None],Y,X);N=np.where(k[:,None],M,N)
        else: o=np.full(n,2)
        hs=np.linspace(-rg,rg,25);C=volume(vw,X,N,scene,step,hs,use,lab=lab,mask=mask,sp_=sp_)[0];pt=Patches(X,N,lab,2);de=np.array([i+j for i in range(3) for j in range(3-i)]);pt.lock=(de[None]>o[:,None]).ravel() if last else None
        if pt.lock is None: del pt.lock
        s=rg/7;d,x=surfacewise(C,hs,pt,np.ones(len(X)),sig=(3*s,2*s,1.2*s,.8*s));w=np.maximum(np.array([np.interp(a,hs,c) for a,c in zip(d,C)]),0)+.02;X=X+d[:,None]*N;Ns=snap(X,N,lab,2,w)[1];N=np.where(big[lab][:,None],Ns,normals(X,N,16));out.append(dict(X=X,N=N,lab=lab,big=big,o=o,w=w,S=S))
    return out
