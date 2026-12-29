# 今のアプリと同じ採点：面から均等に点を取り、点→正解 と 正解（見える所）→点
import sys;sys.path.insert(0,'/home/claude/vec');from common import *;k=sys.argv[1];parts=pickle.load(open('/home/claude/vec/%sout.pkl'%k,'rb'))['parts'];sp=setup(k)
from scipy.spatial import cKDTree as KT
def rep(n,V,F):
    a,_=sp.dense(V,F,60000);Y=sp.f(a);Y=Y[Y[:,1]>.004];d,j=sp.tt.query(Y);d*=1e3;h=KT(Y).query(sp.TX[sp.vis])[0]*1e3;c=sp.TC[sp.vis];print(n,'点→正解 中央 %.2f 9割 %.2f 2mm以内 %.0f%%｜見える正解の取りこぼし(5mm超)'%(np.median(d),np.percentile(d,90),100*(d<2).mean()),' '.join('%s %.0f%%'%(q,100*(h[c==i]>5).mean()) for i,q in enumerate(sp.cl) if (c==i).sum()>200),'三角形',len(F),flush=True)
from backtest import load_glb
g=load_glb('/home/claude/bark/a_%s/model.glb'%k);rep('今のアプリ',g[0].astype(float),g[1])
P=[p for p in parts if '葉先' not in p[0]];o=0;V,F=[],[]
for p in P: V.append(p[1]);F.append(p[2]+o);o+=len(p[1])
rep('式の部品',np.concatenate(V),np.concatenate(F))
