EL7=cv2.getStructuringElement(cv2.MORPH_ELLIPSE,(7,7))
@nb.njit(parallel=True)
def nmed(S):
    n,m,c=S.shape;o=np.full((m,c),np.nan,np.float32)
    for p in nb.prange(m):
        for q in range(c):
            v=S[:,p,q];v=v[~np.isnan(v)]
            if len(v)>1: o[p,q]=np.median(v)
    return o
@nb.njit(parallel=True)
def nmad(S,M):
    n,m,c=S.shape;o=np.full(m,np.nan,np.float32)
    for p in nb.prange(m):
        v=np.maximum(np.abs(S[:,p,1]-M[p,1]),np.abs(S[:,p,2]-M[p,2]));v=v[~np.isnan(v)]
        if len(v)>1: o[p]=np.median(v)
    return o
GS=.0016;G_=np.arange(-.75,.75,GS);gx,gz=np.meshgrid(G_+BC[0],G_+BC[2],indexing='ij');FP=np.c_[gx.ravel(),np.full(gx.size,fl),gz.ravel()]
SI=list(range(0,N,max(1,N//24)));S=np.full((len(SI),len(FP),3),np.nan,np.float32)
def smooth(e,ok,s): w=cv2.GaussianBlur(ok.astype(np.float32),(0,0),s)+1e-3;return cv2.GaussianBlur(np.where(ok[...,None],e,0).astype(np.float32),(0,0),s)/w[...,None]
for j_,i in enumerate(SI):
    u,z=proj(FP,i);g=(z>.1)&(u[:,0]>2)&(u[:,0]<W-3)&(u[:,1]>2)&(u[:,1]<H-3);S[j_,g]=smp(lab(I0[i]),u[g]).reshape(-1,3)
import warnings;warnings.simplefilter('ignore');sh=(len(G_),len(G_),3);MO=nmed(S)
for _ in range(2): # 写真ごとのゆるやかな差（てかり）を除いて、もう一度中央値
    for j in range(len(S)):
        e=(S[j]-MO).reshape(sh);ok=np.isfinite(e).all(-1)&(np.abs(e[...,1:]).max(-1)<6)&(np.abs(e[...,0])<30);S[j]-=smooth(e,ok,25).reshape(-1,3)
    MO=nmed(S)
sd=nmad(S,MO).reshape(sh[:2]);MO=MO.reshape(sh);del S
bad=cv2.dilate((cv2.blur(np.nan_to_num(sd,nan=0).astype(np.float32),(9,9))>2.6).astype(np.uint8),np.ones((3,3)))   # いつも物の下で色がばらばらな所
def feat(L): return np.stack([L[...,1]/(L[...,0]+10)*40,L[...,2]/(L[...,0]+10)*40,L[...,0]*.12],-1)
yy,xx=np.mgrid[0:H,0:W].astype(np.float32);TB=[];BX=[];FA=[];cr=BC+BS/2*np.array([[a,b,c] for a in(-1,1) for b in(-1,1) for c in(-1,1)])
for i in range(N):
    d=np.stack([(xx-K[2])/K[0],(yy-K[3])/K[1],np.ones_like(xx)],-1)@R[i].T.astype(np.float32);l=np.where(d[...,1]<-1e-3,(fl-t[i][1])/d[...,1],np.nan);a=((t[i][0]+d[...,0]*l-G_[0]-BC[0])/GS).astype(np.float32);b=((t[i][2]+d[...,2]*l-G_[0]-BC[2])/GS).astype(np.float32)
    m=cv2.remap(np.nan_to_num(MO,nan=-999).astype(np.float32),b,a,cv2.INTER_LINEAR,borderValue=(-999,)*3);bd=cv2.remap(bad.astype(np.float32),b,a,cv2.INTER_LINEAR)
    L_=lab(I0[i]);e=L_-m;k=(m[...,0]>0)
    for q_ in(25,10): ok=k&(bd<.5)&(np.abs(e[...,1:]).max(-1)<6)&(np.abs(e[...,0])<q_);e=e-cv2.resize(smooth(cv2.resize(e,None,fx=.25,fy=.25,interpolation=cv2.INTER_AREA),cv2.resize(ok.astype(np.float32),None,fx=.25,fy=.25,interpolation=cv2.INTER_AREA)>.9,18),(W,H))
    w_=[.35,1.5,1.5];q=ok&(np.abs(e).max(-1)<8);ns=np.median((e[q]**2*w_).sum(-1)) if q.sum()>99 else 2.
    bl=cv2.bilateralFilter(cv2.cvtColor(I0[i].astype(np.float32)/255,cv2.COLOR_BGR2LAB),7,14.,2.2);bf=feat(bl);w=1-cv2.dilate(((bf[...,0]<-3.5)|(bf[...,1]<2.5)).astype(np.float32),EL7);nb_=lambda x,s:cv2.GaussianBlur((x*w[...,None]).astype(np.float32),(0,0),s)/(cv2.GaussianBlur(w,(0,0),s)[...,None]+.02)   # 葉・空の画素を除いてならす（ふちに偽の帯を作らない）
    d1=(nb_(e,1.6)**2*w_).sum(-1);d2=(nb_(np.minimum(e*e,400.),2.2)*w_).sum(-1);df=np.sqrt(np.maximum(d1,.45*np.maximum(d2-1.5*ns,0)))
    # 葉と机が混ざった色（葉のふち）は、2 つの色を結ぶ線の上にある → 机と同じ扱い
    T=L_-e;lf=(bf[...,0]<-6).astype(np.float32);wl=cv2.GaussianBlur(lf,(0,0),5.);F=cv2.GaussianBlur(bl*lf[...,None],(0,0),5.)/(wl[...,None]+1e-4);s_=np.sqrt(np.array(w_,np.float32));u_=(F-T)*s_;q_=(bl-T)*s_;al=np.clip((q_*u_).sum(-1)/((u_*u_).sum(-1)+1e-3),0,1);dm=np.linalg.norm(q_-al[...,None]*u_,axis=-1);df=np.where(wl>.02,np.minimum(df,dm*.9),df)
    u,_=proj(cr,i);x0,x1,y0,y1=(max(int(u[:,0].min()),0)//8*8,min(int(u[:,0].max())+1,W),max(int(u[:,1].min()),0)//8*8,min(int(u[:,1].max())+1,H));BX.append((x0,x1,y0,y1));c_=np.s_[y0:y1,x0:x1]
    TB.append((np.where(k&(bf[...,0]>-5),np.exp(-(df/2.6)**2),0)[c_]*(1-bd[c_])).astype(np.float16));FA.append(bf[c_].astype(np.float16))
