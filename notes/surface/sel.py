import sys;sys.path.insert(0,'/home/claude/seg2')
from base import Rec;from crease import *
for n,sc in(('リンゴ',1),('岩',2.5),('水飲み場',3)):
    o=Rec(n);step=.0025*sc;q=np.load('r2_%s.npz'%n);vw=Views([cv2.GaussianBlur(cv2.cvtColor(o.img(i),cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for i in range(len(o.f))],o.R,o.t,o.K[0,0],o.K[0,2],o.K[1,2]);vw.fy=o.K[1,1];ix=np.arange(len(o.f));ho=[i for i in ix if (i//3)%3==2];tr=[i for i in ix if i not in ho];X0=q['X0'];z=np.zeros(len(X0),int);S=lambda Y,M,u:volume(vw,Y,M,X0,step,np.zeros(1),u,lab=z,sp_=.0009*sc)
    lab,weak=q['lab'],q['weak'];big=q['big'][lab];TP=S(q['XP'],q['NP'],tr);TS=S(q['XS'],q['NS'],tr);K=lab.max()+1;cv=np.minimum(TP[2],TS[2]);a,b=np.maximum(TS[0][:,0],-.2),np.maximum(TP[0][:,0],-.2);n_=np.bincount(lab,minlength=K)
    print('==',n)
    def out(k,use):
        Y=np.where(use[:,None],q['XS'],q['XP']);M=np.where(use[:,None],q['NS'],q['NP']);C,_,c,_=S(Y,M,ho);m=q['g']&(c>=3);print('  %-34s 全体 %.3f 弱い所 %.3f　連続面の割合 %.0f%%'%(k,C[m,0].mean(),C[m&weak,0].mean(),100*use[q['g']].mean()),flush=True)
    out('点ごと',np.zeros(len(lab),bool));out('弱い所は連続面',weak)
    for zt in(0,1,2.5): w=better(a,b,lab,K,0.,z=zt)[lab];out('決める写真で連続面が勝つ面 z>%.1f'%zt,w);out('　かつ弱い所',w&weak)
    fw=np.bincount(lab,weak,K)/n_.clip(1);dw=np.bincount(lab,(a-b)*weak,K)/np.maximum(np.bincount(lab,weak,K),1);out('弱い所だけで比べて勝つ面の弱い所',(dw>0)[lab]&weak)
