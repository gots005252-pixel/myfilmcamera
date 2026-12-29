from ev import *;from crease import *
import pickle,os
vw=views();use=range(44);step=.0025;S={}
for i in(1,2,3,7): X,N=sample(T['V%d'%i],T['T%d'%i],step,np.random.default_rng(0));S[i]=(X+N*wobble(X,.0025,i)[:,None],N)
scene=np.concatenate([S[i][0] for i in S])
for i in(1,7):
    X,N=S[i];tr=truth(i);N=normals(X,N,24);up=(X[:,1]>.004)&(volume(vw,X,N,scene,step,np.zeros(1),use,sp_=.0009)[2]>=3);f='h%d.pkl'%i
    if not os.path.exists(f): pickle.dump(run2(vw,X,N,scene,step,use)[-1],open(f,'wb'))
    h=pickle.load(open(f,'rb'));Y,M,l,c=absorb(vw,h['X'],h['N'],h['lab'],h['o'],h['big'],h['w'],scene,step,use,.0009);e=err(Y,tr);rep(NAME[i],e,up,'　面 %d 枚 交線へ %d 点'%(l.max()+1,c))
    if i==1:
        V=T['V1'];lo,hi=V.min(0),V.max(0);d=np.minimum(X-lo,hi-X);ed=np.sort(d,1)[:,1];bot=X[:,1]<.02
        for a,b in((0,.005),(.005,.01),(.01,.02),(.02,.1)): k=up&(ed>=a)&(ed<b);print('   角から %2.0f〜%2.0f mm：平均 %.2f 中央 %.2f 9割 %.2f'%(a*1e3,b*1e3,e[k].mean(),np.median(e[k]),np.percentile(e[k],90)))
        k=up&bot;print('   床に近い所(2cm未満)の割合・誤差 %.0f%% %.2f、それ以外 9割 %.2f'%(100*k.sum()/up.sum(),e[k].mean(),np.percentile(e[up&~bot],90)));print('   面ごと',[(int((l==q).sum()),round(float(np.median(e[l==q])),2)) for q in range(l.max()+1)])
