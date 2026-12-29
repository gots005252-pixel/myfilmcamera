from common import *;from prim import *;from pads import *;from vout import *;from scipy.spatial import cKDTree as KT;from scipy.interpolate import PchipInterpolator as PC
sp=setup('pine');vw=sp.vw;D=pickle.load(open('/home/claude/vec/pine_P.pkl','rb'));X,N=D['X'],D['N'];Q=pickle.load(open('/home/claude/vec/pine2.pkl','rb'));pot,pp,cls,ytop,ri,R0=(Q[k] for k in('pot','p','cls','ytop','ri','R0'));T=pickle.load(open('/home/claude/vec/pine3.pkl','rb'));o,p,lo,hi=T['o'],T['p'],T['lo'],T['hi'];Z=pickle.load(open('/home/claude/vec/pine5.pkl','rb'));B,PD=Z['B'],Z['PD']
S=pickle.load(open('/home/claude/vec/pine_S.pkl','rb'));hs=lambda P:np.einsum('ni,ij,nj->n',bs(9,(P[:,0]-lo[0])/(hi[0]-lo[0])),T['h'].reshape(9,7),bs(7,(P[:,2]-lo[1])/(hi[1]-lo[1])))
def med(Pf,Nf,c_): # 色：その素材と塗り分けた画素の中央値
    C=[]
    for k in range(0,60,3):
        u,v,z=vw.proj(Pf,k);V=vw.t[k]-Pf;q=((V*Nf).sum(1)/np.linalg.norm(V,axis=1)>.4)&(u>4)&(v>4)&(u<vw.W-5)&(v<vw.H-5);ui,vi=u[q].astype(int),v[q].astype(int);m=S[k][vi//2,ui//2]==c_;C.append(vw.lab[k][vi[m],ui[m]])
    c=np.median(np.concatenate(C),0).astype(np.uint8);return cv2.cvtColor(c[None,None],cv2.COLOR_LAB2RGB)[0,0]/255.
col={k:med(X[cls==k],N[cls==k],k) for k in(1,2,3,4)};print({k:v.round(2).tolist() for k,v in col.items()})
def score(n,V): d,j=sp.tt.query(sp.f(V.reshape(-1,3)));d*=1e3;t=sp.TC[j];print('  %-12s 中央 %.2f 9割 %.2f mm'%(n,np.median(d),np.percentile(d,90)),{sp.cl[i]:round(float((t==i).mean()),2) for i in np.unique(t) if (t==i).mean()>.1})
G_,ST=[],[];co=0
def add(n,g,c_,step_=True,score_=True,caps=(0,0),nc=0):
    global co
    N_=g[1];P=g[0];nu,nv=P.shape[:2];i=np.arange(nu-1)[:,None]*nv+np.arange(nv);a=i.ravel();b=(np.arange(nu-1)[:,None]*nv+(np.arange(nv)+1)%nv).ravel();F=np.r_[np.c_[a,b,b+nv],np.c_[a,b+nv,a+nv]];V=P.reshape(-1,3);nn=N_.reshape(-1,3);w=np.linalg.norm(np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]),axis=1);F=F[w>1e-13];k=len(F)//2;f=F[k];F=F if np.cross(V[f[1]]-V[f[0]],V[f[2]]-V[f[0]])@nn[f[0]]>0 else F[:,::-1];G_.append((n,V,F,nn,c_));fs=[]
    for e,r in((0,0),(1,-1)):
        if caps[e]: c=P[r].mean(0);d=nz(c-P[1 if r==0 else -2].mean(0));v,t=fan(P[r],d);G_.append((n+'の端%d'%(e+1),v,t,np.tile(d,(len(v),1)),c_));fs.append(disc(P[r]))
    if step_: ST.append((n,solid([face(bsurf(P,True))]+fs),c_))
    if score_: score(n,P)
    co+=nc
# 鉢：外側の側面＋縁＋内側
W=pot.eval(pp);NW=pot.normals(W);add('鉢の側面',(W,NW),col[4],nc=len(pp));top=W[-1] if W[-1,:,1].mean()>W[0,:,1].mean() else W[0];bot=W[0] if top is not W[0] and W[-1,:,1].mean()>W[0,:,1].mean() else W[-1];c0=np.array([pp[0],0,pp[1]])
m=np.arange(1,pot.M+1)[:,None];gg=1+pp[2:2+2*pot.M]@np.r_[np.cos(m*pot.v),np.sin(m*pot.v)];ring=lambda r,y:np.stack([pp[0]+r*gg*np.cos(pot.v),np.broadcast_to(y,gg.shape),pp[1]+r*gg*np.sin(pot.v)],1)
inn=ring(ri,ytop);ys=hs(inn);f=np.linspace(0,1,8)[:,None,None];rim=top*(1-f)+inn*f;add('鉢の縁',(rim,np.tile([0,1.,0],rim.shape[:2]+(1,))),col[4],nc=1);wall=inn*(1-f)+ring(ri,np.minimum(ys,ytop)-.002)*f;add('鉢の内側',(wall,-NW[:1].repeat(8,0)*[1,0,1]),col[4],score_=False)
# 苔の地面：鉢の内側の曲線で切った高さの面（中心→縁の格子）
t=np.linspace(0.001,1,40);Gd=np.stack([ring(ri*q,0.) for q in t]);Gd[...,1]=hs(Gd.reshape(-1,3)).reshape(Gd.shape[:2]);du=np.gradient(Gd,axis=0);dv=np.roll(Gd,-1,1)-np.roll(Gd,1,1);n_=nz(np.cross(dv,du));n_*=np.sign(n_[...,1:2]);add('苔の地面',(Gd,n_),col[2],nc=63)
# 幹：先の続き（枝1として見つかった部分）までつなぐ
c,_,_,_,r=o.parts(p);rm=r.mean(1);q=B[0][1];Cb,Rb=q['C'],q['R']
if np.linalg.norm(Cb[0]-c[-1])>np.linalg.norm(Cb[-1]-c[-1]): Cb,Rb=Cb[::-1],Rb[::-1]
print('幹の先と枝1のすき間 %.0f mm'%(1e3*np.linalg.norm(Cb[0]-c[-1])))
Wt=o.eval(p);add('幹',(Wt,o.normals(Wt)),col[3],caps=(1,1),nc=len(p))
# 幹の苔：塗り分けを幹の展開図へ集め、閉じた曲線で囲む
from relief import Relief,label,regions;import cv2;o.setu(np.linspace(0,1,120),np.arange(72)/72*2*np.pi);Wf=o.eval(p);Rl=Relief(Wf,o.normals(Wf),20,16);L_,t_=label(vw,Rl,S,5,.002,scene_extra=X[(cls==1)|(cls==4)]);Mo=np.where(t_>.3,L_[...,2],0)*(Wf[...,1]>hs(Wf.reshape(-1,3)).reshape(120,72)+.004);low=int(Mo.sum(0).argmin());Mr=np.roll(Mo,-low,1);rg_=regions(np.clip(Mr,0,1),closed=False,minarea=25,smooth=1.,tol=.6);print('幹の苔 囲み',len(rg_),[round(r['area']) for r in rg_])
A8=np.concatenate([Wf,o.normals(Wf),np.repeat(np.arange(120.)[:,None,None],72,1),np.repeat(((np.arange(72)-low)%72)[None,:,None],120,0).astype(float)],2).reshape(-1,8);i_=np.arange(119)[:,None]*72+np.arange(72);a_=i_.ravel();b_=(np.arange(119)[:,None]*72+(np.arange(72)+1)%72).ravel();F_=np.r_[np.c_[a_,b_,b_+72],np.c_[a_,b_+72,a_+72]];sm=np.ptp(A8[F_,7],axis=1)<5;Sm=F_[~sm];F_=F_[sm]
g0=[g for g in G_ if g[0]=='幹'][0];V_,Bd=A8,F_
FS=bsurf(np.roll(Wf,-low,1)[::2,::2],True);from OCP.GeomAPI import GeomAPI_ProjectPointOnSurf;from OCP.gp import gp_Pnt;from scipy.interpolate import RectBivariateSpline as RB
for n_i,r in enumerate(sorted(rg_,key=lambda r:-r['area'])):
    f=np.array([cv2.pointPolygonTest(r['uv'].astype(np.float32).reshape(-1,1,2),(float(x),float(y)),True) for x,y in V_[:,6:8]]);f[np.abs(f)<1e-4]=1e-4;V_,ps,Bd=cut(V_,Bd,f);v,t=clean(V_,ps);n3=nz(v[:,3:6]);w=np.cross(v[t[0,1],:3]-v[t[0,0],:3],v[t[0,2],:3]-v[t[0,0],:3]);t=t if w@n3[t[0,0]]>0 else t[:,::-1];G_.append(('幹の苔%d'%(n_i+1),v[:,:3],t,n3,col[2]));score('幹の苔%d'%(n_i+1),v[:,:3]);co+=2*r['n']
    q=np.stack([RB(range(120),range(72),np.roll(Wf,-low,1)[...,k]).ev(r['uv'][:-1:5,0].clip(1,117),r['uv'][:-1:5,1].clip(1,70)) for k in range(3)],1)*1e3;ST.append(('幹の苔%d'%(n_i+1),patch(FS,np.array([GeomAPI_ProjectPointOnSurf(gp_Pnt(*x.tolist()),FS).LowerDistanceParameters() for x in q])),col[2]))

v,t=clean(V_,np.r_[Bd,Sm]);n3=nz(v[:,3:6]);w=np.cross(v[t[:,1],:3]-v[t[:,0],:3],v[t[:,2],:3]-v[t[:,0],:3]);t=t if (w*n3[t[:,0]]).sum()>0 else t[:,::-1];G_[[g[0] for g in G_].index('幹')]=('幹',v[:,:3],t,n3,col[3])
t0=nz(c[-1]-c[-6]);C2=np.r_[c[-1:],c[-1:]+t0*.006,Cb[2:]];s=np.r_[0,np.cumsum(np.linalg.norm(np.diff(C2,axis=0),axis=1))];u=np.linspace(0,s[-1],60);R2=np.interp(u,[0,s[-1]],[rm[-1],min(rm[-1],np.median(Rb))*.8]);tp_=Sweep(PC(s,C2)(u),R2,K=6,KR=2,M=0,KS=2,nu=30,nv=24);E=tp_.eval(tp_.p0);add('幹の先（一部推定）',(E,tp_.normals(E)),col[3],caps=(1,1),nc=20)
b=B[1][0];
AX=np.r_[c,tp_.axis(tp_.p0)];RA=np.r_[rm,np.exp(tp_.BR@tp_.p0[18:20])];ngot=B[1][1]['C']
for i,(k,A) in enumerate(PD): # 棚と、幹からの枝（葉に隠れて写らないので、つながりだけの推定）
    P=k.eval();add('松葉の棚%d'%(i+1),(P,k.normals(P)),col[1],nc=k.n)
    e=k.c.copy();e[1]-=k.a[1]*.3;h=np.linalg.norm(AX[:,[0,2]]-e[[0,2]],axis=1);cost=np.linalg.norm(AX-e,axis=1)+1.5*np.maximum(AX[:,1]-e[1]+.35*h*0,0)+.8*np.maximum(e[1]-AX[:,1]-.02,0);j=cost.argmin();a0=AX[j]
    if np.linalg.norm(e-a0)<1.6*RA[j]+.004: continue
    mid=(a0+e)/2;mid[1]=min(a0[1],e[1])+.35*abs(e[1]-a0[1]);dn=KT(ngot).query(mid[None])[0][0];lab='枝%d（推定）'%(i+1)
    if dn<.02 and KT(np.linspace(a0,e,30)).query(ngot)[0].max()<.012: mid=ngot.mean(0)*2-.5*(a0+e);lab='枝%d（一部は検出）'%(i+1)
    u=np.linspace(0,1,40)[:,None];C3=(1-u)**2*a0+2*u*(1-u)*mid+u*u*e;R3=np.linspace(min(.0045,RA[j]*.6),.0015,40);w=Sweep(C3,R3,K=4,KR=2,M=0,KS=2,nu=24,nv=14);E=w.eval(w.p0);add(lab,(E,w.normals(E)),col[3],caps=(1,1),nc=14)
# 葉先の表現（GLB だけ）：棚の標本から等間隔に選んだ位置に、上向き外向きの針の束。1本ずつは実物と対応しない
rg=np.random.default_rng(0);VV,FF=[],[];nt=0
for k,A in PD:
    P=k.eval().reshape(-1,3);Np=k.normals(k.eval()).reshape(-1,3);left=P[Np[:,1]>-.3];s=[left[0]];d=np.linalg.norm(left-s[0],axis=1)
    while d.max()>.0075: s.append(left[d.argmax()]);d=np.minimum(d,np.linalg.norm(left-s[-1],axis=1))
    for x in s:
        n=Np[KT(P).query(x)[1]];nt+=1
        for _ in range(18):
            v=nz(n*.7+np.array([0,.5,0])+rg.normal(0,.45,3));a=nz(np.cross(v,[.3,.2,.9]));b_=np.cross(v,a);q=x-n*.005;L=rg.uniform(.011,.015);i=3*4*0+len(VV)*4;VV.append(np.array([q+a*.0005,q-a*.00025+b_*.00043,q-a*.00025-b_*.00043,q+v*L]));FF.append(np.array([[0,1,3],[1,2,3],[2,0,3]])+i)
V=np.concatenate(VV);G_.append(('葉先の表現',V,np.concatenate(FF),None,np.minimum(col[1]*1.25,1)));print('葉の束（表現用）',nt)
glb('/home/claude/vec/pine_vec.glb',G_);step('/home/claude/vec/pine_vec.step',ST);print('係数の合計',co,'部品',len(ST));al=[g for g in G_ if '推定' not in g[0] and '葉先' not in g[0]];pickle.dump(dict(parts=G_,nc=co),open('/home/claude/vec/pineout.pkl','wb'))
