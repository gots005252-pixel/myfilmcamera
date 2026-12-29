from common import *;from sweep import *;from prim import *;from surf import volume
sp=setup('log');vw=sp.vw;st=.0025;X,N=fused(sp,'log',st);fl=float(open('n_log/floor.txt').read().split()[0]);k=X[:,1]>fl+.003;X,N=X[k],N[k];print('標本',len(X),'床',fl)
res,fr=find(X,N,np.ones(len(X),bool),scales=(.012,.025,.045),n=600,rmax=.12,maxn=3,log=1);r=res[0]
cp,kk=caps(X,N,r['C'],r['R']);print('切り口',[None if c is None else (c[0].round(3),c[1].round(2)) for c in cp],'軸の点',kk.sum(),len(kk));C=r['C'][kk]
L=lambda a,b,c:a+(b-a)*(((c[0]-a)@c[1])/((b-a)@c[1]))   # 軸を切り口の平面まで延ばす
Rr=r['R'][kk];C=np.r_[L(C[0],C[3],cp[0])[None],C,L(C[-1],C[-4],cp[1])[None]];Rr=np.r_[Rr[:1],Rr,Rr[-1:]]
Kx=globals().get('Kx',3)
o=Sweep(C,Rr,K=Kx,KR=4,M=3,KS=3,nu=60,nv=72)
def rep(k,P): Y=sp.f(P.reshape(-1,3));d=sp.tt.query(Y)[0]*1e3;print(k,'正解との差 中央 %.2f 9割 %.2f mm'%(np.median(d),np.percentile(d,90)))
rep('初めの当てはめ',o.eval(o.p0));p,h=fit(vw,o,o.p0,range(0,60,2),it=8,volume=volume,log=1,step=.004,extra=o.prior);rep('写真で調整',o.eval(p));pickle.dump((o,p,X,N,fl),open('/home/claude/vec/log1.pkl','wb'));print('係数',len(p))
