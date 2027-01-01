# 旧方式（筋の放射）と網の房を、同じ数・推定した撮影位置で比べ、見えない房を足す。cmp.py <tag> <網> [見えた房の数] [足す数]
from fuse import *;from fill import fill
def truth(z): P,I,K=z['ND'];m=len(K);c=np.bincount(I,minlength=m)[:,None];a=lambda v:np.stack([np.bincount(I,v[:,q],m) for q in range(3)],1)/c;e=P[:,4]-P[:,0];L=np.linalg.norm(e,axis=1);A=a(e/L[:,None]);return a(P[:,0]),A/np.linalg.norm(A,axis=1)[:,None],np.bincount(I,L,m)/c[:,0]
def oldseeds(tag,n,sep=.0027):
    sd=np.load('sd_%s.npz'%tag);G,a=sd['G'],sd['a'];kt=KT(G);dead=np.zeros(len(G),bool);o=[]
    for i in np.argsort(-a):
        if dead[i]: continue
        o.append(i);dead[kt.query_ball_point(G[i],sep)]=True
        if len(o)>=n: break
    return G[o]
def rnd(G,n,sep,r): # 葉のある所にでたらめに、同じ間隔で
    o=[];kt=KT(G);dead=np.zeros(len(G),bool)
    for i in r.permutation(len(G)):
        if dead[i]: continue
        o.append(i);dead[kt.query_ball_point(G[i],sep)]=True
        if len(o)>=n: break
    return G[o]
if __name__=='__main__':
    tag,f=sys.argv[1:3];n=int(sys.argv[3]) if len(sys.argv)>3 else 700;nf=int(sys.argv[4]) if len(sys.argv)>4 else 250;z=pickle.load(open('pad_%s.pkl'%tag,'rb'));z.pop('im');C,A,L=truth(z);V=np.load('vt_%s.npy'%tag);t0=time.time();G,_=hull(z,.0015);M,KK=maps(z,f);print('升',len(G),'網 %.0f s'%(time.time()-t0));r=np.random.default_rng(0)
    report('でたらめ %d'%n,rnd(G,n,.0027,r),C,V);report('旧方式',oldseeds(tag,n),C,V)
    Hv=[np.minimum(votemap(o)/3,1.5) for o in M];Hp=[o[0] for o in M]
    for nm,Hm in(('根元の山',Hp),('投票',Hv),('両方',[.5*a+.5*b for a,b in zip(Hp,Hv)])):
        for sg in(1.3,2.):
            t0=time.time();T,s=select(G,z,KK,Hm,n,.5,sg=sg);a,l,c,nv=states(T,z,KK,M,Hm);d,j,o=report('網 %s sg%.1f'%(nm,sg),T,C,V,A,a);k=d<.003
            from scipy.stats import spearmanr as sp;print('   長さの順位相関 %.2f（よく写る %.2f）  %.0f s'%(sp(l[k],L[j[k]])[0],sp(l[k&(V[j]>np.median(V))],L[j[k&(V[j]>np.median(V))]])[0],time.time()-t0),flush=True)
            np.savez('nt_%s_%s_%.1f.npz'%(tag,{'根元の山':'p','投票':'v','両方':'b'}[nm],sg),T=T,s=s,A=a,L=l,c=c,nv=nv)
