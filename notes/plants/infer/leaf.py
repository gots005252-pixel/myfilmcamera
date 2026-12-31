# 見えない葉：見えている枝のまわりの葉の並び（枝に沿った位置・離れ方・向き・色）を手本に、ほかの枝のまわりへ写す。
# 写真で空や手前に物が見える所、もう葉が見えている所には置かない。
from infer import *
def surf(CLS,Z,R,t,K,YR2,I=None,vx=.0012): # 葉の表面の小片：点・向き・色
    P=[];N_=[];C=[]
    for i in range(len(Z)):
        z=Z[i];h,w=z.shape;yy,xx=np.mgrid[0:h,0:w];X=np.stack([(xx-K[2])/K[0]*z,(yy-K[3])/K[1]*z,z],-1);a=X[2:-2,4:]-X[2:-2,:-4];b=X[4:,2:-2]-X[:-4,2:-2];n=np.cross(b,a);n/=np.linalg.norm(n,axis=-1,keepdims=True)+1e-12
        g=(CLS[i]==0)&(z>0);q=np.ones(g.shape,np.uint8)
        for d in((0,2),(0,-2),(2,0),(-2,0)): s=np.roll(g,d,(0,1))&(np.abs(np.roll(z,d,(0,1))-z)<.004);q&=s
        q[:2]=q[-2:]=0;q[:,:2]=q[:,-2:]=0;v,u=np.nonzero(q);p=X[v,u]@R[i].T+t[i];k=p[:,1]>YR2+.004;v,u,p=v[k],u[k],p[k];P.append(p);N_.append(n[v-2,u-2]@R[i].T);C.append(I[i][v,u] if I is not None else np.full((len(v),3),90))
    P=np.concatenate(P);N_=np.concatenate(N_);C=np.concatenate(C).astype(float);_,j,inv,c=np.unique(np.floor(P/vx).astype(int),axis=0,return_index=True,return_inverse=True,return_counts=True);inv=inv.ravel();N_=np.where((N_[:,1]<0)[:,None],-N_,N_)
    m=lambda A:np.stack([np.bincount(inv,A[:,k]) for k in range(3)],1)/c[:,None]
    P,N_,C=m(P),m(N_),m(C);k=c>=3;return P[k],N_[k]/(np.linalg.norm(N_[k],axis=1)[:,None]+1e-9),C[k]
def frames(P,s): # 枝に沿った座標：水平の向き・その左・上
    x,d,_=at(P,np.ones(len(P)),s);h=np.array([d[0],0,d[2]]);h=h/(np.linalg.norm(h)+1e-9) if np.linalg.norm(h)>.05 else np.array([1.,0,0]);return x,np.stack([h,np.array([0,1.,0]),np.cross(h,[0,1.,0])])
def leaves(TR,CLS,Z,R,t,K,YR2,rng,rho,I=None,mg=.004,Kc=2,verbose=print,far=.0025):
    P,N_,C=surf(CLS,Z,R,t,K,YR2,I);o=max(b['od'] for b in TR if not b['inf']);tw=[k for k,b in enumerate(TR) if b['od']>=1];Q=[resamp(TR[k]['P'],.0005) for k in tw];A=np.concatenate(Q);ai=np.concatenate([np.full(len(q),j) for j,q in enumerate(Q)]);as_=np.concatenate([np.linspace(0,1,len(q)) for q in Q]);d,j=KT(A).query(P);own=ai[j];sf=as_[j]
    EX=[]
    for e,k in enumerate(tw):
        b=TR[k]
        if b['inf'] or b['od']!=o: continue
        g=np.nonzero((own==e)&(d<1.3*rho))[0]
        if len(g)<40: continue
        L=plen(b['P']);X=np.zeros((len(g),3));Nl=X.copy();sb=np.round(sf[g]*12)/12
        for s in np.unique(sb): x,F=frames(b['P'],s*L);m=sb==s;X[m]=(P[g[m]]-x)@F.T;Nl[m]=N_[g[m]]@F.T
        EX.append((sb,X,Nl,C[g],L))
    if not EX: return P,N_,C,np.zeros((0,3)),np.zeros((0,3)),np.zeros((0,3))
    den=np.array([len(e[0])/e[4] for e in EX]);EX=[e for e,x in zip(EX,den) if x>=np.percentile(den,40)]   # よく見えている枝だけを手本に
    n1=[];n2=[];n3=[];hs=any(TR[k]['od']>o for k in tw);base=max(b['od'] for b in TR)
    for k in tw:
        b=TR[k];L=plen(b['P']);kids=any(x['pa']==k for x in TR);
        for c in range(Kc):
            e=EX[rng.integers(len(EX))];nn=max(1,int(round(L/e[4]))) if not kids else 1;mir=np.array([1,1,rng.choice([-1,1])])
            for q in range(nn):
                for s in np.unique(e[0]):
                    if kids and s<.6: continue   # 途中に子の枝がある所は子に任せる
                    x,F=frames(b['P'],(q+s)/nn*L);m=e[0]==s;n1.append(x+(e[1][m]*mir)@F);n2.append((e[2][m]*mir)@F);n3.append(e[3][m])
    X=np.concatenate(n1);NN=np.concatenate(n2);CC=np.concatenate(n3);_,j=np.unique(np.floor(X/.0012).astype(int),axis=0,return_index=True);X,NN,CC=X[j],NN[j],CC[j]
    F,HD=look(X,CLS,Z,R,t,K,mg);g=(F<=.035)&(KT(P).query(X)[0]>far)&(X[:,1]>YR2+.003);verbose('見えている葉の小片 %d、手本 %d 本、写した小片 %d → 写真と食い違わない物 %d'%(len(P),len(EX),len(X),g.sum()));return P,N_,C,X[g],NN[g],CC[g]
def evl(P,X,LC,see,rng,rho,name=''): # 見えない葉の採点
    G=LC.reshape(-1,3) if LC.shape[1]<10 else np.concatenate([LC[:,:10].reshape(-1,3),LC[:,:10].mean(1)]);G=np.concatenate([G]+([LC[:,a]*(1-f)+LC[:,b]*f for a,b in((0,3),(3,6)) for f in(.25,.5,.75)] if LC.shape[1]<10 else [LC[:,:10]*.5+LC[:,:10].mean(1)[:,None]*.5]) if LC.shape[1]<10 else [G,(LC[:,:10]*.5+LC[:,:10].mean(1)[:,None]*.5).reshape(-1,3)])
    d=KT(P).query(G)[0];hid=d>.003;kt=KT(G);r=lambda x:round(100*float(x.mean()))
    B=P[rng.integers(len(P),size=60000)]+rng.normal(0,.006,(60000,3));F,_=see(B);B=B[(F<=.035)&(KT(P).query(B)[0]>.0025)]
    # 隠れた所を同じ数だけでたらめに埋めた時と比べる
    s=B[rng.permutation(len(B))[:len(X)]];print(name,'見えない葉 %.0f%%（全体の）'%(100*hid.mean()),'写した葉：4 mm 以内の再現 %d%%・正しさ（2.5 mm）%d%%｜でたらめに埋める：%d%%・%d%%'%(r(KT(X).query(G[hid])[0]<.004) if len(X) else 0,r(kt.query(X)[0]<.0025) if len(X) else 0,r(KT(s).query(G[hid])[0]<.004),r(kt.query(s)[0]<.0025)),flush=True)
if __name__=='__main__':
    import sys,pickle,evi
    for f in sys.argv[1:]:
        z=pickle.load(open('sim_%s.pkl'%f,'rb'));a=[z[k] for k in('CLS','Z','R','t','K','YR2')];see=lambda X:look(np.asarray(X,float),*a[:5],.004);T0=z['TR'];orders(T0);TR,M,S=infer(T0,*a,np.random.default_rng(0),deep=1 if 'pine' in f else 0,tau1=.4,verbose=lambda *a:0);pickle.dump((TR,M),open('inf_%s.pkl'%f,'wb'));evi.ev(TR,T0,z['SKT'],z['LV'],see,f)
        for kc in(1,2,4): r=leaves(TR,*a,np.random.default_rng(1),M['rho'],Kc=kc);evl(r[0],r[3],z['LV'],see,np.random.default_rng(2),M['rho'],'手本 %d 回'%kc)
