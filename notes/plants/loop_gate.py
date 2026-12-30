# 場所ごとの採否：新しい形で写真どうしの一致が良くなった所だけ入れ替える
CELL=.008
def fld(Dm,al=.3,th=.4,ts=.0016):
    Ft=np.ones(n,np.float32);Wt=np.zeros(n,np.float32);fuse(Dm,R,t,k4,lo,n,vx,max(.003,2.5*vx),Ft,Wt);Ft[Wt<3]=1;A3=np.zeros(n,np.float32);Fr=A3.copy();shell(Dm,R,t,k4,lo,n,vx,max(ts,1.33*vx),.003,A3,Fr);P_=gaussian_filter(A3/(A3+al*Fr+1.),.5);return np.minimum(Ft*.5,th-P_)
def rough(V,F,m): # 半径 3 mm の向きのばらつき（升ごと）
    nv_=vnor(V,orient(V,F.astype(np.int64)));g=KT(V);r=np.array([1-np.linalg.norm(nv_[a].mean(0)) for a in g.query_ball_point(V,.003,workers=2)]);c=np.clip(np.floor((V-lo)/CELL).astype(int),0,m-1);S_1=np.zeros(m);C1=np.zeros(m);np.add.at(S_1,tuple(c.T),r);np.add.at(C1,tuple(c.T),1);return gaussian_filter(S_1,.8)/np.maximum(gaussian_filter(C1,.8),1e-6)
def gate(vo,vn,mo,mw,dlt=.05,mn=8):
    m=np.ceil(n*vx/CELL).astype(int)+1;S0=np.zeros(m);C_=np.zeros(m)
    for i in tr_:
        q=CD[i];q=q[(vo[2][i]|vn[2][i])[q[:,1],q[:,0]]];r=[]
        for v in(vo,vn): D_,NN,nd=hints(i,q,v[0],v[1],False);s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,NB2[i],q,D_,NN,nd,0.,STEP,3,CL[i],25.);r.append(np.where(nd>0,s,0).clip(0))
        k=tx>1;d=(r[1]-r[0]).clip(-.5,.5)
        za,zb=vo[0][i][q[:,1],q[:,0]],vn[0][i][q[:,1],q[:,0]];same=np.abs(za-zb)<.004
        for a,(z,u) in enumerate(((za,k),(zb,k&~same))):
            X=lift(i,q[u],z[u]);c=np.floor((X-lo)/CELL).astype(int);g=((c>=0)&(c<m)).all(1);np.add.at(S0,tuple(c[g].T),d[u][g]);np.add.at(C_,tuple(c[g].T),1)
    s=gaussian_filter(S0,.8);c=gaussian_filter(C_,.8);a=np.where(c>mn/10,s/np.maximum(c,1e-6),-1);ro,rn=rough(*mo,m),rough(*mw,m);w=((a>dlt)|(a>-.01)&(rn<.8*ro)).astype(np.float32)
    w=gaussian_filter(w,.6);occ=C_>0;print('   入れ替える升 %.0f%%（写真で測れた升のうち）'%(100*(w>.5)[occ].mean()));return w
from scipy.ndimage import map_coordinates
def wat(w,X): return map_coordinates(w,((X-lo)/CELL-.5).T,order=1,mode='nearest')
def merge_(V0,F0,vo,PTS,vn,V9,F9,its=3,cut=1.5,rad=8,sc=5.):
    w=gate(vo,vn,(V0,F0),(V9,F9))
    if (w>.5).sum()<3: return V0,F0,w
    Dn=full(PTS,rad,sc);Do=Dn.copy();Dz=np.zeros_like(Dn)
    for i in tr_: Do[i]=np.where((Dn[i]==0)&vn[2][i],vn[0][i],Do[i]);Dz[i]=vo[0][i]
    fo,fn_=fld(Dz),fld(Do);W3=np.stack([wat(w,lo+(np.stack(np.meshgrid([k],np.arange(n[1]),np.arange(n[2]),indexing='ij'),-1).reshape(-1,3)+.5)*vx).reshape(n[1],n[2]) for k in range(n[0])]).astype(np.float32);W3=np.clip((W3-.3)/.4,0,1);f=W3*fn_+(1-W3)*fo;v,F,_,_=marching_cubes(f,0.);V=lo+(v+.5)*vx;F=orient(V,clean(v,F).astype(np.int64)).copy()
    for q in range(its):
        g,dg=topo(F,len(V));nv_=vnor(V,F);o=np.zeros(len(V));c=np.zeros(len(V),np.int64);h=c.copy();Z_=zr(V,F);wv=np.clip((wat(w,V)-.3)/.4,0,1)
        o1=np.zeros(len(V));vmed(V,nv_,Dz,Z_,R,t,k4,tr_.astype(np.int64),.005,.002,o1,c,h);vmed(V,nv_,Dn,Z_,R,t,k4,tr_.astype(np.int64),.005,.002,o,c,h);wt=(c>=3)*1.
        for _ in range(4): s=g@(o*wt);ws=g@wt;o=np.where(wt+ws>0,(o*wt+s)/np.maximum(wt+ws,1e-9),0);wt=np.minimum(1,wt+(ws>0)*.3)
        V=V+nv_*np.clip(wv*o+(1-wv)*o1,-.002,.002)[:,None]*.8   # 替えない所は元の面へ寄せる
        for a in(.5,-.52): V=V+.5*a*((g@V)/dg[:,None]-V)
        fs=(g@h+h)/(dg+1);cs=(g@c+c)/(dg+1);bad=(fs>cut*cs+1)&(wv>.5);F=F[~bad[F].all(1)];F=clean(V,F)
    return V,F,w
