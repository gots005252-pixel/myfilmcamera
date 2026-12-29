from ev import *;from hyb import *
pn,rn=float(sys.argv[1])/1e3,float(sys.argv[2]);vw=views(pn,rn);use=range(44);step=.0025;S={}
for i in(1,2,3,7): X,N=sample(T['V%d'%i],T['T%d'%i],step,np.random.default_rng(0));S[i]=(X+N*wobble(X,.0025,i)[:,None],N)
scene=np.concatenate([S[i][0] for i in S]);print('撮影位置の誤差',pn*1e3,rn)
for i in map(int,sys.argv[3].split(',')):
    X,N=S[i];tr=truth(i);N=normals(X,N,24);up=(X[:,1]>.004)&(volume(vw,X,N,scene,step,np.zeros(1),use,sp_=.0009)[2]>=3);print('==',NAME[i]);h=points(vw,X,N,scene,step,use)[1];rep('点ごと',err(h[0],tr),up)
    for k,h in list(enumerate(run2(vw,X,N,scene,step,use)))[1:]: rep('連続面 %d回目'%(k+1),err(h['X'],tr),up,'　面 %d 枚'%(h['lab'].max()+1));Y,M,ok,u=hybrid(vw,h,scene,step,use);rep('  ＋細かい起伏',err(Y,tr),up,'　起伏を重ねた面 %d/%d'%(ok.sum(),len(ok)))
    np.savez('/home/claude/syn/fin_%d_%s.npz'%(i,sys.argv[1]),X=Y,N=M,lab=h['lab'],o=h['o'],big=h['big'],X0=X,up=up)
