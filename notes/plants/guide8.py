exec(open('guide5.py').read().split("@nb_.njit(parallel=True)\ndef fill")[0])
from backtest import load_glb
q=np.load('/tmp/g7_1_16_3_40.npz');V_,F_=q['V'],q['F'].astype(int);Y=[];C=[]
for i in range(N):
    uv,z,sw=PT[i];k=~sw;uv=uv[k];z=z[k];Y.append(np.c_[(uv[:,0]-K[2])/K[0]*z,(uv[:,1]-K[3])/K[1]*z,z]@R[i].T+t[i]);C.append(G[i][uv[:,1],uv[:,0]])
Y=np.concatenate(Y);C=np.concatenate(C).astype(float);d,j=KT(Y).query(V_,12);cv_=np.median(C[j],1);fn=np.cross(V_[F_[:,1]]-V_[F_[:,0]],V_[F_[:,2]]-V_[F_[:,0]]);fn/=np.linalg.norm(fn,axis=1)[:,None]+1e-12
g0=load_glb('/home/claude/x0/textured.glb');c0=np.median(V,0);cols=[];mid=np.median(np.concatenate([T[c+'|V'] for c in cl]),0)
def draw(i):
    p=(V_-t[i])@R[i];uv=np.stack([K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]],1);s=3;im=np.full((H*s,W*s,3),(255,200,255),np.uint8);L_=(V_[F_].mean(1)-t[i]);L_/=np.linalg.norm(L_,axis=1)[:,None];sh=.55+.55*np.abs((fn*L_).sum(1));c=np.clip(cv_[F_].mean(1)*sh[:,None],0,255)
    for a in np.argsort(-p[F_][:,:,2].mean(1)): cv2.fillConvexPoly(im,np.round(uv[F_[a]]*s).astype(np.int32),tuple(c[a]))
    return cv2.resize(im,(W,H),interpolation=cv2.INTER_AREA)
for a0 in(-60,20,110):
    i=min(range(N),key=lambda i:abs((np.degrees(np.arctan2(*(tp['t'][ix[i]]-mid)[[0,2]]))-a0+180)%360-180)+np.linalg.norm(t[i]-c0)*30+abs(np.degrees(np.arcsin((t[i]-c0)[1]/np.linalg.norm(t[i]-c0)))-22));y,x=np.nonzero(obj[i]);h=int(max(np.ptp(x),np.ptp(y))/2+12);u,v=(x.min()+x.max())//2,(y.min()+y.max())//2
    cut=lambda a:cv2.resize(cv2.copyMakeBorder(a,h,h,h,h,cv2.BORDER_CONSTANT,value=(255,200,255))[v:v+2*h,u:u+2*h],(560,560),interpolation=cv2.INTER_AREA)
    tr=G[i].copy();tr[~obj[i]]=(255,200,255);im,cov,_=render(*g0,R[i],t[i],kk,W,H);im=np.clip(im,0,255).astype(np.uint8);im[~cov]=(255,200,255);cols.append(np.vstack([cut(tr),cut(im),cut(draw(i))]))
F=np.hstack(cols)
for k,s in enumerate(('truth','v0.133.0','new surface from picked points')): cv2.putText(F,s,(10,28+560*k),0,.9,(60,0,60),2)
cv2.imwrite('/home/claude/petal_surface.jpg',F,[1,88]);print(len(F_))
