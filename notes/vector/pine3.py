from common import *;from raster import *;from prim import *;from relief import *;from sweep import *;from ov import show;from surf import volume;import time
sp=setup('pine');vw=sp.vw;D=pickle.load(open('/home/claude/vec/pine_P.pkl','rb'));X,N,fl=D['X'],D['N'],D['fl'];Q=pickle.load(open('/home/claude/vec/pine2.pkl','rb'));pot,pp,cls,S,ytop,ctr,R0,ri=(Q[k] for k in('pot','p','cls','S','ytop','ctr','R0','ri'))
def test(k,P,n=0): d,j=sp.tt.query(sp.f(P.reshape(-1,3)));d*=1e3;t=sp.TC[j];print(k,'中央 %.2f 9割 %.2f mm 係数 %d'%(np.median(d),np.percentile(d,90),n),{sp.cl[i]:round(float((t==i).mean()),2) for i in np.unique(t) if (t==i).mean()>.05},flush=True)
def polr(A): d=A[:,[0,2]]-pp[:2];th=np.arctan2(d[:,1],d[:,0]);m=np.arange(1,pot.M+1)[:,None];return np.linalg.norm(d,axis=1)/(1+pp[2:2+2*pot.M]@np.r_[np.cos(m*th),np.sin(m*th)])
rho=polr(X);W=pot.eval(pp);lo,hi=W[...,[0,2]].reshape(-1,2).min(0),W[...,[0,2]].reshape(-1,2).max(0)
# ---- 苔の地面：y=h(x,z)、境界は鉢の内側の縁の曲線
k=(cls==2)&(rho<ri)&(X[:,1]<ytop+.020)&(N[:,1]>.5);A=X[k];KX,KZ=9,7;B=np.einsum('ni,nj->nij',bs(KX,(A[:,0]-lo[0])/(hi[0]-lo[0])),bs(KZ,(A[:,2]-lo[1])/(hi[1]-lo[1]))).reshape(len(A),-1);d2=lambda n:np.diff(np.eye(n),2,axis=0);Rg=np.r_[np.kron(d2(KX),np.eye(KZ)),np.kron(np.eye(KX),d2(KZ))]*np.sqrt(len(A))*.05;w=np.ones(len(A))
for _ in range(8): h=np.linalg.lstsq(np.r_[B*w[:,None],Rg],np.r_[A[:,1]*w,np.zeros(len(Rg))],rcond=None)[0];e=A[:,1]-B@h;w=np.where(e>0,1/(1+(e/.0012)**2),1.)   # 幹の根元の盛り上がりは外れとみなす
soil=Height(lo,hi,h.reshape(KX,KZ),60,44);G=soil.eval(soil.p0);ins=polr(G.reshape(-1,3)).reshape(G.shape[:2])<ri*.985;test('苔の地面',G[ins],KX*KZ)
hs=lambda P:np.einsum('ni,ij,nj->n',bs(KX,(P[:,0]-lo[0])/(hi[0]-lo[0])),h.reshape(KX,KZ),bs(KZ,(P[:,2]-lo[1])/(hi[1]-lo[1])))
# ---- 幹：樹皮と幹の苔から、いちばん大きな掃引体。まっすぐ→曲がりの順に自由度を増やす
insd=(rho<R0*1.02)&(X[:,1]<ytop+.004);free=((cls==3)|(cls==2))&~(insd&(X[:,1]<hs(X)+.0035))&~((rho>ri*.97)&(X[:,1]<ytop+.003));print('幹・枝の候補の標本',free.sum())
res,fr=find(X,N,free,scales=(.006,.010,.015),n=700,rmax=.03,maxn=1,log=1);r=res[0];C,R=r['C'],r['R']
if C[0][1]>C[-1][1]: C,R=C[::-1],R[::-1]
S5=halo(S,3,(1,2,4));material_s(vw,S5,[3],unknown=[1,2,5]);out=[]
# 地面の中へ寝た部分を切る
from scipy.interpolate import PchipInterpolator as PC;from scipy.spatial import cKDTree as KT
k0=np.nonzero(C[:,1]>hs(C)+.002)[0][0];C,R=C[k0:],R[k0:]
# 太さが急にふくらむ断面（枝や葉を巻き込んだ所）は信用せず、前後の確かな所をなめらかにつなぐ
cm=np.minimum.accumulate(R);good=R<1.10*cm;st_=np.r_[0,np.cumsum(np.linalg.norm(np.diff(C,axis=0),axis=1))];print('確かな断面 %d/%d 長さ %.0f mm'%(good.sum(),len(R),st_[good][-1]*1e3))
sa=np.linspace(0,st_[good][-1],120);Cg,Rg_=C[good],R[good];C=PC(st_[good],Cg)(sa);R=PC(st_[good],np.minimum(Rg_,cm[good]))(sa)
ds,js=KT(C).query(X);ax=((X-C[js])*np.gradient(C,axis=0)[js]).sum(1);use_=free&(ds<1.3*R[js]+.001)&(js>0)&(js<119);XT,NT=X[use_],N[use_];print('幹の標本',len(XT));out=[]
gap=lambda o,p:np.median(KT(o.eval(p).reshape(-1,3)).query(XT)[0])
def taper(o,p): # 先へ行くほど細くなる（太くなるときだけ罰）
    H,g=np.zeros((len(p),)*2),np.zeros(len(p));i0=3*o.K
    for i in range(o.KR-1):
        v=p[i0+i+1]-p[i0+i];a=np.zeros(len(p));a[[i0+i,i0+i+1]]=-1,1
        if v>0: H+=2e-4*np.outer(a,a);g-=2e-4*a*v
    return H,g
scn=np.concatenate([W.reshape(-1,3),G[ins],X[cls==1]])
for K in(5,8,11):
    o=Sweep(C,R,K=K,KR=6,M=2,KS=4,nu=90,nv=40);D_=depth_term(o,XT,NT,3.,rmax=.005)
    def ex(p): return tuple(a*.05+b+c for a,b,c in zip(o.prior(p),D_(p),taper(o,p)))
    p=o.p0 # まず深度だけで
    for _ in range(8): H,g=ex(p);p=p+np.linalg.solve(H+np.diag(np.diag(H)*1e-2+1e-10),g)
    g0=gap(o,p);test(' 軸の点 %d 深度だけ：標本との差 %.2f'%(K,g0*1e3),o.eval(p),len(p))
    q,h_=fit(vw,o,p,range(0,60,2),scene=scn,it=6,step=.002,tex=True,volume=volume,extra=ex,rng=(8,7,6),hs=.002,sp_px=.0008)
    g1=gap(o,q);test('          写真で調整：標本との差 %.2f 縁のずれ %.2f'%(g1*1e3,h_[-1][0]*1e3),o.eval(q),len(q));out.append((g0,o,p) if g1>g0 else (g1,o,q))   # 写真で調整して標本から離れたら、深度だけの式に戻す
b=out[0]
for q in out[1:]:
    if q[0]<b[0]*.95: b=q
o,p=b[1:];print('採用：軸の点',o.K,'太さ mm',(2e3*np.exp(p[3*o.K:3*o.K+o.KR])).round(1));show(vw,o,p,(4,20,32,50),np.concatenate([W.reshape(-1,3),G[ins],X[cls==1]]),'/home/claude/vec/ov.png',step=.002,rng=12);pickle.dump(dict(o=o,p=p,soil=soil,h=h,lo=lo,hi=hi,free=free,C=C,R=R,fr=fr),open('/home/claude/vec/pine3.pkl','wb'))
