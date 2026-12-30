# 任意の輪郭の板：輪郭の点の列をそのまま形として持ち、面の上のあらゆる位置・向きに置いて探す
s=open('run2.py').read();exec(s[:s.index("if __name__=='__main__':")])
z_=open('sheet.py').read();z_=z_[z_.index("@nb_.njit(fastmath=True)\ndef build"):z_.index("def starts(")];a_=z_.index("    nk=len(B)");b_=z_.index("@nb_.njit(fastmath=True)\ndef pose")
exec(z_[:a_]+"    q=mu[1:].copy().reshape(-1,2);q[:,1]*=np.exp(x[7]);return q,np.exp(mu[0]+x[6])*1e-3\n"+z_[b_:])
def resample(p,n=30): p=np.r_[p,p[:1]];d=np.r_[0,np.cumsum(np.linalg.norm(np.diff(p,axis=0),axis=1))];u=np.linspace(0,d[-1],n,endpoint=False);return np.c_[np.interp(u,d,p[:,0]),np.interp(u,d,p[:,1])]
@nb_.njit(parallel=True,fastmath=True)
def scan(P,Nn,mu,B,sv,GR,ZV,Rv,tv,K,tol,nr,scs): # 位置ごとに、向き・回転・大きさの総当たりで最良の 2 つ
    n=len(P);Rb=np.zeros((n,3,3));sb=np.full(n,-1.);xb=np.zeros(n)
    for p in nb_.prange(n):
        for a in range(Nn.shape[1]):
            m=Nn[p,a];h=np.array([0.,1.,0.]) if abs(m[1])<.8 else np.array([1.,0.,0.]);e=np.cross(m,h);e/=np.sqrt((e*e).sum());f=np.cross(m,e)
            for r in range(nr):
                w=2*np.pi*(r+(a%2)*.5)/nr;u=np.cos(w)*e+np.sin(w)*f;v=np.cross(m,u);Rm=np.empty((3,3));Rm[:,0]=u;Rm[:,1]=v;Rm[:,2]=m
                for sc in scs:
                    x=np.zeros(13);x[6]=sc;s,_=score(x,mu,B,sv,Rm,P[p],GR,ZV,Rv,tv,K,tol)
                    if s>sb[p]: sb[p]=s;Rb[p]=Rm;xb[p]=sc
    return Rb,sb,xb
def leafpos(st=.002,off=(0.,)): # 葉の色の面の点と向き
    g=np.linalg.norm(Cv-mc,axis=1)<9;Q=Pv[g];Q=Q[np.unique(np.round(Q/st).astype(int),axis=0,return_index=True)[1]];kt=KT(VS);rg=np.random.default_rng(0);No=np.zeros((len(Q),7,3))
    for a,p in enumerate(Q):
        j=kt.query_ball_point(p,.0035);v=VS[j[:400]];w=np.linalg.svd(v-v.mean(0),full_matrices=False)[2][2] if len(j)>5 else np.array([0,1.,0]);No[a,0]=w
        d=rg.normal(0,.55,(6,3))+w;d[3:]=rg.normal(0,1,(3,3));No[a,1:]=d/np.linalg.norm(d,axis=1)[:,None]
    return Q,No
def detect(mu,rounds=1,cname='葉',adds=(0.,.15,.3)):
    c=dict(mu=mu,B0=np.zeros((1,len(mu))),B=None,sv=np.array([.12]),mc=mc,cs=np.array([5.,5.]));Q,No=leafpos();t1=time.time();Rb,sb,xb=scan(Q,No,mu,c['B0'],c['sv'],GR,ZV,Rv,tv,k4,TOL,12,np.array([-.12,.12]));print('置いた所 %d、総当たり %.0f s、点 %s'%(len(Q),time.time()-t1,np.percentile(sb,[50,90]).round(2)),flush=True)
    k=np.argsort(-sb)[:13000];k=k[sb[k]>0];X=np.zeros((len(k),13));X[:,6]=xb[k];X,S,nv=fitall(X,mu,c['B0'],c['sv'],Rb[k],Q[k],GR,ZV,Rv,tv,k4,300);print('合わせた %.0f s、点 %s'%(time.time()-t1,np.percentile(S,[50,90]).round(2)),flush=True)
    kk=dedupe(X,Rb[k],Q[k],S,.0015,.9);kk=kk[S[kk]>.3][:7000];o=dict(X=X[kk],R0=Rb[k][kk],o0=Q[k][kk],S=S[kk],mu=mu,B=c['B0']);o['P']=[patch(o['X'][a],mu,o['B'],o['R0'][a],o['o0'][a]) for a in range(len(kk))];JJ=[judge(p) if len(p)>8 else (0,False) for p in o['P']];g=np.array([j[1] for j in JJ]);al={j[0] for j in JJ if j[1]};print('候補 %d、正しい葉 %d 枚を含む（見えている物 %d）、点 正 %.2f 誤 %.2f'%(len(kk),len(al),sum(SEEN[a] for a in al),o['S'][g].mean(),o['S'][~g].mean()),'%.0f s'%(time.time()-t1),flush=True)
    A,mat=cover(o,mc,c['cs']);best=None
    for wy in(1.5,4.):
        for add in adds: on=choose(o,o['S']+.3,A,mat,add,1.2,.5,wy);rep_('加える %.2f 重み %.1f'%(add,wy),[JJ[a] for a in on],cname);best=on if best is None else best
    o['on']=on;return o,JJ,A,mat
CLS,E_,R_,sm,Pv,Cv=pickle.load(open('/tmp/r2_%s.pkl'%TAG,'rb'));mc=sm[0]
if __name__=='__main__':
    import math;pts=[]
    for k in range(-2,3):
        a=k*.75;r=(1,.92,.62)[abs(k)];pts.append((math.cos(a)*r,math.sin(a)*r))
        if k<2: b=a+.375;pts.append((math.cos(b)*.38,math.sin(b)*.38))
    pts=np.array([(-.05,0)]+pts)-[.35,0];mu=np.r_[np.log(9.2),resample(pts).ravel()];r=detect(mu);pickle.dump(r[:2],open('/tmp/outl_%s.pkl'%TAG,'wb'))
