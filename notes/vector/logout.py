from common import *;s=open('/home/claude/vec/logreg.py').read();exec(s[:s.index("im=np.repeat")]);from vout import *;from scipy.spatial import cKDTree as KT;from scipy.interpolate import RectBivariateSpline as RB
sp=setup('log');vw=sp.vw
W_=[r for r in W_ if r['area']*du*dv>800];print('ウロとして採用',len(W_))
# 切り口：両端の行（平面）
def med(m): # 部品の色：写った写真の画素の中央値
    C=[]
    Pf,Nf=P.reshape(-1,3),N.reshape(-1,3)
    for k in range(0,60,4):
        u,v,z=vw.proj(Pf,k);D=vw.t[k]-Pf;q=m.ravel()&((D*Nf).sum(1)/np.linalg.norm(D,axis=1)>.5)&(u>4)&(v>4)&(u<vw.W-5)&(v<vw.H-5);C.append(vw.lab[k][v[q].astype(int),u[q].astype(int)])
    c=np.median(np.concatenate(C),0).astype(np.uint8);return cv2.cvtColor(c[None,None],cv2.COLOR_LAB2RGB)[0,0]/255.
wood=np.zeros((U,V),bool);wood[5:-5]=True;cm,cb=med(moss>.6),med((moss<.2)&(L[...,1]>.6));print('色 苔',cm.round(2),'樹皮',cb.round(2))
S3=pickle.load(open('/home/claude/vec/log_S.pkl','rb'));cc=np.median(np.concatenate([vw.lab[k][::2,::2][:S3[k].shape[0],:S3[k].shape[1]][S3[k]==3] for k in range(0,60,4)]),0).astype(np.uint8);cc=cv2.cvtColor(cc[None,None],cv2.COLOR_LAB2RGB)[0,0]/255.
# 細かい格子で評価 → 囲みの曲線で切り分け
uu,vv=np.linspace(0,U-1,2*U-1),np.linspace(0,V-1,2*V-1);G=np.stack([RB(range(U),range(V),P[...,i])(uu,vv) for i in range(3)],2);NG=nz(np.stack([RB(range(U),range(V),R.nrm(R.pos())[:,(np.arange(V)+low)%V,i])(uu,vv) for i in range(3)],2));a,b=np.meshgrid(uu,vv,indexing='ij');A=np.concatenate([G,NG,a[...,None],b[...,None]],2).reshape(-1,8);nu,nv=G.shape[:2]
i=np.arange((nu-1)*nv).reshape(nu-1,nv)[:,:-1].ravel();F=np.r_[np.c_[i,i+1,i+nv+1],np.c_[i,i+nv+1,i+nv]]
m0=np.nonzero((np.arange(V)==V-1))[0]
F=np.r_[F] if (np.cross(A[F[9000,1],:3]-A[F[9000,0],:3],A[F[9000,2],:3]-A[F[9000,0],:3])@A[F[9000,0],3:6])>0 else F[:,::-1]
# 継ぎ目（底）をふさぐ帯
j=np.arange(nu-1)*nv;st=np.r_[np.c_[j+nv-1,j,j+nv],np.c_[j+nv-1,j+nv,j+2*nv-1]];st=st if (np.cross(A[st[99,1],:3]-A[st[99,0],:3],A[st[99,2],:3]-A[st[99,0],:3])@A[st[99,0],3:6])>0 else st[:,::-1]
def sd(q,uv): return np.array([cv2.pointPolygonTest(uv.astype(np.float32).reshape(-1,1,2),(float(x),float(y)),True) for x,y in q],float)
parts=[];body=F
def take(name,r,col):
    global A,body
    f=sd(A[:,6:8],r['uv']);f[np.abs(f)<1e-4]=1e-4;A,pos,neg=cut(A,body,f);body=neg
    if len(pos): v,t_=clean(A,pos);parts.append((name,v[:,:3],t_,nz(v[:,3:6]),col))
for i,r in enumerate(sorted(W_,key=lambda r:-r['area'])): take('ウロ%d'%(i+1),r,cb*.45)
for i,r in enumerate(sorted(M_,key=lambda r:-r['area'])): take('苔%d'%(i+1),r,cm)
v,t_=clean(A,np.r_[body,st]);parts.insert(0,('樹皮',v[:,:3],t_,nz(v[:,3:6]),cb))
ax=nz(o.axis(p)[-1]-o.axis(p)[0])
for n,R_,s in(('切り口1',G[0],-1),('切り口2',G[-1],1)): v,t_=fan(R_,s*ax);parts.append((n,v,t_,np.tile(s*ax,(len(v),1)),cc))
glb('/home/claude/vec/log_vec.glb',parts);print([(n,len(f)) for n,_,f,_,_ in parts])
ALL=np.concatenate([v for _,v,_,_,_ in parts]);print('底の平面より上だけ採点')
for n,v,_,_,_ in parts:
    v=v[v[:,1]>fl+.012]
    if len(v)>50: d=sp.tt.query(sp.f(v))[0]*1e3;print('  %s 中央 %.2f 9割 %.2f mm'%(n,np.median(d),np.percentile(d,90)))
# STEP：起伏つきの樹皮の面＋切り口 → 立体。苔・ウロは同じ面を曲線で切り取った面
X=np.concatenate([P[::2],P[-1:]] if (U-1)%2 else [P[::2]]);iu=np.r_[np.arange(0,U,2),U-1] if (U-1)%2 else np.arange(0,U,2);B_=bsurf(X[:,::2],True);u0,u1,v0,v1=B_.Bounds()
print('STEP の面 制御点',B_.NbUPoles(),'×',B_.NbVPoles())
Pf=np.concatenate([P,P[:,:1]],1)
def par(uv): # 格子の座標 → 面の媒介変数（一番近い点）
    from OCP.GeomAPI import GeomAPI_ProjectPointOnSurf;from OCP.gp import gp_Pnt;q=np.stack([RB(range(U),range(V),P[...,i]).ev(uv[:,0].clip(0,U-1),uv[:,1].clip(0,V-1)) for i in range(3)],1)*1e3;o_=[]
    for x in q: g=GeomAPI_ProjectPointOnSurf(gp_Pnt(*x.tolist()),B_);o_.append(g.LowerDistanceParameters())
    return np.array(o_)
sh=[('丸太の本体',solid([face(B_),disc(P[0]),disc(P[-1])]),cb)]
for k,(nm,rs,col) in enumerate((('ウロ',W_,cb*.45),('苔',M_,cm))):
    for i,r in enumerate(sorted(rs,key=lambda r:-r['area'])): sh.append(('%s%d'%(nm,i+1),patch(B_,par(r['uv'][:-1:5].clip([1,1],[U-2,V-2]))),col))
step('/home/claude/vec/log_vec.step',sh);print(type(sh[0][1]).__name__)
pickle.dump(dict(parts=parts,nc=len(p)+len(R.c),nb=len(p),reg=sum(2*r['n'] for r in M_+W_)),open('/home/claude/vec/logout.pkl','wb'));print('係数 土台',len(p),'起伏',len(R.c),'囲み',sum(2*r['n'] for r in M_+W_))
