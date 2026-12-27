import numpy as np
rng=np.random.default_rng(0);d='tR/now/';L=[l.split() for l in open(d+'poses.txt')];R=np.array([l[1:10] for l in L[:-1]],float).reshape(-1,3,3);C=np.array([l[10:13] for l in L[:-1]],float);fx,fy,cx,cy,k1,k2=map(float,L[-1][1:])
def und(uv):
    x0=(uv-[cx,cy])/[fx,fy];x=x0.copy()
    for _ in range(12): r=(x**2).sum(1,keepdims=True);x=x0/(1+k1*r+k2*r*r)
    return x
def tri(im,x):   # 反復つき交会。戻り値 点, 幾何σ[mm/px], rms[px], 角
    D=np.einsum('nij,nj->ni',R[im],np.c_[x,np.ones(len(x))]);D/=np.linalg.norm(D,axis=1)[:,None];M=np.eye(3)-D[:,:,None]*D[:,None,:];z=np.ones(len(x));
    for _ in range(3):
        A=(M/z[:,None,None]**2).sum(0)+1e-7*np.eye(3);b=np.einsum('nij,nj->ni',M/z[:,None,None]**2,C[im]).sum(0)
        P=np.linalg.solve(A,b);z=np.linalg.norm(P-C[im],axis=1)
    Y=np.einsum('nji,nj->ni',R[im],P-C[im]);e=(Y[:,:2]/Y[:,2:]-x)*fx;return P,1e3/np.sqrt(max(1e-9,np.linalg.eigvalsh(A)[0]))/fx,np.sqrt((e**2).sum()/max(1,2*len(im)-3)),np.degrees(np.arccos(np.clip((D@D.T).min(),-1,1)))
p=np.loadtxt(d+'pts.txt');T=[np.array(l.split(),float).reshape(-1,3) for l in open(d+'pts.txt.obs')]
S=[]
for o in T:
    if len(o)<9: continue
    im=o[:,0].astype(int);x=und(o[:,1:]);
    try: P,g,r,a=tri(im,x)
    except Exception: continue
    s=g*max(r,.35)
    if a<30 or s>.45 or r>1.2 or np.hypot(P[0],P[2])>.6: continue
    for _ in range(6):
        m=rng.choice([2,2,2,3,3,4,5]);j=rng.integers(len(im));V=C[im]-P;V/=np.linalg.norm(V,axis=1)[:,None];w=np.degrees(np.arccos(np.clip(V@V[j],-1,1)));lim=rng.choice([4,8,15,25]);c=np.flatnonzero((w<lim)&(w>0));
        if len(c)<m-1: continue
        q=np.r_[j,rng.choice(c,m-1,False)]; rest=np.setdiff1d(np.arange(len(im)),q)
        if len(rest)<5: continue
        P0,g0,r0,a0=tri(im[rest],x[rest])      # 基準は、使わない写真だけで
        if g0*max(r0,.35)>.6: continue
        Q,g1,r1,a1=tri(im[q],x[q]); 
        if r1>2.5 or np.linalg.norm(Q-P0)>.1: continue
        n=V[q].mean(0);n/=np.linalg.norm(n);S.append((g1,r1,len(q),a1,(Q-P0)@n*1e3,np.linalg.norm(Q-P0)*1e3,len(S)//6))
S=np.array(S);np.save('w/clsR.npy',S);g,r,n,a,e,E=S.T[:6];s=g*np.maximum(r,.35);print('組',len(S),'実際の配分に合わせる前の σ 中央 %.2f'%np.median(s))
from scipy.stats import spearmanr
print('順位の相関 枚数 %.2f 交会角 %.2f 残差 %.2f 幾何 %.2f 予測 %.2f'%tuple(spearmanr(v,E).statistic for v in(-n,-a,r,g,s)))
for q in np.array_split(np.argsort(s),8): print('予測 %.2f → 実際の奥行き誤差 中央 %.2f 9割 %.2f mm'%(np.median(s[q]),np.median(abs(e[q])),np.quantile(abs(e[q]),.9)))
real=p[:,6]*1e3*np.maximum(p[:,7],.35);rock=(np.hypot(p[:,0],p[:,2])<.27)&(p[:,1]>-.09)&(p[:,5]<2);real=real[rock];print('岩の上の点',rock.sum(),'σの割合 ≤0.5 %.0f%% ≤1 %.0f%% ≤2 %.0f%% ≤3 %.0f%% ≤6 %.0f%%'%tuple(100*(real<=v).mean() for v in(.5,1,2,3,6)))
