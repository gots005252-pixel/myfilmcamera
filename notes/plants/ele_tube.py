# 茎・枝：短い円柱を置いて写真の両側の縁に合わせ、つないで 1 本にする
exec(open('ele.py').read())
@nb_.njit(fastmath=True)
def tscore(x,o0,d0,GR,ZS,R,t,K,RS): # x: 位置3 向き2 log半径
    o=o0+x[:3];a=d0;h=np.array([0.,1.,0.]) if abs(a[1])<.8 else np.array([1.,0.,0.]);e=np.cross(a,h);e/=np.sqrt((e*e).sum());f=np.cross(a,e);d=a+x[3]*e+x[4]*f;d/=np.sqrt((d*d).sum());r=np.exp(x[5]);N,H,W=ZS.shape;L=max(.004,1.2*r);s_=np.zeros(N);nv=0;hl=.0006*0
    for i in range(N):
        v=o-t[i];l=np.sqrt((v*v).sum());v/=l;c=abs((v*d).sum())
        if c>.85: continue
        P=np.zeros((5,3));ok=True
        for k in range(5):
            p=o+d*L*(k-2)/2.-t[i];z=R[i,0,2]*p[0]+R[i,1,2]*p[1]+R[i,2,2]*p[2]
            if z<.05: ok=False;break
            P[k,0]=K[0]*(R[i,0,0]*p[0]+R[i,1,0]*p[1]+R[i,2,0]*p[2])/z+K[2];P[k,1]=K[1]*(R[i,0,1]*p[0]+R[i,1,1]*p[1]+R[i,2,1]*p[2])/z+K[3];P[k,2]=z
        if not ok: continue
        tx=P[4,0]-P[0,0];ty=P[4,1]-P[0,1];n=np.sqrt(tx*tx+ty*ty)+1e-9;nx=-ty/n;ny=tx/n;rp=K[0]*r/P[2,2];mr=rp+3
        if min(P[:,0].min(),P[:,1].min())<mr+2 or P[:,0].max()>W-mr-3 or P[:,1].max()>H-mr-3: continue
        se=0.;si=0.;vis=0
        for k in range(5):
            zs=ZS[i,int(P[k,1]+.5),int(P[k,0]+.5)]
            if zs>0 and zs<P[k,2]-r-.004: continue
            e0=9.
            for sg in(-1,1):
                b=0.
                for q in(-.7,0.,.7):
                    X=int(P[k,0]+sg*nx*(rp+q)+.5);Y=int(P[k,1]+sg*ny*(rp+q)+.5);g=0.
                    for c_ in range(3): g+=(GR[i,Y,X,2*c_]*nx+GR[i,Y,X,2*c_+1]*ny)**2
                    b=max(b,np.sqrt(g))
                e0=min(e0,b)
            g=0.
            for q in(-.35,0.,.35):
                X=int(P[k,0]+nx*rp*q+.5);Y=int(P[k,1]+ny*rp*q+.5)
                for c_ in range(3): g+=(GR[i,Y,X,2*c_]*nx+GR[i,Y,X,2*c_+1]*ny)**2/3
            se+=min(e0/.08,1.);si+=min(np.sqrt(g)/.08,1.);vis+=1
        if vis<4: continue
        s_[nv]=(se-(.5 if rp>2.5 else .15)*si)/vis;nv+=1
    if nv<4: return -1.,nv
    a=np.sort(s_[:nv])[::-1];m=max(4,int(.92*nv));return .5*a[:m].mean()+.5*a[int(.8*nv)-1 if nv>5 else nv-1],nv   # 管はどの向きから見ても同じ太さ。板は横から見ると外れる
@nb_.njit(parallel=True,fastmath=True)
def tfit(O_,D_,r0,GR,ZS,R,t,K,RS,it,big):
    n=len(O_);Xo=np.zeros((n,6));S=np.zeros(n)
    for p in nb_.prange(n):
        np.random.seed(p);x=np.zeros(6);x[5]=np.log(r0[p]);b=tscore(x,O_[p],D_[p],GR,ZS,R,t,K,RS)[0]
        for q in range(it):
            f=.12**(q/it);y=x.copy();s=.0012*max(1.,r0[p]/.002)
            for c in range(6):
                if np.random.random()<.6: y[c]+=np.random.normal()*f*(s if c<3 else(.25 if c<5 else .35))
            if y[5]<np.log(.0004) or y[5]>np.log(.016) or np.sqrt((y[:3]**2).sum())>3*s: continue
            v=tscore(y,O_[p],D_[p],GR,ZS,R,t,K,RS)[0]
            if v>b: b=v;x=y
        Xo[p]=x;S[p]=b
    return Xo,S
def tubes(th=.45,big=False):
    # 種：面の頂点を 2 mm ごと。向きは近くの点の広がり
    g=np.unique(np.round(VS/.002).astype(int),axis=0,return_index=True)[1];P=VS[g];P=P[P[:,1]>fl+.004];O_=[];D_=[];r_=[]
    for rad,r0 in((.006,.0012),(.010,.003),(.022,.008)):
        vs=VS[np.unique(np.round(VS/(rad/6)).astype(int),axis=0,return_index=True)[1]];kt=KT(vs);p_=P[np.unique(np.round(P/(rad/3)).astype(int),axis=0,return_index=True)[1]]
        for p in p_:
            j=kt.query_ball_point(p,rad)
            if len(j)<8: continue
            c=vs[j].mean(0);w=np.linalg.svd(vs[j]-c,full_matrices=False)
            if w[1][0]>1.25*w[1][1]: O_.append(c);D_.append(w[2][0]);r_.append(r0)
    O_,D_,r_=np.array(O_),np.array(D_),np.array(r_);X,S=tfit(O_,D_,r_,GR,ZS,R,t,k4,RS,150,big);C=O_+X[:,:3];d=[];
    for a,x in zip(D_,X): h=np.array([0,1.,0]) if abs(a[1])<.8 else np.array([1.,0,0]);e=np.cross(a,h);e/=np.linalg.norm(e);v=a+x[3]*e+x[4]*np.cross(a,e);d.append(v/np.linalg.norm(v))
    return C,np.array(d),np.exp(X[:,5]),S
def link(C,d,r,S,th): # 近くて向きのそろう物をつなぐ
    o=np.argsort(-S);o=o[S[o]>th];kt=KT(C[o]);dead=np.zeros(len(o),bool);kp=[]
    for a in range(len(o)): # 間引き
        if dead[a]: continue
        kp.append(o[a])
        for b in kt.query_ball_point(C[o[a]],max(.0015,.8*r[o[a]])): dead[b]|=abs(d[o[a]]@d[o[b]])>.8 or r[o[b]]<r[o[a]]
    kp=np.array(kp);kt=KT(C[kp]);E=[]
    for a in range(len(kp)):
        for b in kt.query_ball_point(C[kp[a]],.012):
            if b>a:
                v=C[kp[b]]-C[kp[a]];l=np.linalg.norm(v);v/=l;ra,rb=r[kp[a]],r[kp[b]];al=min(abs(v@d[kp[a]]),abs(v@d[kp[b]]))
                if al>.75 and max(ra,rb)/min(ra,rb)<2.2: E.append((l*(2-al),a,b))
    g=S_.coo_matrix(([e[0] for e in E],([e[1] for e in E],[e[2] for e in E])),(len(kp),len(kp)));mst=S_.csgraph.minimum_spanning_tree(g.tocsr()).tocoo();nc,l=S_.csgraph.connected_components(mst,False);ln=np.zeros(nc)
    for a,b in zip(mst.row,mst.col): ln[l[a]]+=np.linalg.norm(C[kp[a]]-C[kp[b]])
    seg=[(kp[a],kp[b]) for a,b in zip(mst.row,mst.col) if ln[l[a]]>.012];return kp,seg,l,ln
def tpoints(C,r,seg,st=.0008): # つないだ管の表面の点と中心の点
    c=[];s=[]
    for a,b in seg:
        n=max(2,int(np.linalg.norm(C[a]-C[b])/st));u=np.linspace(0,1,n)[:,None];p=C[a]*(1-u)+C[b]*u;q=(r[a]*(1-u)+r[b]*u);c.append(p);v=(C[b]-C[a]);v/=np.linalg.norm(v)+1e-12;h=np.array([0,1.,0]) if abs(v[1])<.8 else np.array([1.,0,0]);e=np.cross(v,h);e/=np.linalg.norm(e);f=np.cross(v,e)
        for w in np.arange(8)*np.pi/4: s.append(p+q*(np.cos(w)*e+np.sin(w)*f))
    return np.concatenate(c),np.concatenate(s)
if __name__=='__main__':
    TC=[c for c in cl if c in('枝と茎','幹と枝')][0];t0=time.time();C,d,r,S=tubes();print('円柱を置いた数 %d、%.0f s'%(len(C),time.time()-t0));Tq=samp(TV[TC],TT[TC],20000)
    # 見えている茎・枝の表面だけ
    vis=np.zeros(len(Tq),int);ZT=[rast((AV-t[i])@R[i],AF,*k4,W,H)[0] for i in range(0,N,2)]
    for a,i in enumerate(range(0,N,2)): u,z=proj(Tq,i);v=np.round(u).astype(int);g=(v>=0).all(1)&(v[:,0]<W)&(v[:,1]<H);vis[g]+=np.abs(ZT[a][v[g,1],v[g,0]]-z[g])<.0015
    Tv=Tq[vis>=3];print('見えている割合 %.0f%%'%(100*(vis>=3).mean()))
    for th in(.2,.3,.4,.5,.6):
        kp,seg,l,ln=link(C,d,r,S,th)
        if not seg: continue
        c,s=tpoints(C,r,seg);dr=KT(s).query(Tv)[0];dp=TO[TC].query(s)[0];dd=np.array([TO[q].query(c)[0] for q in cl]).argmin(0);print({q:round(100*(dd==k).mean()) for k,q in enumerate(cl)},end=' ');print('しきい値 %.1f：円柱 %d、つながり %d 本（12 mm 以上）｜見えている茎・枝の 2 mm 以内 %.0f%%｜置いた管のうち本物の 2 mm 以内 %.0f%%'%(th,len(kp),(ln>.012).sum(),100*(dr<.002).mean(),100*(dp<.002).mean()),flush=True)
    pickle.dump((C,d,r,S),open('/tmp/tube_%s.pkl'%TAG,'wb'))
