exec(open('lay.py').read())
@nb_.njit(fastmath=True,error_model='numpy')
def stk(I,R,t,K,i,js,u,v,z,nx,ny,nz,h,CW,sg,ZL,cu,tol,CA,ntop,ck,buf,oc,w_,o_,gs,zz_,cb): # 面に沿って写真を重ね、2 組の平均どうしを比べる
    if z<.05 or nx*nx+ny*ny+nz*nz<.5: return -1.
    n=2*h+1;fx,fy,cx,cy=K;x0=(u-cx)/fx;y0=(v-cy)/fy;num=(nx*x0+ny*y0+nz)*z;zc=ZL[i,v,u];m=0.;ws=0.;J=len(js)
    for r in range(n):
        for c in range(n):
            x=u+c-h;y=v+r-h;e=0.
            for b in range(3): e+=abs(CW[y,x,b]-CW[v,u,b])
            w=np.exp(-e/sg);zz=num/(nx*(x-cx)/fx+ny*(y-cy)/fy+nz);zz_[r*n+c]=zz
            if cu and zc>0 and abs((ZL[i,y,x]-zc)-(zz-z))>tol: w=0.
            w_[r*n+c]=w;buf[J,r*n+c]=I[i,y,x];ws+=w;m+=w*I[i,y,x]
    m/=ws;N2=n*n
    for q in range(N2): buf[J,q]-=m
    if ws<.15*N2: return -1.
    nv=0
    for w in range(J):
        j=js[w];ok=True;M=R[j].T@R[i];T=R[j].T@(t[i]-t[j]);o_[w]=-1.;s0=0.;s1=0.;mb=0.;c0=0.;c1=0.;c2=0.
        for q in range(N2):
            zq=zz_[q];X=(u+q%n-h-cx)/fx*zq;Y=(v+q//n-h-cy)/fy*zq;d=M[2,0]*X+M[2,1]*Y+M[2,2]*zq+T[2]
            if d<.03: ok=False;break
            xx=fx*(M[0,0]*X+M[0,1]*Y+M[0,2]*zq+T[0])/d+cx;yy=fy*(M[1,0]*X+M[1,1]*Y+M[1,2]*zq+T[1])/d+cy
            if not(xx>=0 and yy>=0 and xx<I.shape[2]-1.01 and yy<I.shape[1]-1.01): ok=False;break
            a0=int(xx);b0=int(yy);p=xx-a0;o=yy-b0;buf[w,q]=(I[j,b0,a0]*(1-p)+I[j,b0,a0+1]*p)*(1-o)+(I[j,b0+1,a0]*(1-p)+I[j,b0+1,a0+1]*p)*o
            zj=ZL[j,int(yy+.5),int(xx+.5)];oc[w,q]=cu and zj>0 and zj<d-tol;l=w_[q]*(0. if oc[w,q] else 1.);s0+=l;mb+=l*buf[w,q]
            if ck>0:
                a_=int(xx+.5);b_=int(yy+.5);c0+=l*(CA[j,b_,a_,0]-CW[v+q//n-h,u+q%n-h,0]);c1+=l*(CA[j,b_,a_,1]-CW[v+q//n-h,u+q%n-h,1]);c2+=l*(CA[j,b_,a_,2]-CW[v+q//n-h,u+q%n-h,2])
        if not ok or s0<.5*ws: continue
        mb/=s0;sa=0.;sb=0.;sab=0.;
        for q in range(N2):
            l=w_[q]*(0. if oc[w,q] else 1.);buf[w,q]-=mb;sa+=l*buf[J,q]**2;sb+=l*buf[w,q]**2;sab+=l*buf[J,q]*buf[w,q]
        o_[w]=sab/(np.sqrt(sa*sb)+1e-3);nv+=1
        if ck>0: e=np.sqrt((.5*c0/s0)**2+(c1/s0)**2+(c2/s0)**2);cb[w]=min(e/20.,1.);o_[w]-=ck*cb[w]
        else: cb[w]=0.
    if nv<3: return -1.
    od=np.argsort(-o_)[:min(ntop,nv)];ma=0.;mb=0.;sw=0.;pen=0.
    for a in range(len(od)): pen+=cb[od[a]]/len(od)
    for q in range(N2):
        A=buf[J,q];na=1.;B=0.;nb=0.
        for a in range(len(od)):
            w=od[a]
            if oc[w,q]: continue
            if a%4 in(1,2): A+=buf[w,q];na+=1   # 似た順に A,B,B,A と分ける
            else: B+=buf[w,q];nb+=1
        if nb==0: gs[0,q]=0;gs[1,q]=0;gs[2,q]=0;continue
        gs[0,q]=A/na;gs[1,q]=B/nb;gs[2,q]=w_[q];sw+=w_[q];ma+=w_[q]*gs[0,q];mb+=w_[q]*gs[1,q]
    if sw<.1*N2: return -1.
    ma/=sw;mb/=sw;sa=0.;sb=0.;sab=0.
    for q in range(N2): l=gs[2,q];p=gs[0,q]-ma;o=gs[1,q]-mb;sa+=l*p*p;sb+=l*o*o;sab+=l*p*o
    return sab/(np.sqrt(sa*sb)+1e-3*sw)-ck*pen
@nb_.njit(parallel=True,fastmath=True)
def stv(I,R,t,K,i,js,uv,D,Nn,h,CW,sg,ZL,cu,tol,CA,ntop,ck): # 1 点 1 候補
    o=np.zeros(len(uv))
    for p in nb_.prange(len(uv)):
        n2=(2*h+1)**2;J=len(js);o[p]=stk(I,R,t,K,i,js,uv[p,0],uv[p,1],D[p,0],Nn[p,0,0],Nn[p,0,1],Nn[p,0,2],h,CW,sg,ZL,cu,tol,CA,ntop,ck,np.zeros((J+1,n2)),np.zeros((J,n2),np.bool_),np.zeros(n2),np.zeros(J),np.zeros((3,n2)),np.zeros(n2),np.zeros(J))
    return o
