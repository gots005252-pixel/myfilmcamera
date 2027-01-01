# 比較図：写真｜今の形｜面 npz…（確かめ用の写真の視点） fig.py 記録 出力 枚数 番号 out 面npz...
import sys;from fit import *
D,O,NP,ks,out=sys.argv[1:6];d=load(D,O,int(NP));M=[(d.V,d.F)]+[(lambda m:(m['V'],m['F']))(np.load(f)) for f in sys.argv[6:]];rows=[]
for k in ks.split(','):
    i=d.te[int(k)];y,x=np.nonzero(np.isfinite(d.Z[i]));c=np.s_[max(y.min()-10,0):y.max()+10,max(x.min()-10,0):x.max()+10];r=[d.I[i][c]]
    for V,F in M: z,q=rast((V-d.t[i])@d.R[i],F,*d.K[:4],W,H);n=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]])@d.R[i];n/=np.linalg.norm(n,axis=1)[:,None]+1e-15;s=60+190*np.abs(n@np.array([.4,-.5,-.77]));r.append(np.repeat(np.where(q>=0,s[np.maximum(q,0)],20).astype(np.uint8)[c][...,None],3,-1))
    h=520;rows.append(np.hstack([cv2.resize(a,(int(a.shape[1]*h/a.shape[0]),h),interpolation=cv2.INTER_AREA) for a in r]))
w=min(r.shape[1] for r in rows);cv2.imwrite(out,np.vstack([cv2.resize(r,(w,int(r.shape[0]*w/r.shape[1]))) for r in rows]),[1,86])
