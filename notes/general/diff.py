# 採否を「食い違いの大きさ」で決める：両方の形がほぼ同じ所は今の面（細かい凹凸を持つ）、大きく違う所は新しい面
# diff.py <記録> <出力> <要素 npz> <枚数>
import sys;from gate import *
from scipy.ndimage import gaussian_filter as G
def dgate(d,ZA,ZB,cell,lo,m,U,hi):
    ln=lone(d,cell,lo,m,U)
    S=np.zeros(m);C=np.zeros(m);K=d.K;v0,u0=np.mgrid[0:H,0:W]
    for i in d.tr:
        a,b=np.isfinite(ZA[i]),np.isfinite(ZB[i]);both=a&b;df=np.where(both,np.abs(np.where(a,ZA[i],0)-np.where(b,ZB[i],0))>hi,a^b)
        df&=cv2.morphologyEx(df.astype(np.uint8),cv2.MORPH_OPEN,np.ones((3,3)))>0   # 縁の 1〜2 画素のずれは数えない
        gone=~b|(a&(np.where(b,ZB[i],9)>np.where(a,ZA[i],0)+hi))   # 今の面が無くなる向きの食い違い
        for Z,q in((ZA,a),(ZB,b&df)): z=Z[i][q];X=np.stack([(u0[q]-K[2])/K[0]*z,(v0[q]-K[3])/K[1]*z,z],-1)@d.R[i].T+d.t[i];c=np.floor((X-lo)/cell).astype(int);o=((c>=0)&(c<m)).all(1);k=tuple(c[o].T);np.add.at(S,k,(df[q]&~(gone[q]&(X[:,1]<d.fl+E_('FH',.006)*U**.5)&~ln[tuple(np.clip(c[:,[0,2]],0,np.array(m)[[0,2]]-1).T)]))[o]);np.add.at(C,k,1)
    s,c=G(S,.7),G(C,.7);return np.where(c>.5,s/np.maximum(c,1e-9),0),C>0
def lone(d,cell,lo,m,U): # 床に張りついた薄い面（上 10〜24 mm に物が続かない柱）＝影のかたまりの候補
    from scipy.ndimage import binary_dilation as bd;P,_=samp(d.V,d.F,400000,np.random.default_rng(2));h=(P[:,1]-d.fl)/U**.5;c=np.clip(np.floor((P-lo)/cell).astype(int),0,np.array(m)-1);a=np.zeros((m[0],m[2]),bool);b=a.copy();a[tuple(c[:,[0,2]].T)]=True;q=c[(h>.010)&(h<.024)];b[q[:,0],q[:,2]]=True;return a&~bd(b)
def formal(V,F,lo,cell,m): # 今の面が型どおり（平面・回転体などの当てはめ）か：頂点の向きと隣の平均との差（度）を升ごとに中央値の代わりの平均で
    import scipy.sparse as S;n=vnor(V,F);e=np.concatenate([F[:,[0,1]],F[:,[1,2]],F[:,[2,0]]]);A=S.coo_matrix((np.ones(len(e)*2),(np.r_[e[:,0],e[:,1]],np.r_[e[:,1],e[:,0]])),(len(V),)*2).tocsr();A.data[:]=1;q=A@n;q/=np.linalg.norm(q,axis=1)[:,None]+1e-12;r=np.minimum(np.degrees(np.arccos(np.clip((q*n).sum(1),-1,1))),30)
    P,_=samp(V,F,400000,np.random.default_rng(1));r=r[KT(V).query(P)[1]];c=np.clip(np.floor((P-lo)/cell).astype(int),0,m-1);a=np.zeros(m);b=np.zeros(m);np.add.at(a,tuple(c.T),r);np.add.at(b,tuple(c.T),1);
    if E_('FMED',1)==0: return np.where(b>0,a/np.maximum(b,1),np.nan),r
    g=np.zeros(m);np.add.at(g,tuple(c.T),r<E_('FM',1.5));return np.where(b>0,np.where(g>=.5*np.maximum(b,1),0.,9.),np.nan),r   # 半分以上がなめらか＝型どおり。角の折れ目 1 本で平均が上がるのを避ける
if __name__=='__main__':
    D,O,f,NP=sys.argv[1:5];d=load(D,O,int(NP));z=np.load(f);fm=f.replace('.npz','_m.npz')
    if not os.path.exists(fm): V,F,_=mesh(d,z);np.savez(fm,V=V,F=F)
    m=np.load(fm);U=float(z['u']) if 'u' in z else 1.;cell=.006*U**.5;lo=d.V.min(0)-.03*U;n=np.ceil((d.V.max(0)+.03*U-lo)/cell).astype(int);ZA,ZB=zs(d,d.V,d.F),zs(d,m['V'],m['F']);sc=lambda v,f_,Z:shape(d,(q:=samp(v,f_,200000,np.random.default_rng(0)))[0],lambda i:np.isfinite(Z[i]),q) if d.true else ''
    print('今　',sc(d.V,d.F,ZA));print('新　',sc(m['V'],m['F'],ZB))
    for hi,ct in[(float(a.split(',')[0]),float(a.split(',')[1])) for a in(sys.argv[5:] or ['.002,.15'])]:
        r,occ=dgate(d,ZA,ZB,cell,lo,n,U,hi*U**.5);fr,rr=formal(d.V,d.F,lo,cell,n);ok=fr<E_('FM',1.5);print('面のでこぼこ 度',np.percentile(rr,[25,50,75]).round(2),'型どおりの升 %.0f %%'%(100*ok[~np.isnan(fr)].mean()));w=r-ct;w=np.where(G(ok.astype(float),1.)/np.maximum(G((~np.isnan(fr)).astype(float),1.),1e-6)>.5,-1.,w);y=lo[1]+(np.arange(n[1])+.5)*cell;lw=lone(d,cell,lo,n,U)[:,None]&(y<d.fl+.010*U**.5+cell)[None,:,None];w=np.where(lw,r-ct,w);V,F,_=merged(d,z,w,lo,cell,(d.V,d.F));ZC=zs(d,V,F);np.savez(f.replace('.npz','_g.npz'),V=V,F=F);a=agree(d,ZA,ZC);print('%.4f %.2f 新を採る升 %.0f %% 似方 %.3f→%.3f 合う画素 %.0f→%.0f'%(hi,ct,100*(w>0)[occ].mean(),*a),sc(V,F,ZC),flush=True)
