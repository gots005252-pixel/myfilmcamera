import sys;sys.path.insert(0,'/home/claude/seg2')
from base import Rec,load_glb;from sparse import *;import model2
n,sc,m0=sys.argv[1],float(sys.argv[2]),sys.argv[3];o=Rec(n);step=.0025*sc
def mesh(f):
    g=load_glb(f);V,F=g[0].astype(float),g[1];X,N=sample(V,F,step,np.random.default_rng(0));P=V[F];nn=np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]);
    if (P.mean(1)*nn).sum()<0: N=-N
    return X,normals(X,N,16)
X0,N0=mesh('/home/claude/%s/model.glb'%m0);XA,NA=mesh(o.O+'/model.glb')
vw=Views([cv2.GaussianBlur(cv2.cvtColor(o.img(i),cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for i in range(len(o.f))],o.R,o.t,o.K[0,0],o.K[0,2],o.K[1,2]);vw.fy=o.K[1,1];vw.lab=[cv2.cvtColor(o.img(i),cv2.COLOR_BGR2LAB).astype(np.float32) for i in range(len(o.f))];ix=np.arange(len(o.f));ho=[i for i in ix if (i//3)%3==2];tr=[i for i in ix if i not in ho];model2.FINE=(.018*sc,.0008*sc);R=((.006*sc,.0012*sc,.0015*sc,.05*sc),(.003*sc,.0009*sc,.0010*sc,.08*sc),(.0015*sc,.0009*sc,.0006*sc,.15*sc));sp_=.0009*sc
def score(Y,M,sc_): C,tx,cv,_=volume(vw,Y,M,sc_,step,np.zeros(1),ho,lab=np.zeros(len(Y),int),sp_=sp_);return C[:,0],cv,tx
print('==',n,'点',len(X0),'決める',len(tr),'採点',len(ho),flush=True);s0,cv,tx=score(X0,N0,X0);g=cv>=3;t=time.time();P_=points(vw,X0,N0,X0,step,tr,rounds=[r[:2] for r in R])[1];tp=time.time()-t
# 模様の弱い所：点ごとの方法で測れた点が、まわりで 3 割未満
hs=np.linspace(-R[1][0],R[1][0],25);C=volume(vw,X0,N0,X0,step,hs,tr,sp_=sp_)[0];ok=pointwise(C,hs,X0,N0)[2];nn=KT(X0).query(X0,60)[1];dens=ok[nn].mean(1);weak=dens<.3
def rep(k,Y,M,ex=''): s,c,_=score(Y,M,X0);m=g&(c>=3);print('  %-20s 似方 全体 %.3f 弱い所 %.3f 強い所 %.3f　動き 中央 %.1f mm%s'%(k,s[m].mean(),s[m&weak].mean(),s[m&~weak].mean(),1e3*np.median(np.linalg.norm(Y-X0,axis=1)),ex),flush=True);return s
print('  弱い所の割合 %.0f%%'%(100*weak[g].mean()));A0=rep('測り直す前',X0,N0);sA,cA,_=score(XA,NA,X0);print('  （参考）今のアプリ 全体 %.3f（全写真を使用、点の置き方も別）'%sA[cA>=3].mean());sP=rep('点ごと',*P_[:2],'　測れた %.0f%%　%.0f 秒'%(100*P_[2].mean(),tp))
t=time.time();q=np.load('r2_%s.npz'%n);rep('面ごとに粗い・滑らか',q['XS'],q['NS'])
b=base(vw,X0,N0,X0,step,tr,R);rep('土台だけ',b['X'],b['N'],'　面 %d'%(b['lab'].max()+1))
for it in(1,2):
    F,cn=looks(vw,b['X'],b['N'],X0,step,tr,sc);el,K,z=anomalies(F,cn,b['X'],b['N'],step,sc);e,st=lift(vw,b['X'],b['N'],X0,step,tr,el,K,sc);Y=b['X']+e[:,None]*b['N'];rep('土台＋要素 %d'%it,Y,b['N'],'　候補 %d、うち高さあり %d'%(K,(st==1).sum()))
    if it==1: b=base(vw,b['X'],b['N'],X0,step,tr,R[1:],skip=el>=0)
Z,M,a=local(vw,Y,b['N'],X0,step,tr,sc,rounds=((.006,.0012),(.003,.0009),(.0015,.0009)));rep('土台＋要素＋起伏',Z,M,'　起伏のある所 %.0f%%　%.0f 秒'%(100*a.mean(),time.time()-t))
np.savez('r3_%s.npz'%n,X=Z,N=M,XB=b['X'],el=el,st=st,e=e,a=a,weak=weak,g=g)
