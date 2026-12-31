# つなぐ：候補の点 → 根元からの最短の道 → 得になる道だけ残す → 枝（親子・段・太さ）に分ける
exec(open('tree.py').read().split('#----')[0])
z=np.load('/tmp/pts_%s.npz'%TAG);X,Dd,rr,S,MV=[z[k] for k in('X','D','r','S','MV')];YR,YR2=np.load('/tmp/rim_%s.npy'%TAG)
def thin(X,Dd,rr,S,th): # 近くて向きの同じ物は良い方だけ
    o=np.argsort(-S);o=o[S[o]>th];kt=KT(X[o]);dead=np.zeros(len(o),bool);kp=[]
    for a in range(len(o)):
        if dead[a]: continue
        i=o[a];kp.append(i)
        for b in kt.query_ball_point(X[i],max(.0015,.9*rr[i])):
            j=o[b];v=X[j]-X[i];al=abs(v@Dd[i]);pe=np.sqrt(max(v@v-al*al,0));dead[b]|=(abs(Dd[i]@Dd[j])>.8 and pe<max(.001,.5*rr[i]) and al<max(.001,.3*rr[i]) and .6<rr[j]/rr[i]<1.7) or (rr[i]>.006 and S[i]>.25 and pe<.7*rr[i] and al<.7*rr[i]) or (pe<.9*rr[i] and al<.8*rr[i] and rr[j]<1.15*rr[i] and rr[i]>.006 and S[i]>.25) or np.sqrt(v@v)<.0007
    return np.array(kp)
@nb.njit(parallel=True,fastmath=True)
def edge(A,B,X,Dd,rr,S,R,t,K,B0,BUF,OFF,ZS,full):
    m=len(A);C=np.zeros(m);G_=np.zeros(m)
    for e in nb.prange(m):
        i=A[e];j=B[e];v=X[j]-X[i];l=np.sqrt((v*v).sum());d=v/l;n=max(1,int(l/.0015+.5));c=0.;g=0.;al=.5*(abs((d*Dd[i]).sum())+abs((d*Dd[j]).sum()))
        for q in range(n):
            f=(q+.5)/n;s,mv,ps=S3(X[i]+v*f,d,rr[i]**(1-f)*rr[j]**f,R,t,K,B0,BUF,OFF,ZS,full);s=max(s,.0);c+=l/n/(.03+s)**1.4;g+=l/n*s
        C[e]=c*(1+1.5*(1-al))*(1+.5*abs(np.log(rr[i]/rr[j])));G_[e]=g
    return C,G_
from scipy.sparse import coo_matrix
from scipy.sparse.csgraph import dijkstra
def build(th=.15,GM=.018,tau=float(os.environ.get('TAU','.2'))):
    k=thin(X,Dd,rr,np.where(MV>=4,S,0),th);k=k[X[k,1]>YR2+.001];P,D_,r,s=X[k],Dd[k],rr[k],S[k];kt=KT(P);A=[];B=[]
    for i in range(len(P)):
        d,j=kt.query(P[i],24,distance_upper_bound=GM)
        for a,b in zip(d,j):
            if np.isfinite(a) and b!=i: A.append(min(i,b));B.append(max(i,b))
    e=np.unique(np.c_[A,B],axis=0);C,G=edge(e[:,0],e[:,1],P,D_,r,s,R,t,k4,B0,BUF,OFF,ZS,FULL);log('点 %d、つなぎ %d'%(len(P),len(e)))
    # 根元：太くて低く、鉢のまん中に近い点
    c=np.array([BC[0],BC[2]]);sc=s*np.minimum(r/.006,1.5)*np.exp(-((P[:,1]-YR2)/.02))*np.exp(-(np.hypot(*(P[:,[0,2]]-c).T)/.04)**2);root=int(np.argmax(sc));log('根元',(P[root]*1e3).round(),'太さ %.1f'%(r[root]*1e3))
    g=coo_matrix((np.r_[C,C],(np.r_[e[:,0],e[:,1]],np.r_[e[:,1],e[:,0]])),(len(P),len(P))).tocsr();dist,pre=dijkstra(g,indices=root,return_predecessors=True)
    EG={(a,b):x for (a,b),x in zip(e,G)};ln=lambda a,b:np.linalg.norm(P[a]-P[b])
    on=np.zeros(len(P),bool);on[root]=True;cov=np.zeros(len(P),bool);paths=[]
    def gain(a):
        p=[a];q=0.
        while not on[a]:
            b=pre[a]
            if b<0: return -9,p
            l=ln(a,b);q+=0 if cov[a] and cov[b] else EG[(min(a,b),max(a,b))]-tau*l;a=b;p.append(a)
        return q,p
    # 端点を選ぶたびに、その枝の太さの中にある点は使用済みにする
    cand=set(np.nonzero(np.isfinite(dist))[0].tolist())
    while True:
        b=(0,None)
        G_=np.full(len(P),-9.);G_[root]=0   # 根元から順に、道の得を足していく
        for a in np.argsort(dist):
            if not np.isfinite(dist[a]): break
            if on[a]: G_[a]=0;continue
            p=pre[a];l=ln(a,p);G_[a]=G_[p]+(-.02*l if cov[a] else EG[(min(a,p),max(a,p))]-tau*l)
        a=int(np.argmax(G_))
        if G_[a]<.0007: break
        q=[a]
        while not on[a]: a=pre[a];q.append(a)
        on[q]=True;paths.append((q[::-1],G_.max()))
        for i in q:
            for j in kt.query_ball_point(P[i],max(.003,1.6*r[i])): cov[j]=True
        if len(paths)>300: break
    log('道 %d 本'%len(paths));return P,D_,r,s,pre,root,on,paths
if __name__=='__main__':
    P,D_,r,s,pre,root,on,paths=build();pickle.dump((P,D_,r,s,pre,root,on,paths),open('/tmp/link_%s.pkl'%TAG,'wb'))
    exec(open('score.py').read())
