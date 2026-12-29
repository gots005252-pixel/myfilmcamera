import sys;sys.path.insert(0,'/home/claude/seg2')
from base import Rec;from hyb import *;from ev import wobble
n,sc,am=sys.argv[1],float(sys.argv[2]),float(sys.argv[3])/1e3;o=Rec(n);step=.0025*sc;rng=np.random.default_rng(0);V,F=o.V,o.Fc
if n=='スピーカー': sys.path.insert(0,'/home/claude/scr')
X,N=sample(V,F,step,rng)
c=X.mean(0);P=V[F];nn=np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]);
if ((P.mean(1)-c)*nn).sum()<0: N=-N
N=normals(X,N,20);vw=Views([cv2.GaussianBlur(cv2.cvtColor(o.img(i),cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for i in range(len(o.f))],o.R,o.t,o.K[0,0],o.K[0,2],o.K[1,2]);vw.fy=o.K[1,1]
# 位置の近い写真が両方に入らないよう、続き番号 3 枚ずつの組で取り置く
ix=np.arange(len(o.f));ho=[i for i in ix if (i//3)%3==2];tr=[i for i in ix if i not in ho];print('==',n,'点',len(X),'決める写真',len(tr),'採点の写真',len(ho),flush=True)
R=((.007*sc,.0012*sc,.0015*sc,.05*sc),(.003*sc,.0009*sc,.0010*sc,.08*sc),(.0015*sc,.0009*sc,.0006*sc,.15*sc))
import model2;model2.FINE=(.018*sc,.0008*sc)
def score(Y,M,sp_=.0009*sc): C,tx,cv,_=volume(vw,Y,M,X,step,np.zeros(1),ho,lab=np.zeros(len(Y),int),sp_=sp_);return C[:,0],cv
s0,cv=score(X,N);g=cv>=3
from scipy.spatial import cKDTree as KT;tk=KT(X)
def rep(k,Y,M,ex=''): s,c=score(Y,M);d,j=tk.query(Y);e=np.abs(((Y-X[j])*N[j]).sum(1))*1e3;m=g&(c>=3);print('  %-22s 使わない写真での似方 %.3f　アプリの形との差 中央 %.2f 9割 %.2f mm%s'%(k,s[m].mean(),np.median(e[m]),np.percentile(e[m],90),ex),flush=True)
rep('アプリの形（全写真で作成）',X,N);X0=X+N*wobble(X,am,3,(.05*sc,.11*sc))[:,None];N0=normals(X0,N,24);rep('初めの形（崩した物）',X0,N0)
t=time.time();h=points(vw,X0,N0,X,step,tr,rounds=[r[:2] for r in R])[1];rep('点ごと',h[0],h[1],'　測れた点 %.0f%%　%.0f 秒'%(100*h[2].mean(),time.time()-t));P_=h
for k,h in list(enumerate(run2(vw,X0,N0,X,step,tr,mask=True,rounds=R)))[1:]:
    b,oo=h['big'],h['o'];rep('連続面 %d回目'%(k+1),h['X'],h['N'],'　面 %d 枚（平面 %d）'%(len(b),(oo==1).sum()));Y,M,ok,u=hybrid(vw,h,X,step,tr,sc);rep('  ＋細かい起伏',Y,M,'　起伏を重ねた面 %d/%d'%(ok.sum(),len(ok)))
np.savez('/home/claude/syn/realf_%s.npz'%n,X=Y,N=M,XS=h['X'],NS=h['N'],lab=h['lab'],big=b,o=oo,XA=X,NA=N,XP=P_[0],NP=P_[1],g=g)
