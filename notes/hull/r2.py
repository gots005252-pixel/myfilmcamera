from smt import *
import model2
X=fair(V,1e-3);D=np.linalg.norm(X-V,axis=1);X=V+(X-V)*np.minimum(1,.001/np.maximum(D,1e-9))[:,None]
N=nrm(X,F);x,n=sample(X,F,.0025,np.random.default_rng(0));j=KT(X).query(x)[1];n=n*np.sign((n*N[j]).sum(1))[:,None]
def q(k,Y): 
    y=f(Y);y=y[y[:,1]>.006];d=tt.query(y)[0]*1e3;print('%-20s 点 %d 中央 %.2f 9割 %.2f 2mm以内 %.0f%%'%(k,len(y),np.median(d),np.percentile(d,90),100*(d<2).mean()),flush=True)
q('出発点',x);use=range(len(ix))
for i,h in enumerate(model2.run2(vw,x,n,x,.0025,use)): q('連続面 %d 回目 面%d'%(i+1,h['lab'].max()+1),h['X'])
