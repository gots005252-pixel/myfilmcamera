from ev2 import *;from sparse import *
import pickle,itertools
vw=views();use=list(range(44));step=.002;S={}
for i in(1,7): X,N=sample(T['B%d'%i],T['T%d'%i],step,np.random.default_rng(0));S[i]=(X+N*wobble(X,.002,i)[:,None],N)
scene=np.concatenate([S[i][0] for i in S]);q=pickle.load(open('/home/claude/syn2/res_7_0.pkl','rb'));b,H=q['b'],q['H'];X,N=b['X'],b['N'];nb,ok=knn(X,N);tr=truth(7);hs=np.arange(-10,11)*.0005
C,tx,cv,_=volume(vw,X,N,scene,step,hs,use,nw=7,sp_=.0008,lab=np.zeros(len(X),int),cmin=.35);np.save('/home/claude/syn2/C7.npy',C);up=q['up'];G=C-C[:,10:11]
bt=np.abs(H)>.0005;good=up&(err(X,tr)<.7);print('土台が合っている点',good.sum());print('もう少し詳しく：最大の得（中央）：要素の上 %.3f 土台 %.3f、模様の強さ 要素 %.1f 土台 %.1f'%(np.median(G[bt&up].max(1)),np.median(G[good&~bt].max(1)),np.median(tx[bt&up]),np.median(tx[good&~bt])))
from sklearn.metrics import roc_auc_score as auc
a=up&(bt|good)
print('要素を見分ける力(AUC)：最大の得 %.2f 模様の強さ %.2f 得×模様 %.2f 土台での似方の低さ %.2f'%(auc(bt[a],G[a].max(1)),auc(bt[a],tx[a]),auc(bt[a],(G.max(1)*tx)[a]),auc(bt[a],-C[a,10])))
for mu,lam,tw in itertools.product((.03,.08,.15),(.012,.03),(0,1)):
    W=G*(np.clip(tx/4,0.1,1.5)[:,None] if tw else 1);h,_=mrf(W,hs,nb,ok,mu,lam,.1+lam*3);f=np.abs(h)>.0003;e=err(X+h[:,None]*N,tr);print('mu %.2f lam %.3f 模様の重み %d：要素の上で当たり %.0f%% 余計 %.1f%% 誤差 要素 %.2f 全体平均 %.2f'%(mu,lam,tw,100*(f&bt&up).sum()/(bt&up).sum(),100*(f&~bt&up).sum()/(~bt&up).sum(),np.median(e[bt&up]),e[up].mean()))
