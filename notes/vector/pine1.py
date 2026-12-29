# 松：素材の塗り分け
from common import *;from raster import *;from prim import *
sp=setup('pine');vw=sp.vw;st=.0016;X,N=fused(sp,'pine',st);F,c=looks(sp,X,N,st);fl=float(open('n_pine/floor.txt').read().split()[0]);ob=X[:,1]>fl+.004;near=np.abs(X[:,1]-fl)<.002;ok=(c>=3)
from sklearn.mixture import GaussianMixture
G=np.c_[F[:,1:3],F[:,0]*.2,F[:,3]*.6];q=ob&ok;best=min((GaussianMixture(k,random_state=0,reg_covar=1.).fit(G[q]) for k in range(3,8)),key=lambda g:g.bic(G[q]));km=best.predict(G);print('素材',best.n_components);print(np.c_[best.means_[:,2]*5,best.means_[:,:2],best.means_[:,3]/.6].round(),best.weights_.round(2))
t=sp.TC[sp.tt.query(sp.f(X))[1]]
for i in range(best.n_components): u,n=np.unique(t[q&(km==i)],return_counts=True);print(i,{sp.cl[a]:int(b) for a,b in zip(u,n)})
lab=np.where(ob,1+km,0);s=ok&(ob|near);P,clf=paint(vw,X[s],N[s],lab[s],st);pickle.dump(dict(P=[(p*255).astype(np.uint8) for p in P],means=best.means_,X=X,N=N,F=F,c=c,km=km,fl=fl),open('/home/claude/vec/pine_P.pkl','wb'))
pal=np.array([[60,60,60],[40,90,170],[60,190,60],[200,200,120],[200,80,200],[60,200,220],[230,120,60],[120,120,240]],np.uint8)
cv2.imwrite('/home/claude/vec/paint.png',np.hstack([np.vstack([cv2.resize(cv2.cvtColor(vw.lab[k].astype(np.uint8),cv2.COLOR_LAB2BGR),(640,360)),pal[P[k].argmax(2)]])[:,120:520] for k in(4,20,32,50)]))
