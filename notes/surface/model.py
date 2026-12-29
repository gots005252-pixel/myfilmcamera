from surf import *
def snap(X,N,lab,ordr,w): # 面ごとに、位置そのものを式（平面・2次・3次）に置き換える
    Y=X.copy();M=N.copy()
    for q in np.unique(lab):
        m=np.nonzero(lab==q)[0];n=N[m].mean(0);n/=np.linalg.norm(n)+1e-9;u,v=frame(n);c=X[m].mean(0);P=X[m]-c;r=max(np.linalg.norm(P,axis=1).max(),1e-3);a,b,y=P@u/r,P@v/r,P@n;o=ordr[q] if hasattr(ordr,'__len__') else ordr;B=MON(a,b,o);ww=w[m].copy()
        if len(m)<B.shape[1]+2: o=1;B=MON(a,b,1)
        for _ in range(4): W=ww[:,None]*B;x=np.linalg.solve(B.T@W+1e-6*np.eye(B.shape[1])*ww.sum(),W.T@y);e=y-B@x;s=1.48*np.median(np.abs(e))+1e-5;ww=w[m]/(1+(e/(2*s))**2)
        e=B@x-y;Y[m]=X[m]+e[:,None]*n
        E=1e-4;gu=(MON(a+E/r,b,o)@x-B@x)/E;gv=(MON(a,b+E/r,o)@x-B@x)/E;g=n-gu[:,None]*u-gv[:,None]*v;M[m]=g/np.linalg.norm(g,axis=1)[:,None]
    return Y,M
def choose(vw,X,N,lab,w,scene,step,use,sp_,mask,gain=.006): # 平面で足りるか、2次か、3次か：写真の合い方で決める（難しい式ほど余分に良くないと選ばない）
    K=lab.max()+1;S=np.zeros((3,K));
    for o in(1,2,3): Y,M=snap(X,N,lab,o,w);C=volume(vw,Y,M,scene,step,np.zeros(1),use,lab=lab,mask=mask,sp_=sp_)[0][:,0];S[o-1]=np.bincount(lab,np.maximum(C,-.2),K)/np.bincount(lab,minlength=K).clip(1)
    n=np.bincount(lab,minlength=K);g=gain+.12/np.sqrt(n+1);return 1+np.argmax(S-np.array([0,1,2])[:,None]*g,0)
def run(vw,X,N,scene,step,use,mask=True,log=None,rounds=((.007,.0012,.0015,.05),(.003,.0009,.0010,.08),(.0015,.0009,.0006,.15)),color=None,cth=1e9,snap_=True,wc=.3):
    w=np.ones(len(X));lab=None;hist=[]
    for rd,(rg,sp_,tol,mr) in enumerate(rounds):
        lab=partition(X,N,tol,maxr=mr,color=color,cth=cth);ordr=2
        if rd and snap_:
            if rd==len(rounds)-1: ordr=choose(vw,X,N,lab,w,scene,step,use,sp_,mask)
            else: ordr=np.full(lab.max()+1,2)
            X,N=snap(X,N,lab,ordr,w)
        hs=np.linspace(-rg,rg,25);C,tx,cv,mf=volume(vw,X,N,scene,step,hs,use,lab=lab,mask=mask,sp_=sp_);pt=Patches(X,N,lab,2);s=rg/7
        if rd==len(rounds)-1 and snap_: # 選んだ次数より上の係数は動かさない
            de=np.array([i+j for i in range(3) for j in range(3-i)]);pt.lock=(de[None]>np.asarray(ordr)[:,None]).ravel()
        d,x=surfacewise(C,hs,pt,tx,wc=wc,sig=(3*s,2*s,1.2*s,.8*s));w=np.maximum(np.array([np.interp(a,hs,c) for a,c in zip(d,C)]),0)+.02;X=X+d[:,None]*N
        N=snap(X,N,lab,np.maximum(ordr,2) if hasattr(ordr,'__len__') else 2,w)[1] if snap_ else normals(X,N,20);hist.append((X,N,lab,ordr,w))
    return hist
def points(vw,X,N,scene,step,use,rounds=((.007,.0012),(.003,.0009),(.0015,.0009))):
    h=[]
    for rg,sp_ in rounds: hs=np.linspace(-rg,rg,25);C=volume(vw,X,N,scene,step,hs,use,sp_=sp_)[0];d,ok,u=pointwise(C,hs,X,N);X=X+d[:,None]*N;N=normals(X,N);h.append((X,N,u))
    return h
