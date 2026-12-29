import cv2,numpy as np
from prim import outline
def show(vw,o,p,ks,scene,fn,step=.004,rng=9): # 写真に、式の面の線（白）と、縁の照合（黄→赤）を重ねる
    X=o.eval(p);N=o.normals(X);r=[]
    for k in ks:
        im=cv2.cvtColor(vw.lab[k].astype(np.uint8),cv2.COLOR_LAB2BGR);u,v,z=vw.proj(X,k);f=((vw.t[k]-X)*N).sum(2)>0
        for i in range(0,o.nu,6):
            for j in range(o.nv-1):
                if f[i,j] and f[i,j+1]: cv2.line(im,(int(u[i,j]),int(v[i,j])),(int(u[i,j+1]),int(v[i,j+1])),(255,255,255),1,cv2.LINE_AA)
        for j in range(0,o.nv,6):
            for i in range(o.nu-1):
                if f[i,j] and f[i+1,j]: cv2.line(im,(int(u[i,j]),int(v[i,j])),(int(u[i+1,j]),int(v[i+1,j])),(255,255,255),1,cv2.LINE_AA)
        e=outline(vw,k,X,N,vw.zbuf(np.concatenate([X.reshape(-1,3)]+([scene] if scene is not None else [])),k,step),rng,rings=getattr(o,'rings',()))
        if e:
            a,b,al,d,off,w,_=e;P=X.reshape(-1,3)[a]*(1-al)[:,None]+X.reshape(-1,3)[b]*al[:,None];uu,vv,_=vw.proj(P,k)
            for x,y,dd,q,ww in zip(uu,vv,d,off,w):
                if ww>.05: cv2.circle(im,(int(x),int(y)),2,(0,255,255),-1);cv2.line(im,(int(x),int(y)),(int(x+dd[0]*q),int(y+dd[1]*q)),(0,0,255),2)
        x0,x1,y0,y1=int(max(u.min()-60,0)),int(min(u.max()+60,1280)),int(max(v.min()-60,0)),int(min(v.max()+60,720));r.append(cv2.resize(im[y0:y1,x0:x1],(700,480)))
    cv2.imwrite(fn,np.vstack([np.hstack(r[i:i+2]) for i in range(0,len(r),2)]))
