import numpy as np,json
from scipy.stats import spearmanr
for n,sc in (('S','S'),('F','S2/Scan_20261223_123932')):
    z=np.load('w/raw_%s.npz'%n); T,e,R,C,path=z['T'],z['e'],z['R'],z['C'],z['path']; A=np.array([float(l.split()[0]) for l in open(sc+'/rec_poses.txt') if l[0]!='#' and len(l.split())>=8])*1e-9; A.sort(); A=A[np.r_[True,np.diff(A)>.005]]-A[0]; dg=np.diff(A); gi=np.where(dg>.25)[0]
    de=np.linalg.norm(np.diff(e,axis=0),axis=1)*1000; dt=np.diff(T); dp=np.diff(path); an=np.degrees(np.arccos(np.clip(np.einsum('ij,ij->i',R[1:,:,2],R[:-1,:,2]),-1,1))); g=np.array([dg[gi][(A[gi]>=a)&(A[gi]<b)].sum() for a,b in zip(T[:-1],T[1:])]); V=np.c_[dt,dp,an,g,dt-g]
    print('==',n,'隣の写真までの、ずれの変化との順位相関：'+' '.join('%s %.2f'%(k,spearmanr(V[:,i],de)[0]) for i,k in enumerate(('時間','動いた距離','向きの変化','映像の停止','映像のある時間'))))
    x=np.linalg.lstsq(np.c_[dp,g,dt-g],de**2,rcond=None)[0]; print('   ずれ²の内訳 1m動くごと %.0f 停止1秒ごと %.0f 映像1秒ごと %.0f mm²'%tuple(x))
# 不確かな 16 枚を、確かな写真のズレから予想する（正解＝v0.115 の姿勢）。生の ARCore ＋ 規則の入れ方を変える
z=np.load('w/raw_S.npz'); T,e,C,R=z['T'],z['e'],z['C'],z['R']; nm=[l.split()[0][7:11] for l in open('a2/poses.txt')][:-1]; bad=np.array([q in '0177 0180 0181 0186 0187 0188 0189 0194 0195 0199 0200 0205 0206 0210 0211 0234'.split() for q in nm]); f=R[:,:,2]
def gp(tr,te,mode):
    d=np.abs(T[:,None]-T[None]); p=np.linalg.norm(C[:,None]-C[None],axis=2); k=np.exp(-d/20.)
    if mode=='場所': k=np.exp(-p/.3)
    if mode=='時間＋場所': k=.6*np.exp(-d/20.)+.4*np.exp(-p/.3)
    K=k[np.ix_(tr,tr)]+np.eye(len(tr))*.01; return k[np.ix_(te,tr)]@np.linalg.solve(K,e[tr]-e[tr].mean(0))+e[tr].mean(0)
def lin(tr,te): return np.stack([np.interp(T[te],T[tr],e[tr,c]) for c in range(3)],1)
s=np.where(~bad)[0]; b=np.where(bad)[0]; sh=lambda q:'中央 %.1f 9割 %.1f 最大 %.1f mm'%(np.median(q),np.quantile(q,.9),q.max())
print('流れた 16 枚：補正なし '+sh(np.linalg.norm(e[b]-np.median(e[s],0),axis=1)*1000)); print('   時間で内挿 '+sh(np.linalg.norm(e[b]-lin(s,b),axis=1)*1000))
for m in('時間','場所','時間＋場所'): print('   統計的な予想（%s） '%m+sh(np.linalg.norm(e[b]-gp(s,b,m),axis=1)*1000))
print('確かな写真を 1 枚ずつ抜いて予想（記録ごと）'); 
for n in 'SF':
    z=np.load('w/raw_%s.npz'%n); T,e,C=z['T'],z['e'],z['C']; r={}
    for m in('時間','場所','時間＋場所'):
        q=[]
        for i in range(0,len(T)): tr=np.where(np.abs(T-T[i])>8)[0]; q.append(np.linalg.norm(e[i]-gp(tr,[i],m)[0])*1000)
        r[m]=np.array(q)
    print('  ',n,'前後 8 秒の手がかりなし：補正なし %.1f '%(np.median(np.linalg.norm(e-np.median(e,0),axis=1))*1000)+' '.join('%s %.1f'%(k,np.median(v)) for k,v in r.items()))
