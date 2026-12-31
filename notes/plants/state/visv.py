# 正解の房ごとに、松葉が見える写真の数（平均）を求める：visv.py <tag>
from fit1 import *;import numba as nb
src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."))
tag=sys.argv[1];z=pickle.load(open('pad_%s.pkl'%tag,'rb'));Tr=np.load(z['D']+'/truth.npz');nd=np.load(z['D']+'/needles.npz')['P'].reshape(-1,3);Q=z['ND'][0].reshape(-1,3)
M=np.linalg.lstsq(np.c_[nd,np.ones(len(nd))],Q,rcond=None)[0];f=lambda X:np.c_[X,np.ones(len(X))]@M;V=[];F=[];o=0
for k in Tr.files:
    if k.endswith('|V'): v=Tr[k];V.append(f(v));F.append(Tr[k[:-1]+'T'].astype(np.int64)+o);o+=len(v)
V=np.concatenate(V);F=np.concatenate(F);P=z['ND'][0];n=np.zeros(len(P));Kd=z['Kd']
for i in range(len(z['R'])):
    zz=rast((V-z['t'][i])@z['R'][i],F,Kd[0],Kd[1],Kd[2],Kd[3],1920,1080)[0];w=0
    for q in(1,2,3): x=(P[:,q]-z['t'][i])@z['R'][i];u=np.round(np.c_[Kd[0]*x[:,0]/x[:,2]+Kd[2],Kd[1]*x[:,1]/x[:,2]+Kd[3]]).astype(int);g=(u>=0).all(1)&(u[:,0]<1920)&(u[:,1]<1080);e=np.zeros(len(P));e[g]=np.abs(zz[u[g,1],u[g,0]]-x[g,2])<.0008;w=w+e/3
    n+=w
I=z['ND'][1];v=np.bincount(I,n)/np.bincount(I);np.save('vt_%s.npy'%tag,v);print('見える枚数',np.percentile(v,[10,25,50,75,90]).round(1))
