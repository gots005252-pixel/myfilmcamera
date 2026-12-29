exec(open('/home/claude/vec/log1.py').read().split("rep('初めの当てはめ'")[0])
from raster import *;import time
Xa,Na=fused(sp,'log',.0035);near=np.abs(Xa[:,1]-fl)<.002;ob=Xa[:,1]>fl+.004;F,c=looks(sp,Xa,Na,.0035)
from sklearn.mixture import GaussianMixture
G=np.c_[F[:,1:3],F[:,0]*.25];q=ob&(c>=3);best=min((GaussianMixture(k,random_state=0,reg_covar=1.).fit(G[q]) for k in range(2,6)),key=lambda g:g.bic(G[q])+0);km=best.predict(G);print('素材の数',best.n_components,'色',np.c_[best.means_[:,2]*4,best.means_[:,:2]].round(),'割合',best.weights_.round(2))
lab=np.where(ob,1+km,0);ok=(ob&(c>=3))|near;t=time.time();P,clf=paint(vw,Xa[ok],Na[ok],lab[ok],.0035);print('塗り分け',time.time()-t,'秒')
pickle.dump(dict(P=[ (p*255).astype(np.uint8) for p in P],means=best.means_),open('/home/claude/vec/log_P.pkl','wb'))
pal=np.array([[60,60,60],[40,90,170],[60,190,60],[200,200,120],[200,80,200],[60,200,220]],np.uint8)
r=[np.vstack([cv2.resize(cv2.cvtColor(vw.lab[k].astype(np.uint8),cv2.COLOR_LAB2BGR),(640,360)),pal[P[k].argmax(2)]]) for k in(4,32,50)];cv2.imwrite('/home/claude/vec/paint.png',np.hstack(r))
