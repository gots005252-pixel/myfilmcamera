# 松葉を 1 本ずつの線（位置・向き・長さ・色・濃さ）で表し、写真に描いて比べながら直す（勾配は手計算）
import numpy as np,numba as nb,cv2,pickle,sys,time,os
from infer import look3
RN=.00028;BL2=.55   # 松葉の半分の幅（m）、写真のぼけ（画素の 2 乗）
@nb.njit(fastmath=True)
def one(A,B,C,O,R,t,K,ox,oy,I,BG,ZL,wt,gA,gB,gC,gO,out,grad,rn):
    H,W=ZL.shape;n=len(A);U=np.zeros((n,6));z=np.zeros(n);r=np.zeros((n,2))
    for k in range(n):
        for e in range(2):
            P=A if e==0 else B;x=P[k,0]-t[0];y=P[k,1]-t[1];w=P[k,2]-t[2];a=R[0,0]*x+R[1,0]*y+R[2,0]*w;b=R[0,1]*x+R[1,1]*y+R[2,1]*w;c=R[0,2]*x+R[1,2]*y+R[2,2]*w
            c=max(c,.05);U[k,3*e]=K[0]*a/c+K[2]-ox;U[k,3*e+1]=K[1]*b/c+K[3]-oy;U[k,3*e+2]=c
        z[k]=.5*(U[k,2]+U[k,5]);q=K[0]*rn/z[k];r[k,0]=q*q+BL2;r[k,1]=q/np.sqrt(q*q+BL2)
    od=np.argsort(z);T=np.ones((H,W),np.float32);col=np.zeros((H,W,3),np.float32)
    for pas in range(2 if grad else 1):
        if pas==1:
            loss=0.;G=np.zeros((H,W,3),np.float32)
            for y in range(H):
                for x in range(W):
                    for q in range(3):
                        e=col[y,x,q]+T[y,x]*BG[y,x,q]-I[y,x,q];loss+=wt[y,x]*np.sqrt(e*e+1e-4);G[y,x,q]=wt[y,x]*e/np.sqrt(e*e+1e-4)
            Bk=BG.copy()
        for kk in range(n):
            k=od[kk] if pas==0 else od[n-1-kk];s2=r[k,0];m=2.6*np.sqrt(s2);u0,v0,u1,v1=U[k,0],U[k,1],U[k,3],U[k,4];dx=u1-u0;dy=v1-v0;l2=dx*dx+dy*dy+1e-9;am=O[k]*r[k,1]
            x0=max(int(np.ceil(min(u0,u1)-m)),0);x1=min(int(max(u0,u1)+m),W-1);y0=max(int(np.ceil(min(v0,v1)-m)),0);y1=min(int(max(v0,v1)+m),H-1)
            if x1<x0 or y1<y0: continue
            g0=0.;g1=0.;g2=0.;g3=0.;go=0.;c0=0.;c1=0.;c2=0.
            for y in range(y0,y1+1):
                xa,xb=x0,x1
                if abs(dy)>1e-3: # 帯の外は飛ばす
                    xm=u0+(y-v0)*dx/dy;hw=m*np.sqrt(l2)/abs(dy)
                    xa=max(xa,int(np.ceil(xm-hw)));xb=min(xb,int(xm+hw))
                for x in range(xa,xb+1):
                    s=((x-u0)*dx+(y-v0)*dy)/l2;s=min(max(s,0.),1.);gx=x-u0-s*dx;gy=y-v0-s*dy;d2=gx*gx+gy*gy
                    if d2>m*m: continue
                    if U[k,2]+s*(U[k,5]-U[k,2])>ZL[y,x]: continue
                    al=min(am*np.exp(-.5*d2/s2),.97)
                    if pas==0:
                        w=T[y,x]*al;col[y,x,0]+=w*C[k,0];col[y,x,1]+=w*C[k,1];col[y,x,2]+=w*C[k,2];T[y,x]*=1-al
                    else:
                        Tk=T[y,x]/(1-al);T[y,x]=Tk;e=0.
                        for q in range(3): e+=G[y,x,q]*(C[k,q]-Bk[y,x,q]);Bk[y,x,q]=al*C[k,q]+(1-al)*Bk[y,x,q]
                        c0+=G[y,x,0]*Tk*al;c1+=G[y,x,1]*Tk*al;c2+=G[y,x,2]*Tk*al;e*=Tk*al;go+=e/O[k];ex=e*gx/s2;ey=e*gy/s2;g0+=ex*(1-s);g1+=ey*(1-s);g2+=ex*s;g3+=ey*s
            if pas==1:
                gC[k,0]+=c0;gC[k,1]+=c1;gC[k,2]+=c2;gO[k]+=go
                for e in range(2):
                    gu,gv=(g0,g1) if e==0 else (g2,g3);c=U[k,3*e+2];a=(U[k,3*e]+ox-K[2])/K[0];b=(U[k,3*e+1]+oy-K[3])/K[1];ga=gu*K[0]/c;gb=gv*K[1]/c;gc=-(ga*a+gb*b)
                    for q in range(3):
                        v=R[q,0]*ga+R[q,1]*gb+R[q,2]*gc
                        if e==0: gA[k,q]+=v
                        else: gB[k,q]+=v
        if pas==0:
            for y in range(H):
                for x in range(W):
                    for q in range(3): out[y,x,q]=col[y,x,q]+T[y,x]*BG[y,x,q]
    return loss if grad else 0.
@nb.njit(parallel=True)
def two(js,A,B,C,O,Rs,ts,Ks,OX,I,BG,ZL,wt,rn): # 写真 2 枚を同時に
    n=len(A);m=len(js);gA=np.zeros((m,n,3));gB=np.zeros((m,n,3));gC=np.zeros((m,n,3));gO=np.zeros((m,n));L=np.zeros(m)
    for a in nb.prange(m):
        j=js[a];o=np.zeros(I[j].shape,np.float32);L[a]=one(A,B,C,O,Rs[j],ts[j],Ks,OX[j,0],OX[j,1],I[j],BG[j],ZL[j],wt[j],gA[a],gB[a],gC[a],gO[a],o,True,rn)
    return gA,gB,gC,gO,L
def fillbg(im,m): # 葉の画素を、まわりの葉でない色で埋める
    a=im*m[...,None];w=m.astype(np.float32);P=[(a,w)]
    while min(w.shape)>4: a=cv2.pyrDown(a);w=cv2.pyrDown(w);P.append((a,w))
    o=P[-1][0]/(P[-1][1][...,None]+1e-6)
    for a,w in P[-2::-1]: u=cv2.resize(o,(w.shape[1],w.shape[0]),interpolation=cv2.INTER_LINEAR);k=np.clip(w*3,0,1)[...,None];o=u*(1-k)+a/(w[...,None]+1e-6)*k
    return o
def prep(z,idx=None): # 写真を切り出し、葉のない所・手前の幹を用意する
    Kd=z['Kd'];KM=np.array([[Kd[0],0,Kd[2]],[0,Kd[1],Kd[3]],[0,0,1.]]);dist=np.array([Kd[4],Kd[5],0,0.]) if len(Kd)>5 else None;I=[];BG=[];ZL=[];WT=[];OX=[]
    c=z['BC'];s=z['BS'];cr=c+s/2*np.array([[a,b,e] for a in(-1,1) for b in(-1,1) for e in(-1,1)])
    for i in (range(len(z['R'])) if idx is None else idx):
        im=cv2.undistort(cv2.imread(z['D']+'/'+z['nm'][i]),KM,dist).astype(np.float32)/255;H,W=im.shape[:2];cl=cv2.resize(z['CLS'][i],(W,H),interpolation=0);Z=cv2.resize(z['Z'][i].astype(np.float32),(W,H),interpolation=0)
        p=(cr-z['t'][i])@z['R'][i];u=np.c_[Kd[0]*p[:,0]/p[:,2]+Kd[2],Kd[1]*p[:,1]/p[:,2]+Kd[3]];x0,y0=np.clip(u.min(0),0,[W-9,H-9]).astype(int);x1,y1=np.clip(u.max(0),[9,9],[W,H]).astype(int)
        yy,xx=np.mgrid[0:H,0:W];d=np.stack([(xx-Kd[2])/Kd[0],(yy-Kd[3])/Kd[1],np.ones((H,W))],-1)@z['R'][i].T;Y=z['t'][i][1]+d[...,1]*Z;low=(Z>0)&(Y<z['YR2']+.002)
        f=cv2.GaussianBlur(im*255,(0,0),.8)/255;L=cv2.cvtColor(f.astype(np.float32),cv2.COLOR_BGR2LAB);gr=L[...,1]/(L[...,0]+10)*40;leaf=(gr<-3.7)&~low
        solid=cv2.erode((~leaf).astype(np.uint8),np.ones((3,3)))>0;BG_=fillbg(im,(~cv2.dilate(leaf.astype(np.uint8),np.ones((5,5))).astype(bool)).astype(np.float32));bg=np.where(solid[...,None],im,BG_).astype(np.float32)
        br=(cl==1)&solid;zl=np.where((br|low)&(Z>0),Z+.0005,9.).astype(np.float32);c_=np.s_[y0:y1,x0:x1];w=np.where(low,.3,1.).astype(np.float32)
        I.append(im[c_].copy());BG.append(bg[c_].copy());ZL.append(zl[c_].copy());WT.append(w[c_].copy());OX.append((x0,y0))
    return nb.typed.List(I),nb.typed.List(BG),nb.typed.List(ZL),nb.typed.List(WT),np.array(OX,float)
class Adam:
    def __init__(s,x,lr): s.x=x;s.lr=lr;s.m=np.zeros_like(x);s.v=np.zeros_like(x);s.k=0
    def step(s,g,f=1.): s.k+=1;s.m=.9*s.m+.1*g;s.v=.99*s.v+.01*g*g;s.x-=f*s.lr*(s.m/(1-.9**s.k))/(np.sqrt(s.v/(1-.99**s.k))+1e-12)
def hull(z,vx=.0015,th=.06): # 葉のありそうな所：どの写真でも空・机が透けない升
    P=[];
    for i in range(len(z['CLS'])):
        g=(z['CLS'][i]==0)&(z['Z'][i]>0);v,u=np.nonzero(g);d=z['Z'][i][v,u];K=z['K'];p=np.c_[(u-K[2])/K[0]*d,(v-K[3])/K[1]*d,d]@z['R'][i].T+z['t'][i];P.append(p[p[:,1]>z['YR2']+.004][::7])
    P=np.concatenate(P);lo=np.percentile(P,.2,axis=0)-.012;hi=np.percentile(P,99.8,axis=0)+.012;lo[1]=max(lo[1],z['YR2']+.003);G=np.stack(np.meshgrid(*[np.arange(a,b,vx) for a,b in zip(lo,hi)],indexing='ij'),-1).reshape(-1,3)
    F,_,_=look3(G,z['CLS'],np.zeros_like(z['Z']),z['R'],z['t'],z['K'],.004);return G[F<=th],F[F<=th]
