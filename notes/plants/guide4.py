exec(open('guide3.py').read().split("def rep(")[0])
keep=np.nonzero(ib)[0][two>=2];Y=X[keep];kk_=ii[keep];uv=A_[keep][:,1:3].astype(int);C=G[kk_,uv[:,1],uv[:,0]]
def splat(P,C,i,r=.0011):
    p=(P-t[i])@R[i];u=K[0]*p[:,0]/p[:,2]+K[2];v=K[1]*p[:,1]/p[:,2]+K[3];im=np.full((H,W,3),(255,200,255),np.uint8);s=np.maximum(1,np.round(K[0]*r/p[:,2])).astype(int)
    for q in np.argsort(-p[:,2]):
        if 0<u[q]<W and 0<v[q]<H: cv2.circle(im,(int(u[q]),int(v[q])),int(s[q]),tuple(int(a) for a in C[q]),-1)
    return im
m=Y[:,1]>fl+.002;c0=np.median(V,0);cols=[]
from backtest import load_glb
g0=load_glb('/home/claude/x0/textured.glb')
for a0 in(-60,20,110):
    i=min(range(N),key=lambda i:abs((np.degrees(np.arctan2(*(tp['t'][ix[i]]-np.median(np.concatenate([T[c+'|V'] for c in cl]),0))[[0,2]]))-a0+180)%360-180)+np.linalg.norm(t[i]-c0)*30+abs(np.degrees(np.arcsin((t[i]-c0)[1]/np.linalg.norm(t[i]-c0)))-22))
    y,x=np.nonzero(obj[i]);h=int(max(np.ptp(x),np.ptp(y))/2+12);u,v=(x.min()+x.max())//2,(y.min()+y.max())//2
    cut=lambda a:cv2.resize(cv2.copyMakeBorder(a,h,h,h,h,cv2.BORDER_CONSTANT,value=(255,200,255))[v:v+2*h,u:u+2*h],(560,560),interpolation=cv2.INTER_AREA)
    tr=G[i].copy();tr[~obj[i]]=(255,200,255);im,cov,_=render(*g0,R[i],t[i],kk,W,H);im=np.clip(im,0,255).astype(np.uint8);im[~cov]=(255,200,255)
    oth=kk_!=i;cols.append(np.vstack([cut(tr),cut(im),cut(splat(Y[m&oth],C[m&oth],i))]))
F=np.hstack(cols)
for k,s in enumerate(('truth','model now (v0.133.0 + floor)','picked points (>=2 views)')): cv2.putText(F,s,(10,28+560*k),0,.9,(60,0,60),2)
cv2.imwrite('/home/claude/petal_points.jpg',F,[1,88])
