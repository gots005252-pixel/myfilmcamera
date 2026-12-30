# 面 → 写真どうしの一致を見る → 合わない画素だけ、面のまわりの奥行きを探し直す → 面を作り直す、のくり返し（生け花の合成）
# 確かめ用の写真（3 から 8 枚おき）は、点拾いにも面づくりにも使わない
import sys,os,time;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,numba as nb_,cv2,backtest
@nb_.njit(fastmath=True)
def rast(p,F,fx,fy,cx,cy,W,H):
    Z=np.full((H,W),np.inf,np.float32);ID=np.full((H,W),-1,np.int32)
    for f in range(len(F)):
        a,b,c=p[F[f,0]],p[F[f,1]],p[F[f,2]]
        if a[2]<.02 or b[2]<.02 or c[2]<.02: continue
        ax=fx*a[0]/a[2]+cx;ay=fy*a[1]/a[2]+cy;bx=fx*b[0]/b[2]+cx;by=fy*b[1]/b[2]+cy;qx=fx*c[0]/c[2]+cx;qy=fy*c[1]/c[2]+cy
        d=(by-qy)*(ax-qx)+(qx-bx)*(ay-qy)
        if abs(d)<1e-9: continue
        for y in range(max(int(np.ceil(min(ay,by,qy))),0),min(int(max(ay,by,qy)),H-1)+1):
            for x in range(max(int(np.ceil(min(ax,bx,qx))),0),min(int(max(ax,bx,qx)),W-1)+1):
                u=((by-qy)*(x-qx)+(qx-bx)*(y-qy))/d;v=((qy-ay)*(x-qx)+(ax-qx)*(y-qy))/d;w=1-u-v
                if u<-1e-6 or v<-1e-6 or w<-1e-6: continue
                z=1/(u/a[2]+v/b[2]+w/c[2])
                if z<Z[y,x]: Z[y,x]=z;ID[y,x]=f
    return Z,ID
old=backtest.render
def fast(V,F,uv,col,tex,R,t,k,W,H):
    if uv is not None: return old(V,F,uv,col,tex,R,t,k,W,H)
    z,_=rast((np.asarray(V,float)-t)@R,np.asarray(F,np.int64),*k[:4],W,H);return None,np.isfinite(z),z
backtest.render=fast
g2=open('guide2.py').read();g3=open('guide3.py').read();HOLD="(np.arange(N)%8==3)"
S2=g2.split("if __name__=='__main__':")[0].replace("if 4<a[j]<25]","if 4<a[j]<25 and not "+HOLD+"[j]]")
S3=g3.split("# すき間の空き")[0].replace("exec(open('guide2.py').read().split(\"if __name__=='__main__':\")[0])","exec(S2)").replace("for i in range(N): a,_=one","for i in np.nonzero(~"+HOLD+")[0]: a,_=one")
s5=open('guide5.py').read();S5="exec(S3)\n"+s5[s5.index("from skimage"):s5.index("if __name__")]
s6=open('guide6.py').read();S6="exec(S5)\n"+s6[s6.index("import scipy.sparse"):s6.rindex("if __name__")]
exec(S6)
from scipy.ndimage import gaussian_filter
from backtest import load_glb
hold=np.arange(N)%8==3;tr_=np.nonzero(~hold)[0];k4=np.array(K[:4])
@nb_.njit(fastmath=True)
def sc1(I,R,t,K,i,js,u,v,z,nx,ny,nz,h,CW,sg,out): # (u,v)・奥行き z・向き n の板とみた似方
    n=2*h+1;fx,fy,cx,cy=K;a=np.empty(n*n,np.float32);w_=np.empty(n*n,np.float32);zz_=np.empty(n*n,np.float32);m=0.;ws=0.
    x0=(u-cx)/fx;y0=(v-cy)/fy;num=(nx*x0+ny*y0+nz)*z
    for r in range(n):
        for c in range(n):
            x=u+c-h;y=v+r-h;q=I[i,y,x];a[r*n+c]=q;e=0.
            for b in range(3): e+=abs(CW[y,x,b]-CW[v,u,b])
            w=np.exp(-e/sg);w_[r*n+c]=w;m+=q*w;ws+=w;zz_[r*n+c]=num/(nx*(x-cx)/fx+ny*(y-cy)/fy+nz)
    m/=ws;s=0.
    for q in range(n*n): a[q]-=m;s+=w_[q]*a[q]*a[q]
    sa=np.sqrt(s)+1e-3
    for w in range(len(js)):
        j=js[w];sb=0.;mb=0.;sab=0.;ok=True;M=R[j].T@R[i];T=R[j].T@(t[i]-t[j])
        for q in range(n*n):
            zq=zz_[q];X=(u+q%n-h-cx)/fx*zq;Y=(v+q//n-h-cy)/fy*zq;d=M[2,0]*X+M[2,1]*Y+M[2,2]*zq+T[2]
            if d<.03: ok=False;break
            xx=fx*(M[0,0]*X+M[0,1]*Y+M[0,2]*zq+T[0])/d+cx;yy=fy*(M[1,0]*X+M[1,1]*Y+M[1,2]*zq+T[1])/d+cy
            if not(xx>=0 and yy>=0 and xx<I.shape[2]-1.01 and yy<I.shape[1]-1.01): ok=False;break
            a0=int(xx);b0=int(yy);p=xx-a0;o=yy-b0;g=(I[j,b0,a0]*(1-p)+I[j,b0,a0+1]*p)*(1-o)+(I[j,b0+1,a0]*(1-p)+I[j,b0+1,a0+1]*p)*o;l=w_[q];mb+=l*g;sb+=l*g*g;sab+=l*g*a[q]
        out[w]=-1. if not ok else sab/(sa*(np.sqrt(max(sb-mb*mb/ws,0.))+1e-3))
    return sa/np.sqrt(ws)
@nb_.njit(parallel=True,fastmath=True)
def srch(I,R,t,K,i,js,uv,D,Nn,nd,band,step,h,CW,sg): # 手がかりの奥行き D[p,:nd] と向きの まわり ±band
    n=len(uv);best=np.zeros(n);zb=np.zeros(n);nb=np.zeros((n,3));sup=np.zeros(n,np.int64);mar=np.zeros(n);tx=np.zeros(n);cost=np.zeros(n,np.int64);m=int(round(band/step))
    for p in nb_.prange(n):
        o=np.empty(len(js));zs=np.empty(nd[p]*(2*m+1));s=np.full(len(zs),-1.);L=0;bi=-1;bs=-2.;bk=0;u,v=uv[p]
        for k in range(nd[p]):
            for q in range(-m,m+1):
                z=D[p,k]+q*step;dup=False
                for e in range(L):
                    if abs(zs[e]-z)<.6*step: dup=True;break
                if dup: continue
                tx[p]=sc1(I,R,t,K,i,js,u,v,z,Nn[p,k,0],Nn[p,k,1],Nn[p,k,2],h,CW,sg,o);b=np.sort(o)[::-1];zs[L]=z;s[L]=(b[0]+b[1]+b[2])/3
                if s[L]>bs: bs=s[L];bi=L;bk=k
                L+=1
        cost[p]=L
        if L==0: continue
        z=zs[bi];sec=-1.;l_=-9.;r_=-9.
        for e in range(L):
            if abs(zs[e]-z)>4*step and s[e]>sec: sec=s[e]
        a,b_,c_=Nn[p,bk];sc1(I,R,t,K,i,js,u,v,z-step,a,b_,c_,h,CW,sg,o);q=np.sort(o)[::-1];l_=(q[0]+q[1]+q[2])/3;sc1(I,R,t,K,i,js,u,v,z+step,a,b_,c_,h,CW,sg,o);q=np.sort(o)[::-1];r_=(q[0]+q[1]+q[2])/3;d=l_-2*bs+r_
        if d<-1e-9 and l_<=bs and r_<=bs: z+=.5*(l_-r_)/d*step
        sc1(I,R,t,K,i,js,u,v,z,a,b_,c_,h,CW,sg,o);sup[p]=(o>.6).sum();best[p]=bs;zb[p]=z;mar[p]=bs-sec;nb[p]=Nn[p,bk]
    return best,zb,sup,mar,tx,cost,nb
def views(V,F): # 面を各写真へ：奥行き・向き（カメラ座標、手前向き）。面の無い所は机
    ZR=np.zeros((N,H,W),np.float32);NR=np.zeros((N,H,W,3),np.float16);SF=np.zeros((N,H,W),bool);F=F.astype(np.int64)
    # 向きは頂点で平均してならす
    fn=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]);vn=np.zeros_like(V);[np.add.at(vn,F[:,k],fn) for k in range(3)];vn/=np.linalg.norm(vn,axis=1)[:,None]+1e-12;fn=vn[F].mean(1);fn/=np.linalg.norm(fn,axis=1)[:,None]+1e-12
    ray=np.stack([(u0-K[2])/K[0],(v0-K[3])/K[1],np.ones((H,W))],-1);ray/=np.linalg.norm(ray,axis=-1)[...,None]
    for i in range(N):
        z,d=rast((V-t[i])@R[i],F,*K[:4],W,H);m=np.isfinite(z);tb=table(i);up=np.array([0,1.,0])@R[i];n_=np.where(m[...,None],(fn@R[i])[np.maximum(d,0)],up);c=(n_*ray).sum(-1);n_=np.where((c>0)[...,None],-n_,n_);c=-np.abs(c)
        k=np.clip((-.35-c)/.65,-9,0);n_=np.where((c>-.35)[...,None],n_+(c+.35)[...,None]*-ray*1.2,n_)   # 寝すぎた板は起こす
        ZR[i]=np.where(m,z,tb);NR[i]=n_/np.linalg.norm(n_,axis=-1)[...,None];SF[i]=m
    return ZR,NR,SF
RG=[(0,0)]+[(int(round(r*np.cos(a))),int(round(r*np.sin(a)))) for r in(5,12,24,40) for a in np.arange(8)*np.pi/4]
def hints(i,q,ZR,NR,wide): # 画素のまわりの面の奥行き（違う層だけ）
    of=RG if wide else RG[:1];x=np.clip(q[:,0,None]+[o[0] for o in of],0,W-1);y=np.clip(q[:,1,None]+[o[1] for o in of],0,H-1);z=ZR[i][y,x];nn=NR[i][y,x]
    if wide: tb=table(i)[q[:,1],q[:,0]];z=np.c_[z,tb];nn=np.concatenate([nn,np.broadcast_to(np.array([0,1.,0])@R[i],(len(q),1,3))*np.where((np.array([0,1.,0])@R[i])[2]>0,-1,1)],1)
    D=np.zeros_like(z);NN=np.zeros_like(nn);nd=np.zeros(len(q),np.int64)
    for k in range(z.shape[1]):
        new=(z[:,k]>.05)&~((np.abs(D-z[:,k,None])<.003)&(np.arange(z.shape[1])<nd[:,None])).any(1)&(nd<10);w=np.nonzero(new)[0];D[w,nd[w]]=z[w,k];NN[w,nd[w]]=nn[w,k];nd[w]+=1
    return D.astype(np.float64),NN.astype(np.float64),nd
CD={i:cand(i,'eig').astype(np.int64) for i in range(N)};NB={i:nbr(i) for i in range(N)}
def agree(ZR,NR,SF): # 確かめ用の写真で：面の奥行きのままで写真どうしが合う割合
    a=[]
    for i in np.nonzero(hold)[0]:
        q=CD[i];q=q[SF[i][q[:,1],q[:,0]]|obj[i][q[:,1],q[:,0]]];D,NN,nd=hints(i,q,ZR,NR,False);s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,NB[i],q,D,NN,nd,0.,STEP,3,CL[i],25.);k=tx>1;a.append((s[k]>.75).mean())
    return 100*np.mean(a)
def score(n,V,F,ex=''):
    M=samp(V,F,300000);rep(n,M[M[:,1]>fl+.006]);ZR,NR,SF=views(V,F);print('     すき間を覆う %.0f%%・物の抜け %.0f%%・確かめ用の写真で一致 %.0f%% %s'%(*gaps(V,F),agree(ZR,NR,SF),ex),flush=True);return ZR,NR,SF
def build(PTS,ZR,SF,bad,al=.3,th=.4,ts=.0016,fillold=True):
    Dm=np.zeros((N,H,W),np.float32)
    for i in tr_:
        uv,z=PTS[i];b=[int(q) for q in box(i)];g=np.stack(np.meshgrid(np.arange(b[0],b[1]),np.arange(b[2],b[3])),-1);d,j=KT(uv).query(g,16,distance_upper_bound=14,workers=2);o=np.zeros(g.shape[:2],np.float32);fill(j,np.where(np.isfinite(d),d,0),z,CL[i][uv[:,1],uv[:,0]],CL[i][b[2]:b[3],b[0]:b[1]],o,12.)
        if fillold: c=np.s_[b[2]:b[3],b[0]:b[1]];o=np.where((o==0)&~bad[i][c],ZR[i][c],o)   # 点の無い所は今の面
        Dm[i,b[2]:b[3],b[0]:b[1]]=o
    Ft=np.ones(n,np.float32);Wt=np.zeros(n,np.float32);fuse(Dm,R,t,k4,lo,n,vx,.003,Ft,Wt);Ft[Wt<3]=1;A3=np.zeros(n,np.float32);Fr=A3.copy();shell(Dm,R,t,k4,lo,n,vx,ts,.003,A3,Fr)
    P_=gaussian_filter(A3/(A3+al*Fr+1.),.5);v,f,_,_=marching_cubes(np.minimum(Ft*.5,th-P_),0.);return lo+(v+.5)*vx,clean(v,f),Dm
def back(X_,iv): # 2 枚以上
    j=KT(X_).query_ball_point(X_,.0015,workers=2);return np.array([len(np.unique(iv[q])) for q in j])
def split(i,uv,z): # 縁の点を色で奥へ
    c=CL[i][uv[:,1],uv[:,0]];d,j=KT(uv).query(uv,60,distance_upper_bound=40);j=np.where(np.isfinite(d),j,len(uv));zz=np.r_[z,np.nan];cc=np.r_[c,np.full((1,3),np.nan)];dz=zz[j]-z[:,None];bk=dz>.008;fr=np.abs(dz)<.006;new=z.copy()
    for p in np.nonzero(bk.sum(1)>=3)[0]:
        jb=j[p][bk[p]][:7];cb=np.median(cc[jb],0);df=np.abs(cc[j[p][fr[p]]]-cb).sum(1);far=np.median(df[df>=np.median(df)]) if len(df) else 0
        if far>=8 and np.abs(c[p]-cb).sum()<.45*far: new[p]=np.median(z[jb])
    return new
def lift(i,uv,z): return np.c_[(uv[:,0]-K[2])/K[0]*z,(uv[:,1]-K[3])/K[1]*z,z]@R[i].T+t[i]
def rnd(V,F,r,vw,bands=(.004,.0015),wide=True,skip=True):
    ZR,NR,SF=vw;P1={};tot=0;st=[];bad=np.zeros((N,H,W),bool);T0=time.time()
    for i in tr_:
        q=CD[i];js=NB[i];D,NN,nd=hints(i,q,ZR,NR,False);s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,js,q,D,NN,nd,bands[1],STEP/2,3,CL[i],25.);tot+=co.sum();ok=(s>.8)&(su>=3)&(tx>1);miss=~ok&(tx>1);w=np.nonzero(miss)[0]   # 1) 今の面のすぐ近くで合うか
        D,NN,nd=hints(i,q[w],ZR,NR,True);s2,z2,su2,ma2,tx2,co,_=srch(I,R,t,k4,i,js,q[w],D,NN,nd,bands[0],STEP,3,CL[i],25.);tot+=co.sum();g=(s2>.75)&(su2>=3)&(ma2>.05)   # 2) 合わない所だけ、まわりの面の奥行きから
        z=z.copy();z[w]=z2;ok[w[g]]=True;P1[i]=(q[ok],z[ok]);st.append((len(q),miss.sum(),g.sum()));b=np.zeros((H,W),np.uint8);e=q[w[~g]];b[e[:,1],e[:,0]]=1;bad[i]=cv2.dilate(b,np.ones((5,5)))>0
    iv=np.concatenate([np.full(len(P1[i][0]),i) for i in tr_]);X_=np.concatenate([lift(i,*P1[i]) for i in tr_]);k=back(X_,iv)>=2
    PTS={}
    for i in tr_: a=k[iv==i];uv,z=P1[i];PTS[i]=(uv[a],split(i,uv[a],z[a]))
    Tm=time.time()-T0;V,F,Dm=build(PTS,ZR,SF,bad);st=np.mean(st,0);return V,F,PTS,'｜1 枚：点 %d 合わず %d うち見つけた %d、照合 %.1f 万回、探す %.0f s＋面 %.0f s（全写真）'%(*st,tot/len(tr_)/1e4,Tm,time.time()-T0-Tm)
if __name__=='__main__':
    g=load_glb(O+'/model.glb');V,F=g[0].astype(float),g[1].astype(np.int64);vw=score('アプリの今の形',V,F)
    # 前回の方式（1 回）
    PTS={i:(PT[i][0],PT[i][1]) for i in tr_};V1,F1,_=build(PTS,*vw[::2],np.zeros((N,H,W),bool),fillold=False);score('前回の方式（点だけ）',V1,F1)
    V1,F1,_=build(PTS,*vw[::2],np.zeros((N,H,W),bool));vw=score('　＋点の無い所は今の面',V1,F1);V,F=V1,F1
    for r in range(int(sys.argv[1]) if len(sys.argv)>1 else 5):
        V,F,PTS,ex=rnd(V,F,r,vw);vw=score('くり返し %d'%(r+1),V,F,ex);np.savez('/tmp/loop_%d.npz'%(r+1),V=V,F=F)
