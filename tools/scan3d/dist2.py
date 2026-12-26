import numpy as np,json,sys
sys.argv=['x']; from bias import run
import os
L=[l.split() for l in open('p0/poses.txt')]; K=L[-1]; nm=[l[0] for l in L[:-1]]; R=np.array([l[1:10] for l in L[:-1]],float).reshape(-1,3,3); C=np.array([l[10:13] for l in L[:-1]],float)
at={p['file']:(np.array(p['R'],float).reshape(3,3),np.array(p['t'],float),p['timeNs']*1e-9) for p in json.load(open('S/scan.json'))['photos']}; Ra=np.array([at[n][0] for n in nm]); Ca=np.array([at[n][1] for n in nm]); T=np.array([at[n][2] for n in nm]); B=np.loadtxt('p0/box.txt'); mid=B.mean(0)
import cv2
def save(d,R,C): os.makedirs(d,exist_ok=True); open(d+'/poses.txt','w').write('\n'.join(n+' '+' '.join('%.8f'%v for v in np.r_[r.ravel(),c]) for n,r,c in zip(nm,R,C))+'\n'+' '.join(K)+'\n')
el=np.degrees(np.arctan2(C[:,1]-mid[1],np.hypot(C[:,0]-mid[0],C[:,2]-mid[2])))
# 物の上の点を、高い段（仰角 10° 以上）の写真と 5 点以上共有する写真を「確か」とする（輪郭は使わない）
O=np.loadtxt('x5/obs.txt'); lo=B.min(0)-.03;hi=B.max(0)+.03; X=O[:,3:6]; g=np.unique(X,axis=0,return_inverse=True)[1].ravel(); on=(X>lo).all(1)&(X<hi).all(1)&(X[:,1]>B[:,1].min()+.006); I=O[:,0].astype(int); up=np.zeros(g.max()+1,bool); up[g[(el[I]>10)]]=True
share=np.array([(on&(I==i)&up[g]).sum() for i in range(len(nm))]); floor_=np.array([((I==i)&up[g]).sum() for i in range(len(nm))]); sure=(el>10)|(share>=5); print('2) 不確かな写真',(~sure).sum(),[n[7:11] for n,s in zip(nm,sure) if not s])
# 補正 = 最小二乗の姿勢 と ARCore の姿勢 の差（箱の中心での回転と移動）。不確かな写真は、時間の前後の確かな写真の補正を、経過に比例して配る（閉合差の配賦）
dR=np.einsum('nij,nkj->nik',R,Ra); dt=C-np.einsum('nij,nj->ni',dR,Ca-mid)-mid
w=np.array([cv2.Rodrigues(d)[0].ravel() for d in dR]); path=np.r_[0,np.cumsum(np.linalg.norm(np.diff(Ca,axis=0),axis=1))]
R2,C2=R.copy(),C.copy(); s=np.where(sure)[0]
for i in np.where(~sure)[0]:
    a=s[s<i][-3:]; b=s[s>i][:3]; 
    pa=(np.median(w[a],0),np.median(dt[a],0),path[a].mean()) if len(a) else None; pb=(np.median(w[b],0),np.median(dt[b],0),path[b].mean()) if len(b) else None
    if pa is None or pb is None: q=pa or pb; W,D=q[0],q[1]
    else: k=(path[i]-pa[2])/(pb[2]-pa[2]); W=pa[0]*(1-k)+pb[0]*k; D=pa[1]*(1-k)+pb[1]*k
    M=cv2.Rodrigues(W)[0]; R2[i]=M@Ra[i]; C2[i]=mid+M@(Ca[i]-mid)+D
save('w/d_ar',np.einsum('ij,njk->nik',cv2.Rodrigues(np.median(w[sure],0))[0],Ra),mid+(Ca-mid)@cv2.Rodrigues(np.median(w[sure],0))[0].T+np.median(dt[sure],0)); save('w/d_dist',R2,C2)
def show(t,d,b):
    r=run(np.loadtxt(b),d,quiet=True); m=np.array([x[3] for x in r]); print('   %-34s 不確かな写真 中央 %.1f 最大 %.1f mm | 全体 3mm超 %d'%(t,np.median(m[~sure]),m[~sure].max(),(m>3).sum()))
import io,contextlib
for t,d,b in (('最小二乗だけ（v0.114）','p0','p0/box.txt'),('ARCore のまま（全体で合わせただけ）','w/d_ar','p0/box.txt'),('食い違いを前後から配る','w/d_dist','p0/box.txt'),('箱の輪郭で逆算（v0.115）','tnear','tnear/box.txt')):
    show(t,d,b)
