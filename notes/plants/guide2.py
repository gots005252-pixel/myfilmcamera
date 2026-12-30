# まわりの特徴点の奥行きを手がかりに、足りない特徴点を拾う試験（生け花の合成。撮影位置はアプリが求めた物）
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2,time,numba as nb_
from scipy.spatial import cKDTree as KT
from backtest import render
D,O='/home/claude/ik','/home/claude/i0';T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')]
L=[l.split() for l in open(O+'/poses.txt')];K=[float(x) for x in L[-1][1:]];L=L[:-1];ix=[int(p[0][-8:-4]) for p in L];R=np.array([np.array(p[1:10],float).reshape(3,3) for p in L]);t=np.array([p[10:13] for p in L],float)
A,B=t,tp['t'][ix];ma,mb=A.mean(0),B.mean(0);U,S,Vt=np.linalg.svd((B-mb).T@(A-ma));E=np.diag([1,1,np.sign(np.linalg.det(U@Vt))]);Q=U@E@Vt;sc=(S*np.diag(E)).sum()/((A-ma)**2).sum();inv=lambda X:(X-mb)@Q/sc+ma   # 正解 → アプリの座標
W,H=1280,720;KM=np.array([[K[0],0,K[2]],[0,K[1],K[3]],[0,0,1]]);G=np.stack([cv2.undistort(cv2.imread(D+'/'+p[0]),KM,np.array([K[4],K[5],0,0.])) for p in L]);I=np.stack([cv2.GaussianBlur(cv2.cvtColor(a,cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for a in G]);N=len(L)
TV=[inv(T[c+'|V']) for c in cl];off=np.cumsum([0]+[len(v) for v in TV]);TF=np.concatenate([T[c+'|T']+o for c,o in zip(cl,off)]);V=np.concatenate(TV);fl=float(open(O+'/floor.txt').read().split()[0]) if True else 0
C0=np.array([0,.11,0]);kk=[K[0],K[1],K[2],K[3],0,0]
import os
if os.path.exists('guide_z.npy'): Z=np.load('guide_z.npy')
else: Z=np.stack([render(V,TF,None,None,None,R[i],t[i],kk,W,H)[2] for i in range(N)]).astype(np.float32);np.save('guide_z.npy',Z)
obj=np.isfinite(Z)&(Z>0)&(Z<9);u0,v0=np.meshgrid(np.arange(W),np.arange(H))
def table(i): d=np.stack([(u0-K[2])/K[0],(v0-K[3])/K[1],np.ones((H,W))],-1)@R[i].T;l=(fl-t[i][1])/np.where(np.abs(d[...,1])<1e-6,1e-6,d[...,1]);P=t[i]+l[...,None]*d;ok=(l>0)&(np.abs(P[...,0])<.4)&(np.abs(P[...,2])<.4);return np.where(ok,l,0)
@nb_.njit(fastmath=True)
def ncc(I,R,t,K,i,js,u,v,z,h,out,CW,sg): # i の (u,v) を奥行き z の正面の板とみて、各写真との似方
    n=2*h+1;fx,fy,cx,cy=K;a=np.empty(n*n,np.float32);w_=np.ones(n*n,np.float32);m=0.;ws=0.
    for r in range(n):
        for c in range(n):
            x=u+c-h;y=v+r-h;q=I[i,int(y),int(x)];a[r*n+c]=q
            if sg>0:
                e=0.
                for b in range(3): e+=abs(CW[int(y),int(x),b]-CW[int(v),int(u),b])
                w_[r*n+c]=np.exp(-e/sg)
            m+=q*w_[r*n+c];ws+=w_[r*n+c]
    m/=ws;s=0.
    for q in range(n*n): a[q]-=m;s+=w_[q]*a[q]*a[q]
    sa=np.sqrt(s)+1e-3
    for w in range(len(js)):
        j=js[w];sb=0.;mb=0.;sab=0.;ok=True
        M=R[j].T@R[i];T=R[j].T@(t[i]-t[j])
        for r in range(n):
            for c in range(n):
                X=(u+c-h-cx)/fx*z;Y=(v+r-h-cy)/fy*z;zz=M[2,0]*X+M[2,1]*Y+M[2,2]*z+T[2];xx=fx*(M[0,0]*X+M[0,1]*Y+M[0,2]*z+T[0])/zz+cx;yy=fy*(M[1,0]*X+M[1,1]*Y+M[1,2]*z+T[1])/zz+cy
                if not(xx>=0 and yy>=0 and xx<I.shape[2]-1.01 and yy<I.shape[1]-1.01): ok=False;break
                x0=int(xx);y0=int(yy);p=xx-x0;o=yy-y0;g=(I[j,y0,x0]*(1-p)+I[j,y0,x0+1]*p)*(1-o)+(I[j,y0+1,x0]*(1-p)+I[j,y0+1,x0+1]*p)*o;l=w_[r*n+c];mb+=l*g;sb+=l*g*g;sab+=l*g*a[r*n+c]
            if not ok: break
        out[w]=-1. if not ok else sab/(sa*(np.sqrt(max(sb-mb*mb/ws,0.))+1e-3))
    return sa/np.sqrt(ws)
@nb_.njit(parallel=True,fastmath=True)
def search(I,R,t,K,i,js,uv,hz,nh,h,step,CW,sg): # 候補の奥行き hz[p,:nh[p]]（昇順）から
    n=len(uv);best=np.zeros(n);zb=np.zeros(n);sup=np.zeros(n,np.int64);mar=np.zeros(n);tx=np.zeros(n)
    for p in nb_.prange(n):
        o=np.empty(len(js));s=np.full(hz.shape[1],-1.)
        for q in range(nh[p]): tx[p]=ncc(I,R,t,K,i,js,uv[p,0],uv[p,1],hz[p,q],h,o,CW,sg);b=np.sort(o)[::-1];s[q]=(b[0]+b[1]+b[2])/3
        if nh[p]<1: continue
        q=np.argmax(s);z=hz[p,q];sec=-1.
        for w in range(nh[p]):
            if abs(hz[p,w]-z)>4*step and s[w]>sec: sec=s[w]
        if 0<q<nh[p]-1 and hz[p,q+1]-hz[p,q]<1.5*step and hz[p,q]-hz[p,q-1]<1.5*step:
            d=s[q-1]-2*s[q]+s[q+1]
            if d<-1e-9: z+=.5*(s[q-1]-s[q+1])/d*step
        ncc(I,R,t,K,i,js,uv[p,0],uv[p,1],z,h,o,CW,sg);sup[p]=(o>.6).sum();best[p]=s[q];zb[p]=z;mar[p]=s[q]-sec
    return best,zb,sup,mar,tx
def nbr(i):
    d=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None];a=np.degrees(np.arccos(np.clip(d@d[i],-1,1)));k=[j for j in np.argsort(np.abs(a-10)) if 4<a[j]<25][:6];return np.array(k)
ob=np.loadtxt(O+'/obs.txt');P3=np.unique(np.round(ob[:,3:],5),axis=0);P3=P3[(np.abs(P3[:,0])<.4)&(np.abs(P3[:,2])<.4)];CL=np.stack([cv2.cvtColor(cv2.GaussianBlur(a,(0,0),.7).astype(np.float32)/255,cv2.COLOR_BGR2LAB) for a in G])
def cand(i,kind): # 候補の点
    g=cv2.cvtColor(G[i],cv2.COLOR_BGR2GRAY);b=box(i)
    if kind=='sift': q=np.array([k.pt for k in cv2.SIFT_create(0,3,.01,30).detect(g,None)])
    else: # 4 画素の升ごとに、いちばん角・縁らしい所
        e=cv2.cornerMinEigenVal(cv2.GaussianBlur(g,(0,0),.7),5,3);h,w=H//4,W//4;z=e[:h*4,:w*4].reshape(h,4,w,4).transpose(0,2,1,3).reshape(h,w,16);k=z.argmax(2);y,x=np.nonzero(z.max(2)>EIG);k=k[y,x];q=np.c_[x*4+k%4,y*4+k//4]
    q=np.unique(np.round(q).astype(int),axis=0);return q[(q[:,0]>b[0])&(q[:,0]<b[1])&(q[:,1]>b[2])&(q[:,1]<b[3])]
EIG=2e-6
def box(i): # 囲った箱の写る範囲
    c=np.array([[x,y,z] for x in(-.14,.14) for y in(fl,.28) for z in(-.14,.14)]);p=(c-t[i])@R[i];u=K[0]*p[:,0]/p[:,2]+K[2];v=K[1]*p[:,1]/p[:,2]+K[3];return max(u.min(),8),min(u.max(),W-9),max(v.min(),8),min(v.max(),H-9)
STEP=.001
def one(i,kind,guided,h=3,rounds=3,th=.75,mg=.05,K_=10,R_=45,band=.004,more=False,sg=0.):
    o=ob[ob[:,0]==i];P=(o[:,3:]-t[i])@R[i];au=np.c_[o[:,1:3]];az=P[:,2];q=cand(i,kind);js=nbr(i);k4=np.array(K[:4]);res=[]
    if more: p=(P3-t[i])@R[i];p=p[p[:,2]>.05];uu=np.c_[K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]];au=np.r_[au,uu];az=np.r_[az,p[:,2]]
    tb0=table(i) if more else None;left=np.ones(len(q),bool);zc=np.linalg.norm(t[i]-C0)
    for rd in range(rounds if guided else 1):
        w=np.nonzero(left)[0]
        if guided:
            d,j=KT(au).query(q[w],K_,distance_upper_bound=R_);hz=[]
            for dd,jj,xy in zip(d,j,q[w]):
                z=az[jj[np.isfinite(dd)]]
                if more and tb0[xy[1],xy[0]]>0: z=np.r_[z,tb0[xy[1],xy[0]]]
                if len(z)==0: hz.append(np.zeros(0));continue
                g=np.unique(np.round((z[:,None]+np.arange(-band,band+1e-9,STEP)).ravel()/STEP).astype(int))*STEP;hz.append(g)
        else: g=np.arange(zc-.22,zc+.30,STEP);hz=[g]*len(w)
        nh=np.array([len(a) for a in hz]);M=np.zeros((len(w),max(nh.max(),1)));
        for a,b in enumerate(hz): M[a,:len(b)]=b
        s,z,su,ma_,tx=search(I,R,t,k4,i,js,q[w].astype(np.int64),M,nh,h,STEP,CL[i],sg);ok=(s>th)&(su>=3)&(ma_>mg)&(tx>1.)
        if not ok.any(): break
        res.append(np.c_[q[w][ok],z[ok]]);au=np.r_[au,q[w][ok]];az=np.r_[az,z[ok]];left[w[ok]]=False
    return np.concatenate(res) if res else np.zeros((0,3)),len(q)
def grade(i,r):
    x,y=r[:,0].astype(int),r[:,1].astype(int);zo=np.where(obj[i],Z[i],0);tb=table(i);er=np.full(len(r),9.);
    for dy in(-1,0,1):
        for dx in(-1,0,1):
            for q in(zo,tb): e=np.abs(q[y+dy,x+dx]-r[:,2]);er=np.where(q[y+dy,x+dx]>0,np.minimum(er,e),er)
    known=(zo[y,x]>0)|(tb[y,x]>0);return er,known,zo,tb
if __name__=='__main__':
    views=range(2,N,9)
    G_=dict(guided=True)
    for name,kw in(('自分の写真の点だけ',dict(kind='sift',guided=True)),('＋他の写真の点と床',dict(kind='sift',guided=True,more=True)),('＋色の近い画素で照合',dict(kind='sift',guided=True,more=True,sg=25.)),('同 窓 9',dict(kind='sift',guided=True,more=True,sg=25.,h=4)),('角・縁も 色 窓 7',dict(kind='eig',guided=True,more=True,sg=25.)),('角・縁も 色 窓 9',dict(kind='eig',guided=True,more=True,sg=25.,h=4))):
        st=[];t0=time.time()
        for i in views:
            if kw is None: o=ob[ob[:,0]==i];r=np.c_[np.round(o[:,1:3]),((o[:,3:]-t[i])@R[i])[:,2]];b=box(i);r=r[(r[:,0]>b[0])&(r[:,0]<b[1])&(r[:,1]>b[2])&(r[:,1]<b[3])]
            else: r,_=one(i,**kw)
            er,kn,zo,tb=grade(i,r);good=er<.003;m=zo>0;gap=(cv2.morphologyEx(m.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(41,41)))>0)&~m&(tb>0)
            def cov(mask,near): g=np.zeros((H,W),np.uint8);k=good&near;g[r[k,1].astype(int),r[k,0].astype(int)]=1;return (cv2.dilate(g,np.ones((9,9)))>0)[mask].mean()
            x,y=r[:,0].astype(int),r[:,1].astype(int);ono=np.abs(zo[y,x]-r[:,2])<.003;ont=np.abs(tb[y,x]-r[:,2])<.004;st.append((len(r),np.nan if kn.sum()<5 else good[kn].mean(),cov(m,ono),cov(gap,ont) if gap.sum()>200 else np.nan))
        s=np.nanmean(st,0);print('%-22s 点 %6.0f/枚 正しい %3.0f%% 物の画素のうち点が 4 画素以内 %3.0f%% すき間の画素（机と分かる） %3.0f%%  %.1f s/枚'%(name,s[0],*100*s[1:],(time.time()-t0)/len(st)),flush=True)
