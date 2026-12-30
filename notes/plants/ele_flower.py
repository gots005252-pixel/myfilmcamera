# 花：同じ形の花びらが、中心のまわりに何重かの輪で並ぶ。隠れ合いごと描いて、写真の境目と比べる
NU_,NW_=7,4
GM=np.zeros((N,H,W),np.float32)
for i in range(N): GM[i]=np.minimum(np.sqrt((GR[i]**2).sum(-1))/.07,1.)
GX=np.stack([cv2.dilate(g,np.ones((3,3))) for g in GM])
@nb_.njit(fastmath=True)
def petal(V,k,o,ax,ex,ey,az,op,L,kn,cup,bend,b0): # kn：幅の節 4 つ（長さで割った値）
    rd=np.cos(az)*ex+np.sin(az)*ey;d=rd*np.sin(op)+ax*np.cos(op);b=ax*np.sin(op)-rd*np.cos(op);a=np.cross(b,d)
    for i in range(NU_+1):
        u=i/NU_;s=u*3;j=min(int(s),2);f=s-j;h0=kn[max(j-1,0)];h1=kn[j];h2=kn[j+1];h3=kn[min(j+2,3)];w=h1+.5*f*(h2-h0+f*(2*h0-5*h1+4*h2-h3+f*(3*(h1-h2)+h3-h0)));w=max(w,.03)*L
        for q in range(NW_+1):
            v=q/NW_*2-1;h=cup*(v*v-.3)*w+bend*L*u*u
            for c in range(3): V[k,c]=o[c]+rd[c]*b0+d[c]*u*L*(1-.15*abs(bend)*u)+a[c]*v*w/2+b[c]*h
            k+=1
    return k
@nb_.njit(fastmath=True)
def fdraw(V,np_,R,t,K,x0,y0,w,h,Zb,Ib):
    Zb[:]=1e9;Ib[:]=-1;m=(NU_+1)*(NW_+1);P=np.empty((m,3))
    for p in range(np_):
        for k in range(m):
            a=V[p*m+k]-t;z=R[0,2]*a[0]+R[1,2]*a[1]+R[2,2]*a[2];P[k,0]=K[0]*(R[0,0]*a[0]+R[1,0]*a[1]+R[2,0]*a[2])/z+K[2]-x0;P[k,1]=K[1]*(R[0,1]*a[0]+R[1,1]*a[1]+R[2,1]*a[2])/z+K[3]-y0;P[k,2]=z
        for i in range(NU_):
            for q in range(NW_):
                k=i*(NW_+1)+q
                for tr in range(2):
                    A=P[k];B=P[k+1] if tr==0 else P[k+NW_+2];C=P[k+NW_+2] if tr==0 else P[k+NW_+1];d=(B[1]-C[1])*(A[0]-C[0])+(C[0]-B[0])*(A[1]-C[1])
                    if abs(d)<1e-9: continue
                    for y in range(max(int(np.ceil(min(A[1],B[1],C[1]))),0),min(int(max(A[1],B[1],C[1])),h-1)+1):
                        for x in range(max(int(np.ceil(min(A[0],B[0],C[0]))),0),min(int(max(A[0],B[0],C[0])),w-1)+1):
                            u=((B[1]-C[1])*(x-C[0])+(C[0]-B[0])*(y-C[1]))/d;v=((C[1]-A[1])*(x-C[0])+(A[0]-C[0])*(y-C[1]))/d
                            if u<-1e-6 or v<-1e-6 or u+v>1+1e-6: continue
                            z=u*A[2]+v*B[2]+(1-u-v)*C[2]
                            if z<Zb[y,x]: Zb[y,x]=z;Ib[y,x]=p
@nb_.njit(fastmath=True)
def fgeom(x,nr,indiv): # x: 中心3 軸2 長さ 節4 そり 反り 芯 ｜輪ごと 位相 開き 大きさ ｜花びらごとの差
    ax=np.array([np.sin(x[3])*np.cos(x[4]),np.cos(x[3]),np.sin(x[3])*np.sin(x[4])]);h=np.array([0.,0.,1.]) if abs(ax[2])<.8 else np.array([1.,0.,0.]);ex=np.cross(ax,h);ex/=np.sqrt((ex*ex).sum());ey=np.cross(ax,ex);n=0
    for r in range(len(nr)): n+=nr[r]
    V=np.empty((n*(NU_+1)*(NW_+1),3));k=0;p=0
    for r in range(len(nr)):
        for a in range(nr[r]): d=indiv[p];k=petal(V,k,x[:3],ax,ex,ey,x[13+3*r]+2*np.pi*a/nr[r]+d[0],x[14+3*r]+d[1],np.exp(x[5]+x[15+3*r]+d[2]),x[6:10],x[10],x[11],x[12]);p+=1
    return V,n
@nb_.njit(parallel=True,fastmath=True)
def fscore(x,nr,indiv,GM,GX,MK,ZS,R,t,K,vs,box,rad): # 境目の強さ−内側の強さ＋輪郭の重なり
    V,n=fgeom(x,nr,indiv);s=np.zeros(len(vs))
    for q in nb_.prange(len(vs)):
        i=vs[q];x0,y0,w,h=box[q];Zb=np.empty((h,w));Ib=np.empty((h,w),np.int64);fdraw(V,n,R[i],t[i],K,x0,y0,w,h,Zb,Ib);be=0.;nb=0;ie=0.;ni=0;un=0;it=0
        zc=0.;
        for c in range(3): zc+=R[i,c,2]*(x[c]-t[i,c])
        for yy in range(1,h-1):
            for xx in range(1,w-1):
                Y=yy+y0;X=xx+x0;zs=ZS[i,Y,X]
                if zs>0 and zs<zc-rad*1.6: continue
                a=Ib[yy,xx];m=MK[i,Y,X]
                if a>=0 and m: it+=1
                if a>=0 or m: un+=1
                e=a!=Ib[yy,xx+1] or a!=Ib[yy+1,xx]
                if e: be+=GX[i,Y,X];nb+=1
                elif a>=0 and Ib[yy,xx-1]==a and Ib[yy-1,xx]==a: ie+=GM[i,Y,X];ni+=1
        s[q]=(be/max(nb,1)-ie/max(ni,1))+1.0*it/max(un,1)
    return s.mean()
def fopt(x,nr,ind,sg,it,args,rg,isg=None):
    b=fscore(x,nr,ind,*args)
    for q in range(it):
        f=.1**(q/it);y=x.copy();j=ind;m=rg.random(len(x))<.35;y[m]+=(rg.normal(size=len(x))*sg*f)[m]
        if isg is not None: j=ind.copy();k=rg.integers(len(ind));j[k]+=rg.normal(size=3)*isg*f;y=y if rg.random()<.3 else x.copy()
        if y[6:10].min()<.02 or y[5]>np.log(.05) or y[5]<np.log(.005): continue
        s=fscore(y,nr,j,*args)
        if s>b: b=s;x=y;ind=j
    return x,ind,b
def fitflower(f,r,q,mk,seed=0,shape=None,nv=12,verbose=False):
    rg=np.random.default_rng(seed);vs=[];bx=[];sc_=[]
    for i in UV:
        u,z=proj(q,i);m=u.min(0)-8*RS;M=u.max(0)+8*RS
        if m.min()<2 or M[0]>W-3 or M[1]>H-3: continue
        uc=np.round(u).astype(int);oc=(ZS[i][uc[:,1],uc[:,0]]>0)&(ZS[i][uc[:,1],uc[:,0]]<z-1.6*r);
        if oc.mean()<.25: vs.append(i);bx.append([int(m[0]),int(m[1]),int(M[0]-m[0]),int(M[1]-m[1])]);sc_.append(z.mean())
    # 向きの散らばった写真を選ぶ
    d=np.array([(t[i]-f)/np.linalg.norm(t[i]-f) for i in vs]);k=[int(np.argmin(sc_))]
    while len(k)<min(nv,len(vs)): k.append(int(np.argmin(np.max(d@d[k].T,axis=1)+1e3*np.isin(np.arange(len(vs)),k))))
    vs=np.array(vs)[k];bx=np.array(bx)[k];args=(GM,GX,mk,ZS,R,t,k4,vs,bx,r);w=np.linalg.svd(q-f,full_matrices=False)[2][2];best=None;zero=lambda nr:np.zeros((int(sum(nr)),3));SG=np.r_[.002,.002,.002,.25,.4,.12,np.full(4,.08),.12,.12,.001];rs=np.r_[.25,.2,.12]
    kn0=np.array([.25,.6,.7,.35]) if shape is None else shape[6:10];cb=(.2,.1) if shape is None else shape[10:12]
    for sgn in(-1,1):
        a=w*sgn;th=np.arccos(np.clip(a[1],-1,1));ph=np.arctan2(a[2],a[0])
        for n_ in(5,6,7,8,9):
            c=None
            for ph0 in np.arange(3)/3:
                for op in(.7,1.2): x=np.r_[f-a*.3*r,th,ph,np.log(r*1.05),kn0,cb,.0025,ph0*2*np.pi/n_,op,0.];s=fscore(x,np.array([n_]),zero([n_]),*args);c=max(c or (-9,None),(s,x),key=lambda z:z[0])
            x,ind,s=fopt(c[1],np.array([n_]),zero([n_]),np.r_[SG,rs],250,args,rg)
            if best is None or s>best[0]: best=(s,x,np.array([n_]))
            if verbose: print('   ',sgn,n_,round(s,3))
    s,x,nr=best
    for r_ in range(1,4): # 内側の輪を足す
        nb=None
        for n_ in range(3,9):
            for op in(.6,.35,.15,.8):
                if x[14+3*(r_-1)]*0+op>x[14]+.1: continue
                for ph0 in(0,.5): y=np.r_[x,ph0*2*np.pi/n_,op,-.12*r_];m=np.r_[nr,n_];v=fscore(y,m,zero(m),*args);nb=max(nb or (-9,None,None),(v,y,m),key=lambda z:z[0]) if not (nb and nb[0]>=v) else nb
        y,ind,v=fopt(nb[1],nb[2],zero(nb[2]),np.r_[SG*.5,np.tile(rs,r_+1)],350,args,rg)
        for dn in(-1,1): # 枚数の見直し
            m=nb[2].copy();m[-1]+=dn
            if m[-1]<3: continue
            y2,_,v2=fopt(y,m,zero(m),np.r_[SG*.3,np.tile(rs,r_+1)],250,args,rg)
            if v2>v: y,v,nb=y2,v2,(v2,y2,m)
        if verbose: print('   輪を足す',nb[2],round(v,3),'前',round(s,3))
        if v<s+.012: break
        s,x,nr=v,y,nb[2]
    x,ind,s=fopt(x,nr,zero(nr),np.r_[SG*.4,np.tile(rs*.5,len(nr))],700,args,rg);x,ind,s=fopt(x,nr,ind,np.r_[SG*.15,np.tile(rs*.2,len(nr))],1200,args,rg,np.array([.12,.1,.08]));return dict(x=x,nr=nr,ind=ind,s=s,args=(vs,bx))
def fpatch(fl_): # 花びらごとの点
    V,n=fgeom(fl_['x'],fl_['nr'],fl_['ind']);V=V.reshape(n,NU_+1,NW_+1,3);o=[]
    for v in V: c=v;u=np.linspace(0,NU_,22);w=np.linspace(0,NW_,14);a=np.minimum(u.astype(int),NU_-1);b=np.minimum(w.astype(int),NW_-1);fu=(u-a)[:,None,None];fw=(w-b)[None,:,None];o.append((c[a][:,b]*(1-fu)*(1-fw)+c[a+1][:,b]*fu*(1-fw)+c[a][:,b+1]*(1-fu)*fw+c[a+1][:,b+1]*fu*fw).reshape(-1,3))
    return o
def transfer(f,r,q,mk,m0,seed=0,nv=12): # 学んだ花の作りを写し、向き・回転だけ探してから微調整
    d=fitviews(f,r,q,nv);args=(GM,GX,mk,ZS,R,t,k4,d[0],d[1],r);rg=np.random.default_rng(seed);nr=m0['nr'];x0=m0['x'];ne=int(nr.sum());w=np.linalg.svd(q-f,full_matrices=False)[2][2];C_=[]
    G_=np.array([[np.sin(a)*np.cos(b),np.cos(a),np.sin(a)*np.sin(b)] for a in np.linspace(.15,2.6,8) for b in np.arange(10)*np.pi/5]);
    for a in np.r_[G_,[w,-w]]:
        for ro in np.arange(4)*2*np.pi/nr[0]/4: x=x0.copy();x[3]=np.arccos(np.clip(a[1],-1,1));x[4]=np.arctan2(a[2],a[0]);x[:3]=f-a*.3*r;x[13::3]+=ro;C_.append((fscore(x,nr,np.zeros((ne,3)),*args),x))
    C_.sort(key=lambda a:-a[0]);b=None;SG=np.r_[.002,.002,.002,.25,.4,.05,np.full(4,.02),.03,.03,.0005];rs=np.r_[.25,.05,.03]
    for s,x in C_[:8]: y=fopt(x,nr,np.zeros((ne,3)),np.r_[SG,np.tile(rs,len(nr))],200,args,rg);b=y if b is None or y[2]>b[2] else b
    x,ind,s=fopt(b[0],nr,b[1],np.r_[SG*.4,np.tile(rs*.6,len(nr))],500,args,rg);x,ind,s=fopt(x,nr,ind,np.r_[SG*.15,np.tile(rs*.3,len(nr))],1200,args,rg,np.array([.12,.1,.08]));return dict(x=x,nr=nr,ind=ind,s=s,args=d)
def fitviews(f,r,q,nv):
    vs=[];bx=[];sc_=[]
    for i in UV:
        u,z=proj(q,i);m=u.min(0)-8*RS;M=u.max(0)+8*RS
        if m.min()<2 or M[0]>W-3 or M[1]>H-3: continue
        uc=np.round(u).astype(int);oc=(ZS[i][uc[:,1],uc[:,0]]>0)&(ZS[i][uc[:,1],uc[:,0]]<z-1.6*r)
        if oc.mean()<.25: vs.append(i);bx.append([int(m[0]),int(m[1]),int(M[0]-m[0]),int(M[1]-m[1])]);sc_.append(z.mean())
    if len(vs)<3: return None
    d=np.array([(t[i]-f)/np.linalg.norm(t[i]-f) for i in vs]);k=[int(np.argmin(sc_))]
    while len(k)<min(nv,len(vs)): k.append(int(np.argmin(np.max(d@d[k].T,axis=1)+1e3*np.isin(np.arange(len(vs)),k))))
    return np.array(vs)[k],np.array(bx)[k]
def allflowers(fs,mk,verbose=True):
    fs=[f for f in fs if fitviews(*f,12) is not None];F_=[]
    for f,r,q in fs:
        t1=time.time();a=fitflower(f,r,q,mk);J=[judge(p) for p in fpatch(a)];F_.append(a)
        if verbose: print('  花',(f*1e3).round(),'半径 %.0f'%(r*1e3),'輪',a['nr'],'点 %.2f'%a['s'],'花びら長さ %.1f'%(np.exp(a['x'][5])*1e3),'正しい花びら %d/%d'%(sum(j[1] for j in J),len(J)),'%.0f s'%(time.time()-t1),flush=True)
    for rd in range(2): # いちばん合った花の作りを全部へ
        o=np.argsort([-a['s'] for a in F_]);m0=F_[o[0]]
        for b in range(len(fs)):
            if rd==0 and b==o[0]: continue
            a=transfer(*fs[b],mk,m0,rd)
            if a['s']>F_[b]['s']-.02: F_[b]=a
            J=[judge(p) for p in fpatch(F_[b])]
            if verbose: print('  写した花',(fs[b][0]*1e3).round(),'点 %.2f'%F_[b]['s'],'輪',F_[b]['nr'],'正しい花びら %d/%d'%(sum(j[1] for j in J),len(J)),flush=True)
    return fs,F_
def structure(fs,F_,mk,verbose=True): # 輪の枚数は全部の花で共通：合計の点がいちばん良い組を選ぶ
    g=[b for b in range(len(fs)) if F_[b]['s']>.8];best=max((F_[b] for b in g),key=lambda a:a['s']);rg=np.random.default_rng(3);n0=best['nr']
    for b in g: # 別の作りに落ちた花も、共通の作りへ
        if not np.array_equal(F_[b]['nr'],n0): F_[b]=transfer(*fs[b],mk,best,7)
    def tryit(b,nr,it):
        a=F_[b];d=a['args'];args=(GM,GX,mk,ZS,R,t,k4,d[0],d[1],fs[b][1]);o0=a['nr'];bs=None
        for tr in range(3):
            x=a['x'][:13+3*len(o0)].copy()
            for r_ in range(len(nr)):
                if r_>=len(o0): x=np.r_[x,rg.uniform(0,6.28/nr[r_]),max(x[14+3*(r_-1)]*rg.uniform(.35,.75),.1),x[15+3*(r_-1)]-.2]
                elif nr[r_]!=o0[r_]: x[13+3*r_]=rg.uniform(0,6.28/nr[r_])
            x=x[:13+3*len(nr)];y=fopt(x,np.array(nr),np.zeros((int(sum(nr)),3)),np.r_[np.array([.0005,.0005,.0005,.04,.06,.02]),np.full(4,.02),.03,.03,.0003,np.tile([.3,.12,.1],len(nr))],it,args,rg);bs=y if bs is None or y[2]>bs[2] else bs
        return bs
    use=sorted(g,key=lambda b:-F_[b]['s'])[:4];res=[]
    for n2 in(4,5,6,7):
        for n3 in(0,3,4,5,6):
            nr=[int(n0[0]),n2]+([n3] if n3 else []);s=[tryit(b,nr,150)[2] for b in use];res.append((np.mean(s),nr))
    res.sort(key=lambda a:-a[0])
    if verbose: print('  共通の輪の候補',[(round(a,3),n) for a,n in res[:6]],flush=True)
    fin=[]
    for _,nr in res[:4]: Y=[tryit(b,nr,500) for b in use];fin.append((np.mean([y[2] for y in Y]),nr))
    nr=max(fin,key=lambda a:a[0])[1]
    if verbose: print('  選んだ輪',nr,[(round(a,3),n) for a,n in fin],flush=True)
    for b in g:
        a=F_[b];y=tryit(b,nr,900);d=a['args'];args=(GM,GX,mk,ZS,R,t,k4,d[0],d[1],fs[b][1]);x,ind,s=fopt(y[0],np.array(nr),y[1],np.r_[np.array([.0003,.0003,.0003,.03,.04,.02]),np.full(4,.015),.02,.02,.0002,np.tile([.06,.05,.04],len(nr))],1500,args,rg,np.array([.12,.1,.08]));F_[b]=dict(x=x,nr=np.array(nr),ind=ind,s=s,args=d);J=[judge(p) for p in fpatch(F_[b])]
        if verbose: print('  花',(fs[b][0]*1e3).round(),'点 %.2f'%s,'正しい花びら %d/%d'%(sum(j[1] for j in J),len(J)),flush=True)
    return [fs[b] for b in g],[F_[b] for b in g]
