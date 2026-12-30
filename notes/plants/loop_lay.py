# 層ごとの照合：窓の画素を、いまの面で同じ層の物だけにし、相手の写真で手前の物に隠れる画素も外す
exec(open('core.py').read())
CK=np.array([0.])
@nb_.njit
def stat(o,hd,st): # st=0 上位 3 枚の平均、1 見えているはずの相手の上位 7 割の平均
    if st==1:
        a=np.empty(len(o));m=0
        for k in range(len(o)):
            if o[k]>-.99 and not hd[k]: a[m]=o[k];m+=1
        if m>=3: b=np.sort(a[:m])[::-1];c=max(3,int(np.ceil(.7*m)));return b[:c].mean()
    b=np.sort(o)[::-1];return (b[0]+b[1]+b[2])/3
@nb_.njit(fastmath=True)
def lsc(I,R,t,K,i,js,u,v,z,nx,ny,nz,h,CW,sg,ZL,cu,tol,out,frac,CA,hid,CK): # out＝層を分けた似方と分けない似方の良い方
    n=2*h+1;fx,fy,cx,cy=K;ca=np.empty((n*n,3),np.float32);a=np.empty(n*n,np.float32);w_=np.empty(n*n,np.float32);zz_=np.empty(n*n,np.float32);g_=np.empty(n*n,np.float32);oc=np.empty(n*n,np.bool_);x0=(u-cx)/fx;y0=(v-cy)/fy;num=(nx*x0+ny*y0+nz)*z;zc=ZL[i,v,u];ws=0.;m=0.
    for r in range(n):
        for c in range(n):
            x=u+c-h;y=v+r-h;q=I[i,y,x];a[r*n+c]=q;e=0.
            for b in range(3): e+=abs(CW[y,x,b]-CW[v,u,b])
            w=np.exp(-e/sg);zz=num/(nx*(x-cx)/fx+ny*(y-cy)/fy+nz);zz_[r*n+c]=zz
            if cu and zc>0 and abs((ZL[i,y,x]-zc)-(zz-z))>tol: w=0.
            w_[r*n+c]=w;m+=q*w;ws+=w
    m/=ws;s=0.
    for q in range(n*n): s+=w_[q]*(a[q]-m)**2
    tx=np.sqrt(s/ws)
    for w in range(len(js)):
        j=js[w];ok=True;M=R[j].T@R[i];T=R[j].T@(t[i]-t[j]);any_=False
        for q in range(n*n):
            zq=zz_[q];X=(u+q%n-h-cx)/fx*zq;Y=(v+q//n-h-cy)/fy*zq;d=M[2,0]*X+M[2,1]*Y+M[2,2]*zq+T[2]
            if d<.03: ok=False;break
            xx=fx*(M[0,0]*X+M[0,1]*Y+M[0,2]*zq+T[0])/d+cx;yy=fy*(M[1,0]*X+M[1,1]*Y+M[1,2]*zq+T[1])/d+cy
            if not(xx>=0 and yy>=0 and xx<I.shape[2]-1.01 and yy<I.shape[1]-1.01): ok=False;break
            a0=int(xx);b0=int(yy);p=xx-a0;o=yy-b0
            for b in range(3): ca[q,b]=CA[j,b0+int(o+.5),a0+int(p+.5),b]
            g_[q]=(I[j,b0,a0]*(1-p)+I[j,b0,a0+1]*p)*(1-o)+(I[j,b0+1,a0]*(1-p)+I[j,b0+1,a0+1]*p)*o
            zj=ZL[j,int(yy+.5),int(xx+.5)];oc[q]=zj>0 and zj<d-tol;any_|=oc[q]
        out[w]=-1.;hid[w]=False
        if not ok: continue
        hid[w]=oc[n*n//2]
        for mode in range(2 if (any_ and cu) else 1):
            sw=0.;ma=0.;mb=0.
            for q in range(n*n):
                l=w_[q]*(0. if mode==1 and oc[q] else 1.);sw+=l;ma+=l*a[q];mb+=l*g_[q]
            if sw<frac*n*n: continue
            ma/=sw;mb/=sw;sa=0.;sb=0.;sab=0.
            for q in range(n*n):
                l=w_[q]*(0. if mode==1 and oc[q] else 1.);p=a[q]-ma;o=g_[q]-mb;sa+=l*p*p;sb+=l*o*o;sab+=l*p*o
            sc=sab/(np.sqrt(sa*sb)+1e-3)
            if CK[0]>0: # 窓の平均の色の差（明るさは半分だけ数える）
                e=0.
                for b in range(3):
                    x=0.
                    for q in range(n*n): l=w_[q]*(0. if mode==1 and oc[q] else 1.);x+=l*(ca[q,b]-CW[v+q//n-h,u+q%n-h,b])
                    e+=(x/sw*(.5 if b==0 else 1.))**2
                sc-=CK[0]*min(np.sqrt(e)/20.,1.)
            out[w]=max(out[w],sc)
    return tx
@nb_.njit(parallel=True,fastmath=True)
def lsr(I,R,t,K,i,js,uv,D,Nn,nd,band,step,h,CW,sg,ZL,cu,frac,tol,CA,st,CK):
    n=len(uv);best=np.zeros(n);zb=np.zeros(n);sup=np.zeros(n,np.int64);mar=np.zeros(n);tx=np.zeros(n);cost=0;m=int(round(band/step))
    for p in nb_.prange(n):
        o=np.empty(len(js));hd=np.zeros(len(js),np.bool_);zs=np.empty(nd[p]*(2*m+1));s=np.full(len(zs),-1.);L=0;bi=0;bs=-2.;bk=0;u,v=uv[p]
        for k in range(nd[p]):
            for q in range(-m,m+1):
                z=D[p,k]+q*step;dup=False
                for e in range(L):
                    if abs(zs[e]-z)<.6*step: dup=True;break
                if dup: continue
                tx[p]=lsc(I,R,t,K,i,js,u,v,z,Nn[p,k,0],Nn[p,k,1],Nn[p,k,2],h,CW,sg,ZL,cu,tol,o,frac,CA,hd,CK);zs[L]=z;s[L]=stat(o,hd,st)
                if s[L]>bs: bs=s[L];bi=L;bk=k;sup[p]=(o>.6).sum()
                L+=1
        cost+=L
        if L==0: continue
        z=zs[bi];sec=-1.
        for e in range(L):
            if abs(zs[e]-z)>4*step and s[e]>sec: sec=s[e]
        if m>0:
            a,b_,c_=Nn[p,bk];lsc(I,R,t,K,i,js,u,v,z-step,a,b_,c_,h,CW,sg,ZL,cu,tol,o,frac,CA,hd,CK);l_=stat(o,hd,st);lsc(I,R,t,K,i,js,u,v,z+step,a,b_,c_,h,CW,sg,ZL,cu,tol,o,frac,CA,hd,CK);r_=stat(o,hd,st);d=l_-2*bs+r_
            if d<-1e-9 and l_<=bs and r_<=bs: z+=.5*(l_-r_)/d*step
        best[p]=bs;zb[p]=z;mar[p]=bs-sec
    return best,zb,sup,mar,tx,cost
NB8={}
for i in range(N): d=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None];a=np.degrees(np.arccos(np.clip(d@d[i],-1,1)));l=np.linalg.norm(t-C0,axis=1);c=np.abs(a-10)+20*np.abs(np.log(l/l[i]));NB8[i]=np.array([j for j in np.argsort(c) if 3<a[j]<50 and not hold[j]][:8])
def agr(vw,ref,cu,jn=8): # 確かめ用の写真で一致する割合
    r=[]
    for i in np.nonzero(hold)[0]: q=CD[i];q=q[ref[i][q[:,1],q[:,0]]];D_,NN,nd=hints(i,q,vw[0],vw[1],False);s,z,su,ma_,tx,co=lsr(I,R,t,k4,i,NB8[i][:jn],q,D_,NN,nd,0.,STEP,3,CL[i],25.,vw[0],cu,.2,.004,CL,0,CK);k=tx>1;r.append((s[k]>.75).mean())
    return 100*np.mean(r)
