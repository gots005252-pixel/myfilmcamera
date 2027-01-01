# 房の数を増やす／見えない所を補う、の比較。hid.py <tag> <網>
from cmp import *;from scipy.stats import rankdata
tag,f=sys.argv[1:3];z=pickle.load(open('pad_%s.pkl'%tag,'rb'));z.pop('im');C,A,L=truth(z);V=np.load('vt_%s.npy'%tag);G,_=hull(z,.0015);M,KK=maps(z,f);Hm=[.5*o[0]+.5*np.minimum(votemap(o)/3,1.5) for o in M]
T,s=select(G,z,KK,Hm,1100,.3);a,l,c,nv=states(T,z,KK,M,Hm);d,j,off=report('網 %d'%len(T),T,C,V,A,a);kC=KT(C)
for k in range(0,len(T),100): print(k,'順位ごとの正しさ 3/5 mm %d %d'%tuple(100*(d[k:k+100]<q).mean() for q in(.003,.005)),'山の高さ %.1f 見えた枚数 %.0f'%(np.median(s[k:k+100]),np.median(nv[k:k+100])),'軸の確かさ %.2f'%np.median(c[k:k+100]))
r=np.random.default_rng(0);TRt=z['TR'];br=np.concatenate([b['P'] for b in TRt]) if TRt else None
def add(nm,P,base): # 足した分だけの成績：まだ見つかっていない正解の房に対して
    ms=KT(base+off).query(C)[0]>.003;r2=KT(P+off).query(C[ms])[0];d2=KT(C[ms]).query(P+off)[0];print('   +',nm,len(P),'残りの房 %d'%ms.sum(),'残りの再現 3/5 mm %d %d'%tuple(100*(r2<q).mean() for q in(.003,.005)),'足した物の正しさ 3/5 %d %d'%tuple(100*(d2<q).mean() for q in(.003,.005)),'合計の再現 3 mm %d'%(100*(KT(np.r_[base,P]+off).query(C)[0]<.003).mean()),flush=True)
for n in(600,700,800):
    B=T[:n];print('土台',n)
    for m in(100,200):
        P,_,_,cs=fill(G,B,a[:n],l[:n],s[:n],z,KK,m);add('推測',P,B);P,_,_,_=fill(G,B,a[:n],l[:n],s[:n],z,KK,m,near=br);add('推測＋枝',P,B);add('網の次の候補',T[n:n+m],B);d_=KT(B).query(G)[0];g=G[d_>.0025];add('でたらめ',rnd(g,m,.0027,r),B)
