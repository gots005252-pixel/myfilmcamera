# 層ごとの照合でくり返す＋物陰の推測。 loop2.py <scan> <out> <枚数> <回数> <推測 0/1/2>（1＝無地の補間、2＝＋手前の物の裏）
import sys;NR_=int(sys.argv[4]);INF=int(sys.argv[5]);exec(open('stk.py').read());import gc
@nb_.njit(parallel=True)
def plfill(nn,dd,pz,pc,im,uv,out,x0,y0,mk,rin): # 点の無い画素：色の似た近くの点に、奥行きの逆数の平面を当てる。まわり 3 方向以上に点がある時だけ
    h,w,k=nn.shape
    for y in nb_.prange(h):
        for x in range(w):
            if out[y,x]>0 or not mk[y,x]: continue
            b=1e9;zb=0.
            for q in range(k):
                j=nn[y,x,q]
                if j>=len(pz): break
                e=dd[y,x,q]/10.
                for c in range(3): e+=abs(im[y,x,c]-pc[j,c])/8.
                if e<b: b=e;zb=pz[j]
            if b>5.: continue
            A=np.zeros((3,3));g=np.zeros(3);m=0;qd=np.zeros(4)
            for q in range(k):
                j=nn[y,x,q]
                if j>=len(pz): break
                if abs(pz[j]-zb)>.010: continue
                e=dd[y,x,q]/10.
                for c in range(3): e+=abs(im[y,x,c]-pc[j,c])/8.
                if e>7.: continue
                l=np.exp(-e*.5);dx=(uv[j,0]-x-x0)/20.;dy=(uv[j,1]-y-y0)/20.;r=np.array([1.,dx,dy]);A+=l*np.outer(r,r);g+=l*r/pz[j];m+=1;qd[(1 if dx>0 else 0)+(2 if dy>0 else 0)]=1
            if m<8 or qd.sum()<4: continue
            A[1,1]+=.02*A[0,0];A[2,2]+=.02*A[0,0];s=np.linalg.solve(A,g)
            rs=0.;lw=0.
            for q in range(k):
                j=nn[y,x,q]
                if j>=len(pz): break
                if abs(pz[j]-zb)<=.010: l=np.exp(-dd[y,x,q]/10.);rs+=l*abs(1/pz[j]-s[0]-s[1]*(uv[j,0]-x-x0)/20.-s[2]*(uv[j,1]-y-y0)/20.)*pz[j]**2;lw+=l
            if s[0]>0 and abs(1/s[0]-zb)<.008 and rs/lw<.0015: out[y,x]=1/s[0]
@nb_.njit(parallel=True)
def bridge(D,C,out,far,gap,dc): # 手前の細い物の両側に見える、色のそろった奥の面を、裏へつなぐ
    H,W=D.shape;DX=(1,0,1,1);DY=(0,1,1,-1)
    for y in nb_.prange(far,H-far):
        for x in range(far,W-far):
            z=D[y,x]
            if z<=0: continue
            sw=0.;s=0.
            for a in range(4):
                p=-1;q=-1
                for r in range(2,far):
                    d=D[y+DY[a]*r,x+DX[a]*r]
                    if d>z+gap: p=r+2;break
                for r in range(2,far):
                    d=D[y-DY[a]*r,x-DX[a]*r]
                    if d>z+gap: q=r+2;break
                if p<0 or q<0 or p>=far or q>=far: continue
                z1=D[y+DY[a]*p,x+DX[a]*p];z2=D[y-DY[a]*q,x-DX[a]*q]
                if z1<z+gap or z2<z+gap or abs(z1-z2)>.004+.0004*(p+q): continue
                e=0.
                for c in range(3): e+=abs(C[y+DY[a]*p,x+DX[a]*p,c]-C[y-DY[a]*q,x-DX[a]*q,c])
                if e>dc: continue
                l=1./(p+q);sw+=l;s+=l*(q/z1+p/z2)/(p+q)
            if sw>0: out[y,x]=sw/s
@nb_.njit(parallel=True)
def verify(D2,D,C,R,t,K,use,i,ok,dc): # 推測した点を他の写真で確かめる：見通せたら不可。見えるはずなら色が合うこと
    H,W=D2.shape
    for y in nb_.prange(H):
        for x in range(W):
            z=D2[y,x]
            if z<=0: continue
            a=(x-K[2])/K[0]*z;b=(y-K[3])/K[1]*z;X=np.zeros(3)
            for k in range(3): X[k]=R[i,k,0]*a+R[i,k,1]*b+R[i,k,2]*z+t[i,k]
            thr=0;see=0
            for w in range(len(use)):
                j=use[w]
                if j==i: continue
                p=X-t[j];d=R[j,0,2]*p[0]+R[j,1,2]*p[1]+R[j,2,2]*p[2]
                if d<.05: continue
                u=int(K[0]*(R[j,0,0]*p[0]+R[j,1,0]*p[1]+R[j,2,0]*p[2])/d+K[2]+.5);v=int(K[1]*(R[j,0,1]*p[0]+R[j,1,1]*p[1]+R[j,2,1]*p[2])/d+K[3]+.5)
                if u<0 or v<0 or u>=W or v>=H or D[j,v,u]<=0: continue
                if D[j,v,u]>d+.005: thr+=1
                elif abs(D[j,v,u]-d)<.004: see+=1
            ok[y,x]=thr<=max(1,see//3)
def dens2(PTS,vw,bad):
    Dn=full(PTS,8,5.);Di=Dn.copy();D2=None
    if INF>=1:
        for i in tr_:
            uv,z=PTS[i];b=[int(q) for q in box(i)];g=np.stack(np.meshgrid(np.arange(b[0],b[1]),np.arange(b[2],b[3])),-1);c=np.s_[b[2]:b[3],b[0]:b[1]];mk=(cv2.dilate(vw[2][i].astype(np.uint8),np.ones((9,9)))>0)[c]&~bad[i][c]&(Dn[i][c]==0)
            if len(uv)<10: continue
            d,j=KT(uv).query(g,24,distance_upper_bound=30,workers=2);o=Di[i][c].copy();plfill(j.astype(np.int32),np.where(np.isfinite(d),d,0).astype(np.float32),z,CL[i][uv[:,1],uv[:,0]],CL[i][c],uv,o,b[0],b[2],mk,12);Di[i][c]=o
    if INF>=2:
        D2=np.zeros_like(Dn)
        for i in tr_:
            o=np.zeros((H,W),np.float32);bridge(Di[i],CL[i],o,18,.006,30.);k=np.zeros((H,W),bool);verify(o,Di,CL,R,t,k4,tr_.astype(np.int64),i,k,20.);D2[i]=np.where(k,o,0)
    return Dn,Di,D2
def fus2(Do,D2,al=.3,th=.4,ts=.0016):
    ts=max(ts,1.33*vx);Ft=np.ones(n,np.float32);Wt=np.zeros(n,np.float32);fuse(Do,R,t,k4,lo,n,vx,max(.003,2.5*vx),Ft,Wt);Ft[Wt<3]=1;A3=np.zeros(n,np.float32);Fr=A3.copy();shell(Do,R,t,k4,lo,n,vx,ts,.003,A3,Fr)
    if D2 is not None: A2=np.zeros(n,np.float32);shell(D2,R,t,k4,lo,n,vx,ts,9.,A2,Wt);A3+=np.where((A3<.3)&(Fr<1.5),1.5*A2*(A2>1.2),0)   # 他に手がかりの無い升だけ。2 枚分以上の推測がそろう時
    P_=gaussian_filter(A3/(A3+al*Fr+1.),.5);v,f,_,_=marching_cubes(np.minimum(Ft*.5,th-P_),0.);return lo+(v+.5)*vx,clean(v,f)
@nb_.njit(parallel=True,fastmath=True)
def srs(I,R,t,K,i,js,uv,D,Nn,nd,band,step,h,CW,sg,ZL,tol,CA,ntop,ck): # 重ね合わせで奥行きを探す
    n=len(uv);best=np.full(n,-1.);zb=np.zeros(n);mar=np.zeros(n);cost=0;m=int(round(band/step));n2=(2*h+1)**2;J=len(js)
    for p in nb_.prange(n):
        zs=np.empty(nd[p]*(2*m+1));s=np.full(len(zs),-1.);L=0;bs=-2.;bk=0;bi=0;u,v=uv[p];b0=np.zeros((J+1,n2));b1=np.zeros((J,n2),np.bool_);b2=np.zeros(n2);b3=np.zeros(J);b4=np.zeros((3,n2));b5=np.zeros(n2);b6=np.zeros(J)
        for k in range(nd[p]):
            for q in range(-m,m+1):
                z=D[p,k]+q*step;dup=False
                for e in range(L):
                    if abs(zs[e]-z)<.6*step: dup=True;break
                if dup: continue
                zs[L]=z;s[L]=stk(I,R,t,K,i,js,u,v,z,Nn[p,k,0],Nn[p,k,1],Nn[p,k,2],h,CW,sg,ZL,True,tol,CA,ntop,ck,b0,b1,b2,b3,b4,b5,b6)
                if s[L]>bs: bs=s[L];bk=k;bi=L
                L+=1
        cost+=L
        if L==0: continue
        z=zs[bi];sec=-1.
        for e in range(L):
            if abs(zs[e]-z)>4*step and s[e]>sec: sec=s[e]
        l_=stk(I,R,t,K,i,js,u,v,z-step,Nn[p,bk,0],Nn[p,bk,1],Nn[p,bk,2],h,CW,sg,ZL,True,tol,CA,ntop,ck,b0,b1,b2,b3,b4,b5,b6);r_=stk(I,R,t,K,i,js,u,v,z+step,Nn[p,bk,0],Nn[p,bk,1],Nn[p,bk,2],h,CW,sg,ZL,True,tol,CA,ntop,ck,b0,b1,b2,b3,b4,b5,b6);d=l_-2*bs+r_
        if d<-1e-9 and l_<=bs and r_<=bs: z+=.5*(l_-r_)/d*step
        best[p]=bs;zb[p]=z;mar[p]=bs-sec
    return best,zb,mar,cost
NBS={}
for i in range(N): d=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None];a=np.degrees(np.arccos(np.clip(d@d[i],-1,1)));l=np.linalg.norm(t-C0,axis=1);c=np.abs(a-10)+20*np.abs(np.log(l/l[i]));NBS[i]=np.array([j for j in np.argsort(c) if 3<a[j]<50 and not hold[j]][:14])
def agS(vw,ref,dz=0.):
    r=[]
    for i in np.nonzero(hold)[0]: q=CD[i];q=q[ref[i][q[:,1],q[:,0]]];D_,NN,nd=hints(i,q,vw[0],vw[1],False);r.append((stv(I,R,t,k4,i,NBS[i],q,D_+dz,NN,5,CL[i],60.,vw[0],True,.004,CL,10,.5)>.76).mean())
    return 100*np.mean(r)
TH1,TH2,MG=.76,.80,.05
def rnd3(V,F,vw,mem):
    ZR,NR,SF=vw;T0=time.time();P1={};tot=0;st=[];bad=np.zeros((N,H,W),bool);TOL=.004;f=lambda i,q,h,b,s,w=5:lsr(I,R,t,k4,i,NB8[i],q,*h,b,s,w,CL[i],60. if w>3 else 25.,ZR,True,.2,TOL,CL,0,CK)
    for i in tr_:
        if i not in mem: q=CD[i];q=q[near(i,SF)[q[:,1],q[:,0]]];q=q[(q[:,0]>8)&(q[:,0]<W-9)&(q[:,1]>8)&(q[:,1]<H-9)];mem[i]=dict(q=q,z=np.zeros(len(q)),ok=np.zeros(len(q),bool),sg=np.full((len(q),17),-1.))
        m=mem[i];q=m['q'];z0=ZR[i][q[:,1],q[:,0]];x=np.clip(q[:,0,None]+[o[0] for o in RG[:17]],0,W-1);y=np.clip(q[:,1,None]+[o[1] for o in RG[:17]],0,H-1);sg=ZR[i][y,x];todo=np.where(m['ok'],np.abs(z0-m['z'])>.001,(np.abs(sg-m['sg'])>.0015).mean(1)>.25);w0=np.nonzero(todo)[0];m['sg'][w0]=sg[w0]
        g_=lambda q,hh,b_,s_:srs(I,R,t,k4,i,NBS[i],q,*hh,b_,s_,5,CL[i],60.,ZR,TOL,CL,10,.5)
        s,z,ma_,co=g_(q[w0],hints(i,q[w0],ZR,NR,False),.0015,.00075);tot+=co;ok=s>TH1;w=np.nonzero(~ok)[0]
        s2,z2,ma2,co=g_(q[w0[w]],hints(i,q[w0[w]],ZR,NR,True),.004,STEP);tot+=co;g=(s2>TH2)&(ma2>MG);z[w]=z2;ok[w[g]]=True;tx2=np.full(len(w),9.)
        m['z'][w0]=z;m['ok'][w0]=ok;k=m['ok'];P1[i]=(q[k],m['z'][k]);st.append((len(w0),len(w),g.sum()));b=np.zeros((H,W),np.uint8);e=q[w0[w[~g]]];e=e[tx2[~g]>4];b[e[:,1],e[:,0]]=1;bad[i]=cv2.dilate(b,np.ones((5,5)))>0
    iv=np.concatenate([np.full(len(P1[i][0]),i) for i in tr_]);X_=np.concatenate([lift(i,*P1[i]) for i in tr_]);k=back(X_,iv)>=2;PTS={}
    for i in tr_: a=k[iv==i];uv,z=P1[i];PTS[i]=(uv[a],split(i,uv[a],z[a]))
    Tm=time.time()-T0;Dn,Di,D2=dens2(PTS,vw,bad);Do=Di.copy()
    for i in tr_: Do[i]=np.where((Di[i]==0)&~bad[i]&SF[i],ZR[i],Do[i])
    V,F=fus2(Do,D2);del Do;V,F=refit(V,F,Di,its=3,cut=1.5);st=np.mean(st,0);ex='調べた %d 合わず %d 見つけた %d、照合 %.0f 万/枚、探す %.0f＋面 %.0f s、点 %d'%(*st,tot/len(tr_)/1e4,Tm,time.time()-T0-Tm,k.sum())
    if TRU: Y=X_[k];Y=Y[Y[:,1]>fl+.005];ex+=' 正しい %.0f%%'%(100*(tt.query(Y)[0]<.002).mean())
    if TRU and INF:
        a=[];b=[]
        for i in tr_[::6]:
            m=(Di[i]>0)&(Dn[i]==0)&obj[i];a.append(np.c_[np.abs(Di[i]-Z[i])[m]]);
            if D2 is not None: y,x=np.nonzero(D2[i]>0);X=lift(i,np.c_[x,y],D2[i][y,x]);X=X[X[:,1]>fl+.005];b.append(tt.query(X)[0] if len(X) else np.zeros(0))
        a=np.concatenate(a);ex+='｜補間 3mm 以内 %.0f%%'%(100*(a<.003).mean())
        if D2 is not None: b=np.concatenate(b);ex+=' 裏の推測 %d 画素/枚 3mm 以内 %.0f%%'%(len(b)/len(tr_[::6]),100*(b<.003).mean())
    return V,F,PTS,ex
if __name__=='__main__':
    V_,F_=V0,F0;vw=views(V_,F_);ref=vw[2].copy()
    if TRU: ref|=obj;print('物陰（1〜5 枚にだけ写る）の面 %.0f%%'%(100*((vis>=1)&(vis<=5)).mean()))
    vt_=views(VT,TF) if TRU else None
    if TRU: print('正解の形：一致 %.0f%%'%agS(vt_,ref),flush=True);del vt_
    print('今：一致 %.0f%% %s'%(agS(vw,ref),tru(V_,F_) if TRU else ''),flush=True);mem={}
    for r in range(NR_):
        V_,F_,PTS,ex=rnd3(V_,F_,vw,mem);del vw;gc.collect();vw=views(V_,F_);print('回 %d：一致 %.0f%% %s\n     %s'%(r+1,agS(vw,ref),tru(V_,F_) if TRU else '',ex),flush=True);np.savez('/tmp/l4_%s_%d.npz'%(os.path.basename(O),INF),V=V_,F=F_)
