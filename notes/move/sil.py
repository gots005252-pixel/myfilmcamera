import sys,re,numpy as np,cv2; sys.path.insert(0,'/home/claude/r5/tools/scan3d'); import backtest as B
def load(h):
    pos,idx,*_=B.load_glb(h+'/textured.glb'); fl=float(open(h+'/floor.txt').read().split()[0]); pos=np.asarray(pos,float); idx=np.asarray(idx).reshape(-1,3); return pos,idx[(pos[idx][:,:,1]>fl+.003).all(1)]
def mask(m,R,t,K):
    pos,idx=m; c=(pos-t)@R; x=c[:,0]/c[:,2];y=c[:,1]/c[:,2];r=x*x+y*y;d=1+K[4]*r+K[5]*r*r; p=np.stack([K[0]*x*d+K[2],K[1]*y*d+K[3]],1); im=np.zeros((1120,1680),np.uint8)
    for f in idx: cv2.fillConvexPoly(im,np.round((p[f]+200)*16).astype(np.int32),255,shift=4)
    return im,np.median(c[:,2])
def best(im,g):
    cs,_=cv2.findContours(im,cv2.RETR_EXTERNAL,cv2.CHAIN_APPROX_NONE); c=max(cs,key=cv2.contourArea)[:,0].astype(float)-200; s=cv2.GaussianBlur(im.astype(np.float32),(0,0),3); nx=cv2.Sobel(s,5,1,0);ny=cv2.Sobel(s,5,0,1); ii=(c+200).astype(int); n=np.stack([nx[ii[:,1],ii[:,0]],ny[ii[:,1],ii[:,0]]],1); n/=np.linalg.norm(n,axis=1)[:,None]+1e-9
    L=cv2.cvtColor(g,cv2.COLOR_BGR2LAB).astype(np.float32); L=cv2.GaussianBlur(L,(0,0),1.5); G=[(cv2.Sobel(L[:,:,k],5,1,0),cv2.Sobel(L[:,:,k],5,0,1)) for k in range(3)]; W=25; S=np.zeros((2*W+1,2*W+1))
    for dy in range(-W,W+1):
        for dx in range(-W,W+1):
            q=np.round(c+[dx,dy]).astype(int); ok=(q[:,0]>2)&(q[:,1]>2)&(q[:,0]<1277)&(q[:,1]<717)
            if ok.sum()<.4*len(q): continue
            S[dy+W,dx+W]=np.minimum(sum(np.abs(gx[q[ok,1],q[ok,0]]*n[ok,0]+gy[q[ok,1],q[ok,0]]*n[ok,1]) for gx,gy in G),60).mean()
    y,x=np.unravel_index(S.argmax(),S.shape); return x-W,y-W,S.max()/np.median(S[S>0])
