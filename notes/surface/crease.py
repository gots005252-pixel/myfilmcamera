from hyb import *
class Surf: # 面 1 枚の式（位置そのもの）
    def __init__(o,X,N,w,order):
        n=N.mean(0);o.n=n/np.linalg.norm(n);o.u,o.v=frame(o.n);o.c=X.mean(0);P=X-o.c;o.r=max(np.linalg.norm(P,axis=1).max(),1e-3);o.o=order;B=MON(P@o.u/o.r,P@o.v/o.r,order);y=P@o.n;ww=w.copy()
        for _ in range(4): W=ww[:,None]*B;o.x=np.linalg.solve(B.T@W+1e-6*np.eye(B.shape[1])*ww.sum(),W.T@y);e=y-B@o.x;s=1.48*np.median(np.abs(e))+1e-5;ww=w/(1+(e/(2*s))**2)
    def f(o,X): P=X-o.c;return P@o.n-MON(P@o.u/o.r,P@o.v/o.r,o.o)@o.x   # 面からの高さ
    def g(o,X): E=1e-4;return np.stack([(o.f(X+E*np.eye(3)[k])-o.f(X-E*np.eye(3)[k]))/(2*E) for k in range(3)],1)
    def put(o,X,it=4): # いちばん近い面の点
        Y=X.copy()
        for _ in range(it): f=o.f(Y);g=o.g(Y);Y=Y-(f/(g*g).sum(1))[:,None]*g
        g=o.g(Y);return Y,g/np.linalg.norm(g,axis=1)[:,None]
def absorb(vw,X,N,lab,o,big,w,scene,step,use,sp_,small=.012,log=False):
    """小さな切れ端を、隣の大きな面の延長で説明できるなら（写真の合い方が確かに悪くならないなら）その面に入れる。最後に、向きの違う面どうしは交線で切る"""
    lab=lab.copy();X=X.copy();N=N.copy();o=np.asarray(o);K=lab.max()+1;big=np.asarray(big)
    def area(q): return (lab==q).sum()*step*step
    sf={q:Surf(X[lab==q],N[lab==q],w[lab==q],int(o[q]) if big[q] else 2) for q in range(K) if (lab==q).sum()>12};own=np.maximum(at0(vw,X,N,lab,scene,step,use,sp_,False),-.2)
    for it in range(4):
        nn=KT(X).query(X,9)[1][:,1:];ch=0;ar=np.bincount(lab,minlength=K)
        for p in sorted(np.unique(lab),key=lambda q:ar[q]):
            m=np.nonzero(lab==p)[0]
            if len(m)==0: continue
            nb=np.unique(lab[nn[m]]);cand=[q for q in nb if q!=p and q in sf and ar[q]>(2 if o[q]==1 and big[q] else 6)*ar[p]];best=None
            for q in cand:
                Y,M=sf[q].put(X[m]);mv=np.linalg.norm(Y-X[m],axis=1)
                if np.median(mv)>.009*step/.0025 or not np.isfinite(Y).all(): continue
                s=np.maximum(at0(vw,Y,M,np.zeros(len(m),int),scene,step,use,sp_,False),-.2);d=s-own[m];se=d.std()/np.sqrt(max(len(m)/6,1))+1e-4;z=d.mean()/se
                if z>(-2.5 if o[q]==1 and big[q] else 0.) and (best is None or s.mean()>best[0]): best=(s.mean(),q,Y,M,s)
            if best: _,q,Y,M,s=best;X[m],N[m],own[m]=Y,M,s;lab[m]=q;ar=np.bincount(lab,minlength=K);ch+=1
        if not ch: break
    # 1 点ずつ：境目の点を、写真ではなく形で決める：隣の面 q の外側にはみ出した点は、2 面の交線へ
    nn=KT(X).query(X,25)[1][:,1:];Z=X.copy();cut=0
    for i in range(len(X)):
        for q in np.unique(lab[nn[i]]):
            if q==lab[i] or q not in sf or lab[i] not in sf: continue
            j=nn[i][lab[nn[i]]==q]
            if N[i]@N[j].mean(0)>.8: continue
            a,b=sf[lab[i]],sf[q];h=b.f(Z[i:i+1])[0];convex=np.median(b.f(X[nn[i][lab[nn[i]]==lab[i]]])) <0 if (lab[nn[i]]==lab[i]).any() else True
            if (h>0)==convex and abs(h)<3*step: # 相手の面を越えている → 両方の面の上へ
                y=Z[i:i+1].copy()
                for _ in range(5): J=np.r_[a.g(y),b.g(y)];y=y-(np.linalg.pinv(J)@np.r_[a.f(y),b.f(y)])[None]
                if np.linalg.norm(y-Z[i])<4*step: Z[i]=y[0];cut+=1
    return Z,N,np.unique(lab,return_inverse=True)[1],cut
