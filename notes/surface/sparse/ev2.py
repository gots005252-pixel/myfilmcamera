import sys;sys.path.insert(0,'/home/claude/syn')
from surf import *
import glob,os
T=np.load('/home/claude/syn2/truth.npz');NAME={1:'点在する要素つきの黒い箱',7:'点在する要素つきの丸い物'}
def views(pn=0,rn=0,seed=0):
    fs=sorted(f for f in glob.glob('/home/claude/syn2/in/*.png') if os.path.getmtime(f)<time.time()-3);ix=[int(f[-6:-4]) for f in fs];rng=np.random.default_rng(seed);R=T['R'][ix].copy();t=T['t'][ix].copy()
    for k in range(len(ix)): t[k]+=rng.normal(0,pn,3);R[k]=R[k]@cv2.Rodrigues(np.radians(rng.normal(0,rn,3)))[0]
    return Views([cv2.GaussianBlur(cv2.cvtColor(cv2.imread(f),cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for f in fs],R,t,float(T['f']),479.5,269.5)
def truth(i,step=.0005):
    f='/home/claude/syn2/dense%d.npz'%i
    if not os.path.exists(f): X,N=sample(T['V%d'%i],T['T%d'%i],.0008,np.random.default_rng(1));np.savez(f,X=X,N=N)
    q=np.load(f);return q['X'],q['N'],KT(q['X'])
def wobble(X,s,seed,wl=(.05,.11)): # なめらかな誤差（粗い形の代わり）
    r=np.random.default_rng(seed);d=np.zeros(len(X))
    for _ in range(12): k=r.normal(size=3);k*=2*np.pi/r.uniform(*wl)/np.linalg.norm(k);d+=np.sin(X@k+r.uniform(0,6.28))
    return d/np.std(d)*s
def err(X,tr): d,j=tr[2].query(X,4);return np.abs(((X[:,None]-tr[0][j])*tr[1][j]).sum(2)).min(1)*1e3*(d[:,0]<.002)+(d[:,0]>=.002)*d[:,0]*1e3
def rep(n,e,g,ex=''): print('  %-36s 平均 %.2f 中央 %.2f 9割 %.2f mm　1mm以内 %.0f%%%s'%(n,e[g].mean(),np.median(e[g]),np.percentile(e[g],90),100*(e[g]<1).mean(),ex),flush=True)
