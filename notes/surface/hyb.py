from model2 import *
def field(C,hs,X,N,lam,anchor=.03,it=150): # 土台の面からの起伏：似方の山がはっきりした点だけを重みにし、連続な場としてならす。裏付けの無い所は 0（土台のまま）へ
    n=len(C);b=C.argmax(1);mx=C.max(1);far=np.abs(np.arange(len(hs))[None]-b[:,None])>3;sec=np.where(far,C,-1).max(1);ok=(b>0)&(b<len(hs)-1)&(mx>.35)&(mx-sec>.02);i=np.arange(n);bb=b.clip(1,len(hs)-2);l,q,r=C[i,bb-1],C[i,bb],C[i,bb+1];y=hs[bb]+np.clip(.5*(l-r)/(l-2*q+r-1e-9),-.5,.5)*(hs[1]-hs[0]);nn=KT(X).query(X,7)[1][:,1:];w=ok*(mx-.2)*2;med=np.array([np.median(y[a[w[a]>0]]) if (w[a]>0).sum()>=3 else np.nan for a in nn]);w=np.where(np.isfinite(med)&(np.abs(y-med)<.3*hs[-1]),w,0);sm=(N[nn]*N[:,None]).sum(2)>.6;sw=sm.sum(1).clip(1);d=np.zeros(n)
    for _ in range(it): d=(w*y+lam*(d[nn]*sm).sum(1)/sw)/(w+lam+anchor)
    return d,w>0
def hybrid(vw,h,scene,step,use,sc=1.):
    X,N,lab=h['X'],h['N'],h['lab'];use=list(use);A,B=use[::2],use[1::2];K=lab.max()+1;tot=np.zeros(K,bool);u=0
    for rg,sp_ in((.003*sc,.0009*sc),(.0015*sc,.0009*sc)):
        hs=np.linspace(-rg,rg,25);S=[0,0]
        for a,b in((A,B),(B,A)): C=volume(vw,X,N,scene,step,hs,a,lab=lab,mask=True,sp_=sp_)[0];d,_=field(C,hs,X,N,.8);Y=X+d[:,None]*N;S[0]=S[0]+np.maximum(at0(vw,X,N,lab,scene,step,b,.0009*sc,False),-.2)/2;S[1]=S[1]+np.maximum(at0(vw,Y,normals(Y,N,16),lab,scene,step,b,.0009*sc,False),-.2)/2
        ok=better(S[1],S[0],lab,K,.001,z=1.5);C=volume(vw,X,N,scene,step,hs,use,lab=lab,mask=True,sp_=sp_)[0];d,m=field(C,hs,X,N,.8);d=np.where(ok[lab],d,0);X=X+d[:,None]*N;N=np.where(ok[lab][:,None],normals(X,N,16),N);tot|=ok;u=m.mean()
    return X,N,tot,u
