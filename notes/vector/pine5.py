s=open('/home/claude/vec/pine4.py').read();exec(s[:s.index("F=X[cls==1]")]);from pads import *;import scipy.sparse as ss;from scipy.sparse.csgraph import connected_components as cc
hs=lambda P:np.einsum('ni,ij,nj->n',bs(9,(P[:,0]-T['lo'][0])/(T['hi'][0]-T['lo'][0])),T['h'].reshape(9,7),bs(7,(P[:,2]-T['lo'][1])/(T['hi'][1]-T['lo'][1])))
S=Sq=pickle.load(open('/home/claude/vec/pine_S.pkl','rb'))
import cv2;fg=[cv2.dilate((q>0).astype(np.uint8),np.ones((3,3))) for q in S]
def inside(P): # 写った写真の 95% 以上で、背景に出ていない
    a=np.zeros(len(P));n=np.zeros(len(P))
    for k in range(len(S)):
        u,v,z=vw.proj(P,k);m=(z>.05)&(u>4)&(v>4)&(u<vw.W-5)&(v<vw.H-5);ui,vi=np.where(m,u,0).astype(int)//2,np.where(m,v,0).astype(int)//2;a+=m*fg[k][vi,ui];n+=m
    return a>=.95*np.maximum(n,1)
d,j=KT(c).query(X);F=X[(cls==1)&(X[:,1]>hs(X)+.008)&~(d<1.35*rm[j]+.0015)];Pq=KT(F).query_pairs(.004,output_type='ndarray');n,l=cc(ss.coo_matrix((np.ones(len(Pq)),Pq.T),(len(F),)*2),False);b=np.bincount(l);PD=[]
res_=lambda q,A:KT(q.eval().reshape(-1,3)).query(A)[0].mean()*1e3
def split(A,dep=0): # 2つに分けた方が標本によく合うときだけ分ける
    q=Blob(A,3,inside=inside);e=res_(q,A)
    if len(A)>300 and dep<2:
        from sklearn.mixture import GaussianMixture as GM
        m=GM(2,random_state=0,n_init=3).fit_predict(A)
        if min(np.bincount(m))>120:
            Q2=[Blob(A[m==i],3,inside=inside) for i in(0,1)];e2=sum(res_(Q2[i],A[m==i])*(m==i).mean() for i in(0,1))
            if e2<.72*e: return split(A[m==0],dep+1)+split(A[m==1],dep+1)
    return [(q,A)]
for k in np.argsort(-b):
    if b[k]>=100: PD+=split(F[l==k])
nd=np.random.default_rng(0).permutation(np.nonzero(sp.TC==sp.cl.index('松葉'))[0])[:20000];TR=sp.tt.data[nd]
for i,(q,A) in enumerate(PD): print('  棚 %d 点 %d 大きさ %s mm 標本との差 %.2f'%(i,len(A),(2e3*q.a).round(),res_(q,A)),end=' ');test('',q.eval(),q.n)
al=np.concatenate([q.eval().reshape(-1,3) for q,_ in PD]);dd=KT(sp.f(al)).query(TR)[0]*1e3;print('正解の松葉 → 棚の面 中央 %.1f 9割 %.1f mm'%(np.median(dd),np.percentile(dd,90)),'係数 計',sum(q.n for q,_ in PD),'使った標本 %.0f%%'%(100*sum(len(a) for _,a in PD)/len(F)))
pickle.dump(dict(B=B,PD=PD),open('/home/claude/vec/pine5.pkl','wb'))
