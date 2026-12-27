# 起伏の再現：点（1級・2級、岩の上）から面までの距離と、半径 r の中の起伏（平面を引いた高さ）の再現率
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np;from backtest import load_glb
from scipy.spatial import cKDTree
def pts(t='t1'):
    L=[l.split() for l in open(t+'/poses.txt')];C=np.array([l[10:13] for l in L if l[0]!='K'],float);o=np.loadtxt(t+'/obs.txt');f=float(open(t+'/intr.txt').read().split()[0])
    X,inv=np.unique(o[:,3:],axis=0,return_inverse=True);inv=inv.ravel();im=o[:,0].astype(int);d=X[inv]-C[im];z2=(d**2).sum(1);A=(np.eye(3)[None]-d[:,:,None]*d[:,None,:]/z2[:,None,None])/z2[:,None,None]
    M=np.zeros((len(X),3,3));np.add.at(M,inv,A);e=np.linalg.eigvalsh(M)[:,0];n=np.bincount(inv);vd=np.zeros((len(X),3));np.add.at(vd,inv,-d/np.sqrt(z2)[:,None]);return X,np.sqrt(1/np.maximum(e,1e-12))/f*1e3*.45,n,vd/n[:,None]
def closest(m,Q):
    p,F=m;tri=p[F];ce=tri.mean(1);T=cKDTree(ce);_,I=T.query(Q,k=24);best=np.full(len(Q),1e9);P=np.zeros((len(Q),3));N=np.zeros((len(Q),3))
    for k in range(24):
        a,b,c=[tri[I[:,k],j] for j in range(3)];ab=b-a;ac=c-a;n=np.cross(ab,ac);nn=np.linalg.norm(n,axis=1)+1e-15;ap=Q-a
        w2=(np.cross(ab,ap)*n).sum(1)/nn**2;w1=(np.cross(ap,ac)*n).sum(1)/nn**2;w=np.stack([1-w1-w2,w1,w2],1);ins=(w>=0).all(1);q=(w[:,:,None]*np.stack([a,b,c],1)).sum(1)
        def seg(u,v): t=np.clip(((Q-u)*(v-u)).sum(1)/(((v-u)**2).sum(1)+1e-15),0,1);return u+t[:,None]*(v-u)
        cs=[seg(a,b),seg(b,c),seg(c,a)];D=np.stack([np.linalg.norm(Q-x,axis=1) for x in cs]);j=D.argmin(0);q2=np.stack(cs)[j,np.arange(len(Q))];q=np.where(ins[:,None],q,q2);d=np.linalg.norm(Q-q,axis=1);u=d<best;best[u]=d[u];P[u]=q[u];N[u]=(n/nn[:,None])[u]
    return P,N,best
if __name__=='__main__':
    X,s,n,vd=pts(sys.argv[1]);M=load_glb(sys.argv[2]);base=(M[0].astype(float),M[1].reshape(-1,3))
    lo,hi=base[0].min(0),base[0].max(0);y0=lo[1]
    P,N,d=closest(base,X);k=(s<=1.0)&(n>=3)&(d<.03)&(X[:,1]>float(sys.argv[3]));Q=X[k];print('岩の上の1級の点',k.sum(),'範囲',np.round((hi-lo)*1e3),'y',y0)
    # 基準の向き：点のまわり 40 mm の平面の法線
    T=cKDTree(Q)
    for g in sys.argv[2:3]+sys.argv[4:]:
        G=load_glb(g);m=(G[0].astype(float),G[1].reshape(-1,3));P,N,d=closest(m,Q);sd=((Q-P)*np.where(((N*vd[k]).sum(1)>=0)[:,None],N,-N)).sum(1);sd=np.sign(sd)*d
        r=[]
        for R in(.015,.03,.06):
            hp,hm=[],[]
            for i in range(0,len(Q)):
                I=T.query_ball_point(Q[i],R)
                if len(I)<8: continue
                c=Q[I].mean(0);U,S,V=np.linalg.svd(Q[I]-c);nn=V[2];a=(Q[I]-c)@nn;j=I.index(i);hp.append(a[j]);
                # 面の側も、同じ点の位置での高さ（同じ法線の向き）に平面を引く
                b=(P[I]-c)@nn;A=np.c_[(Q[I]-c)@V[0],(Q[I]-c)@V[1],np.ones(len(I))];x=np.linalg.lstsq(A,b,rcond=None)[0];hm.append(b[j]-A[j]@x)
            hp,hm=np.array(hp)*1e3,np.array(hm)*1e3;q=np.abs(hp)<4*np.median(abs(hp))+1;hp,hm=hp[q],hm[q];r.append('半径%d: 起伏 %.2f→%.2f 再現 %.2f 相関 %.2f'%(R*1e3,hp.std(),hm.std(),(hp*hm).sum()/(hp**2).sum(),np.corrcoef(hp,hm)[0,1]))
        print('%-26s 三角形 %6d 点とのずれ 中央 %.1f 9割 %.1f 偏り %+.1f mm | %s'%(g,len(m[1]),np.median(d)*1e3,np.quantile(d,.9)*1e3,np.median(sd)*1e3,' | '.join(r)))
