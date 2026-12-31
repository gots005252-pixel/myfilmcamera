# 房ごとの状態の採点：evs.py <tag> <g_*.npz（前の方式 fit2）| s_*.npz（fit3）>…
from fit1 import *;from scipy.stats import spearmanr
def state(P,O,c): # P：(本, 3 点, 3)、O：濃さ、c：明るさと色。1 房の状態
    k=O>.25;P,O,c=P[k],O[k],c[k]
    if len(P)<4: return None
    e=P[:,2]-P[:,0];L=np.linalg.norm(e,axis=1);u=e/L[:,None];m=u.mean(0);mm=np.linalg.norm(m);bow=P[:,1]-.5*(P[:,0]+P[:,2]);return [np.median(L)*1e3,np.degrees(np.arccos(np.clip(u@(m/(mm+1e-9)),-1,1))).mean(),100*np.median(bow[:,1]/L),len(P),mm,np.log(np.median(c.mean(1))),np.median(np.log(c[:,2]/c[:,1])),*(m/(mm+1e-9))]
NMS=['長さ','開き','垂れ・反り','本数','まとまり','明るさ','赤み']
def load(f):
    g=np.load(f)
    if 'S' in g:
        import fit3;X=fit3.geom(g);n=X.shape[0];C=np.stack([g['C']*np.exp(.5*g['E'][:,None])]*2,2).reshape(n,-1,3);return g['T'],X.reshape(n,-1,3,3),np.repeat(g['O'],2,1),C
    T,D=g['T'],g['D'];r=np.repeat(T[:,None],D.shape[1],1);return T,np.stack([r+D*.04,r+D*.5,r+D],2),g['O'],g['C']
def truth(z):
    P,I,K=z['ND'];P3=P[:,[0,2,4]];col=np.array([(1.,1,1),(1.9,1.45,1.3),(.75,.72,.85),(1.25,1.05,.9),(1.1,1,1)]);o=[];c=[]
    for i in range(len(K)): q=P3[I==i];y=K[i][7];b=col[int(K[i][0])][::-1]*np.array([1-.05*y,1+.17*y,1+.47*y]);o.append(state(q,np.ones(len(q)),np.tile(b*[.05,.135,.06],(len(q),1))));c.append(q[:,0].mean(0))
    return np.array(o),np.array(c)
if __name__=='__main__':
    tag=sys.argv[1];z=pickle.load(open('pad_%s.pkl'%tag,'rb'));S,Cn=truth(z);kd=KT(Cn);V=np.load('vt_%s.npy'%tag) if os.path.exists('vt_%s.npy'%tag) else np.ones(len(S))
    for f in sys.argv[2:]:
        T,P,O,C=load(f);g=[(state(P[i],O[i],C[i]),np.average(P[i][:,0],axis=0,weights=O[i]+1e-9)) for i in range(len(T))];g=[a for a in g if a[0]];E=np.array([a[0] for a in g]);c=np.array([a[1] for a in g]);d,j=kd.query(c)
        o=np.zeros(3)   # 撮影位置の推定に残る平行移動（約 1 mm）を除いてから、互いにいちばん近い 3 mm 以内の組だけ比べる
        for _ in range(30): d,j=kd.query(c+o);m=d<np.median(d);o=o+np.median(Cn[j[m]]-(c+o)[m],0)
        d,j=kd.query(c+o);jj=KT(c+o).query(Cn)[1];m=(d<.003)&(jj[j]==np.arange(len(c)));hv=V[j]>np.median(V)
        for nm,g_ in(('全部',m),('よく写る房',m&hv)):
            a,b=E[g_],S[j[g_]];print(f,nm,'房',len(E),'対応',g_.sum(),'軸の向きのずれ %.0f 度'%np.degrees(np.median(np.arccos(np.clip((a[:,-3:]*b[:,-3:]).sum(1),-1,1)))),' '.join('%s %+.2f(%.2f/%.2f)'%(n,spearmanr(a[:,q],b[:,q])[0],a[:,q].std(),b[:,q].std()) for q,n in enumerate(NMS)))
        k=O.reshape(-1)>.25;Q=P.reshape(-1,3,3)[k];nev(Q[:,0],Q[:,2],z['LCT'],None,'   1 本ずつ')
