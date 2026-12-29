from ev import *;from model2 import *
vw=views();use=list(range(44));step=.0025;S={}
for i in(1,2,3,7): X,N=sample(T['V%d'%i],T['T%d'%i],step,np.random.default_rng(0));S[i]=(X,N)
scene=np.concatenate([S[i][0] for i in S])
for i in(7,1,2,3):
    X,N=S[i];tr=truth(i);z=np.zeros(len(X),int);print(NAME[i])
    for a in(0,.3,.6,1,2,3): 
        r=[]
        for sp_ in(.0012,.0009): Y=X+N*wobble(X,a/1e3,i)[:,None];C,tx,cv,_=volume(vw,Y,N,scene,step,np.zeros(1),use,lab=z,sp_=sp_);k=cv>=3;r.append(C[k,0].mean())
        print('  形の誤差 %.1f mm：写真どうしの似方 %.3f %.3f（窓 10・7 mm）'%(a,*r),end='')
    print('\n  3 枚以上に見える点 %.0f%% 模様の強さ %.1f'%(100*k.mean(),np.median(tx[k])))
    q=np.load('out_%d_0.npz'%i) if i!=2 else None
    if q is not None:
        Y=q['X'];C,tx,cv,_=volume(vw,Y,q['N'],scene,step,np.zeros(1),use,lab=np.zeros(len(Y),int),sp_=.0009);v=cv>=3;print('  結果の似方 %.3f、見える点だけの誤差 中央 %.2f 9割 %.2f、見えない点 中央 %.2f'%(C[v,0].mean(),np.median(q['e'][v]),np.percentile(q['e'][v],90),np.median(q['e'][~v])))
